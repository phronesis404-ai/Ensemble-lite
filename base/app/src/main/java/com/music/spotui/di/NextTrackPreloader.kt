/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import app.myspoti.extensions.AudioStream
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.PlaybackService
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalLibraryBridge
import com.music.spotui.data.local.LocalMatchMethod
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.DashLive
import com.music.spotui.data.offline.ExtStreamCache
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.StreamHead
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/** Timing and resource-budget policy for intelligent upcoming-track preloading (pure JVM). */
internal object PreloadPolicy {
    /** Begin resolving & buffering the next track when <= 60 s remain on the current track. */
    const val TRIGGER_REMAINING_MS = 60_000L

    /** Important preparation checkpoint: verify buffer / retry a transient miss once. */
    const val CHECKPOINT_REMAINING_MS = 30_000L

    /** Short settle delay so rapid skipping on tracks <= 60 s never spams providers. */
    const val SHORT_TRACK_DEBOUNCE_MS = 1_500L

    /** Upper bound between remaining-time checks while outside the preload window. */
    const val POLL_MAX_MS = 15_000L
    const val POLL_MIN_MS = 1_000L

    /** Grace window given to a higher-priority streaming provider when a lower one already answered. */
    const val PRELOAD_SOURCE_GRACE_MS = 3_500L

    /** Bounded fast ISRC lookup timeout for preloading (never blocks current playback). */
    const val ISRC_LOOKUP_TIMEOUT_MS = 2_500L

    /** Maximum age of an in-memory `StreamHead` prefix buffer read ahead. */
    const val HEAD_KEEP_MS = 10 * 60_000L

    /**
     * Returns whether preparation should start right now based on playback position and duration.
     * Tracks whose duration is unknown or <= 60 s prepare immediately (subject to [SHORT_TRACK_DEBOUNCE_MS]
     * managed by the engine).
     */
    fun shouldPrepare(positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0L) return true
        val remaining = (durationMs - positionMs).coerceAtLeast(0L)
        return remaining <= TRIGGER_REMAINING_MS
    }

    /** Returns true once playback reaches the 30-second remaining checkpoint. */
    fun atCheckpoint(positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0L) return false
        val remaining = (durationMs - positionMs).coerceAtLeast(0L)
        return remaining <= CHECKPOINT_REMAINING_MS
    }

    /**
     * Computes when the monitor should next wake up (null = sleep until next play/seek/queue event).
     * Minimizes wakeups on battery when far from the 60-second window and stops completely while paused.
     */
    fun nextPollDelayMs(
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        prepared: Boolean,
        canRetryAtCheckpoint: Boolean,
    ): Long? {
        if (!isPlaying) return null
        if (durationMs <= 0L) return if (prepared) null else POLL_MAX_MS
        val remaining = (durationMs - positionMs).coerceAtLeast(0L)
        return when {
            remaining > TRIGGER_REMAINING_MS ->
                (remaining - TRIGGER_REMAINING_MS).coerceIn(POLL_MIN_MS, POLL_MAX_MS)
            !prepared ->
                if (remaining > CHECKPOINT_REMAINING_MS) {
                    (remaining - CHECKPOINT_REMAINING_MS).coerceIn(POLL_MIN_MS, POLL_MAX_MS)
                } else {
                    null
                }
            canRetryAtCheckpoint && remaining > CHECKPOINT_REMAINING_MS ->
                (remaining - CHECKPOINT_REMAINING_MS).coerceIn(POLL_MIN_MS, POLL_MAX_MS)
            else -> null
        }
    }

    /** Progressive cache cap matching device RAM and network conditions. */
    fun bufferBudgetBytes(metered: Boolean, lowRam: Boolean): Long =
        if (metered || lowRam) ExtStreamCache.PRELOAD_CONSTRAINED_BYTES
        else ExtStreamCache.PRELOAD_WIFI_BYTES
}

