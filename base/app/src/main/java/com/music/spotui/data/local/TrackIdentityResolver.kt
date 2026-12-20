/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.local

import android.content.Context
import android.util.Log
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.Graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Verified canonical streaming catalog identity for an offline/device audio file. */
data class ResolvedTrackIdentity(
    val spotifyTrackId: String,
    val artistIds: List<String> = emptyList(),
    val albumId: String = "",
    val coverUri: String = "",
)

/**
 * Resolves raw device audio files (with no Spotify track ID yet) to their verified canonical
 * Spotify track ID, artist IDs, and album ID so Offline tracks behave identically to Spotify and
 * Obsidian streams in YouRadio, Zeek DJ, Lyrics, Likes, and infinite-queue autoplay.
 *
 * Strictly reuses [LocalLibraryIndex.match] so title-only false matches are never accepted.
 */
object TrackIdentityResolver {
    private const val TAG = "TrackIdentityResolver"
    private const val PREFS = "resolved_local_identities"
    private const val NOT_FOUND_TTL_MS = 24L * 60L * 60L * 1000L
    private const val LOOKUP_TIMEOUT_MS = 6_000L
    private val SPOTIFY_ID = Regex("[A-Za-z0-9]{22}")

    private data class CacheEntry(
        val identity: ResolvedTrackIdentity?,
        val atMs: Long,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val byUri = ConcurrentHashMap<String, CacheEntry>()
    private val inFlight = ConcurrentHashMap<String, Deferred<ResolvedTrackIdentity?>>()
    @Volatile private var loadedPrefs = false

    private fun hasUsableArtist(artist: String): Boolean {
        val trimmed = artist.trim()
        return trimmed.isNotEmpty() && !trimmed.equals("<unknown>", ignoreCase = true)
    }

    /** Pure-JVM strict matcher reusing [LocalLibraryIndex.match] (title+artist+edition+duration). */
    fun matchCandidate(local: LocalTrack, candidates: List<SongsModel>): ResolvedTrackIdentity? {
        if (local.isRadio || local.speech) return null
        if (local.title.isBlank() || !hasUsableArtist(local.artist)) return null
        val singleIndex = LocalLibraryIndex.build(listOf(local))
        if (singleIndex.isEmpty) return null

        var bestSong: SongsModel? = null
        var bestScore = -1
        var bestDurDelta = Long.MAX_VALUE
        for (cand in candidates) {
            val id = cand.spotifyTrackId
            if (!id.matches(SPOTIFY_ID)) continue
            val hit = LocalLibraryIndex.match(cand, singleIndex) ?: continue
            val better = hit.score > bestScore ||
                (hit.score == bestScore && hit.durationDeltaMs < bestDurDelta)
            if (better) {
                bestSong = cand
                bestScore = hit.score
                bestDurDelta = hit.durationDeltaMs
            }
        }
        val winner = bestSong ?: return null
        return ResolvedTrackIdentity(
            spotifyTrackId = winner.spotifyTrackId,
            artistIds = winner.artistIds.map { it.substringAfterLast(':') }.filter { it.matches(SPOTIFY_ID) },
            albumId = winner.albumId.substringAfterLast(':'),
            coverUri = winner.coverUri,
        )
    }

    /** Returns a stable cache key tied to the file's URI and current metadata. */
    private fun cacheKey(track: LocalTrack): String =
        "${track.uri}|${track.dateModifiedSec}|${track.durationMs}"

    private fun ensureLoaded(context: Context) {
        if (loadedPrefs) return
        synchronized(this) {
            if (loadedPrefs) return
            loadedPrefs = true
            runCatching {
                val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                for ((k, raw) in prefs.all) {
                    val text = raw as? String ?: continue
                    val obj = JSONObject(text)
                    val atMs = obj.optLong("at", 0L)
                    val id = obj.optString("id", "")
                    if (id.matches(SPOTIFY_ID)) {
                        val artists = ArrayList<String>()
                        val arr = obj.optJSONArray("artists")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val a = arr.optString(i)
                                if (a.isNotBlank()) artists.add(a)
                            }
                        }
                        val identity = ResolvedTrackIdentity(
                            spotifyTrackId = id,
                            artistIds = artists,
                            albumId = obj.optString("album", ""),
                            coverUri = obj.optString("cover", ""),
                        )
                        byUri[k] = CacheEntry(identity, atMs)
                        val uri = k.substringBefore('|')
                        LocalLibraryBridge.registerResolvedTrackId(uri, id)
                    } else if (now - atMs < NOT_FOUND_TTL_MS) {
                        byUri[k] = CacheEntry(null, atMs)
                    }
                }
            }.onFailure { Log.w(TAG, "cache load failed: ${it.message}") }
        }
    }

    private fun persist(context: Context, key: String, entry: CacheEntry) {
        runCatching {
            val obj = JSONObject().put("at", entry.atMs)
            entry.identity?.let { id ->
                obj.put("id", id.spotifyTrackId)
                obj.put("artists", JSONArray(id.artistIds))
                obj.put("album", id.albumId)
                obj.put("cover", id.coverUri)
            }
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(key, obj.toString())
                .apply()
        }
    }

    /** Non-blocking memory cache lookup by device file [uri] (prefers the newest entry). */
    fun cached(uri: String): ResolvedTrackIdentity? =
        byUri.entries
            .asSequence()
            .filter { it.key.substringBefore('|') == uri && it.value.identity != null }
            .maxByOrNull { it.value.atMs }
            ?.value?.identity

    /** Non-blocking memory cache lookup returning only the verified 22-char Spotify track ID. */
    fun cachedSpotifyId(uri: String): String? = cached(uri)?.spotifyTrackId

    /** Non-blocking fire-and-forget resolver invoking [onResolved] on Main when a verified hit arrives. */
    fun resolveAsync(context: Context, track: LocalTrack, onResolved: (ResolvedTrackIdentity?) -> Unit) {
        val app = context.applicationContext
        if (track.isRadio || track.speech || track.title.isBlank() || !hasUsableArtist(track.artist)) return
        val uri = track.uri.toString()
        val key = cacheKey(track)
        if (inFlight.containsKey(key)) return
        scope.launch {
            // Load cache off Main so cold starts never block UI, and still deliver cached hits to onResolved.
            ensureLoaded(app)
            val existing = byUri[key]
            if (existing != null && (existing.identity != null || System.currentTimeMillis() - existing.atMs < NOT_FOUND_TTL_MS)) {
                val hit = existing.identity
                if (hit != null) {
                    LocalLibraryBridge.registerResolvedTrackId(uri, hit.spotifyTrackId)
                    withContext(Dispatchers.Main) { onResolved(hit) }
                }
                return@launch
            }
            val found = resolve(app, track)
            if (found != null) {
                withContext(Dispatchers.Main) { onResolved(found) }
            }
        }
    }

    /** Single-flight suspending lookup; caches hits permanently and online misses for 24 h. */
    suspend fun resolve(context: Context, track: LocalTrack): ResolvedTrackIdentity? {
        val app = context.applicationContext
        if (track.isRadio || track.speech || track.title.isBlank() || !hasUsableArtist(track.artist)) return null
        ensureLoaded(app)
        val uri = track.uri.toString()
        val key = cacheKey(track)
        val now = System.currentTimeMillis()
        val cachedEntry = byUri[key]
        if (cachedEntry != null && (cachedEntry.identity != null || now - cachedEntry.atMs < NOT_FOUND_TTL_MS)) {
            cachedEntry.identity?.let { LocalLibraryBridge.registerResolvedTrackId(uri, it.spotifyTrackId) }
            return cachedEntry.identity
        }
        if (!OfflineStore.isOnline(app)) return null

        val deferred = inFlight.computeIfAbsent(key) {
            scope.async {
                try {
                    val primaryArtist = track.artist
                        .split(Regex("""(?i)\s*(?:,|&|;|/|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b)\s*"""))
                        .firstOrNull { it.isNotBlank() }
                        ?: track.artist
                    val query = "${track.title} $primaryArtist".trim()
                    val api = MyspotiRuntime.api
                    val candidates = withTimeoutOrNull(LOOKUP_TIMEOUT_MS) {
                        api.ready.first { it }
                        api.search.tracks(query, offset = 0, limit = 8).items.map(Graph.api::songOf)
                    } ?: return@async null

                    val matched = matchCandidate(track, candidates)
                    val entry = CacheEntry(matched, System.currentTimeMillis())
                    byUri[key] = entry
                    persist(app, key, entry)
                    if (matched != null) {
                        LocalLibraryBridge.registerResolvedTrackId(uri, matched.spotifyTrackId)
                    }
                    matched
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "identity lookup failed for ${track.title}: ${t.message}")
                    null
                } finally {
                    inFlight.remove(key)
                }
            }
        }
        return deferred.await()
    }
}
