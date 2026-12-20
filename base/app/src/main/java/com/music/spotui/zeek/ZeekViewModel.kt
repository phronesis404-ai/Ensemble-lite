/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.ensemble.zeekvoice.CommentaryContext
import app.ensemble.zeekvoice.CommentaryTrigger
import app.ensemble.zeekvoice.ZeekSpeechController
import app.myspoti.automix.DjSetPlanner
import app.myspoti.automix.DjTrackCandidate
import app.myspoti.automix.DjTrackSource
import app.myspoti.automix.DjVibe
import app.myspoti.automix.DjVibeSpec
import app.myspoti.automix.ZeekFeedback
import app.myspoti.engine.R
import com.music.spotui.data.api.SpotifySync
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.widget.Toast
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.snapshotFlow

class ZeekViewModel : ViewModel() {
    data class PlayingTrack(
        val id: String = "",
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val cover: String = "",
        val artistIds: List<String> = emptyList(),
        val bpm: Double? = null,
        val bpmVerified: Boolean = false,
        val key: Int? = null,
        /** Catalogue tempo (Deezer/SonoVault) for a Spotify track; the analyzer's [bpm] wins when present. */
        val tempo: Double? = null,
        val tempoSource: String? = null,
    ) {
        val effectiveBpm: Double? get() = bpm ?: tempo
    }

    /** One discovered track with the signals the planner may use. */
    private data class Pooled(
        val song: SongsModel,
        val affinity: Double,
        val genres: Set<String>,
        val tempo: ZeekTempo.Tempo?,
        val features: ZeekTempo.AudioFeatures? = null,
    )

    data class Suggestion(
        val song: SongsModel,
        val candidate: DjTrackCandidate,
        val reasons: List<String>,
        val score: Double,
    )

    enum class QueueStatus { IDLE, QUEUING, QUEUED, FAILED }

    val current = mutableStateOf(PlayingTrack())
    val vibe = ZeekSetStore.vibe
    val suggestions = mutableStateListOf<Suggestion>()
    val loading = mutableStateOf(false)
    val statusLabel = mutableStateOf("")
    val queueStatuses = mutableStateMapOf<String, QueueStatus>()
    val feedback = mutableStateOf(ZeekFeedback())
    val voiceEnabled = mutableStateOf(false)
    val voiceReady = mutableStateOf(false)
    val selectedVoice = mutableStateOf("")
    val voiceRate = mutableStateOf(1.0f)

    private data class RankResult(
        val suggestions: List<Suggestion>,
        val reasonTags: Map<String, List<String>>,
    )

    private val feedbackStore = ZeekFeedbackStore(Graph.app)
    val speechController: ZeekSpeechController = ZeekSpeechController.get(Graph.app) { gain ->
        SongPlayer.setVoiceDuckGain(gain)
    }
    private var discoveryJob: Job? = null
    private var pendingStartDjJob: Job? = null
    private var discoveryGeneration = 0L
    private var rerankJob: Job? = null
    private var steerJob: Job? = null
    private var rankGeneration = 0L
    private val queueLock = Any()
    private val queueInFlight = mutableSetOf<String>()
    private var mixRound = 0
    private var lastMixTrackId = ""
    private val previousMixIds = linkedSetOf<String>()
    private var lastTrackId = ""
    private var latestCandidates: List<Pooled> = emptyList()
    private var currentGenres: Set<String> = emptySet()
    private var lastTemplate = -1

    init {
        ZeekSetStore.init(Graph.app)
        CustomVibeStore.init(Graph.app)
        ZeekTimeAware.init(Graph.app)
        feedback.value = feedbackStore.snapshot().also { ZeekSetStore.feedback.value = it }
        voiceEnabled.value = speechController.repository.enabled.value
        selectedVoice.value = speechController.repository.selectedVoiceId.value
        voiceRate.value = speechController.repository.rate.value
        voiceReady.value = true
        // Keep ZeekScreen & ImmersiveZeekScreen in sync when edited from ZeekVoiceStudioSheet or Settings.
        viewModelScope.launch {
            speechController.repository.enabled.collect { voiceEnabled.value = it }
        }
        viewModelScope.launch {
            speechController.repository.selectedVoiceId.collect { selectedVoice.value = it }
        }
        viewModelScope.launch {
            speechController.repository.rate.collect { voiceRate.value = it }
        }
    }

    /** Refresh the now-playing context from Revera's existing player facade. */
    fun syncCurrent(): PlayingTrack {
        val state = Graph.currentSongState
        val local = if (LocalPlayer.active.value) LocalPlayer.current() else null
        val currentId = ZeekSetActions.resolveCurrentSpotifyId(
            localActive = local != null,
            localSpotifyId = local?.let(LocalPlayer::spotifyIdOf),
            engineTrackId = SongPlayer.currentTrackId,
        )
        val engineSong = SongPlayer.engineQueue.value.current
        val listSong = state.queue.value.getOrNull(state.songIndex.value)
        val song = listOfNotNull(engineSong, listSong).firstOrNull { it.spotifyTrackId == currentId }
            ?: engineSong ?: listSong
        val analysis = local?.let { com.music.spotui.automix.AutoMix.analysis(it.uri) }
        val id = currentId.ifBlank { song?.spotifyTrackId.orEmpty() }
        val cachedMeta = local?.let { com.music.spotui.data.local.TrackIdentityResolver.cached(it.uri.toString()) }
        val resolvedArtists = listOfNotNull(
            engineSong?.artistIds?.takeIf { it.isNotEmpty() },
            listSong?.artistIds?.takeIf { it.isNotEmpty() },
            ZeekSetStore.artistIdsFor(id).takeIf { it.isNotEmpty() },
            cachedMeta?.artistIds?.takeIf { it.isNotEmpty() },
        ).firstOrNull().orEmpty()
        // A looked-up tempo belongs to the track it was found for; keep it while that track plays.
        val prior = current.value.takeIf { it.id == id && id.isNotBlank() }
        return PlayingTrack(
            id = id,
            title = state.title.value.ifBlank { song?.title.orEmpty() }.ifBlank { local?.title.orEmpty() },
            artist = state.singer.value.ifBlank { song?.singer.orEmpty() }.ifBlank { local?.artist.orEmpty() },
            album = state.album.value.ifBlank { song?.album.orEmpty() }.ifBlank { local?.album.orEmpty() },
            cover = state.coverUri.value.ifBlank { song?.coverUri.orEmpty() },
            artistIds = resolvedArtists,
            bpm = analysis?.bpm,
            bpmVerified = false,
            key = analysis?.key?.takeIf { it >= 0 },
            tempo = prior?.tempo,
            tempoSource = prior?.tempoSource,
        ).also { current.value = it }
    }

    fun loadIfNeeded(context: Context? = null) {
        val playing = syncCurrent()
        if (ZeekSetStore.active.value) {
            lastTrackId = playing.id
            if (isSpotifyId(playing.id) &&
                ZeekSetStore.shouldAutoRebuildForTrack(playing.id) &&
                context != null &&
                !ZeekSetActions.building.value &&
                !ZeekSetActions.queuing.value
            ) {
                ZeekSetActions.rebuildForTrack(context, playing.id)
            }
            return
        }
        if (playing.id == lastTrackId && (suggestions.isNotEmpty() || loading.value)) return
        lastTrackId = playing.id
        mixRound = 0
        lastMixTrackId = playing.id
        previousMixIds.clear()
        // Reopening the interface refreshes its cards only; the app-wide queue replenisher owns
        // the live set, so navigation never replaces or interrupts the queue already in progress.
        refresh(mixItUp = false, statusText = "Finding tracks…")
    }

