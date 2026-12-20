/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

import app.myspoti.api.TimeRange
import app.myspoti.api.Track
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.TopStats
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.ConcurrentHashMap

/**
 * Reuses Ensemble's existing Spotify/library integrations without duplicating playback or API clients.
 * Caches genre metadata and provider lists briefly so continuous queue refills stay gentle on quota.
 */
class EnsembleProviderAdapter : YouRadioProvider {
    private val artistTopCache = ConcurrentHashMap<String, Pair<Long, List<RadioCandidate>>>()
    private val relatedCache = ConcurrentHashMap<String, Pair<Long, List<String>>>()
    private val radioCache = ConcurrentHashMap<String, Pair<Long, List<RadioCandidate>>>()
    private val genreCache = ConcurrentHashMap<String, Pair<Long, Set<String>>>()
    private var newReleaseCache: Pair<Long, List<RadioCandidate>>? = null

    private suspend fun isReady(): Boolean =
        withTimeoutOrNull(8_000L) { MyspotiRuntime.api.ready.first { it } } != null

    override suspend fun likedTracks(limit: Int): List<RadioCandidate> = withContext(Dispatchers.IO) {
        val list = Api.LikedCache.tracks
            ?: withTimeoutOrNull(8_000L) { Api.LikedCache.loadOnce().await() }.orEmpty()
        list.asSequence()
            .filter { it.playable && isSpotifyId(it.spotifyTrackId) }
            .take(limit)
            .map { it.toCandidate(CandidateSource.LIKED_LIBRARY) }
            .toList()
    }

    override suspend fun topTracks(limit: Int): List<RadioCandidate> = withContext(Dispatchers.IO) {
        if (!isReady()) return@withContext emptyList()
        val seen = LinkedHashMap<String, RadioCandidate>()
        for (range in listOf(TimeRange.SHORT_TERM, TimeRange.MEDIUM_TERM, TimeRange.LONG_TERM)) {
            val content = try {
                TopStats.get(range)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            } ?: continue
            for (track in content.tracks) {
                val c = track.toCandidate(CandidateSource.RECENTLY_ENJOYED) ?: continue
                seen.putIfAbsent(c.trackId, c)
                if (seen.size >= limit) return@withContext seen.values.toList()
            }
        }
        seen.values.toList()
    }

    override suspend fun topArtistIds(limit: Int): List<String> = withContext(Dispatchers.IO) {
        if (!isReady()) return@withContext emptyList()
        val ids = LinkedHashSet<String>()
        for (range in listOf(TimeRange.SHORT_TERM, TimeRange.MEDIUM_TERM)) {
            val content = try {
                TopStats.get(range)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            } ?: continue
            content.artists.forEach { artist ->
                val id = artist.uri.substringAfterLast(':')
                if (isSpotifyId(id)) ids.add(id)
                if (ids.size >= limit) return@withContext ids.toList()
            }
        }
        ids.toList()
    }

    override suspend fun artistTopTracks(artistId: String): List<RadioCandidate> = withContext(Dispatchers.IO) {
        if (!isSpotifyId(artistId) || !isReady()) return@withContext emptyList()
        val now = System.currentTimeMillis()
        artistTopCache[artistId]?.takeIf { now - it.first < LIST_TTL_MS }?.let { return@withContext it.second }
        val tracks = MyspotiRuntime.api.catalog.artistTopTracks("spotify:artist:$artistId")
            .mapNotNull { it.toCandidate(CandidateSource.FREQUENT_ARTIST) }
        artistTopCache[artistId] = now to tracks
        trimCache(artistTopCache, MAX_CACHE_ENTRIES)
        tracks
    }

    override suspend fun relatedArtistIds(artistId: String): List<String> = withContext(Dispatchers.IO) {
        if (!isSpotifyId(artistId) || !isReady()) return@withContext emptyList()
        val now = System.currentTimeMillis()
        relatedCache[artistId]?.takeIf { now - it.first < LIST_TTL_MS }?.let { return@withContext it.second }
        val ids = MyspotiRuntime.api.catalog.relatedArtists("spotify:artist:$artistId")
            .map { it.uri.substringAfterLast(':') }
            .filter(::isSpotifyId)
        relatedCache[artistId] = now to ids
        trimCache(relatedCache, MAX_CACHE_ENTRIES)
        ids
    }

    override suspend fun trackRadio(seedTrackId: String): List<RadioCandidate> = withContext(Dispatchers.IO) {
        if (!isSpotifyId(seedTrackId) || !isReady()) return@withContext emptyList()
        val now = System.currentTimeMillis()
        radioCache[seedTrackId]?.takeIf { now - it.first < RADIO_TTL_MS }?.let { return@withContext it.second }
        val songs = Graph.api.getRecommendations(listOf(seedTrackId))
            .filter { it.playable && isSpotifyId(it.spotifyTrackId) }
            .map { it.toCandidate(CandidateSource.PROVIDER_RADIO) }
        radioCache[seedTrackId] = now to songs
        trimCache(radioCache, MAX_CACHE_ENTRIES)
        songs
    }

