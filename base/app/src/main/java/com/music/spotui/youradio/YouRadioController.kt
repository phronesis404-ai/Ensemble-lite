/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.snapshotFlow
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.zeek.ZeekSetStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * App-lifetime YouRadio session & continuous queue controller.
 *
 * Strictly independent from Zeek's DJ sequencing algorithm: shares Ensemble's playback facade
 * (`SongPlayer`), local listen history (`ListenHistory`), and Spotify APIs only.
 */
object YouRadioController {
    data class UiState(
        val active: Boolean = false,
        val activeStationType: StationType = StationType.MY_UNIVERSE,
        val stations: List<RadioStation> = StationType.entries.map {
            RadioStation(it.stationId, it.displayName, it.tagline, it, it.defaultConfig, 0L)
        },
        val queue: List<RadioQueueItem> = emptyList(),
        val currentTrackId: String = "",
        val currentReason: String = "",
        val loading: Boolean = false,
        val replenishing: Boolean = false,
        val error: String? = null,
        val profileTracksTracked: Int = 0,
        val profileArtistsTracked: Int = 0,
        val globalLikedIds: Set<String> = emptySet(),
        val globalDislikedIds: Set<String> = emptySet(),
        val stationLikedIds: Set<String> = emptySet(),
        val stationDislikedIds: Set<String> = emptySet(),
        val lastUpdatedMs: Long = 0L,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val queueLock = Mutex()
    private val persistLock = Any()
    private val queueManager = RadioQueueManager()
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private const val REPLENISH_COOLDOWN_MS = 10_000L

    @Volatile private var initialized = false
    @Volatile private var lastReplenishAtMs = 0L
    @Volatile private var activeTrackReason = ""
    @Volatile private var store: YouRadioStore? = null
    @Volatile private var stationManager = StationManager()
    @Volatile private var provider = EnsembleProviderAdapter()
    @Volatile private var candidateGenerator = CandidateGenerator(provider)
    @Volatile private var eventTracker = ListeningEventTracker()
    @Volatile private var profile = UserTasteProfile()
    @Volatile private var overlays = mutableMapOf<String, StationTasteOverlay>()
    @Volatile private var feedbackLog = mutableListOf<StationFeedbackEntry>()
    @Volatile private var session = RadioSession(
        sessionId = UUID.randomUUID().toString(),
        activeStationId = StationType.MY_UNIVERSE.stationId,
        activeStationType = StationType.MY_UNIVERSE,
    )
    @Volatile private var lastCandidatePool: List<RadioCandidate> = emptyList()
    @Volatile private var lastPoolStation: StationType? = null
    @Volatile private var batchCounter = 0L
    @Volatile private var watcherStarted = false
    @Volatile private var replenishJob: Job? = null
    @Volatile private var previewJob: Job? = null
    @Volatile private var previewGeneration = 0L

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val s = YouRadioStore(context.applicationContext)
            store = s
            stationManager = StationManager(s.loadConfigs())
            overlays = s.loadOverlays().toMutableMap()
            feedbackLog = s.loadFeedback().toMutableList()
            eventTracker = ListeningEventTracker(initialEvents = s.loadEvents())
            profile = s.loadProfile()
            // Seed day-one profile from Ensemble's existing local ListenHistory when brand new.
            if (profile.trackPlayCounts.isEmpty() && profile.artistAffinity.isEmpty()) {
                profile = seedProfileFromListenHistory(profile)
                val seeded = profile
                scope.launch { synchronized(persistLock) { s.saveProfile(seeded) } }
            }
            val savedSession = s.loadSession()
            if (savedSession != null) {
                session = savedSession
            }
            initialized = true
            publishUiState()
            startQueueWatcher(context.applicationContext)
        }
    }

    /** Pure-JVM stable feedback key so Offline/local files support like & dislike even before/without a Spotify ID. */
    internal fun localFeedbackKey(title: String, artist: String, durationMs: Long = 0L, rawUrl: String = ""): String {
        val cleanTitle = title.trim().lowercase().replace(Regex("\\s+"), " ")
        val cleanArtist = artist.trim().lowercase().replace(Regex("\\s+"), " ")
        if (cleanTitle.isEmpty()) return rawUrl.trim()
        val durBucket = if (durationMs > 0L) durationMs / 2_000L else 0L
        return "local:$cleanTitle|$cleanArtist|$durBucket"
    }

    /** Returns the canonical Spotify ID if known/resolved, else a stable local feedback key ("" for live radio or empty). */
    fun feedbackTrackId(
        currentTrackId: String,
        song: SongsModel?,
        fallbackTitle: String = "",
        fallbackArtist: String = "",
        isRadio: Boolean = false,
    ): String {
        if (isRadio) return ""
        currentTrackId.takeIf(EnsembleProviderAdapter::isSpotifyId)?.let { return it }
        song?.spotifyTrackId?.takeIf(EnsembleProviderAdapter::isSpotifyId)?.let { return it }
        val rawUrl = song?.url.orEmpty()
        val uriStr = rawUrl.removePrefix("local:")
        if (rawUrl.startsWith("local:") && uriStr.isNotBlank()) {
            com.music.spotui.data.local.LocalLibraryBridge.spotifyTrackIdForUri(uriStr)
                ?.takeIf(EnsembleProviderAdapter::isSpotifyId)
                ?.let { return it }
            com.music.spotui.data.local.TrackIdentityResolver.cachedSpotifyId(uriStr)
                ?.takeIf(EnsembleProviderAdapter::isSpotifyId)
                ?.let { return it }
        }
        val title = song?.title?.ifBlank { fallbackTitle } ?: fallbackTitle
        val artist = song?.singer?.ifBlank { fallbackArtist } ?: fallbackArtist
        return localFeedbackKey(title, artist, song?.durationMs?.toLong() ?: 0L, rawUrl)
    }

    fun artistIdsFor(song: SongsModel?): List<String> {
        song ?: return emptyList()
        if (song.artistIds.isNotEmpty()) return song.artistIds
        val uriStr = song.url.removePrefix("local:").takeIf { song.url.startsWith("local:") }.orEmpty()
        return if (uriStr.isNotBlank()) {
            com.music.spotui.data.local.TrackIdentityResolver.cached(uriStr)?.artistIds.orEmpty()
        } else emptyList()
    }

    fun albumIdFor(song: SongsModel?): String {
        song ?: return ""
        if (song.albumId.isNotBlank()) return song.albumId
        val uriStr = song.url.removePrefix("local:").takeIf { song.url.startsWith("local:") }.orEmpty()
        return if (uriStr.isNotBlank()) {
            com.music.spotui.data.local.TrackIdentityResolver.cached(uriStr)?.albumId.orEmpty()
        } else ""
    }

    private fun startQueueWatcher(context: Context) {
        if (watcherStarted) return
        watcherStarted = true
        var lastAnnouncedUri = ""
        scope.launch {
            combine(
                snapshotFlow { SongPlayer.engineQueue.value to LocalPlayer.active.value },
                _state.map { it.active }.distinctUntilChanged(),
            ) { (engineQueue, localActive), isActive ->
                Triple(engineQueue, isActive, localActive)
            }.collect { (engineQueue, isActive, localActive) ->
                if (!isActive) {
                    lastAnnouncedUri = ""
                    return@collect
                }
                val local = if (localActive) LocalPlayer.current() else null
                if (local?.isRadio == true) return@collect
                val currentSong = engineQueue.current
                val rawUri = local?.uri?.toString() ?: currentSong?.url.orEmpty()
                val currentId = feedbackTrackId(
                    currentTrackId = local?.let(LocalPlayer::spotifyIdOf).orEmpty().ifBlank { SongPlayer.currentTrackId },
                    song = currentSong,
                    fallbackTitle = local?.title.orEmpty(),
                    fallbackArtist = local?.artist.orEmpty(),
                )
                if (currentId.isNotBlank() && currentId != session.currentTrackId) {
                    val samePhysicalTrack = rawUri.isNotBlank() && rawUri == lastAnnouncedUri
                    lastAnnouncedUri = rawUri
                    synchronized(persistLock) {
                        val matchedReason = session.queue.firstOrNull { it.trackId == currentId }?.reason
                        if (!matchedReason.isNullOrBlank()) activeTrackReason = matchedReason
                        val updatedRecent = if (samePhysicalTrack) {
                            session.recentlyPlayedIds
                        } else {
                            queueManager.pushRecent(session.recentlyPlayedIds, currentId)
                        }
                        val remaining = session.queue.filterNot { it.trackId == currentId }
                        session = session.copy(
                            currentTrackId = currentId,
                            recentlyPlayedIds = updatedRecent,
                            queue = remaining.mapIndexed { idx, item -> item.copy(queuePosition = idx) },
                            lastUpdatedMs = System.currentTimeMillis(),
                        )
                        store?.saveSession(session)
                    }
                    publishUiState()
                }
                val liveUpcoming = engineQueue.queued.size + engineQueue.nextUp.size
                val now = System.currentTimeMillis()
                if (
                    queueManager.shouldReplenish(liveUpcoming, now) &&
                    now - lastReplenishAtMs > REPLENISH_COOLDOWN_MS &&
                    !_state.value.loading &&
                    !_state.value.replenishing
                ) {
                    replenishAsync(context, replaceUpcoming = false, playFirst = false)
                }
            }
        }
    }

    /** Called by SongPlayer when a track finishes or changes so skips and completion percentages are tracked. */
    fun onTrackTransition(
        trackKey: String,
        song: SongsModel?,
        playedMs: Long,
        durationMs: Long,
        wasSkipped: Boolean,
    ) {
        if (!initialized || song == null || playedMs <= 0L) return
        val id = feedbackTrackId(song.spotifyTrackId, song)
        if (id.isBlank()) return
        val effectiveDur = if (durationMs > 0L) durationMs else song.durationMs.toLong()
        val (type, pct) = ListeningEventTracker.classifyListenEnd(playedMs, effectiveDur, wasSkipped)
        val stationId = if (session.active) session.activeStationId else null
        val event = ListeningEvent(
            trackId = id,
            artistIds = artistIdsFor(song).map { it.substringAfterLast(':') }.filter(EnsembleProviderAdapter::isSpotifyId),
            albumId = albumIdFor(song),
            eventType = type,
            playbackPositionMs = playedMs,
            durationMs = effectiveDur,
            completionPct = pct,
            stationId = stationId,
            timestampMs = System.currentTimeMillis(),
        )
        scope.launch {
            synchronized(persistLock) {
                val emitted = eventTracker.record(event)
                var nextProfile = profile
                var nextOverlay = stationId?.let { overlays[it] ?: StationTasteOverlay(it) }
                emitted.forEach { e ->
                    nextProfile = TasteProfileManager.applyEvent(nextProfile, e)
                    if (stationId != null && nextOverlay != null) {
                        nextOverlay = TasteProfileManager.applyStationEvent(nextOverlay!!, e)
                    }
                }
                profile = nextProfile
                if (stationId != null && nextOverlay != null) {
                    overlays[stationId] = nextOverlay!!
                    store?.saveOverlays(overlays)
                }
                store?.saveProfile(profile)
                store?.saveEvents(eventTracker.snapshot())
            }
            publishUiState()
        }
    }

    /** Starts or switches to [stationType], deactivating Zeek DJ so both queue engines never collide. */
    fun startStation(context: Context, stationType: StationType, playImmediately: Boolean = true) {
        init(context)
        replenishJob?.cancel()
        previewJob?.cancel()
        // Mutual exclusion with Zeek DJ Mode (separate recommendation engine, shared player).
        if (ZeekSetStore.active.value) {
            ZeekSetStore.setActive(false)
        }
        val station = stationManager.stationOf(stationType)
        val local = if (LocalPlayer.active.value) LocalPlayer.current()?.takeIf { !it.isRadio } else null
        val currentPlayingId = SongPlayer.currentTrackId.takeIf(EnsembleProviderAdapter::isSpotifyId)
            ?: local?.let(LocalPlayer::spotifyIdOf)?.takeIf(EnsembleProviderAdapter::isSpotifyId)
            .orEmpty()
        val nextRecent = if (currentPlayingId.isNotBlank()) {
            queueManager.pushRecent(session.recentlyPlayedIds, currentPlayingId)
        } else {
            session.recentlyPlayedIds
        }
        val newSession = synchronized(persistLock) {
            RadioSession(
                sessionId = UUID.randomUUID().toString(),
                activeStationId = station.id,
                activeStationType = station.type,
                currentTrackId = currentPlayingId,
                recentlyPlayedIds = nextRecent,
                queue = emptyList(),
                config = station.config,
                startedAtMs = System.currentTimeMillis(),
                lastUpdatedMs = System.currentTimeMillis(),
                active = true,
            ).also { session = it }
        }
        queueManager.recordSuccess()
        lastReplenishAtMs = 0L
        activeTrackReason = ""
        if (playImmediately) SongPlayer.clearPlaybackContext(trimUpcoming = true)
        scope.launch { synchronized(persistLock) { store?.saveSession(newSession) } }
        publishUiState()
        val hasLoadedTrack = currentPlayingId.isNotBlank() ||
            (LocalPlayer.active.value && LocalPlayer.current() != null) ||
            SongPlayer.nowPlaying.value.uri.isNotBlank()
        val shouldResume = shouldResumeCurrentTrack(
            playImmediately = playImmediately,
            hasLoadedTrack = hasLoadedTrack,
            isPlaying = SongPlayer.isPlaying(),
        )
        if (shouldResume) {
            SongPlayer.play(by = "youradio start")
        }
        val playFirst = shouldPlayFirstTrack(
            playImmediately = playImmediately,
            hasLoadedTrack = hasLoadedTrack,
        )
        replenishAsync(context.applicationContext, replaceUpcoming = true, playFirst = playFirst)
    }

    /** Pure rule: only auto-play the first radio track when nothing is already loaded in the player. */
    internal fun shouldPlayFirstTrack(
        playImmediately: Boolean,
        hasLoadedTrack: Boolean,
    ): Boolean = playImmediately && !hasLoadedTrack

    /** Pure rule: tapping Start on YouRadio resumes a paused loaded track rather than leaving it silent. */
    internal fun shouldResumeCurrentTrack(
        playImmediately: Boolean,
        hasLoadedTrack: Boolean,
        isPlaying: Boolean,
    ): Boolean = playImmediately && hasLoadedTrack && !isPlaying

    fun switchStation(context: Context, stationType: StationType) {
        init(context)
        if (!session.active) {
            val station = stationManager.stationOf(stationType)
            val updated = synchronized(persistLock) {
                session.copy(
                    activeStationId = station.id,
                    activeStationType = station.type,
                    config = station.config,
                    lastUpdatedMs = System.currentTimeMillis(),
                ).also { session = it }
            }
            scope.launch { synchronized(persistLock) { store?.saveSession(updated) } }
            publishUiState()
            previewStationQueue(context, stationType)
            return
        }
        // Keep the current song playing seamlessly; rebuild upcoming radio queue for the new station.
        startStation(context, stationType, playImmediately = false)
    }

    fun stopRadio() {
        lastReplenishAtMs = 0L
        replenishJob?.cancel()
        replenishJob = null
        previewJob?.cancel()
        previewJob = null
        val stopped = synchronized(persistLock) {
            session.copy(active = false, lastUpdatedMs = System.currentTimeMillis()).also { session = it }
        }
        scope.launch { synchronized(persistLock) { store?.saveSession(stopped) } }
        publishUiState(loading = false, replenishing = false)
    }

    fun previewStationQueue(context: Context, stationType: StationType = session.activeStationType) {
        init(context)
        previewJob?.cancel()
        val myGen = ++previewGeneration
        val mySessionId = session.sessionId
        previewJob = scope.launch {
            queueLock.withLock {
                _state.update { it.copy(loading = true, error = null) }
                try {
                    val station = stationManager.stationOf(stationType)
                    val local = if (LocalPlayer.active.value) LocalPlayer.current()?.takeIf { !it.isRadio } else null
                    var currentId = SongPlayer.currentTrackId.takeIf(EnsembleProviderAdapter::isSpotifyId)
                        ?: local?.let(LocalPlayer::spotifyIdOf)?.takeIf(EnsembleProviderAdapter::isSpotifyId)
                        .orEmpty()
                    if (currentId.isBlank() && local != null && !local.speech) {
                        currentId = com.music.spotui.data.local.TrackIdentityResolver.resolve(context, local)?.spotifyTrackId.orEmpty()
                        if (currentId.isNotBlank()) {
                            withContext(Dispatchers.Main) {
                                if (LocalPlayer.current()?.id == local.id) LocalPlayer.refreshPublishedState()
                            }
                        }
                    }
                    val gen = candidateGenerator.generate(
                        station = station,
                        profile = profile,
                        seedTrackId = currentId,
                        recentlyPlayedIds = session.recentlyPlayedIds.toSet(),
                        excludedIds = setOfNotNull(currentId.ifBlank { null }),
                    )
                    if (myGen != previewGeneration || session.sessionId != mySessionId || session.activeStationType != stationType || session.active) {
                        return@withLock
                    }
                    if (gen.candidates.isEmpty()) {
                        _state.update {
                            it.copy(
                                loading = false,
                                error = gen.errors.firstOrNull() ?: "No tracks found yet — sign in or play a few songs first.",
                            )
                        }
                        return@withLock
                    }
                    val enrichedCandidates = enrichCandidateEnergy(gen.candidates)
                    if (myGen != previewGeneration || session.sessionId != mySessionId || session.activeStationType != stationType || session.active) {
                        return@withLock
                    }
                    lastCandidatePool = enrichedCandidates
                    lastPoolStation = station.type
                    val scored = RecommendationScoringEngine.rank(
                        candidates = enrichedCandidates,
                        profile = profile,
                        station = station,
                        stationOverlay = overlays[station.id],
                        recentlyPlayedIds = session.recentlyPlayedIds.toSet(),
                        limit = queueManager.initialQueueSize,
                        batchSeed = ++batchCounter,
                    )
                    val items = queueManager.buildQueueItems(
                        sessionId = session.sessionId,
                        scored = scored,
                        existingUpcomingIds = emptySet(),
                        startPosition = 0,
                        limit = queueManager.initialQueueSize,
                    )
                    synchronized(persistLock) {
                        if (myGen != previewGeneration || session.sessionId != mySessionId || session.activeStationType != stationType || session.active) {
                            return@withLock
                        }
                        session = session.copy(queue = items, lastUpdatedMs = System.currentTimeMillis())
                        store?.saveSession(session)
                    }
                    publishUiState(loading = false, error = if (items.isEmpty()) "All matched tracks were filtered out." else null)
                } catch (ce: CancellationException) {
                    throw ce
                }
            }
        }
    }

    /** Updates Familiarity / Discovery / Energy for [stationType], persists, and rebuilds upcoming queue without interrupting playback. */
    fun updateStationConfig(context: Context, stationType: StationType, config: StationConfig) {
        init(context)
        val station = stationManager.updateConfig(stationType, config)
        val configsSnap = stationManager.exportConfigs()
        val updatedSession = synchronized(persistLock) {
            if (session.activeStationType == stationType) {
                session.copy(config = station.config, lastUpdatedMs = System.currentTimeMillis()).also { session = it }
            } else null
        }
        scope.launch {
            synchronized(persistLock) {
                store?.saveConfigs(configsSnap)
                updatedSession?.let { store?.saveSession(it) }
            }
        }
        publishUiState()
        // Re-score immediately from cached candidates when available so slider drags feel instant
        // and never interrupt the currently playing track.
        if (lastCandidatePool.isNotEmpty() && lastPoolStation == stationType) {
            scope.launch {
                queueLock.withLock {
                    rebuildFromCachedPoolLocked(context.applicationContext, station)
                }
            }
        } else if (session.active && session.activeStationType == stationType) {
            replenishAsync(context.applicationContext, replaceUpcoming = true, playFirst = false)
        }
    }

    fun resetStationConfig(context: Context, stationType: StationType) {
        val station = stationManager.resetConfig(stationType)
        updateStationConfig(context, stationType, station.config)
    }

    fun rateTrack(
        context: Context,
        trackId: String,
        artistIds: List<String>,
        albumId: String,
        feedbackType: FeedbackType,
        feedbackScope: FeedbackScope,
    ) {
        init(context)
        if (trackId.isBlank()) return
        val appContext = context.applicationContext
        val label: String
        val profileSnap: UserTasteProfile
        val overlaysSnap: Map<String, StationTasteOverlay>
        val feedbackSnap: List<StationFeedbackEntry>
        val sessionSnap: RadioSession?
        synchronized(persistLock) {
            val stationId = session.activeStationId
            val result = FeedbackProcessor.process(
                profile = profile,
                overlays = overlays,
                stationId = stationId,
                trackId = trackId,
                artistIds = artistIds,
                albumId = albumId,
                genres = emptySet(),
                feedbackType = feedbackType,
                scope = feedbackScope,
            )
            profile = result.globalProfile
            result.stationOverlay?.let { overlays[stationId] = it }
            result.entry?.let { feedbackLog.add(it) }
            profileSnap = profile
            overlaysSnap = overlays.toMap()
            feedbackSnap = feedbackLog.toList()
            sessionSnap = if (feedbackType == FeedbackType.DISLIKE) {
                session.copy(
                    queue = session.queue.filterNot { it.trackId == trackId },
                    lastUpdatedMs = System.currentTimeMillis(),
                ).also { session = it }
            } else null
            label = when {
                feedbackType == FeedbackType.LIKE && feedbackScope == FeedbackScope.STATION ->
                    "Liked for ${session.activeStationType.displayName} only"
                feedbackType == FeedbackType.DISLIKE && feedbackScope == FeedbackScope.STATION ->
                    "Hidden on ${session.activeStationType.displayName} only"
                feedbackType == FeedbackType.LIKE -> "Liked across YouRadio"
                feedbackType == FeedbackType.DISLIKE -> "Hidden across all stations"
                else -> "Feedback cleared"
            }
        }
        publishUiState()
        scope.launch {
            synchronized(persistLock) {
                store?.saveProfile(profileSnap)
                store?.saveOverlays(overlaysSnap)
                store?.saveFeedback(feedbackSnap)
                sessionSnap?.let { store?.saveSession(it) }
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(appContext, label, Toast.LENGTH_SHORT).show()
            }
        }
        if (feedbackType == FeedbackType.DISLIKE) {
            SongPlayer.removeTrackFromQueue(trackId)
            if (session.active) replenishAsync(appContext, replaceUpcoming = false, playFirst = false)
        }
    }

    fun playQueueItem(context: Context, item: RadioQueueItem) {
        init(context)
        if (ZeekSetStore.active.value) ZeekSetStore.setActive(false)
        val wasInactive = !session.active
        replenishJob?.cancel()
        previewJob?.cancel()
        val remaining: List<RadioQueueItem>
        val updatedSession: RadioSession
        synchronized(persistLock) {
            activeTrackReason = item.reason
            val nextQueue = session.queue
                .filterNot { it.trackId == item.trackId }
                .mapIndexed { i, q -> q.copy(queuePosition = i, status = QueueStatus.QUEUED) }
            updatedSession = session.copy(
                active = true,
                currentTrackId = item.trackId,
                recentlyPlayedIds = queueManager.pushRecent(session.recentlyPlayedIds, item.trackId),
                queue = nextQueue,
                lastUpdatedMs = System.currentTimeMillis(),
            )
            session = updatedSession
            remaining = nextQueue
        }
        scope.launch { synchronized(persistLock) { store?.saveSession(updatedSession) } }
        publishUiState()
        SongPlayer.playAndQueue(
            first = item.toSongsModel(),
            upcoming = if (wasInactive) remaining.map { it.toSongsModel() } else emptyList(),
            context = context,
            replaceExisting = true,
        )
    }

    private fun replenishAsync(context: Context, replaceUpcoming: Boolean, playFirst: Boolean) {
        val expectedSessionId = session.sessionId
        val expectedStationType = session.activeStationType
        if (!session.active) return
        if (replaceUpcoming) replenishJob?.cancel()
        replenishJob = scope.launch {
            queueLock.withLock {
                if (!session.active || session.sessionId != expectedSessionId || session.activeStationType != expectedStationType) {
                    return@withLock
                }
                if (replaceUpcoming) _state.update { it.copy(loading = true, error = null) }
                else _state.update { it.copy(replenishing = true) }
                try {
                    val station = stationManager.stationOf(expectedStationType)
                    val local = if (LocalPlayer.active.value) LocalPlayer.current()?.takeIf { !it.isRadio } else null
                    var currentId = SongPlayer.currentTrackId.takeIf(EnsembleProviderAdapter::isSpotifyId)
                        ?: local?.let(LocalPlayer::spotifyIdOf)?.takeIf(EnsembleProviderAdapter::isSpotifyId)
                        ?: session.currentTrackId.takeIf(EnsembleProviderAdapter::isSpotifyId)
                        .orEmpty()
                    if (currentId.isBlank() && local != null && !local.speech) {
                        currentId = com.music.spotui.data.local.TrackIdentityResolver.resolve(context, local)?.spotifyTrackId.orEmpty()
                        if (currentId.isNotBlank()) {
                            withContext(Dispatchers.Main) {
                                if (LocalPlayer.current()?.id == local.id) LocalPlayer.refreshPublishedState()
                            }
                        }
                    }
                    val existingQueueIds = if (replaceUpcoming) {
                        emptySet()
                    } else {
                        val engine = SongPlayer.engineQueue.value
                        ((engine.queued + engine.nextUp).map { it.song.spotifyTrackId } +
                            session.queue.map { it.trackId })
                            .filter(String::isNotBlank)
                            .toSet()
                    }
                    val gen = candidateGenerator.generate(
                        station = station,
                        profile = profile,
                        seedTrackId = currentId,
                        recentlyPlayedIds = session.recentlyPlayedIds.toSet(),
                        excludedIds = existingQueueIds + setOfNotNull(currentId.ifBlank { null }),
                    )
                    if (!session.active || session.sessionId != expectedSessionId || session.activeStationType != expectedStationType) {
                        publishUiState(loading = false, replenishing = false)
                        return@withLock
                    }
                    if (gen.candidates.isEmpty()) {
                        val msg = gen.errors.firstOrNull() ?: "No fresh tracks available right now."
                        queueManager.recordFailure(msg, System.currentTimeMillis())
                        publishUiState(loading = false, replenishing = false, error = msg)
                        return@withLock
                    }
                    val enrichedCandidates = enrichCandidateEnergy(gen.candidates)
                    if (!session.active || session.sessionId != expectedSessionId || session.activeStationType != expectedStationType) {
                        publishUiState(loading = false, replenishing = false)
                        return@withLock
                    }
                    lastCandidatePool = enrichedCandidates
                    lastPoolStation = station.type
                    val need = if (replaceUpcoming) {
                        queueManager.initialQueueSize
                    } else {
                        val live = SongPlayer.engineQueue.value.let { it.queued.size + it.nextUp.size }
                        queueManager.neededCount(live).coerceAtLeast(6)
                    }
                    val existingArtists = HashMap<String, Int>()
                    session.queue.forEach { q ->
                        q.artistIds.forEach { existingArtists[it] = (existingArtists[it] ?: 0) + 1 }
                    }
                    val scored = RecommendationScoringEngine.rank(
                        candidates = enrichedCandidates,
                        profile = profile,
                        station = station,
                        stationOverlay = overlays[station.id],
                        recentlyPlayedIds = session.recentlyPlayedIds.toSet(),
                        upcomingQueueIds = existingQueueIds,
                        existingArtistCounts = existingArtists,
                        limit = need,
                        batchSeed = ++batchCounter,
                    )
                    val newItems = queueManager.buildQueueItems(
                        sessionId = session.sessionId,
                        scored = scored,
                        existingUpcomingIds = existingQueueIds,
                        startPosition = if (replaceUpcoming) 0 else session.queue.size,
                        limit = need,
                    )
                    if (newItems.isEmpty()) {
                        queueManager.recordFailure("All candidates were filtered or already queued.", System.currentTimeMillis())
                        publishUiState(loading = false, replenishing = false, error = "Waiting for fresh recommendations…")
                        return@withLock
                    }
                    queueManager.recordSuccess()
                    lastReplenishAtMs = System.currentTimeMillis()
                    val firstToPlay = if (playFirst) newItems.first() else null
                    val queuedItems = if (firstToPlay != null) newItems.drop(1) else newItems
                    if (firstToPlay != null) activeTrackReason = firstToPlay.reason
                    val stale = synchronized(persistLock) {
                        if (!session.active || session.sessionId != expectedSessionId || session.activeStationType != expectedStationType) {
                            true
                        } else {
                            val mergedQueue = if (replaceUpcoming) queuedItems else session.queue + queuedItems
                            session = session.copy(
                                currentTrackId = firstToPlay?.trackId ?: session.currentTrackId,
                                queue = mergedQueue.mapIndexed { idx, item -> item.copy(queuePosition = idx, status = QueueStatus.QUEUED) },
                                lastUpdatedMs = System.currentTimeMillis(),
                            )
                            store?.saveSession(session)
                            false
                        }
                    }
                    if (stale) {
                        publishUiState(loading = false, replenishing = false)
                        return@withLock
                    }
                    withContext(Dispatchers.Main) {
                        if (!session.active || session.sessionId != expectedSessionId || session.activeStationType != expectedStationType) {
                            return@withContext
                        }
                        if (firstToPlay != null) {
                            SongPlayer.playAndQueue(
                                first = firstToPlay.toSongsModel(),
                                upcoming = queuedItems.map { it.toSongsModel() },
                                context = context,
                                replaceExisting = replaceUpcoming,
                            )
                        } else {
                            SongPlayer.queueSongs(
                                songs = queuedItems.map { it.toSongsModel() },
                                next = false,
                                replaceExisting = replaceUpcoming,
                            ) {}
                        }
                    }
                    publishUiState(loading = false, replenishing = false, error = null)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    val msg = t.message?.take(140) ?: "Radio queue refresh failed"
                    queueManager.recordFailure(msg, System.currentTimeMillis())
                    publishUiState(loading = false, replenishing = false, error = msg)
                }
            }
        }
    }

    private suspend fun rebuildFromCachedPoolLocked(context: Context, station: RadioStation) {
        val currentId = SongPlayer.currentTrackId.takeIf(EnsembleProviderAdapter::isSpotifyId)
            ?: session.currentTrackId
        val scored = RecommendationScoringEngine.rank(
            candidates = lastCandidatePool,
            profile = profile,
            station = station,
            stationOverlay = overlays[station.id],
            recentlyPlayedIds = session.recentlyPlayedIds.toSet(),
            upcomingQueueIds = setOfNotNull(currentId.ifBlank { null }),
            limit = queueManager.initialQueueSize,
            batchSeed = ++batchCounter,
        )
        val items = queueManager.buildQueueItems(
            sessionId = session.sessionId,
            scored = scored,
            existingUpcomingIds = setOfNotNull(currentId.ifBlank { null }),
            startPosition = 0,
            limit = queueManager.initialQueueSize,
        )
        if (items.isEmpty()) return
        synchronized(persistLock) {
            session = session.copy(
                queue = items.map { it.copy(status = if (session.active) QueueStatus.QUEUED else QueueStatus.PENDING) },
                lastUpdatedMs = System.currentTimeMillis(),
            )
            store?.saveSession(session)
        }
        if (session.active) {
            withContext(Dispatchers.Main) {
                // Non-interrupting: replaces only upcoming queued tracks while the active song plays.
                SongPlayer.queueSongs(items.map { it.toSongsModel() }, next = false, replaceExisting = true) {}
            }
        }
        publishUiState(loading = false, replenishing = false, error = null)
    }

    private suspend fun enrichCandidateEnergy(candidates: List<RadioCandidate>): List<RadioCandidate> {
        val missing = candidates.filter { it.providerEnergy == null }.map { it.trackId }.distinct()
        if (missing.isEmpty()) return candidates
        val fetched = runCatching {
            com.music.spotui.zeek.ZeekTempo.prefetchFeatures(missing, budgetMs = 3_500L)
        }.getOrDefault(emptyMap())
        if (fetched.isEmpty()) return candidates
        return candidates.map { c ->
            if (c.providerEnergy != null) c
            else fetched[c.trackId]?.energy?.let { c.copy(providerEnergy = it) } ?: c
        }
    }

    private fun seedProfileFromListenHistory(base: UserTasteProfile): UserTasteProfile {
        var next = base
        ListenHistory.all().takeLast(200).forEach { listen ->
            val resolvedLocal = if (listen.key.startsWith("local:")) {
                val rawUri = listen.key.removePrefix("local:")
                com.music.spotui.data.local.TrackIdentityResolver.cached(rawUri)
            } else null
            val offlineHit = if (listen.key.startsWith("local:")) {
                val rawUri = listen.key.removePrefix("local:")
                rawUri.toLongOrNull()?.let { com.music.spotui.data.offline.OfflineStore.byLocalId(it) }
            } else null
            val id = when {
                listen.key.startsWith("spotify:track:") -> listen.key.removePrefix("spotify:track:").substringBefore('|')
                EnsembleProviderAdapter.isSpotifyId(listen.key) -> listen.key
                resolvedLocal?.spotifyTrackId?.let(EnsembleProviderAdapter::isSpotifyId) == true -> resolvedLocal.spotifyTrackId
                offlineHit?.trackId?.let(EnsembleProviderAdapter::isSpotifyId) == true -> offlineHit.trackId
                else -> ""
            }
            if (id.isBlank()) return@forEach
            val artists = resolvedLocal?.artistIds?.takeIf { it.isNotEmpty() }
                ?: offlineHit?.artistIds?.takeIf { it.isNotEmpty() }
                ?: com.music.spotui.zeek.ZeekSetStore.artistIdsFor(id)
            val (type, pct) = ListeningEventTracker.classifyListenEnd(listen.playedMs, 210_000L, wasSkipped = false)
            next = TasteProfileManager.applyEvent(
                next,
                ListeningEvent(
                    trackId = id,
                    artistIds = artists,
                    eventType = type,
                    playbackPositionMs = listen.playedMs,
                    durationMs = 210_000L,
                    completionPct = pct,
                    timestampMs = listen.atMs,
                ),
            )
        }
        return next
    }

    private fun RadioQueueItem.toSongsModel(): SongsModel = SongsModel(
        id = trackId.hashCode() and 0x7fffffff,
        title = title,
        album = album,
        singer = artist,
        coverUri = coverUri,
        url = "spotify:track:$trackId",
        spotifyTrackId = trackId,
        durationMs = durationMs,
        albumId = albumId,
        playable = true,
        artistIds = artistIds,
    )

    private fun publishUiState(
        loading: Boolean = _state.value.loading,
        replenishing: Boolean = _state.value.replenishing,
        error: String? = _state.value.error,
    ) {
        val overlay = overlays[session.activeStationId]
        val currentReason = activeTrackReason
            .ifBlank { session.queue.firstOrNull { it.trackId == session.currentTrackId }?.reason.orEmpty() }
            .ifBlank { session.queue.firstOrNull()?.reason.orEmpty() }
        _state.value = UiState(
            active = session.active,
            activeStationType = session.activeStationType,
            stations = stationManager.allStations(),
            queue = session.queue,
            currentTrackId = session.currentTrackId,
            currentReason = currentReason,
            loading = loading,
            replenishing = replenishing,
            error = error,
            profileTracksTracked = profile.trackPlayCounts.size,
            profileArtistsTracked = profile.artistAffinity.size,
            globalLikedIds = profile.likedTrackIds,
            globalDislikedIds = profile.dislikedTrackIds,
            stationLikedIds = overlay?.likedTrackIds.orEmpty(),
            stationDislikedIds = overlay?.dislikedTrackIds.orEmpty(),
            lastUpdatedMs = session.lastUpdatedMs,
        )
    }
}
