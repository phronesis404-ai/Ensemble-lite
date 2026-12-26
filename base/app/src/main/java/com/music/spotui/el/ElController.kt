/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.el

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.snapshotFlow
import app.ensemble.el.ElDiscoveryKind
import app.ensemble.el.ElFeedbackEvent
import app.ensemble.el.ElFeedbackKind
import app.ensemble.el.ElQueueEntry
import app.ensemble.el.ElQueueSource
import app.ensemble.el.ElSessionOrchestrator
import app.ensemble.el.ElTrack
import app.ensemble.el.ElTrackRole
import app.ensemble.el.ElVoiceSettings
import app.ensemble.zeekvoice.ZeekSpeechController
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.youradio.YouRadioController
import com.music.spotui.zeek.ZeekSetStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * App-lifetime EL controller. It is the only bridge between EL's isolated `:el` module and C⁰.
 *
 * Responsibilities: load/save EL state, gather candidates from existing C⁰ sources, pass them to
 * [ElSessionOrchestrator], apply the committed EL queue to C⁰'s shared player (ahead of manual
 * entries while EL is active), observe playback and feed listening behaviour back to EL.
 *
 * It does not use YouRadio's scoring or Zeek's sequencing; it only stops those DJ modes when EL
 * starts, because they share the same player and must not collide.
 */
object ElController {
    data class UiQueueItem(
        val id: String,
        val title: String,
        val artist: String,
        val coverUrl: String,
        val bpm: Int?,
        val source: ElQueueSource,
        val role: ElTrackRole?,
        val reason: String,
    )

    data class UiState(
        val active: Boolean = false,
        val discoveryLevel: Int = 50,
        val voiceEnabled: Boolean = true,
        val voiceVolume: Float = 0.85f,
        val nowPlayingId: String = "",
        val nowPlayingTitle: String = "",
        val nowPlayingArtist: String = "",
        val nowPlayingCover: String = "",
        val currentBpm: Int? = null,
        val currentReason: String = "",
        val direction: String = "",
        val tempoRange: String = "",
        val anchorInTracks: Int = 6,
        val liked: Boolean = false,
        val queue: List<UiQueueItem> = emptyList(),
        val commentary: String? = null,
        val loading: Boolean = false,
        val error: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val persistLock = Any()
    private val orchestrator = ElSessionOrchestrator()

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    @Volatile private var initialized = false
    @Volatile private var appContext: Context? = null
    @Volatile private var store: ElStore? = null
    @Volatile private var watcherStarted = false
    @Volatile private var replenishJob: Job? = null
    @Volatile private var lastSeenTrackId = ""
    @Volatile private var lastTrackStartedAtMs = 0L
    @Volatile private var lastDurationMs = 0L
    @Volatile private var lastFromEl = false
    @Volatile private var currentTrack: ElTrack? = null
    @Volatile private var currentEntry: ElQueueEntry? = null
    @Volatile private var lastPlaybackTrack: ElTrack? = null
    @Volatile private var lastPlaybackDiscoveryKind: ElDiscoveryKind? = null
    @Volatile private var commentaryLine: String? = null
    private val currentElIds = LinkedHashSet<String>()

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        appContext = app
        val s = ElStore(app)
        store = s
        s.load()?.let(orchestrator::restore)
        if (orchestrator.tasteProfile.playCounts.isEmpty()) seedFromListenHistory()
        initialized = true
        publish()
        startWatcher(app)
    }

    /** Starts an EL session. Stops other DJ modes because they share the same player. */
    fun startDj(context: Context) {
        init(context)
        val app = context.applicationContext
        runCatching { YouRadioController.stopRadio() }
        runCatching {
            ZeekSetStore.init(app)
            if (ZeekSetStore.active.value) ZeekSetStore.setActive(false)
        }
        val currentSong = readCurrentSong()
        val track = currentSong?.let { ElCandidates.toElTrack(it, orchestrator.tasteProfile) }
        val now = System.currentTimeMillis()
        val freshSession = orchestrator.sessionProfile.tracksPlayed == 0 && orchestrator.queue.current == null
        orchestrator.activate(track, now, newSession = freshSession)
        if (track != null) {
            lastSeenTrackId = track.id
            lastTrackStartedAtMs = now
            lastDurationMs = track.durationMs
            lastPlaybackTrack = track
            currentTrack = track
            val entry = orchestrator.onTrackStarted(track, now)
            currentEntry = entry
            lastFromEl = entry?.source == ElQueueSource.EL
            lastPlaybackDiscoveryKind = entry?.discoveryKind
        }
        runCatching {
            if (track != null && !SongPlayer.isPlaying()) SongPlayer.play(by = "el start")
        }
        persist()
        publish()
        scope.launch { replenishAsync(app, currentTrack) }
    }

