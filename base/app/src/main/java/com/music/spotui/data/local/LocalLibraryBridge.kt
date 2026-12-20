/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.local

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getStreamingQuality
import com.music.spotui.di.Graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Per-track playback preference when both a local file and streaming version exist. */
enum class LocalSourceChoice {
    AUTO,
    LOCAL,
    STREAMING,
}

/**
 * Coordinates Local Library indexing, read-only codec/sample-rate/bit-depth probing,
 * quality-aware playback selection, and duplicate-download prevention across Ensemble.
 * Never copies, moves, encrypts, or modifies user files.
 */
object LocalLibraryBridge {
    private const val PREF = "local_library_bridge"
    private const val KEY_MATCH_ENABLED = "match_enabled"
    private const val KEY_PREFER_LOCAL_BETTER = "prefer_local_better"
    private const val KEY_PREFER_LOCAL_ALWAYS = "prefer_local_always"
    private const val KEY_CHOICE_PREFIX = "source_choice_"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val probingUris = ConcurrentHashMap.newKeySet<String>()
    private val uriToSpotifyId = ConcurrentHashMap<String, String>()
    private val bumpScheduled = AtomicBoolean(false)

    @Volatile private var initialized = false
    @Volatile private var index: LocalLibraryIndex = LocalLibraryIndex.build(emptyList())

    /** Compose-observable flags & version bumped whenever the index, choices, or metadata cache change. */
    var matchEnabled by mutableStateOf(true)
        private set
    var preferLocalWhenBetter by mutableStateOf(true)
        private set
    var preferLocalAlways by mutableStateOf(true)
        private set
    var indexedCount by mutableIntStateOf(0)
        private set
    var losslessCount by mutableIntStateOf(0)
        private set
    var version by mutableIntStateOf(0)
        private set

    private fun bumpVersionDebounced() {
        if (!bumpScheduled.compareAndSet(false, true)) return
        scope.launch {
            delay(250L)
            bumpScheduled.set(false)
            withContext(Dispatchers.Main) { version++ }
        }
    }