/** Immutable snapshot of the next queued track to preload. */
internal data class PreloadTarget(
    val key: String,
    val spotifyTrackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val coverUri: String,
    val queueIndex: Int = -1,
    val expectedMediaId: String = "",
    val rawUri: String = "",
    val isLocalDeviceFile: Boolean = false,
    val isDownloaded: Boolean = false,
    val isRadio: Boolean = false,
    val isEpisode: Boolean = false,
    val source: SongsModel? = null,
) {
    fun toSongModel(): SongsModel = source ?: SongsModel(
        id = spotifyTrackId.hashCode(),
        title = title,
        album = album,
        singer = artist,
        coverUri = coverUri,
        url = if (spotifyTrackId.isNotBlank()) "spotify:track:$spotifyTrackId" else rawUri,
        spotifyTrackId = spotifyTrackId,
        durationMs = durationMs.toInt(),
    )
}

/** Resolved playback source for an upcoming track. */
internal sealed interface PreparedSource {
    val targetKey: String
    val trackId: String

    data class LocalFile(
        override val targetKey: String,
        override val trackId: String,
        val track: LocalTrack?,
        val uri: String,
        val method: LocalMatchMethod,
        val score: Int,
    ) : PreparedSource

    data class Downloaded(
        override val targetKey: String,
        override val trackId: String,
    ) : PreparedSource

    data class ExtensionStream(
        override val targetKey: String,
        override val trackId: String,
        val providerId: String?,
        val bufferedBytes: Long,
        val isDash: Boolean,
        val stream: AudioStream? = null,
    ) : PreparedSource

    data class SpotifyFallback(
        override val targetKey: String,
        override val trackId: String,
        val reason: String,
    ) : PreparedSource

    data class Failed(
        override val targetKey: String,
        override val trackId: String,
        val reason: String,
        val transient: Boolean,
    ) : PreparedSource
}

/** Result of checking the Local Library for an upcoming track. */
internal data class LocalPreloadHit(
    val track: LocalTrack?,
    val uri: String,
    val method: LocalMatchMethod,
    val score: Int,
)

/** Result of warming a bounded progressive buffer for an internet stream. */
internal data class WarmResult(
    val bufferedBytes: Long,
    val isDash: Boolean,
)

/**
 * Pure-JVM asynchronous preloading state machine with strict stale-result protection,
 * Local Library priority, internet fallback, 60 s trigger / 30 s checkpoint, and cancellation.
 */