    override suspend fun newReleaseTracks(limit: Int): List<RadioCandidate> = withContext(Dispatchers.IO) {
        if (!isReady()) return@withContext emptyList()
        val now = System.currentTimeMillis()
        newReleaseCache?.takeIf { now - it.first < NEW_RELEASE_TTL_MS }?.let { return@withContext it.second.take(limit) }
        val albums = MyspotiRuntime.api.home.whatsNew(offset = 0, limit = 10).items
        val out = mutableListOf<RadioCandidate>()
        for (album in albums.take(6)) {
            if (out.size >= limit) break
            val tracks = try {
                MyspotiRuntime.api.catalog.albumTracks(album.uri, offset = 0, limit = 4).items
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                emptyList()
            }
            tracks.mapNotNull { it.toCandidate(CandidateSource.NEW_RELEASE) }.forEach(out::add)
        }
        val deduped = out.distinctBy { it.trackId }
        newReleaseCache = now to deduped
        deduped.take(limit)
    }

    override suspend fun genreSearchTracks(genre: String, limit: Int): List<RadioCandidate> = withContext(Dispatchers.IO) {
        if (genre.isBlank() || !isReady()) return@withContext emptyList()
        val tagged = MyspotiRuntime.api.search.tracks("genre:\"$genre\"", offset = 0, limit = limit)
        val items = tagged.items.ifEmpty {
            MyspotiRuntime.api.search.tracks(genre, offset = 0, limit = limit).items
        }
        items.mapNotNull { it.toCandidate(CandidateSource.GENRE_EXPLORE, extraGenre = genre) }
    }

    override suspend fun artistGenres(artistIds: List<String>): Map<String, Set<String>> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val ids = artistIds.filter(::isSpotifyId).distinct()
        val missing = ids.filter { id -> genreCache[id]?.let { now - it.first < GENRE_TTL_MS } != true }
        if (missing.isNotEmpty() && isReady()) {
            val raw = try {
                MyspotiRuntime.spotify.raw.get("https://api.spotify.com/v1/artists?ids=${missing.take(50).joinToString(",")}")
                    as? JsonObject
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            }
            val artists = (raw?.get("artists") as? JsonArray).orEmpty()
            val found = artists.mapNotNull { entry ->
                val obj = entry as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val genres = (obj["genres"] as? JsonArray).orEmpty()
                    .mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.lowercase()?.takeIf(String::isNotBlank) }
                    .toSet()
                id to genres
            }.toMap()
            missing.take(50).forEach { id -> genreCache[id] = now to found[id].orEmpty() }
            trimCache(genreCache, MAX_GENRE_CACHE)
        }
        ids.mapNotNull { id -> genreCache[id]?.takeIf { now - it.first < GENRE_TTL_MS }?.let { id to it.second } }.toMap()
    }

    private fun SongsModel.toCandidate(source: CandidateSource): RadioCandidate = RadioCandidate(
        trackId = spotifyTrackId,
        title = title,
        artist = singer,
        album = album,
        albumId = albumId,
        coverUri = coverUri,
        durationMs = durationMs,
        artistIds = artistIds.map { it.substringAfterLast(':') }.filter(::isSpotifyId),
        providerEnergy = com.music.spotui.zeek.ZeekTempo.cachedFeatures(spotifyTrackId)?.energy,
        source = source,
        playable = playable,
    )

    private fun Track.toCandidate(source: CandidateSource, extraGenre: String? = null): RadioCandidate? {
        val song = Graph.api.songOf(this)
        if (!song.playable || !isSpotifyId(song.spotifyTrackId)) return null
        return song.toCandidate(source).let { base ->
            if (extraGenre.isNullOrBlank()) base else base.copy(genres = setOf(extraGenre.lowercase().trim()))
        }
    }

    private fun <V> trimCache(cache: ConcurrentHashMap<String, Pair<Long, V>>, max: Int) {
        if (cache.size <= max) return
        val keys = cache.entries.sortedBy { it.value.first }.take(cache.size - max).map { it.key }
        keys.forEach(cache::remove)
    }

    companion object {
        private val SPOTIFY_ID = Regex("[A-Za-z0-9]{22}")
        private const val RADIO_TTL_MS = 10 * 60_000L
        private const val LIST_TTL_MS = 20 * 60_000L
        private const val NEW_RELEASE_TTL_MS = 60 * 60_000L
        private const val GENRE_TTL_MS = 6 * 60 * 60_000L
        private const val MAX_CACHE_ENTRIES = 80
        private const val MAX_GENRE_CACHE = 400

        fun isSpotifyId(value: String): Boolean = SPOTIFY_ID.matches(value)
    }
}