    fun chooseVibe(next: DjVibe, context: Context) {
        val hadCustom = CustomVibeStore.activeCustomId.value != null
        val priorVibeLabel = CustomVibeStore.activeCustomVibe()?.displayName ?: vibe.value.displayName
        if (!hadCustom && vibe.value == next) return
        CustomVibeStore.selectCustom(null)
        val priorTrackId = current.value.id
        val playing = syncCurrent()
        val keepDjRunning = ZeekSetStore.active.value
        ZeekSetStore.setVibe(next, startTrackId = playing.id)
        if (keepDjRunning) ZeekSetStore.clearExternalTrack()
        val canKeepCards = latestCandidates.isNotEmpty() && playing.id == priorTrackId
        // Selecting any steady mode (other than Ascend/Descend ramp modes) always refetches a
        // fresh queue tailored to the new vibe, even before DJ Mode is actively playing.
        val needsFreshPool = ZeekSetStore.shouldRefetchForVibe(next) ||
            loading.value || latestCandidates.isEmpty() || suggestions.isEmpty() ||
            playing.id != priorTrackId || keepDjRunning
        if (needsFreshPool) {
            refresh(
                mixItUp = false,
                requeueInContext = context.takeIf { keepDjRunning },
                vibeShift = true,
                previousVibeLabel = priorVibeLabel.takeIf { keepDjRunning && it != next.displayName },
                preserveExisting = canKeepCards,
                debounceMs = VIBE_SHIFT_DEBOUNCE_MS,
                fast = true,
                statusText = "Switching to ${next.displayName}…",
            )
        } else if (canKeepCards) {
            rerankAsync()
        }
    }

    fun chooseCustomVibe(spec: DjVibeSpec, context: Context) {
        val priorVibeLabel = CustomVibeStore.activeCustomVibe()?.displayName ?: vibe.value.displayName
        if (CustomVibeStore.activeCustomId.value == spec.id) return
        CustomVibeStore.selectCustom(spec.id)
        val priorTrackId = current.value.id
        val playing = syncCurrent()
        val keepDjRunning = ZeekSetStore.active.value
        val canKeepCards = latestCandidates.isNotEmpty() && playing.id == priorTrackId
        // Custom vibes always fetch a fresh queue slice for the vibe (not just reranking stale tracks).
        refresh(
            mixItUp = false,
            requeueInContext = context.takeIf { keepDjRunning },
            vibeShift = true,
            previousVibeLabel = priorVibeLabel.takeIf { keepDjRunning && it != spec.displayName },
            preserveExisting = canKeepCards,
            debounceMs = VIBE_SHIFT_DEBOUNCE_MS,
            fast = true,
            statusText = "Switching to ${spec.displayName}…",
        )
    }

    fun deleteCustomVibe(id: String) {
        CustomVibeStore.delete(id)
        rerankAsync()
    }

    /** Live queue steering: shift toward more familiar (< 0) or more obscure (> 0) picks. */
    fun steerDiscovery(delta: Double, context: Context) {
        val next = (ZeekSetStore.discoveryBias.value + delta).coerceIn(-0.5, 0.5)
        ZeekSetStore.setDiscoveryBias(next)
        val label = when {
            next >= 0.2 -> "digging deeper cuts"
            next <= -0.2 -> "sticking closer to familiar favorites"
            else -> "balanced mix"
        }
        Toast.makeText(context, "Zeek: $label", Toast.LENGTH_SHORT).show()
        scheduleSteerRerank(context)
    }

    /** Resets live discovery steering and restarts any active vibe ramp from the current song. */
    fun resetCurve(context: Context) {
        ZeekSetStore.setDiscoveryBias(0.0)
        ZeekSetStore.setVibe(vibe.value, startTrackId = current.value.id)
        Toast.makeText(context, "Vibe curve reset", Toast.LENGTH_SHORT).show()
        scheduleSteerRerank(context)
    }

    private fun scheduleSteerRerank(context: Context) {
        val appContext = context.applicationContext
        steerJob?.cancel()
        steerJob = viewModelScope.launch {
            delay(STEER_DEBOUNCE_MS)
            val bias = ZeekSetStore.discoveryBias.value
            if (kotlin.math.abs(bias) >= 0.15) {
                // Steering strongly obscure or familiar actually fetches fresh material instead of only re-sorting.
                refresh(
                    mixItUp = false,
                    requeueInContext = appContext.takeIf { ZeekSetStore.active.value },
                    vibeShift = true,
                    preserveExisting = suggestions.isNotEmpty(),
                    fast = true,
                    statusText = if (bias > 0) "Digging deeper cuts…" else "Finding familiar favorites…",
                )
            } else {
                rerankAsync {
                    if (ZeekSetStore.active.value && suggestions.isNotEmpty()) ZeekSetActions.replaceQueue(appContext)
                }
            }
        }
    }

