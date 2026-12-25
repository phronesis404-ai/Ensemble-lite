/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.el

import app.ensemble.el.ElBpmInfo
import app.ensemble.el.ElBpmSource
import app.ensemble.el.ElCandidateSource
import app.ensemble.el.ElSonicProfile
import app.ensemble.el.ElTasteProfile
import app.ensemble.el.ElTrack
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.youradio.EnsembleProviderAdapter
import com.music.spotui.youradio.RadioCandidate
import com.music.spotui.zeek.ZeekTempo
import kotlinx.coroutines.CancellationException

/**
 * Adapts C⁰'s existing music sources and metadata into EL's own candidate model.
 *
 * It reuses the provider data layer (library, catalogue, related artists, genre lookups and
 * cached tempo/features) but none of C⁰'s recommendation logic (YouRadio scoring, Zeek
 * sequencing, AutoMix planning). EL scores every candidate itself inside the `:el` module.
 */
object ElCandidates {
    private val SPOTIFY_ID = Regex("[A-Za-z0-9]{22}")

    fun isSpotifyId(id: String): Boolean = SPOTIFY_ID.matches(id)

    /** Builds a candidate pool for EL from existing sources, bounded and fault tolerant. */
    suspend fun load(seedId: String, profile: ElTasteProfile): List<ElTrack> {
        val provider = EnsembleProviderAdapter()
        val byId = LinkedHashMap<String, RadioCandidate>()

        suspend fun grab(block: suspend () -> List<RadioCandidate>) {
            try {
                block().forEach { c ->
                    if (c.trackId.isNotBlank() && c.playable) byId.putIfAbsent(c.trackId, c)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // One unavailable source must not break EL; the rest of the pool still works.
            }
        }

        grab { provider.likedTracks(limit = 50) }
        grab { provider.topTracks(limit = 30) }

        val likedSeeds = profile.likedTrackIds.toList().takeLast(3).filter(::isSpotifyId)
        val seedList = (listOf(seedId).filter(::isSpotifyId) + likedSeeds).distinct().take(3)
        seedList.forEach { seed ->
            grab { provider.trackRadio(seed) }
        }

        val topArtists = try {
            provider.topArtistIds(limit = 8)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            emptyList()
        }
        topArtists.take(3).forEach { artistId ->
            grab { provider.artistTopTracks(artistId) }
            grab {
                provider.relatedArtistIds(artistId).filterNot { it in topArtists }.take(2)
                    .flatMap { related -> provider.artistTopTracks(related).take(4) }
            }
        }

        val topGenres = profile.genreAffinity.entries
            .filter { it.value > 0.05f }
            .sortedByDescending { it.value }
            .map { it.key }
            .take(2)
        topGenres.forEach { genre ->
            grab { provider.genreSearchTracks(genre, limit = 10) }
        }

        val artistIds = byId.values.flatMap { it.artistIds }.distinct().take(50)
        val genreMap = if (artistIds.isEmpty()) emptyMap() else try {
            provider.artistGenres(artistIds)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            emptyMap()
        }

        return byId.values.map { candidate ->
            val genres = candidate.genres.ifEmpty {
                candidate.artistIds.flatMap { genreMap[it].orEmpty() }.toSet()
            }
            radioToElTrack(candidate, genres, profile)
        }
    }

    fun radioToElTrack(c: RadioCandidate, genres: Set<String>, profile: ElTasteProfile): ElTrack {
        val plays = maxOf(profile.playCounts[c.trackId] ?: 0, 0)
        val sonic = sonicFor(
            trackId = c.trackId,
            title = c.title,
            artist = c.artist,
            genres = genres,
            providerEnergy = c.providerEnergy,
        )
        return ElTrack(
            id = c.trackId,
            title = c.title,
            artist = c.artist,
            artistIds = c.artistIds.map { it.substringAfterLast(':') }.filter(String::isNotBlank),
            album = c.album,
            coverUrl = c.coverUri,
            durationMs = c.durationMs.toLong(),
            sonic = sonic,
            source = when (c.source.name) {
                "LIKED_LIBRARY", "RECENTLY_ENJOYED" -> ElCandidateSource.PREVIOUSLY_DISCOVERED
                "PROVIDER_RADIO", "RELATED_TRACK" -> ElCandidateSource.CATALOG
                else -> ElCandidateSource.CATALOG
            },
            playable = c.playable,
            isFavourite = c.trackId in profile.favouriteTrackIds,
            known = plays > 0 || c.trackId in profile.trackAffinity,
            playCount = plays,
            isPreviouslyDiscovered = c.trackId in profile.playCounts || c.trackId in profile.trackAffinity,
        )
    }

    /** Maps a C⁰ [SongsModel] (current track or manual queue entry) to an EL track. */
    fun toElTrack(song: SongsModel, profile: ElTasteProfile, source: ElCandidateSource = ElCandidateSource.LOCAL_LIBRARY): ElTrack {
        val id = song.spotifyTrackId.ifBlank { song.id.toString() }
        val genres = emptySet<String>() // track-level genres arrive with provider candidates; current track stays neutral
        val sonic = sonicFor(id, song.title, song.singer, genres, providerEnergy = null, cachedGenresFromProfile = profile, genreMap = null)
        val plays = profile.playCounts[id] ?: 0
        return ElTrack(
            id = id,
            title = song.title,
            artist = song.singer,
            artistIds = song.artistIds.map { it.substringAfterLast(':') }.filter(String::isNotBlank),
            album = song.album,
            coverUrl = song.coverUri,
            durationMs = song.durationMs.toLong(),
            sonic = sonic,
            source = source,
            playable = song.playable,
            isFavourite = id in profile.favouriteTrackIds,
            known = plays > 0 || id in profile.trackAffinity,
            playCount = plays,
            isPreviouslyDiscovered = id in profile.playCounts,
            isLocal = song.url.startsWith("local:") || song.spotifyTrackId.isBlank(),
            playbackUrl = song.url,
            songsRowId = song.id,
        )
    }

    private fun sonicFor(
        trackId: String,
        title: String,
        artist: String,
        genres: Set<String>,
        providerEnergy: Double?,
        cachedGenresFromProfile: ElTasteProfile? = null,
        genreMap: Map<String, Set<String>>? = null,
    ): ElSonicProfile {
        val features = if (isSpotifyId(trackId)) runCatching { ZeekTempo.cachedFeatures(trackId) }.getOrNull() else null
        val tempo = if (isSpotifyId(trackId) && features?.bpm == null) {
            runCatching { ZeekTempo.cachedTempo(trackId, title, artist) }.getOrNull()
        } else null
        val bpm = features?.bpm ?: tempo?.bpm
        val bpmInfo = if (bpm != null && bpm > 0.0) {
            ElBpmInfo(bpm = bpm.toFloat(), confidence = 0.8f, source = ElBpmSource.PROVIDER_METADATA)
        } else {
            ElBpmInfo()
        }
        val energy = (features?.energy ?: providerEnergy)?.toFloat()?.coerceIn(0f, 1f)
        val mood = buildMap {
            features?.valence?.let { put("valence", it.toFloat().coerceIn(0f, 1f)) }
            features?.acousticness?.let { put("acousticness", it.toFloat().coerceIn(0f, 1f)) }
        }
        val vocal = buildMap {
            features?.instrumentalness?.let {
                val inst = it.toFloat().coerceIn(0f, 1f)
                put("instrumental", inst)
                put("vocal", 1f - inst)
            }
            features?.speechiness?.let { put("spoken", it.toFloat().coerceIn(0f, 1f)) }
        }
        val rhythm = buildMap {
            features?.danceability?.let { put("danceability", it.toFloat().coerceIn(0f, 1f)) }
        }
        val production = buildMap {
            features?.acousticness?.let {
                val a = it.toFloat().coerceIn(0f, 1f)
                put("acoustic", a)
                put("electronic", 1f - a)
            }
            features?.loudness?.let { put("loudness", ((it + 60.0) / 60.0).coerceIn(0.0, 1.0).toFloat()) }
        }
        val allGenres = if (genres.isNotEmpty()) genres else emptySet()
        return ElSonicProfile(
            bpm = bpmInfo,
            camelot = camelotFromKey(features?.key),
            energy = energy,
            mood = mood,
            genre = allGenres.associateWith { 1f },
            instrumentation = emptySet(),
            vocal = vocal,
            rhythm = rhythm,
            production = production,
        )
    }

    /** Converts C⁰'s TrackAnalysis key (0..11 major, 12..23 minor, C = 0) to Camelot notation. */
    fun camelotFromKey(key: Int?): String? {
        if (key == null || key !in 0..23) return null
        val major = intArrayOf(8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1)
        val minor = intArrayOf(5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10)
        val pitch = key % 12
        return if (key < 12) "${major[pitch]}B" else "${minor[pitch]}A"
    }
}
