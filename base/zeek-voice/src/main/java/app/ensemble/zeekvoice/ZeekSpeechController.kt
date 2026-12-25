/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, engine-agnostic speech controller for Zeek DJ, YouRadio, and player commentary.
 *
 * Separates two independent online TTS providers:
 * 1. [TtsProvider.EDGE_TTS] — Microsoft Edge neural TTS via WebSocket (primary online, no API key).
 * 2. [TtsProvider.EIST_TTS] — Éist OpenAI-compatible API (`eist-1`, secondary online, BYO free key).
 *
 * No neural models are downloaded or executed locally. Remote audio streams directly to a bounded
 * disk LRU cache (`16 MB`, `64` entries) with in-flight deduplication and non-blocking playback.
 * Music is only ducked while audio is actively playing and is never interrupted on TTS failure.
 */
class ZeekSpeechController private constructor(
    context: Context,
    private val duckCallback: (Float) -> Unit,
    shouldRequestAudioFocus: () -> Boolean,
) {
    private val appContext = context.applicationContext
    val repository = VoiceRepository(appContext)
    val policy = ZeekCommentaryPolicy()

    private val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "zeek-voice-worker").apply { isDaemon = true }
    }
    private val workerDispatcher = workerExecutor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + workerDispatcher)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val audioCache = TtsAudioCache(File(appContext.cacheDir, "zeek-tts-cache"))
    @Volatile
    private var focusPredicate: () -> Boolean = shouldRequestAudioFocus
    private val audioOutput = VoiceAudioOutput(
        context = appContext,
        duckCallback = { gain -> duckHandler(gain) },
        shouldRequestAudioFocus = { focusPredicate() },
        volumeProvider = { repository.voiceVolume.value },
    )

    @Volatile
    private var duckHandler: (Float) -> Unit = duckCallback

    private val edgeProvider = EdgeTtsProvider(settingsProvider = { repository.edgeSettings.value })
    private val eistProvider = EistTtsProvider(settingsProvider = { repository.eistSettings.value })

    private val remoteProviders: Map<TtsProvider, RemoteTtsProvider> = mapOf(
        TtsProvider.EDGE_TTS to edgeProvider,
        TtsProvider.EIST_TTS to eistProvider,
    )

    private val _edgeVoices = MutableStateFlow<List<EdgeTtsVoice>>(EdgeTtsProvider.FALLBACK_VOICES)
    val edgeVoices: StateFlow<List<EdgeTtsVoice>> = _edgeVoices.asStateFlow()

    private val _edgeVoicesLoading = MutableStateFlow(false)
    val edgeVoicesLoading: StateFlow<Boolean> = _edgeVoicesLoading.asStateFlow()

    private val _eistVoices = MutableStateFlow<List<EistTtsVoice>>(EistTtsProvider.FALLBACK_VOICES)
    val eistVoices: StateFlow<List<EistTtsVoice>> = _eistVoices.asStateFlow()

    private val _eistVoicesLoading = MutableStateFlow(false)
    val eistVoicesLoading: StateFlow<Boolean> = _eistVoicesLoading.asStateFlow()

    private val _eistUsage = MutableStateFlow<EistUsageInfo?>(null)
    val eistUsage: StateFlow<EistUsageInfo?> = _eistUsage.asStateFlow()

    private val _eistUsageLoading = MutableStateFlow(false)
    val eistUsageLoading: StateFlow<Boolean> = _eistUsageLoading.asStateFlow()

    private val _cacheBytes = MutableStateFlow(audioCache.sizeBytes())
    val cacheBytes: StateFlow<Long> = _cacheBytes.asStateFlow()

    private val _status = MutableStateFlow(
        SpeechStatus(
            runtimeReady = true,
            activeVoiceName = resolveActiveVoiceLabel(),
            activeEngine = engineTypeFor(repository.provider.value),
            activeProvider = repository.provider.value,
        ),
    )
    val status: StateFlow<SpeechStatus> = _status.asStateFlow()

    private val requestSeq = AtomicLong(0L)
    @Volatile private var currentJob: Job? = null
    @Volatile private var lastUserInteractionAtMs: Long = 0L

    init {
        scope.launch {
            repository.provider.collect { refreshStatusHeader() }
        }
        scope.launch {
            repository.edgeSettings.collect { refreshStatusHeader() }
        }
        scope.launch {
            repository.eistSettings.collect { refreshStatusHeader() }
        }
    }

    /** Updates the music-duck callback without rebuilding the singleton controller. */
    fun setDuckCallback(callback: (Float) -> Unit) {
        duckHandler = callback
    }

    /** Controls whether transient OS audio focus is requested (skip when in-app ducking covers playback). */
    fun setShouldRequestAudioFocus(predicate: () -> Boolean) {
        focusPredicate = predicate
    }

    /** Returns the user-friendly name of the currently active voice inside the active provider. */
    fun resolveActiveVoiceLabel(): String = when (repository.provider.value) {
        TtsProvider.EDGE_TTS -> {
            val id = repository.edgeSettings.value.voice
            _edgeVoices.value.firstOrNull { it.shortName == id }?.displayName ?: id
        }
        TtsProvider.EIST_TTS -> {
            val id = repository.eistSettings.value.voice
            _eistVoices.value.firstOrNull { it.id == id }?.displayName ?: id
        }
    }

    private fun refreshStatusHeader() {
        val provider = repository.provider.value
        val activeLabel = resolveActiveVoiceLabel()
        _status.update {
            it.copy(
                runtimeReady = true,
                activeVoiceName = activeLabel,
                activeEngine = engineTypeFor(provider),
                activeProvider = provider,
            )
        }
    }

    private fun engineTypeFor(provider: TtsProvider): VoiceEngineType = when (provider) {
        TtsProvider.EDGE_TTS -> VoiceEngineType.EDGE_TTS
        TtsProvider.EIST_TTS -> VoiceEngineType.EIST_TTS
    }

    fun setEnabled(value: Boolean) {
        repository.setEnabled(value)
        if (!value) stop()
    }

    fun setProvider(provider: TtsProvider) {
        stop()
        repository.setProvider(provider)
        val activeLabel = resolveActiveVoiceLabel()
        _status.update {
            it.copy(
                activeProvider = provider,
                activeEngine = engineTypeFor(provider),
                activeVoiceName = activeLabel,
                fallbackFrom = null,
                lastError = null,
            )
        }
        if (provider == TtsProvider.EDGE_TTS && _edgeVoices.value === EdgeTtsProvider.FALLBACK_VOICES) {
            refreshEdgeVoices(force = false)
        } else if (provider == TtsProvider.EIST_TTS && _eistVoices.value === EistTtsProvider.FALLBACK_VOICES) {
            refreshEistVoices(force = false)
        }
    }

    fun setAutoFallbackOnline(enabled: Boolean) {
        repository.setAutoFallbackOnline(enabled)
    }

    fun notifyUserControlInteraction() {
        lastUserInteractionAtMs = System.currentTimeMillis()
    }

    fun updateEdgeSettings(settings: EdgeTtsSettings, activateProvider: Boolean = false) {
        repository.updateEdgeSettings(settings, activateProvider = activateProvider)
        refreshStatusHeader()
    }

    fun updateEistSettings(settings: EistTtsSettings, activateProvider: Boolean = false) {
        repository.updateEistSettings(settings, activateProvider = activateProvider)
        refreshStatusHeader()
    }

    fun setRate(value: Float) = repository.setRate(value)
    fun setPitch(value: Float) = repository.setPitch(value)
    fun setVoiceVolume(value: Float) {
        repository.setVoiceVolume(value)
        audioOutput.setVolume(repository.voiceVolume.value)
    }
    fun setFrequency(value: CommentaryFrequency) = repository.setFrequency(value)
    fun setStyle(value: VoiceStyle) = repository.setStyle(value)

    fun refreshEdgeVoices(force: Boolean = false) {
        if (_edgeVoicesLoading.value) return
        _edgeVoicesLoading.value = true
        ioScope.launch {
            try {
                edgeProvider.fetchVoices(forceRefresh = force).fold(
                    onSuccess = { list ->
                        _edgeVoices.value = list
                        refreshStatusHeader()
                    },
                    onFailure = { err ->
                        _status.update { it.copy(lastError = err.message) }
                    },
                )
            } finally {
                _edgeVoicesLoading.value = false
            }
        }
    }

    fun refreshEistVoices(force: Boolean = false) {
        if (_eistVoicesLoading.value) return
        _eistVoicesLoading.value = true
        ioScope.launch {
            try {
                eistProvider.fetchVoices(forceRefresh = force).fold(
                    onSuccess = { list ->
                        _eistVoices.value = list
                        refreshStatusHeader()
                    },
                    onFailure = { err ->
                        _status.update { it.copy(lastError = err.message) }
                    },
                )
            } finally {
                _eistVoicesLoading.value = false
            }
        }
    }

    fun refreshEistUsage() {
        if (_eistUsageLoading.value) return
        _eistUsageLoading.value = true
        ioScope.launch {
            try {
                eistProvider.fetchUsage().fold(
                    onSuccess = { info -> _eistUsage.value = info },
                    onFailure = { err ->
                        _status.update { it.copy(lastError = err.message) }
                    },
                )
            } finally {
                _eistUsageLoading.value = false
            }
        }
    }

    fun clearAudioCache() {
        ioScope.launch {
            audioCache.clear()
            _cacheBytes.value = audioCache.sizeBytes()
        }
    }

    /**
     * Speaks a caller-provided line with the active TTS provider and voice, independent of
     * Zeek's own enabled flag and commentary policy. Used by other features (such as EL) that
     * schedule their own commentary and volume. Non-blocking; never throws.
     */
    fun speakLine(text: String, volumeOverride: Float? = null) {
        val prefs = VoicePrefsSnapshot(
            enabled = repository.enabled.value,
            provider = repository.provider.value,
            style = repository.style.value,
            rate = repository.rate.value,
            pitch = repository.pitch.value,
            allowFallback = repository.autoFallbackOnline.value,
        )
        val plan = SpeechLinePlanner.planDirect(text, volumeOverride, prefs) ?: return
        enqueueSpeech(
            text = plan.text,
            provider = plan.provider,
            style = plan.style,
            allowFallback = plan.allowFallback,
            effectiveRate = plan.rate,
            effectivePitch = plan.pitch,
            volumeOverride = plan.volumeOverride,
        )
    }

    /** Adjusts the active speech output volume live without changing Zeek's saved preference. */
    fun setOutputVolume(volume: Float) {
        audioOutput.setVolume(volume)
    }

    /** Policy-gated DJ, YouRadio, or playback commentary. Non-blocking; never throws. */
    fun speakEvent(context: CommentaryContext) {
        if (!SpeechLinePlanner.eventsAllowed(repository.enabled.value) && context.trigger != CommentaryTrigger.TEST_PREVIEW) return
        val effectiveContext = context.copy(
            isUserInteracting = context.isUserInteracting ||
                policy.shouldSuppressForInteraction(lastUserInteractionAtMs, context.nowMs),
        )
        val frequency = repository.frequency.value
        val style = repository.style.value
        val line = policy.decide(effectiveContext, frequency, style) ?: return
        enqueueSpeech(
            text = line,
            provider = repository.provider.value,
            style = style,
            allowFallback = repository.autoFallbackOnline.value,
        )
    }

    /** Speaks a short preview using the currently active provider and voice. */
    fun testActiveVoice(trackTitle: String = "Midnight Drive") {
        val style = repository.style.value
        val line = policy.decide(
            CommentaryContext(trigger = CommentaryTrigger.TEST_PREVIEW, trackTitle = trackTitle),
            CommentaryFrequency.HIGH,
            style,
        ) ?: "Hey, this is Zeek — ready for your next mix."
        enqueueSpeech(
            text = line,
            provider = repository.provider.value,
            style = style,
            allowFallback = repository.autoFallbackOnline.value,
        )
    }

    /** Previews a Microsoft Edge neural voice temporarily without persisting or activating Edge. */
    fun previewEdgeVoice(voice: EdgeTtsVoice, customLine: String? = null) {
        val style = repository.style.value
        val line = customLine ?: "Hey, this is ${voice.displayName} speaking through Microsoft Edge."
        val ephemeral = repository.edgeSettings.value.copy(voice = voice.shortName, language = voice.locale)
        enqueueSpeech(
            text = line,
            provider = TtsProvider.EDGE_TTS,
            style = style,
            allowFallback = false,
            edgeSettingsOverride = ephemeral,
        )
    }

    /** Previews an Éist voice temporarily without persisting or activating Éist. */
    fun previewEistVoice(voice: EistTtsVoice, customLine: String? = null) {
        val style = repository.style.value
        val line = customLine ?: "Hey, this is ${voice.name} speaking through Éist."
        val ephemeral = repository.eistSettings.value.copy(voice = voice.id)
        enqueueSpeech(
            text = line,
            provider = TtsProvider.EIST_TTS,
            style = style,
            allowFallback = false,
            eistSettingsOverride = ephemeral,
        )
    }

    private fun enqueueSpeech(
        text: String,
        provider: TtsProvider,
        style: VoiceStyle,
        allowFallback: Boolean,
        edgeSettingsOverride: EdgeTtsSettings? = null,
        eistSettingsOverride: EistTtsSettings? = null,
        effectiveRate: Float? = null,
        effectivePitch: Float? = null,
        volumeOverride: Float? = null,
    ) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return

        val seq = requestSeq.incrementAndGet()
        cancelCurrentWork()

        val rate = effectiveRate ?: (repository.rate.value * style.rateMultiplier)
            .coerceIn(VoiceRepository.MIN_RATE, VoiceRepository.MAX_RATE)
        val pitch = effectivePitch ?: (repository.pitch.value * style.pitchMultiplier)
            .coerceIn(VoiceRepository.MIN_PITCH, VoiceRepository.MAX_PITCH)

        currentJob = scope.launch {
            val startedMs = SystemClock.elapsedRealtime()
            val activeLabel = resolveActiveVoiceLabel()
            _status.update {
                it.copy(
                    runtimeReady = true,
                    activeProvider = provider,
                    activeEngine = engineTypeFor(provider),
                    activeVoiceName = activeLabel,
                    synthesizing = true,
                    speaking = false,
                    fromCache = false,
                    fallbackFrom = null,
                    lastError = null,
                    lastLine = cleanText,
                )
            }

            try {
                // Online providers synthesize BEFORE ducking so music is never muted on slow/failed requests.
                val outcome = TtsProviderRouter.synthesizeOnline(
                    selected = provider,
                    autoFallbackOnline = allowFallback,
                    providers = remoteProviders,
                    request = TtsSynthesisRequest(
                        text = cleanText,
                        rateMultiplier = rate,
                        pitchMultiplier = pitch,
                        edgeSettingsOverride = edgeSettingsOverride,
                        eistSettingsOverride = eistSettingsOverride,
                    ),
                    cache = audioCache,
                )
                if (seq != requestSeq.get()) return@launch

                val artifact = outcome.artifact
                val usedProvider = outcome.usedProvider
                if (artifact == null || usedProvider == null) {
                    _status.update {
                        it.copy(
                            synthesizing = false,
                            speaking = false,
                            fallbackFrom = null,
                            lastError = outcome.error?.message ?: "${provider.displayName} failed to generate speech.",
                        )
                    }
                    return@launch
                }

                _cacheBytes.value = audioCache.sizeBytes()
                _status.update {
                    it.copy(
                        synthesizing = false,
                        speaking = true,
                        activeProvider = usedProvider,
                        activeEngine = engineTypeFor(usedProvider),
                        fromCache = artifact.fromCache,
                        fallbackFrom = outcome.fallbackFrom,
                        lastLatencyMs = SystemClock.elapsedRealtime() - startedMs,
                        lastError = null,
                    )
                }

                val sizeBytes = artifact.file.length()
                val playback = audioOutput.playAudioFile(artifact.file, artifact.format, volumeOverride)
                val errorDetail = playback.exceptionOrNull()?.let { err ->
                    val ct = artifact.contentType?.let { ", $it" }.orEmpty()
                    val detail = "${err.message ?: "Audio playback failed."} [${usedProvider.shortLabel}, ${artifact.format}, ${sizeBytes}B$ct]"
                    runCatching { android.util.Log.w("ZeekVoice", detail, err) }
                    detail
                }
                if (playback.isFailure) {
                    audioCache.evict(artifact.file)
                    _cacheBytes.value = audioCache.sizeBytes()
                }
                if (seq == requestSeq.get()) {
                    _status.update {
                        it.copy(
                            synthesizing = false,
                            speaking = false,
                            lastError = errorDetail,
                        )
                    }
                }
            } catch (_: CancellationException) {
                if (seq == requestSeq.get()) {
                    _status.update { it.copy(synthesizing = false, speaking = false) }
                }
            } catch (t: Throwable) {
                if (seq == requestSeq.get()) {
                    _status.update {
                        it.copy(
                            synthesizing = false,
                            speaking = false,
                            lastError = t.message?.take(160) ?: "Speech playback error.",
                        )
                    }
                }
            }
        }
    }

    private fun cancelCurrentWork() {
        currentJob?.cancel()
        currentJob = null
        edgeProvider.cancelActive()
        eistProvider.cancelActive()
        audioOutput.stop()
    }

    fun stop() {
        requestSeq.incrementAndGet()
        cancelCurrentWork()
        _status.update { it.copy(synthesizing = false, speaking = false) }
    }

    /** Trims disk cache on memory pressure; no audio buffers are retained in RAM. */
    fun onTrimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            stop()
            ioScope.launch {
                audioCache.evictIfNeeded()
                _cacheBytes.value = audioCache.sizeBytes()
            }
        }
    }

    companion object {
        @Volatile private var instance: ZeekSpeechController? = null

        fun get(
            context: Context,
            duckCallback: (Float) -> Unit = NO_OP_DUCK,
        ): ZeekSpeechController =
            instance ?: synchronized(this) {
                instance ?: ZeekSpeechController(
                    context.applicationContext,
                    duckCallback,
                    { true },
                ).also {
                    instance = it
                }
            }.also { existing ->
                if (duckCallback !== NO_OP_DUCK) existing.setDuckCallback(duckCallback)
            }

        fun peek(): ZeekSpeechController? = instance

        private val NO_OP_DUCK: (Float) -> Unit = {}
    }
}