    /** Saves the current Zeek queue (plus playing track) as a Spotify playlist. */
    fun saveSetAsPlaylist(context: Context) {
        val q = SongPlayer.engineQueue.value
        val activeSongs = buildList {
            q.current?.let(::add)
            addAll(q.queued.map { it.song })
            addAll(q.nextUp.map { it.song })
        }.ifEmpty { suggestions.map { it.song } }
        val ids = activeSongs.mapNotNull { it.spotifyTrackId.takeIf(::isSpotifyId) }.distinct()
        if (ids.isEmpty()) {
            Toast.makeText(context, "Build a Zeek set first before saving.", Toast.LENGTH_SHORT).show()
            return
        }
        val vibeTitle = CustomVibeStore.activeCustomVibe()?.displayName ?: vibe.value.displayName
        val date = SimpleDateFormat("MMM d", Locale.getDefault()).format(Date())
        val name = "Zeek · $vibeTitle · $date"
        SpotifySync.createPlaylistWithTracks(context.applicationContext, name, ids) { ok ->
            Toast.makeText(
                context.applicationContext,
                if (ok) "Saved \"$name\" (${ids.size} tracks)" else "Could not save playlist — try again.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    /** Renders and opens the share sheet with a visual Zeek session recap card. */
    fun shareSessionCard(context: Context) {
        val q = SongPlayer.engineQueue.value
        val tracks = buildList {
            q.current?.let(::add)
            addAll(q.queued.map { it.song })
            addAll(q.nextUp.map { it.song })
        }.ifEmpty { suggestions.map { it.song } }
        if (tracks.isEmpty()) {
            Toast.makeText(context, "Nothing in the Zeek session yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val vibeName = CustomVibeStore.activeCustomVibe()?.displayName ?: vibe.value.displayName
        viewModelScope.launch {
            ZeekTempo.ensureLoadedAsync()
            val bpmPoints = tracks.mapNotNull { ZeekTempo.cachedTempo(it.spotifyTrackId, it.title, it.singer)?.bpm }
            val cards = tracks.distinctBy { it.spotifyTrackId.ifBlank { it.title } }.take(7).map { s ->
                ZeekShareCard.SessionTrack(
                    title = s.title,
                    artist = s.singer,
                    bpm = ZeekTempo.cachedTempo(s.spotifyTrackId, s.title, s.singer)?.bpm?.toInt(),
                )
            }
            ZeekShareCard.share(
                context = context,
                vibeName = vibeName,
                bpmPoints = bpmPoints,
                tracks = cards,
                totalCount = tracks.size,
            )
        }
    }

    fun startDjMode(context: Context) {
        val playing = syncCurrent()
        val hasLoadedTrack = playing.id.isNotBlank() ||
            (LocalPlayer.active.value && LocalPlayer.current() != null) ||
            SongPlayer.nowPlaying.value.uri.isNotBlank()
        val shouldResume = ZeekSetStore.shouldResumeOnStart(
            isPlaying = SongPlayer.isPlaying(),
            hasLoadedTrack = hasLoadedTrack,
        )
        val hasReadySet = suggestions.isNotEmpty() &&
            latestCandidates.isNotEmpty() &&
            ZeekSetStore.contextTrackId == playing.id &&
            ZeekSetStore.tracks.isNotEmpty()
        if (!hasReadySet && loading.value) {
            val pendingDiscovery = discoveryJob?.takeIf { it.isActive }
            if (pendingDiscovery != null) {
                // Page entry already started discovery for the preview. If Start DJ is tapped
                // before it finishes, wait for that same pool instead of cancelling and fetching it again.
                if (pendingStartDjJob?.isActive != true) {
                    val appContext = context.applicationContext
                    pendingStartDjJob = viewModelScope.launch {
                        pendingDiscovery.join()
                        pendingStartDjJob = null
                        if (!ZeekSetStore.active.value) startDjMode(appContext)
                    }
                }
                return
            }
        }
        if (hasReadySet) SongPlayer.clearPlaybackContext(trimUpcoming = true)
        val savedFeedback = feedbackStore.snapshot()
        feedback.value = savedFeedback
        ZeekSetStore.beginSession(
            currentTrackId = playing.id,
            initialTracks = ZeekSetStore.tracks.toList(),
            persistedFeedback = savedFeedback,
            enterStandalone = hasReadySet,
        )
        feedback.value = ZeekSetStore.feedback.value
        if (shouldResume) {
            SongPlayer.play(by = "zeek dj start")
        }
        val activeVibeLabel = CustomVibeStore.activeCustomVibe()?.displayName ?: vibe.value.displayName
        speechController.speakEvent(
            app.ensemble.zeekvoice.CommentaryContext(
                trigger = app.ensemble.zeekvoice.CommentaryTrigger.SESSION_START,
                trackTitle = playing.title,
                artistName = playing.artist,
                vibeName = activeVibeLabel,
                bpm = (playing.bpm ?: playing.tempo)?.toInt(),
                isPaused = !SongPlayer.isPlaying() && !shouldResume,
            ),
        )
        // Queue immediately when a set for the playing track is already built; skip the extra
        // tempo-load + rerank stall that made Start DJ feel buffered/sluggish.
        if (hasReadySet) {
            ZeekSetActions.replaceQueue(context)
        } else {
            refresh(mixItUp = false, requeueInContext = context, fast = true, statusText = "Building DJ set…")
        }
    }

    fun stopDjMode() {
        pendingStartDjJob?.cancel()
        pendingStartDjJob = null
        discoveryGeneration++
        rankGeneration++
        discoveryJob?.cancel()
        rerankJob?.cancel()
        steerJob?.cancel()
        loading.value = false
        statusLabel.value = ""
        ZeekSetStore.setActive(false)
        speechController.stop()
    }

    /** Mix changes the candidate pool only; the selected vibe is deliberately untouched. */
    fun mixItUp(context: Context) {
        val keepDjRunning = ZeekSetStore.active.value
        ZeekSetStore.clearExternalTrack()
        refresh(
            mixItUp = true,
            requeueInContext = context.takeIf { keepDjRunning },
            preserveExisting = suggestions.isNotEmpty(),
            fast = true,
            statusText = "Refreshing mix…",
        )
    }

    /** Starts Set the Mood from the already-discovered cards instead of hitting discovery twice. */
    private fun startTheMoodFromCachedSuggestions(
        context: Context,
        playing: PlayingTrack,
        wasActive: Boolean,
    ): Boolean {
        val currentId = playing.id.takeIf(::isSpotifyId)
        val currentSig = trackSignature(playing.title, playing.artist)
        val cached = suggestions.toList()
            .filter { suggestion ->
                val id = suggestion.song.spotifyTrackId
                id != currentId && isSpotifyId(id) &&
                    (currentSig.isBlank() || trackSignature(suggestion.song.title, suggestion.song.singer) != currentSig)
            }
            .distinctBy { it.song.spotifyTrackId }
        if (cached.isEmpty()) return false

        val appContext = context.applicationContext
        val activeVibe = vibe.value
        val activeCustom = CustomVibeStore.activeCustomVibe()
        val vibeLabel = activeCustom?.displayName?.takeIf { it.isNotBlank() } ?: activeVibe.displayName
        val savedFeedback = feedbackStore.snapshot()
        discoveryJob?.cancel()
        rerankJob?.cancel()
        steerJob?.cancel()
        val myGen = ++discoveryGeneration
        rankGeneration++
        discoveryJob = viewModelScope.launch {
            loading.value = true
            statusLabel.value = "Setting the mood…"
            try {
                val opener = cached.first().song
                val openerId = opener.spotifyTrackId
                val upcomingSongs = cached.drop(1).take(ZeekSetStore.MAX_SET_SIZE).map { it.song }

                ZeekSetStore.replaceReasonTags(cached.associate { it.song.spotifyTrackId to it.reasons })
                if (wasActive) {
                    ZeekSetStore.clearExternalTrack()
                    ZeekSetStore.setSeedTrack(openerId)
                    ZeekSetStore.standaloneContext.value = true
                } else {
                    ZeekSetStore.setActive(true)
                    ZeekSetStore.beginSession(
                        currentTrackId = openerId,
                        initialTracks = upcomingSongs,
                        persistedFeedback = savedFeedback,
                        enterStandalone = true,
                    )
                    feedback.value = ZeekSetStore.feedback.value
                }
                ZeekSetStore.replace(upcomingSongs, forTrackId = openerId)
                ZeekSetStore.registerQueueTracks(upcomingSongs.map { it.spotifyTrackId })
                if (activeCustom == null) ZeekSetStore.setVibe(activeVibe, startTrackId = openerId)
                feedbackStore.recordSuggested(listOf(opener) + upcomingSongs)
                cached.take(ZeekSetStore.MAX_SET_SIZE + 1).forEach { suggestion ->
                    ZeekSetStore.rememberTrack(
                        suggestion.song.spotifyTrackId,
                        genres = suggestion.candidate.genres,
                        artistIds = suggestion.song.artistIds,
                    )
                }
                lastTrackId = openerId
                lastMixTrackId = openerId

                com.music.spotui.extensions.ObsidianSource.activateForDjMode()
                SongPlayer.clearPlaybackContext(trimUpcoming = true)
                SongPlayer.clearAllQueued()
                SongPlayer.playAndQueue(first = opener, upcoming = upcomingSongs, context = appContext, replaceExisting = true)
                speechController.speakEvent(
                    CommentaryContext(
                        trigger = if (wasActive) CommentaryTrigger.VIBE_SHIFT else CommentaryTrigger.SESSION_START,
                        trackTitle = opener.title,
                        artistName = opener.singer,
                        vibeName = vibeLabel,
                        isPaused = false,
                    ),
                )
                Toast.makeText(appContext, "Setting the mood · $vibeLabel", Toast.LENGTH_SHORT).show()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                if (myGen == discoveryGeneration) {
                    Toast.makeText(appContext, R.string.zeek_mix_failed, Toast.LENGTH_SHORT).show()
                }
            } finally {
                if (myGen == discoveryGeneration) {
                    loading.value = false
                    statusLabel.value = ""
                }
            }
        }
        return true
    }

    /**
     * Re-evaluates the active vibe/custom vibe and discovery steering, picks a brand-new opening
     * song (never immediately repeating the currently playing track), starts playing it right away,
     * and rebuilds the upcoming queue around it. Turns DJ mode on if it is currently off.
     */
    fun setTheMood(context: Context) {
        val appContext = context.applicationContext
        val playing = syncCurrent()
        val currentId = playing.id.takeIf(::isSpotifyId)
        val currentSig = trackSignature(playing.title, playing.artist)
        val activeVibe = vibe.value
        val activeCustom = CustomVibeStore.activeCustomVibe()
        val vibeLabel = activeCustom?.displayName?.takeIf { it.isNotBlank() } ?: activeVibe.displayName
        val discoveryBias = ZeekSetStore.discoveryBias.value
        val wasActive = ZeekSetStore.active.value

        // loadIfNeeded already filled these cards for this track. Start from that pool instead of
        // throwing it away and repeating the same discovery request after the user taps.
        if (!loading.value && lastTrackId == playing.id &&
            startTheMoodFromCachedSuggestions(appContext, playing, wasActive)
        ) return

        discoveryJob?.cancel()
        rerankJob?.cancel()
        steerJob?.cancel()
        val myGen = ++discoveryGeneration
        discoveryJob = viewModelScope.launch {
            loading.value = true
            statusLabel.value = "Setting the mood…"
            try {
                ZeekTempo.ensureLoadedAsync()
                val savedFeedback = feedbackStore.snapshot()
                feedback.value = savedFeedback
                val likedOrdered = feedbackStore.likedTracksOrdered().filter(::isSpotifyId)
                val history = ListenHistory.all()
                val seedId = currentId
                    ?: run {
                        val local = if (LocalPlayer.active.value) LocalPlayer.current()?.takeIf { !it.isRadio && !it.speech } else null
                        if (local != null && local.title.isNotBlank() && local.artist.isNotBlank()) {
                            com.music.spotui.data.local.TrackIdentityResolver.resolve(appContext, local)?.spotifyTrackId
                        } else null
                    }
                    ?: likedOrdered.firstOrNull()
                    ?: history.asReversed().firstNotNullOfOrNull { it.key.substringAfterLast(':').takeIf(::isSpotifyId) }

                if (seedId == null) {
                    Toast.makeText(appContext, "Play a track first so Zeek can set the mood.", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                mixRound++
                val round = mixRound
                val (recentIds, recentSigs) = ZeekSetStore.recentHistoryMatches(history, limit = 120)
                val strictExclude = buildSet {
                    if (currentId != null) add(currentId)
                    addAll(savedFeedback.dislikedTracks)
                }
                val softExclude = strictExclude + recentIds + queuedTrackIds() + ZeekSetStore.sessionTrackIds() +
                    ZeekSetStore.earlySkippedTrackIds()
                val excludedSigs = buildSet {
                    if (currentSig.isNotBlank()) add(currentSig)
                    addAll(recentSigs)
                    addAll(ZeekSetStore.earlySkippedSignatures())
                }
                val likedSeeds = likedOrdered.filter { it != currentId && it != seedId }
                val extraSeeds = if (likedSeeds.isNotEmpty()) {
                    listOf(likedSeeds[Math.floorMod(round, likedSeeds.size)])
                } else emptyList()

                val found = withContext(Dispatchers.IO) {
                    ZeekDiscovery.discover(
                        trackId = seedId,
                        artistIds = if (seedId == currentId) playing.artistIds else emptyList(),
                        mixRound = round,
                        extraSeedTrackIds = extraSeeds,
                        fast = true,
                        excludeIds = strictExclude,
                        excludeSignatures = if (currentSig.isNotBlank()) setOf(currentSig) else emptySet(),
                        discoveryBias = discoveryBias,
                        focusGenres = activeCustom?.focusGenres.orEmpty(),
                    )
                }
                if (myGen != discoveryGeneration) return@launch

                val seedGenres = found.firstOrNull()?.seedGenres.orEmpty()
                val seedTrack = playing.copy(id = seedId)
                val gen = ++rankGeneration
                val (unique, rankedResult) = withContext(Dispatchers.Default) {
                    val suggestedOrdered = feedbackStore.suggestedTrackIdsOrdered()
                    val olderArtists = feedbackStore.suggestedArtistIds()
                    fun buildPool(excludeIds: Set<String>, excludeSigs: Set<String>): List<Pooled> {
                        val seen = HashSet<String>(excludeSigs)
                        val filtered = found.asSequence()
                            .filter { cand ->
                                val id = cand.song.spotifyTrackId
                                if (!cand.song.playable || !isSpotifyId(id) || id in excludeIds) return@filter false
                                val sig = trackSignature(cand.song.title, cand.song.singer)
                                if (sig.isNotBlank() && !seen.add(sig)) return@filter false
                                true
                            }
                            .distinctBy { it.song.spotifyTrackId }
                            .toList()
                        return chooseMixPool(
                            basePool = filtered,
                            idOf = { it.song.spotifyTrackId },
                            suggestedOrdered = suggestedOrdered,
                            previousMixIds = previousMixIds.toSet(),
                            targetSize = ZeekSetStore.MAX_SET_SIZE + 1,
                        ).take(MAX_CANDIDATES)
                            .map { Pooled(it.song, it.artistAffinity, it.genres, it.tempo, it.features) }
                    }
                    val freshPool = buildPool(softExclude, excludedSigs)
                        .ifEmpty { buildPool(strictExclude, if (currentSig.isNotBlank()) setOf(currentSig) else emptySet()) }
                    val result = computeRank(
                        candidates = freshPool,
                        playing = seedTrack,
                        seedGenres = seedGenres,
                        currentSource = if (playing.bpm != null || playing.key != null) DjTrackSource.LOCAL_AUDIO else DjTrackSource.SPOTIFY_STREAM,
                        activeVibe = activeVibe,
                        activeCustom = activeCustom,
                        activeFeedback = savedFeedback,
                        recentIds = strictExclude,
                        olderArtists = olderArtists,
                        mixItUp = true,
                        mixRound = round,
                        discoveryBias = discoveryBias,
                    )
                    freshPool to result
                }
                if (gen != rankGeneration || myGen != discoveryGeneration) return@launch

                val validRanked = rankedResult.suggestions.filter { s ->
                    val id = s.song.spotifyTrackId
                    id != currentId && (currentSig.isBlank() || trackSignature(s.song.title, s.song.singer) != currentSig)
                }
                val openerSuggestion = validRanked.firstOrNull()
                if (openerSuggestion == null) {
                    Toast.makeText(appContext, R.string.zeek_mix_failed, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val opener = openerSuggestion.song
                val openerId = opener.spotifyTrackId
                val upcomingSuggestions = validRanked.drop(1).take(ZeekSetStore.MAX_SET_SIZE)
                val upcomingSongs = upcomingSuggestions.map { it.song }

                latestCandidates = unique
                suggestions.clear()
                suggestions.addAll(upcomingSuggestions)
                ZeekSetStore.replaceReasonTags(rankedResult.reasonTags)
                if (wasActive) {
                    ZeekSetStore.clearExternalTrack()
                    ZeekSetStore.setSeedTrack(openerId)
                    ZeekSetStore.standaloneContext.value = true
                } else {
                    ZeekSetStore.setActive(true)
                    ZeekSetStore.beginSession(
                        currentTrackId = openerId,
                        initialTracks = upcomingSongs,
                        persistedFeedback = savedFeedback,
                        enterStandalone = true,
                    )
                    feedback.value = ZeekSetStore.feedback.value
                }
                ZeekSetStore.replace(upcomingSongs, forTrackId = openerId)
                ZeekSetStore.registerQueueTracks(upcomingSongs.map { it.spotifyTrackId })
                if (activeCustom == null) {
                    ZeekSetStore.setVibe(activeVibe, startTrackId = openerId)
                }
                feedbackStore.recordSuggested(listOf(opener) + upcomingSongs)
                validRanked.take(ZeekSetStore.MAX_SET_SIZE + 1).forEach { s ->
                    ZeekSetStore.rememberTrack(s.song.spotifyTrackId, genres = s.candidate.genres, artistIds = s.song.artistIds)
                }
                lastTrackId = openerId
                lastMixTrackId = openerId

                com.music.spotui.extensions.ObsidianSource.activateForDjMode()
                SongPlayer.clearPlaybackContext(trimUpcoming = true)
                SongPlayer.clearAllQueued()
                SongPlayer.playAndQueue(first = opener, upcoming = upcomingSongs, context = appContext, replaceExisting = true)

                speechController.speakEvent(
                    CommentaryContext(
                        trigger = if (wasActive) CommentaryTrigger.VIBE_SHIFT else CommentaryTrigger.SESSION_START,
                        trackTitle = opener.title,
                        artistName = opener.singer,
                        vibeName = vibeLabel,
                        isPaused = false,
                    ),
                )
                Toast.makeText(appContext, "Setting the mood · $vibeLabel", Toast.LENGTH_SHORT).show()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                if (myGen == discoveryGeneration) {
                    Toast.makeText(appContext, R.string.zeek_mix_failed, Toast.LENGTH_SHORT).show()
                }
            } finally {
                if (myGen == discoveryGeneration) {
                    loading.value = false
                    statusLabel.value = ""
                }
            }
        }
    }

    /** Re-applies tempo matching preferences to the current candidate pool without wiping live playback unnecessarily. */
    fun onTempoSettingsChanged(context: Context) {
        val playing = current.value
        if (ZeekTempoPrefs.enabled && playing.bpm == null && playing.tempo == null && isSpotifyId(playing.id)) {
            viewModelScope.launch {
                val found = ZeekTempo.lookup(playing.title, ZeekTempo.leadArtist(playing.artist), trackId = playing.id)
                if (found != null && current.value.id == playing.id) {
                    current.value = current.value.copy(tempo = found.bpm, tempoSource = found.source)
                    rerankAsync()
                }
            }
        }
        if (ZeekTempoPrefs.enabled && latestCandidates.isNotEmpty() && latestCandidates.all { it.tempo == null } && !ZeekSetStore.active.value) {
            refresh(mixItUp = false)
            return
        }
        rerankAsync {
            if (ZeekSetStore.active.value && suggestions.isNotEmpty()) {
                ZeekSetActions.replaceQueue(context)
            }
        }
    }

    fun refresh(
        mixItUp: Boolean,
        requeueInContext: Context? = null,
        vibeShift: Boolean = false,
        previousVibeLabel: String? = null,
        preserveExisting: Boolean = false,
        debounceMs: Long = 0L,
        fast: Boolean = false,
        statusText: String = "Finding tracks…",
    ) {
        val playing = syncCurrent()
        if (!isSpotifyId(playing.id)) {
            val local = if (LocalPlayer.active.value) LocalPlayer.current()?.takeIf { !it.isRadio && !it.speech } else null
            if (local != null && local.title.isNotBlank() && local.artist.isNotBlank()) {
                val myGen = ++discoveryGeneration
                discoveryJob?.cancel()
                rerankJob?.cancel()
                loading.value = true
                statusLabel.value = statusText
                discoveryJob = viewModelScope.launch {
                    val resolved = com.music.spotui.data.local.TrackIdentityResolver.resolve(
                        requeueInContext?.applicationContext ?: Graph.app,
                        local,
                    )
                    if (myGen != discoveryGeneration) return@launch
                    if (resolved != null && LocalPlayer.current()?.id == local.id) {
                        LocalPlayer.refreshPublishedState()
                        refresh(
                            mixItUp = mixItUp,
                            requeueInContext = requeueInContext,
                            vibeShift = vibeShift,
                            previousVibeLabel = previousVibeLabel,
                            preserveExisting = preserveExisting,
                            debounceMs = 0L,
                            fast = fast,
                            statusText = statusText,
                        )
                    } else {
                        suggestions.clear()
                        ZeekSetStore.replace(emptyList())
                        loading.value = false
                        statusLabel.value = ""
                    }
                }
                return
            }
            discoveryGeneration++
            rankGeneration++
            discoveryJob?.cancel()
            rerankJob?.cancel()
            suggestions.clear()
            ZeekSetStore.replace(emptyList())
            loading.value = false
            statusLabel.value = ""
            return
        }
        if (playing.id != lastMixTrackId) {
            lastMixTrackId = playing.id
            previousMixIds.clear()
        }
        if (mixItUp) {
            suggestions.forEach { s ->
                val id = s.song.spotifyTrackId
                if (isSpotifyId(id)) {
                    previousMixIds.remove(id)
                    previousMixIds.add(id)
                }
            }
            while (previousMixIds.size > MAX_PREVIOUS_MIX_IDS) previousMixIds.remove(previousMixIds.first())
        } else if (!vibeShift) {
            previousMixIds.clear()
        }
        if (mixItUp || vibeShift) mixRound++
        val round = mixRound
        val avoidedMixIds = if (mixItUp || vibeShift) previousMixIds.toSet() else emptySet()
        if (!preserveExisting) {
            suggestions.clear()
            latestCandidates = emptyList()
            ZeekSetStore.replace(emptyList(), forTrackId = playing.id)
        }
        discoveryJob?.cancel()
        val myDiscoveryGen = ++discoveryGeneration
        discoveryJob = viewModelScope.launch {
            loading.value = true
            statusLabel.value = statusText
            try {
                if (debounceMs > 0L) delay(debounceMs)
                // Warm cached BPMs/features off Main before ranking or discovery.
                ZeekTempo.ensureLoadedAsync()
                val activeFeedback = feedback.value
                val activeVibe = vibe.value
                val activeCustom = CustomVibeStore.activeCustomVibe()
                val discoveryBias = ZeekSetStore.discoveryBias.value
                val currentSource = if (playing.bpm != null || playing.key != null) DjTrackSource.LOCAL_AUDIO else DjTrackSource.SPOTIFY_STREAM
                val queuedIds = queuedTrackIds()
                val (recentIds, recentSigs) = ZeekSetStore.recentHistoryMatches(ListenHistory.all(), limit = 120)
                val hardExclude = buildSet {
                    add(playing.id)
                    addAll(activeFeedback.dislikedTracks)
                    addAll(recentIds)
                    addAll(queuedIds)
                    addAll(ZeekSetStore.sessionTrackIds())
                    addAll(ZeekSetStore.earlySkippedTrackIds())
                }
                val excludedSigs = buildSet {
                    trackSignature(playing.title, playing.artist).takeIf(String::isNotBlank)?.let(::add)
                    addAll(recentSigs)
                    addAll(ZeekSetStore.earlySkippedSignatures())
                }
                val focusGenres = activeCustom?.focusGenres.orEmpty()
                val extraSeeds = if (mixItUp || vibeShift || kotlin.math.abs(discoveryBias) >= 0.15) {
                    val liked = feedbackStore.likedTracksOrdered().filter { it != playing.id && isSpotifyId(it) }
                    if (liked.isEmpty()) emptyList()
                    else {
                        // Mood-match: prefer liked seeds whose cached energy/valence sit close to
                        // the playing track's, so eclectic libraries stay on-vibe. Falls back to
                        // the round-robin pick when no cached features match.
                        val playingFeats = ZeekTempo.cachedFeatures(playing.id)
                        val targetEnergy = playingFeats?.energy
                        val targetValence = playingFeats?.valence
                        val moodMatched = if (targetEnergy != null || targetValence != null) {
                            liked.filter { id ->
                                val f = ZeekTempo.cachedFeatures(id) ?: return@filter false
                                val eOk = targetEnergy == null || f.energy == null || kotlin.math.abs(f.energy - targetEnergy) <= 0.25
                                val vOk = targetValence == null || f.valence == null || kotlin.math.abs(f.valence - targetValence) <= 0.25
                                eOk && vOk
                            }
                        } else emptyList()
                        val pool = if (moodMatched.isNotEmpty()) moodMatched else liked
                        listOf(pool[Math.floorMod(round, pool.size)])
                    }
                } else emptyList()

                // Fetch now-playing tempo and candidate discovery in parallel to cut mood-switch latency.
                val (playingTempo, found) = coroutineScope {
                    val tempoDeferred = if (playing.bpm == null && ZeekTempoPrefs.enabled) {
                        async(Dispatchers.IO) {
                            if (fast) {
                                kotlinx.coroutines.withTimeoutOrNull(FAST_TEMPO_CAP_MS) {
                                    ZeekTempo.lookup(playing.title, ZeekTempo.leadArtist(playing.artist), trackId = playing.id)
                                }
                            } else {
                                ZeekTempo.lookup(playing.title, ZeekTempo.leadArtist(playing.artist), trackId = playing.id)
                            }
                        }
                    } else null
                    val discoveryDeferred = async(Dispatchers.IO) {
                        ZeekDiscovery.discover(
                            trackId = playing.id,
                            artistIds = playing.artistIds,
                            mixRound = round,
                            extraSeedTrackIds = extraSeeds,
                            fast = fast,
                            excludeIds = hardExclude,
                            excludeSignatures = excludedSigs,
                            discoveryBias = discoveryBias,
                            focusGenres = focusGenres,
                        )
                    }
                    tempoDeferred?.await() to discoveryDeferred.await()
                }
                val playingNow = if (playingTempo == null) playing else playing.copy(tempo = playingTempo.bpm, tempoSource = playingTempo.source)
                if (current.value.id == playing.id) current.value = playingNow
                val seedGenres = found.firstOrNull()?.seedGenres.orEmpty()
                currentGenres = seedGenres
                ZeekSetStore.rememberTrack(playing.id, genres = seedGenres, artistIds = playing.artistIds)

                val gen = ++rankGeneration
                val (unique, rankedResult) = withContext(Dispatchers.Default) {
                    val suggestedOrdered = feedbackStore.suggestedTrackIdsOrdered()
                    val olderArtists = feedbackStore.suggestedArtistIds()
                    val seenSigs = HashSet<String>(excludedSigs)
                    val basePool = found.asSequence()
                        .filter { cand ->
                            val id = cand.song.spotifyTrackId
                            if (!cand.song.playable || !isSpotifyId(id) || id in hardExclude) return@filter false
                            val sig = trackSignature(cand.song.title, cand.song.singer)
                            if (sig.isNotBlank() && !seenSigs.add(sig)) return@filter false
                            true
                        }
                        .distinctBy { it.song.spotifyTrackId }
                        .toList()
                    val chosenPool = chooseMixPool(
                        basePool = basePool,
                        idOf = { it.song.spotifyTrackId },
                        suggestedOrdered = suggestedOrdered,
                        previousMixIds = avoidedMixIds,
                        targetSize = ZeekSetStore.MAX_SET_SIZE,
                    )
                    val pooled = chosenPool
                        .take(MAX_CANDIDATES)
                        .map { Pooled(it.song, it.artistAffinity, it.genres, it.tempo, it.features) }
                    val result = computeRank(
                        candidates = pooled,
                        playing = playingNow,
                        seedGenres = seedGenres,
                        currentSource = currentSource,
                        activeVibe = activeVibe,
                        activeCustom = activeCustom,
                        activeFeedback = activeFeedback,
                        recentIds = hardExclude,
                        olderArtists = olderArtists,
                        mixItUp = round > 0,
                        mixRound = round,
                        discoveryBias = discoveryBias,
                    )
                    pooled to result
                }
                if (gen != rankGeneration) return@launch
                latestCandidates = unique
                val ranked = rankedResult.suggestions.take(ZeekSetStore.MAX_SET_SIZE)
                if (ranked.isEmpty() && mixItUp) {
                    Toast.makeText(requeueInContext ?: Graph.app, R.string.zeek_mix_failed, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                ZeekSetStore.replaceReasonTags(rankedResult.reasonTags)
                suggestions.clear(); suggestions.addAll(ranked)
                ZeekSetStore.replace(ranked.map { it.song }, forTrackId = playing.id)
                feedbackStore.recordSuggested(ranked.map { it.song })
                ranked.forEach { s ->
                    ZeekSetStore.rememberTrack(s.song.spotifyTrackId, genres = s.candidate.genres, artistIds = s.song.artistIds)
                }
                if (requeueInContext != null && ranked.isNotEmpty()) {
                    ZeekSetActions.replaceQueue(requeueInContext, expectedTrackId = playing.id)
                    if (previousVibeLabel != null && ZeekSetStore.active.value) {
                        val nextVibeLabel = activeCustom?.displayName ?: activeVibe.displayName
                        if (nextVibeLabel != previousVibeLabel) {
                            speechController.speakEvent(
                                app.ensemble.zeekvoice.CommentaryContext(
                                    trigger = app.ensemble.zeekvoice.CommentaryTrigger.VIBE_SHIFT,
                                    trackTitle = playingNow.title,
                                    artistName = playingNow.artist,
                                    vibeName = nextVibeLabel,
                                    previousVibeName = previousVibeLabel,
                                    isPaused = !SongPlayer.isPlaying(),
                                ),
                            )
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                if (myDiscoveryGen == discoveryGeneration) {
                    if (mixItUp) {
                        Toast.makeText(requeueInContext ?: Graph.app, R.string.zeek_mix_failed, Toast.LENGTH_SHORT).show()
                    }
                    if (!preserveExisting) {
                        suggestions.clear()
                        ZeekSetStore.replace(emptyList(), forTrackId = playing.id)
                    }
                }
            } finally {
                if (myDiscoveryGen == discoveryGeneration) {
                    loading.value = false
                    statusLabel.value = ""
                }
            }
        }
    }

    /** Session-only feedback about what's playing; it gently weights matching artists and genres. */
    fun rateCurrent(liked: Boolean, context: Context) {
        val playing = syncCurrent()
        val trackId = playing.id.ifBlank {
            if (playing.title.isBlank()) ""
            else "local:${playing.title.trim().lowercase()}|${playing.artist.trim().lowercase()}"
        }
        if (trackId.isBlank()) return
        val prior = feedback.value
        val likedTracks = prior.likedTracks.toMutableSet()
        val dislikedTracks = prior.dislikedTracks.toMutableSet()
        val likedArtists = prior.likedArtists.toMutableSet()
        val dislikedArtists = prior.dislikedArtists.toMutableSet()
        val likedGenres = prior.likedGenres.toMutableSet()
        val dislikedGenres = prior.dislikedGenres.toMutableSet()
        val chosenTracks = if (liked) likedTracks else dislikedTracks
        val otherTracks = if (liked) dislikedTracks else likedTracks
        val chosenArtists = if (liked) likedArtists else dislikedArtists
        val otherArtists = if (liked) dislikedArtists else likedArtists
        val chosenGenres = if (liked) likedGenres else dislikedGenres
        val otherGenres = if (liked) dislikedGenres else likedGenres
        chosenTracks += trackId
        otherTracks -= trackId
        chosenArtists += playing.artistIds
        otherArtists -= playing.artistIds.toSet()
        chosenGenres += currentGenres
        otherGenres -= currentGenres
        feedbackStore.rateTrack(trackId, playing.artistIds, liked, currentGenres)
        feedback.value = ZeekFeedback(likedTracks, dislikedTracks, likedArtists, dislikedArtists, likedGenres, dislikedGenres)
        ZeekSetStore.feedback.value = feedback.value
        // Silent, non-disruptive taste update: refresh upcoming recommendation cards without
        // speaking or tearing down/rebuilding the live playing queue on every like/dislike tap.
        rerankAsync()
    }

    fun removeFeedbackTrack(trackId: String, liked: Boolean) {
        feedbackStore.removeTrack(trackId, liked)
        feedback.value = feedbackStore.snapshot()
        ZeekSetStore.feedback.value = feedback.value
        rerankAsync()
    }

    /** Clears persisted Zeek likes, dislikes, and surfaced-track history on this device. */
    fun resetFeedback() {
        feedbackStore.clear()
        feedback.value = ZeekFeedback()
        ZeekSetStore.feedback.value = feedback.value
    }

    /** Queue status changes to QUEUED only after Revera's queue state confirms the track id. */
    fun queue(suggestion: Suggestion) {
        val id = suggestion.song.spotifyTrackId.takeIf(::isSpotifyId) ?: return
        synchronized(queueLock) {
            if (!queueInFlight.add(id)) return
        }
        viewModelScope.launch {
            queueStatuses[id] = QueueStatus.QUEUING
            try {
                if (id in queuedTrackIds()) {
                    queueStatuses[id] = QueueStatus.QUEUED
                    return@launch
                }
                SongPlayer.addToQueue(id)
                val confirmed = withTimeoutOrNull(QUEUE_CONFIRM_MS) {
                    snapshotFlow { SongPlayer.engineQueue.value }.first { queue ->
                        (queue.queued + queue.nextUp).any { it.song.spotifyTrackId == id }
                    }
                } != null
                queueStatuses[id] = if (confirmed) QueueStatus.QUEUED else QueueStatus.FAILED
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                queueStatuses[id] = QueueStatus.FAILED
            } finally {
                synchronized(queueLock) { queueInFlight.remove(id) }
            }
        }
    }

    fun setVoice(enabled: Boolean) {
        speechController.setEnabled(enabled)
        voiceEnabled.value = enabled
        voiceReady.value = true
    }

    fun setVoiceRate(rate: Float) {
        speechController.setRate(rate)
        voiceRate.value = speechController.repository.rate.value
    }

    fun testVoice() {
        speechController.testActiveVoice(current.value.title)
    }

    private fun computeRank(
        candidates: List<Pooled>,
        playing: PlayingTrack,
        seedGenres: Set<String>,
        currentSource: DjTrackSource,
        activeVibe: DjVibe,
        activeCustom: DjVibeSpec?,
        activeFeedback: ZeekFeedback,
        recentIds: Set<String>,
        olderArtists: Set<String>,
        mixItUp: Boolean,
        mixRound: Int = 0,
        discoveryBias: Double,
    ): RankResult {
        val useExternalTempo = ZeekTempoPrefs.enabled
        val allowHalfDouble = ZeekTempoPrefs.halfDouble
        val playingFeats = ZeekTempo.cachedFeatures(playing.id).takeIf { useExternalTempo }
        var previous = DjTrackCandidate(
            id = playing.id, title = playing.title, artist = playing.artist, source = currentSource,
            bpm = playing.bpm, key = playing.key, bpmVerified = playing.bpmVerified,
            artistIds = playing.artistIds.toSet(), genres = seedGenres,
            externalBpm = playing.tempo.takeIf { useExternalTempo && playing.bpm == null },
            externalBpmSource = playing.tempoSource.takeIf { useExternalTempo && playing.bpm == null && playing.tempo != null },
            album = playing.album,
            externalEnergy = playingFeats?.energy,
            externalKey = playingFeats?.key,
            externalDanceability = playingFeats?.danceability,
            externalValence = playingFeats?.valence,
            externalAcousticness = playingFeats?.acousticness,
            externalFeaturesSource = playingFeats?.source,
        )
        val remaining = candidates.map { pooled ->
            val feats = (pooled.features ?: ZeekTempo.cachedFeatures(pooled.song.spotifyTrackId)).takeIf { useExternalTempo }
            pooled.song to DjTrackCandidate(
                id = pooled.song.spotifyTrackId, title = pooled.song.title, artist = pooled.song.singer,
                source = DjTrackSource.SPOTIFY_STREAM, artistIds = pooled.song.artistIds.toSet(),
                genres = pooled.genres, artistAffinity = pooled.affinity,
                externalBpm = pooled.tempo?.bpm?.takeIf { useExternalTempo },
                externalBpmSource = pooled.tempo?.source?.takeIf { useExternalTempo },
                album = pooled.song.album,
                externalEnergy = feats?.energy,
                externalKey = feats?.key,
                externalDanceability = feats?.danceability,
                externalValence = feats?.valence,
                externalAcousticness = feats?.acousticness,
                externalFeaturesSource = feats?.source,
            )
        }.toMutableList()
        val selectedIds = linkedSetOf<String>()
        val rankedSet = mutableListOf<Suggestion>()
        val tagsMap = LinkedHashMap<String, List<String>>()
        val recentEnergies = mutableListOf<Double>()
        previous.effectiveEnergy?.let(recentEnergies::add)
        val artistUse = HashMap<String, Int>()
        artistKeysOf(previous).forEach { artistUse[it] = (artistUse[it] ?: 0) + 1 }
        val rng = kotlin.random.Random(mixRound.toLong() * 31L + playing.id.hashCode() + System.nanoTime())
        val spread = (0.08 + discoveryBias.coerceAtLeast(0.0) * 0.10 + if (mixItUp) 0.04 else 0.0).coerceIn(0.06, 0.18)

        // Pick one track at each point in the set so Ascend/Descend (or custom vibes) ramp gradually.
        repeat(ZeekSetStore.MAX_SET_SIZE) { position ->
            if (remaining.isEmpty()) return@repeat
            val progress = (position + 1.0) / ZeekSetStore.MAX_SET_SIZE
            val next = rankAndPickNextDjCandidate(
                current = previous,
                candidates = remaining.map { it.second },
                artistUse = artistUse,
                vibe = activeVibe,
                alreadyPlayed = recentIds + selectedIds,
                recentEnergy = recentEnergies,
                recentArtistIds = artistUse.keys,
                olderArtistIds = olderArtists,
                feedback = activeFeedback,
                mixItUp = mixItUp,
                modeProgress = progress,
                allowHalfDouble = allowHalfDouble,
                customVibe = activeCustom,
                discoveryBias = discoveryBias,
                spread = spread,
                random = rng,
            ) ?: return@repeat
            val pair = remaining.firstOrNull { it.second.id == next.track.id } ?: return@repeat
            rankedSet += Suggestion(pair.first, next.track, next.reasons, next.score)
            tagsMap[next.track.id] = compactReasonTags(next.reasons)
            selectedIds += next.track.id
            artistKeysOf(next.track).forEach { artistUse[it] = (artistUse[it] ?: 0) + 1 }
            next.track.effectiveEnergy?.let(recentEnergies::add)
            previous = next.track
            remaining.removeAll { it.second.id == next.track.id }
        }
        return RankResult(rankedSet, tagsMap)
    }

    /** Re-ranks existing candidates off the main thread and commits once so mood switches stay smooth. */
    private fun rerankAsync(onComplete: (() -> Unit)? = null) {
        val playing = current.value
        val snapshot = latestCandidates
        if (snapshot.isEmpty() || !isSpotifyId(playing.id)) {
            onComplete?.invoke()
            return
        }
        val seedGenres = currentGenres
        val currentSource = if (playing.bpm != null || playing.key != null) DjTrackSource.LOCAL_AUDIO else DjTrackSource.SPOTIFY_STREAM
        val activeVibe = vibe.value
        val activeCustom = CustomVibeStore.activeCustomVibe()
        val activeFeedback = feedback.value
        val mixItUp = mixRound > 0
        val discoveryBias = ZeekSetStore.discoveryBias.value
        val gen = ++rankGeneration
        rerankJob?.cancel()
        rerankJob = viewModelScope.launch {
            ZeekTempo.ensureLoadedAsync()
            val result = withContext(Dispatchers.Default) {
                computeRank(
                    candidates = snapshot,
                    playing = playing,
                    seedGenres = seedGenres,
                    currentSource = currentSource,
                    activeVibe = activeVibe,
                    activeCustom = activeCustom,
                    activeFeedback = activeFeedback,
                    recentIds = recentTrackIds(),
                    olderArtists = feedbackStore.suggestedArtistIds(),
                    mixItUp = mixItUp,
                    discoveryBias = discoveryBias,
                )
            }
            if (gen != rankGeneration) return@launch
            val reranked = result.suggestions.take(ZeekSetStore.MAX_SET_SIZE)
            ZeekSetStore.replaceReasonTags(result.reasonTags)
            suggestions.clear(); suggestions.addAll(reranked)
            ZeekSetStore.replace(reranked.map { it.song }, forTrackId = playing.id)
            onComplete?.invoke()
        }
    }

    private fun recentTrackIds(): Set<String> = ListenHistory.all().takeLast(120).mapNotNull { listen ->
        val key = listen.key
        val id = when {
            key.startsWith("spotify:track:") -> key.removePrefix("spotify:track:").substringBefore('|')
            isSpotifyId(key) -> key
            else -> ""
        }
        id.takeIf(::isSpotifyId)
    }.toSet()

    private fun queuedTrackIds(): Set<String> = SongPlayer.engineQueue.value.queued
        .plus(SongPlayer.engineQueue.value.nextUp).mapNotNull { it.song.spotifyTrackId.takeIf(::isSpotifyId) }.toSet()

    private fun introFor(suggestion: Suggestion): String {
        val title = suggestion.song.title
        val artist = suggestion.song.singer
        val reason = suggestion.reasons.firstOrNull { it.contains("tempo") || it.contains("artist") || it.contains("energy") }
            ?.replace("artist connection", "it opens a new artist lane")
            ?.replace("fits the groove energy", "keeps the groove in motion")
            ?.replace("moves toward the groove energy", "brings the energy up naturally")
            ?: "it feels like a good next turn"
        val bpm = suggestion.candidate.tempo?.toInt()
        val tempoLines = if (bpm == null) emptyList<String>() else listOf(
            "$title by $artist runs at $bpm BPM, so it should slide right in.",
            "Keeping the tempo around $bpm BPM: $title by $artist.",
        )
        val lines = tempoLines + listOf(
            "I've got one for the next move: $title by $artist. $reason.",
            "Let's take this somewhere good. $title by $artist should sit nicely after that.",
            "Here's a fresh one: $title from $artist. $reason.",
            "I'm hearing a nice path into $title by $artist. Give it a spin.",
            "For the next chapter, try $title by $artist. $reason.",
        )
        val index = Math.floorMod((title + artist + mixRound).hashCode(), lines.size)
            .let { if (it == lastTemplate) (it + 1) % lines.size else it }
        lastTemplate = index
        return lines[index].take(200)
    }

    override fun onCleared() {
        // Speech controller is app-scoped so voice playback survives leaving the Zeek screen.
        super.onCleared()
    }

    private fun isSpotifyId(value: String): Boolean = value.matches(Regex("[A-Za-z0-9]{22}"))

    private companion object {
        const val MAX_CANDIDATES = 60
        const val MAX_PREVIOUS_MIX_IDS = 24
        const val QUEUE_CONFIRM_MS = 10_000L
        const val VIBE_SHIFT_DEBOUNCE_MS = 450L
        const val STEER_DEBOUNCE_MS = 350L
        const val FAST_TEMPO_CAP_MS = 1_800L
    }
}