internal class PreloadEngine(
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val lookupIsrc: suspend (PreloadTarget) -> String? = { null },
    private val matchLocal: (PreloadTarget, String?) -> LocalPreloadHit? = { _, _ -> null },
    private val resolveExtension: suspend (PreloadTarget, String?, Long) -> AudioStream? = { _, _, _ -> null },
    private val warmBuffer: suspend (PreloadTarget, AudioStream, Long, () -> Boolean) -> WarmResult = { _, _, _, _ -> WarmResult(0L, false) },
    private val applyLocalUpgrade: (PreloadTarget, LocalPreloadHit) -> Unit = { _, _ -> },
    private val isOnline: () -> Boolean = { true },
    private val isDataSaver: () -> Boolean = { false },
    private val isMetered: () -> Boolean = { false },
    private val isLowRam: () -> Boolean = { false },
    private val hasExtensions: () -> Boolean = { false },
    private val canUseSpotifyFallback: () -> Boolean = { true },
    private val debounceShortTracksMs: Long = PreloadPolicy.SHORT_TRACK_DEBOUNCE_MS,
    private val onEvent: (String) -> Unit = {},
) {
    private val generation = AtomicLong(0L)
    private val lock = Any()

    @Volatile private var currentTargetKey: String? = null
    @Volatile private var prepared: PreparedSource? = null
    @Volatile private var activeJob: Job? = null
    @Volatile private var activeJobKey: String? = null
    @Volatile private var checkpointRetriedKey: String? = null
    @Volatile private var failedSourceKeys = HashSet<String>()
    @Volatile private var currentTrackStartedAtMs: Long = 0L
    @Volatile private var lastCurrentTrackKey: String? = null

    fun currentPrepared(): PreparedSource? = prepared

    fun currentGeneration(): Long = generation.get()

    /**
     * Evaluates playback state and schedules/cancels upcoming-track preloading.
     * Returns the recommended delay (ms) until the next monitor check, or null when idle/paused.
     */
    fun update(
        isPlaying: Boolean,
        currentTrackKey: String?,
        positionMs: Long,
        durationMs: Long,
        next: PreloadTarget?,
    ): Long? {
        if (currentTrackKey != lastCurrentTrackKey) {
            lastCurrentTrackKey = currentTrackKey
            currentTrackStartedAtMs = clock()
        }
        // Pause: stop polling wakeups, keep any already-prepared result for the same next track.
        if (!isPlaying) {
            if (next?.key != currentTargetKey) {
                cancelAndClearLocked(next?.key)
            }
            return null
        }

        // No eligible upcoming track (end of queue, repeat-one, radio, episode).
        if (next == null || next.isRadio || next.isEpisode) {
            cancelAndClearLocked(null)
            return null
        }

        // Upcoming track changed (skip, manual select, reorder, remove, DJ regeneration):
        // cancel obsolete work immediately and bump generation so stale results cannot land.
        synchronized(lock) {
            if (next.key != currentTargetKey) {
                activeJob?.cancel()
                activeJob = null
                activeJobKey = null
                generation.incrementAndGet()
                currentTargetKey = next.key
                prepared = null
                checkpointRetriedKey = null
                failedSourceKeys.clear()
                onEvent("target changed -> ${next.title} (${next.key})")
            }
        }

        val ready = prepared?.takeIf { it.targetKey == next.key }
        val atCheckpoint = PreloadPolicy.atCheckpoint(positionMs, durationMs)
        val shouldStart = PreloadPolicy.shouldPrepare(positionMs, durationMs)
        val needsRetry = ready != null && atCheckpoint && checkpointRetriedKey != next.key && (
            (ready is PreparedSource.Failed && ready.transient) ||
                (ready is PreparedSource.ExtensionStream && ready.bufferedBytes == 0L && isOnline() && !isDataSaver() && !isMetered())
            )

        if (!shouldStart) {
            return PreloadPolicy.nextPollDelayMs(
                isPlaying = true,
                positionMs = positionMs,
                durationMs = durationMs,
                prepared = ready != null,
                canRetryAtCheckpoint = false,
            )
        }

        if (needsRetry) {
            val isBufferOnly = ready is PreparedSource.ExtensionStream && ready.stream != null
            synchronized(lock) { checkpointRetriedKey = next.key }
            onEvent("30s checkpoint retry for ${next.title} (${if (isBufferOnly) "buffer" else "resolve"})")
            if (isBufferOnly) {
                val stream = (ready as PreparedSource.ExtensionStream).stream!!
                launchWarmOnly(next, stream)
            } else {
                launchPrepare(next, settleMs = 0L)
            }
            return null
        }

        if (ready == null) {
            val jobRunning = synchronized(lock) { activeJob?.isActive == true && activeJobKey == next.key }
            if (!jobRunning) {
                // On short tracks (duration <= 60s), wait briefly so fast consecutive skips don't spam providers.
                val elapsedSinceStart = (clock() - currentTrackStartedAtMs).coerceAtLeast(0L)
                val shortTrack = durationMs in 1..PreloadPolicy.TRIGGER_REMAINING_MS
                val settle = if (shortTrack && elapsedSinceStart < debounceShortTracksMs) {
                    debounceShortTracksMs - elapsedSinceStart
                } else {
                    0L
                }
                launchPrepare(next, settleMs = settle)
            }
        }

        val canRetry = ready != null && (
            (ready is PreparedSource.Failed && ready.transient) ||
                (ready is PreparedSource.ExtensionStream && ready.bufferedBytes == 0L)
            ) && checkpointRetriedKey != next.key
        return PreloadPolicy.nextPollDelayMs(
            isPlaying = true,
            positionMs = positionMs,
            durationMs = durationMs,
            prepared = ready != null,
            canRetryAtCheckpoint = canRetry,
        )
    }

    /** Called when a previously prepared source fails or vanishes before/during handoff. */
    fun markSourceUnavailable(targetKey: String, reason: String, next: PreloadTarget?, isPlaying: Boolean, positionMs: Long, durationMs: Long) {
        synchronized(lock) {
            failedSourceKeys.add(targetKey)
            if (currentTargetKey == targetKey) {
                activeJob?.cancel()
                activeJob = null
                activeJobKey = null
                generation.incrementAndGet()
                prepared = null
                onEvent("source unavailable for $targetKey: $reason")
            }
        }
        if (next != null && next.key == targetKey && isPlaying && PreloadPolicy.shouldPrepare(positionMs, durationMs)) {
            launchPrepare(next, settleMs = 0L, skipLocalMatch = true)
        }
    }

    /** Returns and consumes a ready [PreparedSource.LocalFile] matching [trackId] (for instant transition handoff). */
    fun consumePreparedLocal(trackId: String): PreparedSource.LocalFile? {
        if (trackId.isBlank()) return null
        synchronized(lock) {
            val hit = prepared as? PreparedSource.LocalFile ?: return null
            if (hit.trackId != trackId) return null
            prepared = null
            return hit
        }
    }

    /** Returns a ready prepared source for [trackId] without removing it. */
    fun peekForTrack(trackId: String): PreparedSource? {
        if (trackId.isBlank()) return null
        return prepared?.takeIf { it.trackId == trackId }
    }

    /** Cancels all pending background work and clears stale prepared state. */
    fun reset() {
        cancelAndClearLocked(null)
        lastCurrentTrackKey = null
    }

    private fun cancelAndClearLocked(nextKey: String?) {
        synchronized(lock) {
            if (activeJob != null || prepared != null || currentTargetKey != nextKey) {
                activeJob?.cancel()
                activeJob = null
                activeJobKey = null
                generation.incrementAndGet()
                currentTargetKey = nextKey
                prepared = null
                checkpointRetriedKey = null
                failedSourceKeys.clear()
            }
        }
    }

    private fun isCurrent(gen: Long, key: String): Boolean =
        generation.get() == gen && currentTargetKey == key

    private fun launchPrepare(next: PreloadTarget, settleMs: Long, skipLocalMatch: Boolean = false) {
        val gen: Long
        val job = synchronized(lock) {
            activeJob?.cancel()
            gen = generation.incrementAndGet()
            currentTargetKey = next.key
            activeJobKey = next.key
            scope.launch {
                runPrepare(gen, next, settleMs, skipLocalMatch)
            }.also { activeJob = it }
        }
        job.invokeOnCompletion {
            synchronized(lock) {
                if (activeJob === job) {
                    activeJob = null
                    activeJobKey = null
                }
            }
        }
    }

    private fun launchWarmOnly(next: PreloadTarget, stream: AudioStream) {
        val gen: Long
        val job = synchronized(lock) {
            activeJob?.cancel()
            gen = generation.incrementAndGet()
            activeJobKey = next.key
            scope.launch {
                if (!isCurrent(gen, next.key)) return@launch
                val budget = PreloadPolicy.bufferBudgetBytes(isMetered(), isLowRam())
                val warm = try {
                    warmBuffer(next, stream, budget) { isCurrent(gen, next.key) }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    WarmResult(0L, stream.manifest != null)
                }
                if (!isCurrent(gen, next.key)) return@launch
                prepared = PreparedSource.ExtensionStream(
                    targetKey = next.key,
                    trackId = next.spotifyTrackId,
                    providerId = stream.providerId,
                    bufferedBytes = warm.bufferedBytes,
                    isDash = warm.isDash,
                    stream = stream,
                )
                onEvent("checkpoint buffered ${next.title}: ${warm.bufferedBytes} B")
            }.also { activeJob = it }
        }
        job.invokeOnCompletion {
            synchronized(lock) {
                if (activeJob === job) {
                    activeJob = null
                    activeJobKey = null
                }
            }
        }
    }

    private suspend fun runPrepare(gen: Long, next: PreloadTarget, settleMs: Long, skipLocalMatch: Boolean) {
        try {
            if (settleMs > 0L) delay(settleMs)
            if (!isCurrent(gen, next.key)) return

            // Already a local device file — nothing to look up or buffer into RAM/cache.
            if (next.isLocalDeviceFile && !skipLocalMatch) {
                prepared = PreparedSource.LocalFile(
                    targetKey = next.key,
                    trackId = next.spotifyTrackId,
                    track = null,
                    uri = next.rawUri,
                    method = LocalMatchMethod.METADATA,
                    score = 100,
                )
                onEvent("ready (already local): ${next.title}")
                return
            }

            // Already downloaded — plays straight from disk without network access.
            if (next.isDownloaded) {
                prepared = PreparedSource.Downloaded(next.key, next.spotifyTrackId)
                onEvent("ready (downloaded): ${next.title}")
                return
            }

            val online = isOnline()
            val saver = isDataSaver()

            // Step 1: Lookup ISRC (cache-first, bounded) for exact recording verification.
            val isrc = if (!skipLocalMatch || (online && !saver && hasExtensions())) {
                try {
                    lookupIsrc(next)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                }
            } else null
            if (!isCurrent(gen, next.key)) return

            // Step 2: Local Library First — always prefer a verified local file over internet sources.
            if (!skipLocalMatch && next.key !in failedSourceKeys) {
                val localHit = try {
                    matchLocal(next, isrc)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                }
                if (!isCurrent(gen, next.key)) return
                if (localHit != null) {
                    applyLocalUpgrade(next, localHit)
                    if (!isCurrent(gen, next.key)) return
                    prepared = PreparedSource.LocalFile(
                        targetKey = next.key,
                        trackId = next.spotifyTrackId,
                        track = localHit.track,
                        uri = localHit.uri,
                        method = localHit.method,
                        score = localHit.score,
                    )
                    onEvent("ready (local/${localHit.method.name} score=${localHit.score}): ${next.title}")
                    return
                }
            }

            // Step 3: Internet Source Fallback (Obsidian / Extensions with grace failover).
            if (!online) {
                prepared = PreparedSource.Failed(next.key, next.spotifyTrackId, "offline", transient = true)
                onEvent("failed (offline, no local match): ${next.title}")
                return
            }
            if (saver) {
                prepared = PreparedSource.Failed(next.key, next.spotifyTrackId, "data saver", transient = false)
                onEvent("skipped internet (data saver): ${next.title}")
                return
            }

            if (hasExtensions()) {
                val stream = try {
                    resolveExtension(next, isrc, PreloadPolicy.PRELOAD_SOURCE_GRACE_MS)
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    onEvent("extension resolve error for ${next.title}: ${t.javaClass.simpleName}")
                    null
                }
                if (!isCurrent(gen, next.key)) return
                if (stream != null) {
                    val budget = PreloadPolicy.bufferBudgetBytes(isMetered(), isLowRam())
                    val warm = try {
                        warmBuffer(next, stream, budget) { isCurrent(gen, next.key) }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        WarmResult(0L, stream.manifest != null)
                    }
                    if (!isCurrent(gen, next.key)) return
                    prepared = PreparedSource.ExtensionStream(
                        targetKey = next.key,
                        trackId = next.spotifyTrackId,
                        providerId = stream.providerId,
                        bufferedBytes = warm.bufferedBytes,
                        isDash = warm.isDash,
                        stream = stream,
                    )
                    onEvent("ready (ext=${stream.providerId ?: "?"} ${if (warm.isDash) "DASH" else "URL"} buf=${warm.bufferedBytes}B): ${next.title}")
                    return
                }
            }

            // Step 4: Fall back to Spotify (or report unavailable if no Spotify account player).
            if (canUseSpotifyFallback()) {
                prepared = PreparedSource.SpotifyFallback(next.key, next.spotifyTrackId, "no local/extension match")
                onEvent("fallback ready (Spotify): ${next.title}")
            } else {
                prepared = PreparedSource.Failed(next.key, next.spotifyTrackId, "no source available", transient = true)
                onEvent("failed (no source): ${next.title}")
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            if (isCurrent(gen, next.key)) {
                prepared = PreparedSource.Failed(next.key, next.spotifyTrackId, t.message ?: t.javaClass.simpleName, transient = true)
                onEvent("failed (${t.javaClass.simpleName}): ${next.title}")
            }
        }
    }
}

/**
 * Ensemble's singleton preloading & handoff coordinator wired to [LocalPlayer], [SongPlayer],
 * [MixedPlaylistQueue], [LocalLibraryBridge], [ExtensionAudio], and [ExtStreamCache].
 */
object NextTrackPreloader {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var lowRamCached: Boolean? = null

    private fun isLowRamDevice(): Boolean =
        lowRamCached ?: runCatching {
            val am = Graph.app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.isLowRamDevice == true
        }.getOrDefault(false).also { lowRamCached = it }

    private val engine = PreloadEngine(
        scope = scope,
        lookupIsrc = { target ->
            if (target.spotifyTrackId.isBlank()) null
            else Extensions.cachedIsrc(target.spotifyTrackId)
                ?: if (OfflineStore.isOnline(Graph.app) && !DataSaver.active) {
                    Extensions.lookupIsrc(target.spotifyTrackId, PreloadPolicy.ISRC_LOOKUP_TIMEOUT_MS)
                } else null
        },
        matchLocal = { target, isrc ->
            if (!LocalLibraryBridge.matchEnabled || target.spotifyTrackId.isBlank() && target.title.isBlank()) null
            else {
                val song = target.toSongModel()
                val ctx = runCatching { Graph.app }.getOrNull() ?: return@PreloadEngine null
                val offline = !OfflineStore.isOnline(ctx)
                val saver = DataSaver.active
                if (!LocalLibraryBridge.shouldPlayLocal(ctx, song, offline = offline, dataSaver = saver, isrc = isrc)) {
                    null
                } else {
                    val hit = LocalLibraryBridge.localMatch(song, isrc = isrc) ?: return@PreloadEngine null
                    val merged = LocalLibraryBridge.toPlaybackLocalTrack(song, hit.track)
                    LocalPreloadHit(merged, merged.uri.toString(), hit.method, hit.score)
                }
            }
        },
        resolveExtension = { target, isrc, graceMs ->
            PlaybackService.noteNetworkLoad()
            val song = target.toSongModel()
            if (target.rawUri.startsWith("${ExtensionAudio.SCHEME}:")) {
                ExtensionAudio.resolveAsync(Uri.parse(target.rawUri), ahead = true, graceMs = graceMs)
            } else {
                ExtensionAudio.resolveSongAhead(song, isrc = isrc, graceMs = graceMs)
            }
        },
        warmBuffer = { target, stream, budgetBytes, keepGoing ->
            if (!keepGoing()) WarmResult(0L, stream.manifest != null)
            else if (stream.manifest != null) {
                val live = DashLive.open(stream.manifest!!, stream.headers, OfflineDownloader.DownloadUa)
                if (!DataSaver.metered && keepGoing()) {
                    live.warm()
                }
                WarmResult(if (!DataSaver.metered) 1L else 0L, isDash = true)
            } else {
                var buffered = 0L
                val key = target.spotifyTrackId.ifBlank { Uri.parse(target.rawUri).lastPathSegment.orEmpty() }
                if (!DataSaver.metered && keepGoing() && key.isNotBlank()) {
                    val headBytes = runCatching {
                        StreamHead.fetch(
                            key = key,
                            url = stream.url,
                            headers = stream.headers,
                            until = System.currentTimeMillis() + stream.keepMs(PreloadPolicy.HEAD_KEEP_MS),
                            active = keepGoing,
                        )
                    }.getOrDefault(0L)
                    if (headBytes > 0L) {
                        buffered = headBytes
                    }
                }
                if (!DataSaver.metered && !DataSaver.active && keepGoing() && target.rawUri.startsWith("${ExtensionAudio.SCHEME}:")) {
                    val cached = runCatching {
                        ExtStreamCache.cacheAhead(Graph.app, Uri.parse(target.rawUri), maxBytes = budgetBytes, keepGoing = keepGoing)
                    }.getOrDefault(0L)
                    if (cached > buffered) buffered = cached
                }
                WarmResult(buffered, isDash = false)
            }
        },
        applyLocalUpgrade = { target, hit ->
            val track = hit.track ?: return@PreloadEngine
            if (target.queueIndex >= 0 && target.rawUri.startsWith("${ExtensionAudio.SCHEME}:")) {
                handler.post {
                    LocalPlayer.upgradeNextToLocal(target.queueIndex, target.expectedMediaId, track)
                }
            }
        },
        isOnline = { OfflineStore.isOnline(Graph.app) },
        isDataSaver = { DataSaver.active },
        isMetered = { DataSaver.metered },
        isLowRam = { isLowRamDevice() },
        hasExtensions = { Extensions.hasAudioSource() },
        canUseSpotifyFallback = { SongPlayer.accountPlays },
        onEvent = { msg -> AppLog.d("preload: $msg") },
    )

    private var scheduledTick: Runnable? = null

    private fun schedulePoll(delayMs: Long?, run: () -> Unit) {
        scheduledTick?.let(handler::removeCallbacks)
        scheduledTick = null
        if (delayMs == null) return
        val task = Runnable {
            scheduledTick = null
            run()
        }
        scheduledTick = task
        handler.postDelayed(task, delayMs.coerceAtLeast(PreloadPolicy.POLL_MIN_MS))
    }

    /** Called by [LocalPlayer] whenever state, position, seek, transition, queue, or repeat changes. */
    fun onLocalPlayerState(p: ExoPlayer, tracks: List<LocalTrack>, repeatsCurrent: Boolean) {
        if (!LocalPlayer.active.value) {
            reset()
            return
        }
        val cur = tracks.getOrNull(p.currentMediaItemIndex)
        val isPlaying = p.isPlaying
        val pos = p.currentPosition.coerceAtLeast(0L)
        val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: cur?.durationMs ?: 0L
        val next = when {
            repeatsCurrent -> null
            MixedPlaylistQueue.active -> MixedPlaylistQueue.peekNext()?.let(::songTarget)
            else -> {
                val idx = p.nextMediaItemIndex
                if (idx == C.INDEX_UNSET || idx !in tracks.indices) null
                else {
                    val t = tracks[idx]
                    val mediaId = runCatching { p.getMediaItemAt(idx).mediaId }.getOrDefault(t.id.toString())
                    localTarget(t, idx, mediaId)
                }
            }
        }
        val curKey = cur?.let { "local:${it.id}:${it.uri}" }
        val delayMs = engine.update(isPlaying, curKey, pos, dur, next)
        schedulePoll(delayMs) {
            LocalPlayer.checkPreload()
        }
    }

    /** Called by [SongPlayer] when playing through Spotify Web Player (or when queue changes). */
    fun onSpotifyState(
        isPlaying: Boolean,
        currentTrackId: String,
        positionMs: Long,
        durationMs: Long,
        nextSong: SongsModel?,
        remoteDevice: Boolean,
    ) {
        if (LocalPlayer.active.value || remoteDevice) {
            return
        }
        val effectiveNext = if (MixedPlaylistQueue.active) MixedPlaylistQueue.peekNext() else nextSong
        val next = effectiveNext?.takeIf {
            !it.isEpisode && !it.isChapter && (it.spotifyTrackId.isNotBlank() || it.url.isNotBlank())
        }?.let(::songTarget)
        val delayMs = engine.update(
            isPlaying = isPlaying,
            currentTrackKey = currentTrackId.takeIf { it.isNotBlank() }?.let { "spotify:$it" },
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            next = next,
        )
        schedulePoll(delayMs) {
            SongPlayer.checkPreload()
        }
    }

    /** Called when an extension/local file disappears or fails before playback starts. */
    fun onLocalSourceFailed(targetTrack: LocalTrack, index: Int, mediaId: String, reason: String) {
        val key = targetKeyFor(targetTrack)
        engine.markSourceUnavailable(
            targetKey = key,
            reason = reason,
            next = localTarget(targetTrack, index, mediaId),
            isPlaying = LocalPlayer.isPlaying(),
            positionMs = LocalPlayer.position(),
            durationMs = LocalPlayer.duration(),
        )
    }

    /** Returns & consumes a pre-verified Local Library match for instant transition handoff. */
    fun consumePreparedLocal(trackId: String): LocalTrack? =
        engine.consumePreparedLocal(trackId)?.track

    /** Returns true if preloading already determined [trackId] has no local/extension match and should go straight to Spotify. */
    fun isPreparedSpotifyFallback(trackId: String): Boolean =
        engine.peekForTrack(trackId) is PreparedSource.SpotifyFallback

    /** Cancels pending preloads and clears stale state (stop, logout, cast takeover). */
    fun reset() {
        scheduledTick?.let(handler::removeCallbacks)
        scheduledTick = null
        engine.reset()
    }

    private fun targetKeyFor(t: LocalTrack): String {
        val sid = LocalPlayer.spotifyIdOf(t)
        return when {
            OfflineStore.byLocalId(t.id) != null -> "dl:$sid"
            t.uri.scheme == ExtensionAudio.SCHEME -> "ext:${t.uri.lastPathSegment.orEmpty()}"
            else -> "local:${t.id}:${t.uri}"
        }
    }

    private fun localTarget(t: LocalTrack, index: Int, mediaId: String): PreloadTarget {
        val sid = LocalPlayer.spotifyIdOf(t)
        val isDownloaded = OfflineStore.byLocalId(t.id) != null
        val isExt = t.uri.scheme == ExtensionAudio.SCHEME
        val isDevice = !isDownloaded && !isExt && !t.isRadio
        val song = if (isExt && sid.isNotBlank()) {
            SongsModel(
                id = sid.hashCode(),
                title = t.title,
                album = t.album,
                singer = t.artist,
                coverUri = t.artUri.toString(),
                url = "spotify:track:$sid",
                spotifyTrackId = sid,
                durationMs = t.durationMs.toInt(),
            )
        } else null
        return PreloadTarget(
            key = targetKeyFor(t),
            spotifyTrackId = sid,
            title = t.title,
            artist = t.artist,
            album = t.album,
            durationMs = t.durationMs,
            coverUri = t.artUri.toString(),
            queueIndex = index,
            expectedMediaId = mediaId,
            rawUri = t.uri.toString(),
            isLocalDeviceFile = isDevice,
            isDownloaded = isDownloaded,
            isRadio = t.isRadio,
            isEpisode = t.speech,
            source = song,
        )
    }

    private fun songTarget(s: SongsModel): PreloadTarget {
        val sid = s.spotifyTrackId
        val isDevice = s.url.startsWith(com.music.spotui.data.local.LocalFileMatch.DEVICE_PREFIX)
        val isDl = sid.isNotBlank() && OfflineStore.isDownloaded(sid)
        val extUri = if (!isDevice && !isDl && sid.isNotBlank() && Extensions.hasAudioSource()) {
            ExtensionAudio.uri(s).toString()
        } else ""
        return PreloadTarget(
            key = when {
                isDevice -> "local:${s.url}"
                isDl -> "dl:$sid"
                sid.isNotBlank() -> "ext:$sid"
                else -> "song:${s.url}"
            },
            spotifyTrackId = sid,
            title = s.title,
            artist = s.singer,
            album = s.album,
            durationMs = s.durationMs.toLong(),
            coverUri = s.coverUri,
            rawUri = extUri.ifBlank { s.url },
            isLocalDeviceFile = isDevice,
            isDownloaded = isDl,
            isEpisode = s.isEpisode || s.isChapter,
            source = s,
        )
    }
}
