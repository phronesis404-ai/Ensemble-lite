/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import app.myspoti.api.Artist
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Native discovery adapter: Spotify track radio plus top tracks from related artists. */
object ZeekDiscovery {
    data class Candidate(
        val song: SongsModel,
        val artistAffinity: Double,
        val genres: Set<String> = emptySet(),
        val seedGenres: Set<String> = emptySet(),
    )

    private data class SeedCache(
        val cachedAtMs: Long,
        val radio: List<SongsModel>,
        val relatedArtists: List<Artist>,
    )

    private val lock = Mutex()
    private val cache = LinkedHashMap<String, SeedCache>(8, 0.75f, true)
    private const val CACHE_TTL_MS = 5 * 60_000L
    private const val MAX_SEEDS = 8
    private const val ARTISTS_PER_MIX = 3

    /**
     * Builds a new candidate pool. Mix It Up rotates to another slice of related artists instead
     * of shuffling the same recommendation cards. Results and related-artist metadata are cached
     * for five minutes; network failures degrade to whatever track radio returned.
     */
    suspend fun discover(trackId: String, artistIds: List<String>, mixRound: Int): List<Candidate> {
        if (!trackId.matches(Regex("[A-Za-z0-9]{22}"))) return emptyList()
        val artistId = artistIds.firstOrNull { it.matches(Regex("[A-Za-z0-9]{22}")) }.orEmpty()
        val key = "$trackId|$artistId"
        val seed = lock.withLock {
            val now = System.currentTimeMillis()
            cache[key]?.takeIf { now - it.cachedAtMs < CACHE_TTL_MS } ?: loadSeed(trackId, artistId).also {
                cache[key] = it
                while (cache.size > MAX_SEEDS) cache.remove(cache.keys.first())
            }
        }
        val related = seed.relatedArtists
        val start = if (related.isEmpty()) 0 else Math.floorMod(mixRound.coerceAtLeast(0) * ARTISTS_PER_MIX, related.size)
        val selected = (0 until minOf(ARTISTS_PER_MIX, related.size)).map { related[(start + it) % related.size] }
        val byArtist = coroutineScope {
            selected.map { artist -> async {
                val tracks = try {
                    MyspotiRuntime.api.catalog.artistTopTracks(artist.uri)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    emptyList()
                }
                artist.uri.substringAfterLast(':') to tracks.map(Graph.api::songOf)
            } }.map { it.await() }
        }
        val relatedSongs = byArtist.flatMap { it.second }.distinctBy { it.spotifyTrackId }
        val combined = (relatedSongs.map { Candidate(it, 0.94) } + seed.radio.map { Candidate(it, 0.62) })
            .filter { it.song.spotifyTrackId.isNotBlank() }
            .distinctBy { it.song.spotifyTrackId }
        val allArtistGenres = loadGenres((artistIds + combined.flatMap { it.song.artistIds }).distinct().take(50))
        val seedGenres = artistIds.flatMap { allArtistGenres[it].orEmpty() }.toSet()
        return combined.map { candidate ->
            val genres = candidate.song.artistIds.flatMap { allArtistGenres[it].orEmpty() }.toSet()
            candidate.copy(genres = genres, seedGenres = seedGenres)
        }
    }

    /** Spotify artist genres are optional metadata; fetch in one bounded request and cache locally. */
    private val genreCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Set<String>>>()
    private const val GENRE_TTL_MS = 6 * 60 * 60_000L
    private const val MAX_GENRE_CACHE = 500
    private const val SPOTIFY_API = "https://api.spotify.com/v1"

    private suspend fun loadGenres(artistIds: List<String>): Map<String, Set<String>> {
        val now = System.currentTimeMillis()
        val ids = artistIds.filter { it.matches(Regex("[A-Za-z0-9]{22}")) }.distinct()
        val missing = ids.filter { id -> genreCache[id]?.let { now - it.first < GENRE_TTL_MS } != true }
        if (missing.isNotEmpty()) {
            try {
                val raw = MyspotiRuntime.spotify.raw.get("$SPOTIFY_API/artists?ids=${missing.take(50).joinToString(",")}")
                    as? kotlinx.serialization.json.JsonObject
                val artists = (raw?.get("artists") as? kotlinx.serialization.json.JsonArray).orEmpty()
                val found = artists.mapNotNull { value ->
                    val artist = value as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                    val id = artist["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val genres = (artist["genres"] as? kotlinx.serialization.json.JsonArray).orEmpty()
                        .mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.lowercase()?.takeIf(String::isNotBlank) }.toSet()
                    id to genres
                }.toMap()
                missing.take(50).forEach { id -> genreCache[id] = now to found[id].orEmpty() }
                if (genreCache.size > MAX_GENRE_CACHE) {
                    genreCache.keys.toList().forEach { id ->
                        if (genreCache[id]?.let { now - it.first >= GENRE_TTL_MS } == true) genreCache.remove(id)
                    }
                    while (genreCache.size > MAX_GENRE_CACHE) genreCache.keys.firstOrNull()?.let { genreCache.remove(it) } ?: break
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Missing genres are neutral; don't turn a soft metadata endpoint failure into a DJ failure.
            }
        }
        return ids.mapNotNull { id -> genreCache[id]?.takeIf { now - it.first < GENRE_TTL_MS }?.let { id to it.second } }.toMap()
    }

    private suspend fun loadSeed(trackId: String, artistId: String): SeedCache {
        val radio = try {
            Graph.api.getRecommendations(listOf(trackId))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            emptyList()
        }
        val related = if (artistId.isBlank()) emptyList() else try {
            MyspotiRuntime.api.catalog.relatedArtists("spotify:artist:$artistId")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            emptyList()
        }
        return SeedCache(System.currentTimeMillis(), radio.filter { it.playable && it.spotifyTrackId.isNotBlank() }, related)
    }
}