    /** Stops EL. Playback is not interrupted; manual entries stay in the queue. */
    fun stopDj() {
        if (!initialized) return
        orchestrator.deactivate()
        val currentId = orchestrator.queue.current?.id.orEmpty().ifBlank { currentTrack?.id.orEmpty() }
        val toRemove = currentElIds.filter { it != currentId }
        currentElIds.clear()
        currentEntry = null
        commentaryLine = null
        runCatching { ZeekSpeechController.peek()?.stop() }
        persist()
        publish()
        scope.launch {
            toRemove.forEach { runCatching { SongPlayer.removeTrackFromQueue(it) } }
            publish()
        }
    }

    fun toggleDj(context: Context) {
        init(context)
        if (orchestrator.active) stopDj() else startDj(context)
    }

    fun setDiscoveryLevel(level: Int) {
        if (!initialized) return
        val changed = orchestrator.setDiscoveryLevel(level.coerceIn(0, 100))
        if (!changed) return
        persist()
        publish()
        val app = appContext ?: return
        if (orchestrator.active) {
            scope.launch { replenishAsync(app, currentTrack) }
        }
    }

    fun setVoiceEnabled(enabled: Boolean) {
        if (!initialized) return
        orchestrator.setVoiceSettings(orchestrator.voiceSettings.copy(enabled = enabled))
        if (!enabled) runCatching { ZeekSpeechController.peek()?.stop() }
        persist()
        publish()
    }

    fun setVoiceVolume(volume: Float) {
        if (!initialized) return
        val clamped = volume.coerceIn(0f, 1f)
        orchestrator.setVoiceSettings(ElVoiceSettings(enabled = orchestrator.voiceSettings.enabled, volume = clamped))
        runCatching { ZeekSpeechController.peek()?.setOutputVolume(clamped) }
        persist()
        publish()
    }

    fun likeCurrent(context: Context) {
        init(context)
        val track = currentTrack ?: return
        submitFeedback(track, ElFeedbackKind.LIKE, context)
    }

    fun dislikeCurrent(context: Context) {
        init(context)
        val track = currentTrack ?: return
        submitFeedback(track, ElFeedbackKind.DISLIKE, context)
    }

    private fun submitFeedback(track: ElTrack, kind: ElFeedbackKind, context: Context) {
        val now = System.currentTimeMillis()
        val event = ElFeedbackEvent(
            trackId = track.id,
            kind = kind,
            track = track,
            durationMs = track.durationMs,
            discoveryKind = currentEntry?.discoveryKind,
            timestampMs = now,
        )
        orchestrator.submitFeedback(event, now)
        if (kind == ElFeedbackKind.DISLIKE) {
            runCatching { SongPlayer.removeTrackFromQueue(track.id) }
        }
        persist()
        publish()
        if (orchestrator.active) scope.launch { replenishAsync(context.applicationContext, currentTrack) }
    }