    private fun isCellular(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun init(context: Context) {
        val app = context.applicationContext
        if (!initialized) {
            initialized = true
            val p = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            matchEnabled = p.getBoolean(KEY_MATCH_ENABLED, true)
            preferLocalWhenBetter = p.getBoolean(KEY_PREFER_LOCAL_BETTER, true)
            preferLocalAlways = p.getBoolean(KEY_PREFER_LOCAL_ALWAYS, true)
            LocalAudioProbe.loadCache(app)
        }
        refreshAsync(app, force = false)
    }

    fun setMatchEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        matchEnabled = enabled
        app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_MATCH_ENABLED, enabled).apply()
        if (!enabled) uriToSpotifyId.clear()
        com.music.spotui.di.NextTrackPreloader.reset()
        version++
        if (enabled) refreshAsync(app, force = true)
    }

    fun setPreferLocalWhenBetter(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        preferLocalWhenBetter = enabled
        app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PREFER_LOCAL_BETTER, enabled).apply()
        com.music.spotui.di.NextTrackPreloader.reset()
        version++
    }

    fun setPreferLocalAlways(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        preferLocalAlways = enabled
        app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PREFER_LOCAL_ALWAYS, enabled).apply()
        com.music.spotui.di.NextTrackPreloader.reset()
        version++
    }

    /** Triggers a fresh MediaStore scan off the main thread. */
    fun rescanNow(context: Context) {
        refreshAsync(context.applicationContext, force = true)
    }

    fun trackChoice(context: Context, spotifyTrackId: String): LocalSourceChoice {
        if (spotifyTrackId.isBlank()) return LocalSourceChoice.AUTO
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_CHOICE_PREFIX + spotifyTrackId, null)
        return raw?.let { runCatching { LocalSourceChoice.valueOf(it) }.getOrNull() } ?: LocalSourceChoice.AUTO
    }

    fun setTrackChoice(context: Context, spotifyTrackId: String, choice: LocalSourceChoice) {
        if (spotifyTrackId.isBlank()) return
        val editor = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
        if (choice == LocalSourceChoice.AUTO) editor.remove(KEY_CHOICE_PREFIX + spotifyTrackId)
        else editor.putString(KEY_CHOICE_PREFIX + spotifyTrackId, choice.name)
        editor.apply()
        com.music.spotui.di.NextTrackPreloader.reset()
        version++
    }

    /** Refreshes the in-memory title-bucketed index from MediaStore off the main thread. */
    fun refreshAsync(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        scope.launch {
            if (!LocalMusic.hasPermission(app)) {
                index = LocalLibraryIndex.build(emptyList())
                withContext(Dispatchers.Main) {
                    indexedCount = 0
                    losslessCount = 0
                    version++
                }
                return@launch
            }
            val tracks = runCatching { LocalMusic.tracks(app, refresh = force) }.getOrDefault(emptyList())
            val rebuilt = LocalLibraryIndex.build(tracks) { t -> LocalAudioProbe.cached(t) }
            val lossless = rebuilt.allTracks.count { t ->
                val info = LocalAudioProbe.cached(t) ?: LocalAudioMetaParser.hintFromMediaStore(
                    t.mimeType, t.displayName, t.sizeBytes, t.durationMs, t.bitrateBps,
                )
                info?.isLossless == true
            }
            index = rebuilt
            withContext(Dispatchers.Main) {
                indexedCount = rebuilt.allTracks.size
                losslessCount = lossless
                version++
            }
            // Gently fill missing ISRC header tags off the main thread for tracks not yet scanned.
            probeMissingIsrcAsync(app, rebuilt.allTracks)
        }
    }

    private val isrcBackfillRunning = AtomicBoolean(false)
    private const val MAX_ISRC_PROBES_PER_REFRESH = 120

    /**
     * Incrementally extracts read-only header ISRC tags for local files not yet marked
     * `isrcChecked`, capped per refresh so battery and I/O stay minimal.
     */
    private fun probeMissingIsrcAsync(app: Context, tracks: List<LocalTrack>) {
        if (!matchEnabled || tracks.isEmpty()) return
        if (!isrcBackfillRunning.compareAndSet(false, true)) return
        scope.launch {
            try {
                val pending = tracks.asSequence()
                    .filter { !it.isRadio && !it.speech && LocalAudioProbe.cached(it)?.isrcChecked != true }
                    .take(MAX_ISRC_PROBES_PER_REFRESH)
                    .toList()
                if (pending.isEmpty()) return@launch
                var foundAny = false
                for (t in pending) {
                    if (!matchEnabled) break
                    val info = runCatching { LocalAudioProbe.probe(app, t) }.getOrNull()
                    if (info?.isrc != null) foundAny = true
                }
                if (foundAny) {
                    val rebuilt = LocalLibraryIndex.build(tracks) { t -> LocalAudioProbe.cached(t) }
                    index = rebuilt
                    bumpVersionDebounced()
                }
            } finally {
                isrcBackfillRunning.set(false)
            }
        }
    }

    /** Updates the index asynchronously from an already-loaded LocalMusic track list. */
    fun updateFromTracks(tracks: List<LocalTrack>) {
        val snapshot = tracks.toList()
        scope.launch(Dispatchers.Default) {
            val rebuilt = LocalLibraryIndex.build(snapshot) { t -> LocalAudioProbe.cached(t) }
            val lossless = rebuilt.allTracks.count { t ->
                val info = LocalAudioProbe.cached(t) ?: LocalAudioMetaParser.hintFromMediaStore(
                    t.mimeType, t.displayName, t.sizeBytes, t.durationMs, t.bitrateBps,
                )
                info?.isLossless == true
            }
            index = rebuilt
            withContext(Dispatchers.Main) {
                indexedCount = rebuilt.allTracks.size
                losslessCount = lossless
                version++
            }
        }
    }

    /** Finds a matching file in the user's Local Library for streaming track [song], prioritizing ISRC. */
    fun localMatch(song: SongsModel, isrc: String? = null): LocalLibraryMatch? {
        if (!matchEnabled) return null
        val resolvedIsrc = isrc ?: runCatching { com.music.spotui.extensions.Extensions.cachedIsrc(song.spotifyTrackId) }.getOrNull()
        val hit = LocalLibraryIndex.match(song, index, isrc = resolvedIsrc) ?: return null
        if (song.spotifyTrackId.isNotBlank()) {
            uriToSpotifyId[hit.track.uri.toString()] = song.spotifyTrackId
        }
        return hit
    }

    /** Records a verified canonical Spotify track ID resolved for an offline/device file URI. */
    fun registerResolvedTrackId(uri: String, spotifyTrackId: String) {
        if (uri.isNotBlank() && spotifyTrackId.isNotBlank()) {
            uriToSpotifyId[uri] = spotifyTrackId
        }
    }

    /** Removes a stale URI mapping (e.g. a local file deleted from disk before playback). */
    fun forgetUri(uri: String) {
        uriToSpotifyId.remove(uri)
    }

    /** Looks up a Spotify track id when a matched local file is currently playing. */
    fun spotifyTrackIdForUri(uri: String): String? =
        if (!matchEnabled) null else uriToSpotifyId[uri]

    /** Match check for downloader callers that only hold metadata fields. */
    fun localMatch(
        trackId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
    ): LocalLibraryMatch? {
        if (!matchEnabled) return null
        return localMatch(
            SongsModel(
                id = 0,
                title = title,
                album = album,
                singer = artist,
                coverUri = "",
                url = "spotify:track:$trackId",
                spotifyTrackId = trackId,
                durationMs = durationMs.toInt(),
            ),
        )
    }

    fun matchCollection(tracks: List<SongsModel>): CollectionLocalMatch {
        if (!matchEnabled) {
            val count = tracks.filter {
                it.spotifyTrackId.isNotBlank() &&
                    !it.url.startsWith("episode:") &&
                    !it.url.startsWith("chapter:")
            }.distinctBy { it.spotifyTrackId }.size
            return CollectionLocalMatch(emptyMap(), count)
        }
        val res = LocalLibraryIndex.matchCollection(tracks, index)
        res.matchesByTrackId.forEach { (id, match) -> uriToSpotifyId[match.track.uri.toString()] = id }
        return res
    }

    /**
     * Returns cached technical audio info immediately (or MediaStore hint) and triggers a
     * non-blocking read-only header/extractor probe so codec/sample-rate/bit-depth stay accurate.
     */
    fun audioInfo(context: Context, track: LocalTrack): LocalAudioInfo? {
        LocalAudioProbe.cached(track)?.let { return it }
        val key = track.uri.toString()
        if (probingUris.add(key)) {
            val app = context.applicationContext
            scope.launch {
                try {
                    val info = LocalAudioProbe.probe(app, track)
                    if (info != null) {
                        bumpVersionDebounced()
                    }
                } finally {
                    probingUris.remove(key)
                }
            }
        }
        return LocalAudioMetaParser.hintFromMediaStore(
            track.mimeType, track.displayName, track.sizeBytes, track.durationMs, track.bitrateBps,
        )
    }

    /** Returns a compact badge summary for [song] (e.g. "FLAC · 24-bit · 96 kHz"), or null if unmatched. */
    fun badgeSummary(song: SongsModel): String? {
        if (!matchEnabled) return null
        val hit = localMatch(song) ?: return null
        val ctx = runCatching { Graph.app }.getOrNull()
        val info = ctx?.let { audioInfo(it, hit.track) } ?: hit.audioHint
        return info?.summaryLabel()?.ifBlank { "Offline" } ?: "Offline"
    }

    /**
     * Returns the user's untouched local file (with streaming metadata/art filling any missing
     * tags) whenever [song] should resolve to Local Files as an audio source.
     */
    fun playbackLocalTrack(song: SongsModel, isrc: String? = null): LocalTrack? {
        val ctx = runCatching { Graph.app }.getOrNull() ?: return null
        if (!matchEnabled || song.title.isBlank()) return null
        val offline = !com.music.spotui.data.offline.OfflineStore.isOnline(ctx)
        val dataSaver = com.music.spotui.data.DataSaver.active
        if (!shouldPlayLocal(ctx, song, offline = offline, dataSaver = dataSaver, isrc = isrc)) return null
        val hit = localMatch(song, isrc = isrc) ?: return null
        return toPlaybackLocalTrack(song, hit.track)
    }

    /** Merges catalog metadata/artwork onto a matched untouched local file without modifying the file. */
    fun toPlaybackLocalTrack(song: SongsModel, local: LocalTrack): LocalTrack =
        local.copy(
            title = local.title.ifBlank { song.title },
            artist = local.artist.ifBlank { song.singer },
            album = local.album.ifBlank { song.album },
            artUri = local.artUri.takeUnless { it == android.net.Uri.EMPTY }
                ?: song.coverUri.takeIf { it.isNotBlank() }?.let(android.net.Uri::parse)
                ?: local.artUri,
        )

    /**
     * Decides whether [song] should play from its matching local file instead of streaming.
     * Respects explicit per-track Local/Streaming choice, offline/data-saver mode,
     * [preferLocalAlways], and quality comparison.
     */
    fun shouldPlayLocal(
        context: Context,
        song: SongsModel,
        offline: Boolean,
        dataSaver: Boolean,
        isrc: String? = null,
    ): Boolean {
        val hit = localMatch(song, isrc = isrc) ?: return false
        val choice = trackChoice(context, song.spotifyTrackId)
        if (choice == LocalSourceChoice.LOCAL) return true
        if (choice == LocalSourceChoice.STREAMING && !offline && !dataSaver) return false
        if (offline || dataSaver) return true
        if (preferLocalAlways) return true
        if (!preferLocalWhenBetter) return false
        val info = LocalAudioProbe.cached(hit.track)
            ?: hit.audioHint
            ?: LocalAudioMetaParser.hintFromMediaStore(
                hit.track.mimeType, hit.track.displayName, hit.track.sizeBytes, hit.track.durationMs, hit.track.bitrateBps,
            )
        val streamingQuality = getStreamingQuality(context, cellular = isCellular(context))
        return info?.beatsStreaming(streamingQuality) ?: false
    }
}