    /** Saves the current EL queue (current + upcoming) as a playlist via C⁰'s existing sync. */
    fun saveQueueAsPlaylist(context: Context) {
        init(context)
        val ids = orchestrator.orderedTracks().mapNotNull { t -> t.id.takeIf(ElCandidates::isSpotifyId) }.distinct()
        if (ids.isEmpty()) {
            Toast.makeText(context.applicationContext, "Nothing to save yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val date = SimpleDateFormat("MMM d", Locale.getDefault()).format(Date())
        SpotifySync.createPlaylistWithTracks(context.applicationContext, "EL · $date", ids) { ok ->
            Toast.makeText(
                context.applicationContext,
                if (ok) "Saved EL set (${ids.size} tracks)" else "Could not save the EL set",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun startWatcher(context: Context) {
        if (watcherStarted) return
        watcherStarted = true
        scope.launch {
            combine(
                snapshotFlow { SongPlayer.engineQueue.value to LocalPlayer.active.value },
                _state.map { it.active }.distinctUntilChanged(),
            ) { (queue, localActive), active -> Triple(queue, active, localActive) }
                .collect { (queue, active, localActive) ->
                    if (!active) {
                        lastSeenTrackId = ""
                        return@collect
                    }
                    val local = if (localActive) withContext(Dispatchers.Main) { LocalPlayer.current() } else null
                    if (local?.isRadio == true) return@collect
                    val song = queue.current ?: return@collect
                    val rawId = song.spotifyTrackId.ifBlank { song.id.toString() }
                    if (rawId.isBlank() || rawId == lastSeenTrackId) return@collect
                    val now = System.currentTimeMillis()
                    val profile = orchestrator.tasteProfile
                    val track = ElCandidates.toElTrack(song, profile)

                    // Close out the previous track's listening event (completion vs contextual skip).
                    val previous = lastPlaybackTrack
                    if (lastTrackStartedAtMs > 0L && previous != null) {
                        val elapsed = (now - lastTrackStartedAtMs).coerceAtLeast(0L)
                        val dur = lastDurationMs.takeIf { it > 0L } ?: previous.durationMs
                        val played = if (dur > 0L) elapsed.coerceAtMost(dur) else elapsed
                        val skipped = dur > 0L && played < (dur * 0.85f).toLong()
                        orchestrator.onPlaybackEnded(
                            trackId = previous.id,
                            track = previous,
                            playedMs = played,
                            durationMs = dur,
                            skipped = skipped,
                            fromEl = lastFromEl,
                            nowMs = now,
                            discoveryKind = lastPlaybackDiscoveryKind,
                        )
                    }

                    lastSeenTrackId = rawId
                    lastTrackStartedAtMs = now
                    lastDurationMs = track.durationMs
                    lastPlaybackTrack = track
                    lastPlaybackDiscoveryKind = null
                    currentTrack = track
                    val entry = orchestrator.onTrackStarted(track, now)
                    currentEntry = entry
                    lastFromEl = entry?.source == ElQueueSource.EL
                    lastPlaybackDiscoveryKind = entry?.discoveryKind
                    persist()
                    publish()
                    replenishAsync(context, track)
                }
        }
    }

    private suspend fun replenishAsync(context: Context, current: ElTrack?) {
        if (!orchestrator.active || current == null) return
        replenishJob?.cancel()
        replenishJob = scope.launch {
            publish(loading = true, error = null)
            try {
                val profile = orchestrator.tasteProfile
                val pool = ElCandidates.load(current.id, profile)
                if (!orchestrator.active) {
                    publish(loading = false)
                    return@launch
                }
                val now = System.currentTimeMillis()
                // Learn the manual queue from the shared player so EL never duplicates it and
                // never removes it. EL-injected IDs are filtered out.
                val playerSongs = withContext(Dispatchers.Main) {
                    val q = SongPlayer.engineQueue.value
                    (q.queued + q.nextUp).map { it.song }
                }
                val currentId = current.id
                val manualTracks = playerSongs
                    .filter { song ->
                        val id = song.spotifyTrackId.ifBlank { song.id.toString() }
                        id != currentId && id !in currentElIds && currentElIds.none { it == song.spotifyTrackId }
                    }
                    .distinctBy { it.spotifyTrackId.ifBlank { it.id.toString() } }
                    .map { ElCandidates.toElTrack(it, profile) }
                orchestrator.setManualQueue(manualTracks, now)

                val result = orchestrator.replenish(pool, current, now)
                if (result.added.isNotEmpty() || result.reassessed) {
                    applyElQueue(context)
                }
                val firstAdded = result.added.firstOrNull()
                val prompt = orchestrator.maybeCommentary(
                    role = firstAdded?.role ?: currentEntry?.role,
                    discoveryKind = firstAdded?.discoveryKind ?: currentEntry?.discoveryKind,
                    nowMs = now,
                )
                if (prompt != null) {
                    commentaryLine = prompt.line
                    speakCommentary(prompt.line)
                }
                persist()
                publish(loading = false, error = result.skippedReason?.takeIf { result.added.isEmpty() && result.reassessed })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                publish(loading = false, error = t.message?.take(140) ?: "EL could not refresh the queue")
            }
        }
    }

    /**
     * Re-applies EL's upcoming block to C⁰'s player ahead of manual entries. Only EL-injected
     * IDs are removed and re-inserted; manual entries are never removed or reordered.
     */
    private suspend fun applyElQueue(context: Context) {
        val elEntries = orchestrator.queue.elUpcoming
        val newIds = elEntries.map { it.track.id }
        val currentId = orchestrator.queue.current?.id.orEmpty()
        val removeIds = (currentElIds + newIds).filter { it.isNotBlank() && it != currentId }.distinct()
        withContext(Dispatchers.Main) {
            removeIds.forEach { runCatching { SongPlayer.removeTrackFromQueue(it) } }
            if (removeIds.isNotEmpty()) delay(180)
            if (!orchestrator.active) return@withContext
            val songs = elEntries.map { it.track.toSongsModel() }
            if (songs.isNotEmpty()) {
                // next = true places the EL block directly after the current track, ahead of
                // every manually queued track, in the planned order. Manual entries stay in place.
                SongPlayer.queueSongs(songs, next = true, replaceExisting = false) {}
            }
        }
        currentElIds.clear()
        currentElIds += newIds
    }

    /** Speaks an EL commentary line through zeek-voice at EL's own voice volume. */
    private fun speakCommentary(line: String) {
        val context = appContext ?: return
        val settings = orchestrator.voiceSettings
        if (!settings.enabled || settings.volume <= 0f || line.isBlank()) return
        runCatching {
            ZeekSpeechController.get(context) { gain -> SongPlayer.setVoiceDuckGain(gain) }
                .speakLine(line, volumeOverride = settings.volume)
        }
    }

    private fun readCurrentSong(): SongsModel? = SongPlayer.engineQueue.value.current

    private fun seedFromListenHistory() {
        val history = runCatching { ListenHistory.all().takeLast(200) }.getOrNull() ?: return
        for (listen in history) {
            val id = listen.key.removePrefix("spotify:track:").substringBefore('|')
            if (!ElCandidates.isSpotifyId(id)) continue
            val stub = ElTrack(id = id, known = true, playable = true)
            orchestrator.submitFeedback(
                ElFeedbackEvent(
                    trackId = id,
                    kind = ElFeedbackKind.COMPLETE,
                    track = stub,
                    timestampMs = listen.atMs,
                ),
                listen.atMs,
            )
        }
    }

    private fun persist() {
        val s = store ?: return
        val snapshot = orchestrator.snapshot()
        scope.launch {
            synchronized(persistLock) { runCatching { s.save(snapshot) } }
        }
    }

    private fun publish(loading: Boolean = _state.value.loading, error: String? = _state.value.error) {
        val current = orchestrator.queue.current ?: currentTrack
        val profile = orchestrator.tasteProfile
        val upcoming: List<ElQueueEntry> = orchestrator.upcoming()
        val uiQueue = upcoming.map { entry ->
            UiQueueItem(
                id = entry.track.id,
                title = entry.track.title,
                artist = entry.track.artist,
                coverUrl = entry.track.coverUrl,
                bpm = entry.track.sonic.bpm.bpm?.roundToInt(),
                source = entry.source,
                role = entry.role,
                reason = entry.reason,
            )
        }
        val direction = orchestrator.sessionProfile.directionGenres.entries
            .filter { it.value > 0.02f }
            .sortedByDescending { it.value }
            .take(2)
            .joinToString(" · ") { it.key.replaceFirstChar { c -> c.uppercase() } }
        val bpms = buildList {
            current?.sonic?.bpm?.bpm?.roundToInt()?.let { add(it) }
            upcoming.forEach { entry -> entry.track.sonic.bpm.bpm?.roundToInt()?.let { add(it) } }
        }
        val tempoRange = if (bpms.isEmpty()) "" else "${bpms.min()}–${bpms.max()} BPM"
        _state.value = UiState(
            active = orchestrator.active,
            discoveryLevel = orchestrator.discoveryLevel,
            voiceEnabled = orchestrator.voiceSettings.enabled,
            voiceVolume = orchestrator.voiceSettings.volume,
            nowPlayingId = current?.id.orEmpty(),
            nowPlayingTitle = current?.title.orEmpty(),
            nowPlayingArtist = current?.artist.orEmpty(),
            nowPlayingCover = current?.coverUrl.orEmpty(),
            currentBpm = current?.sonic?.bpm?.bpm?.roundToInt(),
            currentReason = currentEntry?.reason.orEmpty(),
            direction = direction,
            tempoRange = tempoRange,
            anchorInTracks = orchestrator.nextFavouriteAnchorIn(),
            liked = current != null && current.id in profile.likedTrackIds,
            queue = uiQueue,
            commentary = commentaryLine,
            loading = loading,
            error = error,
        )
    }

    private fun ElTrack.toSongsModel(): SongsModel = SongsModel(
        id = songsRowId.takeIf { it != 0 } ?: (id.hashCode() and 0x7fffffff),
        title = title,
        album = album,
        singer = artist,
        coverUri = coverUrl,
        url = playbackUrl.ifBlank { if (isLocal) "local:$id" else "spotify:track:$id" },
        spotifyTrackId = if (isLocal) "" else id,
        durationMs = durationMs.toInt(),
        playable = true,
        artistIds = artistIds,
    )
}
