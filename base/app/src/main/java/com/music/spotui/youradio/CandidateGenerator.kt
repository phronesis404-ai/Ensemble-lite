/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

import kotlinx.coroutines.CancellationException

/**
 * Abstraction over Ensemble's music sources so [CandidateGenerator] is fully unit-testable
 * and never assumes unrestricted provider access or audio-feature endpoints.
 */
interface YouRadioProvider {
    suspend fun likedTracks(limit: Int = 50): List<RadioCandidate>
    suspend fun topTracks(limit: Int = 30): List<RadioCandidate>
    suspend fun topArtistIds(limit: Int = 15): List<String>
    suspend fun artistTopTracks(artistId: String): List<RadioCandidate>
    suspend fun relatedArtistIds(artistId: String): List<String>
    suspend fun trackRadio(seedTrackId: String): List<RadioCandidate>
    suspend fun newReleaseTracks(limit: Int = 18): List<RadioCandidate>
    suspend fun genreSearchTracks(genre: String, limit: Int = 15): List<RadioCandidate>
    suspend fun artistGenres(artistIds: List<String>): Map<String, Set<String>>
}

/**
 * Generates a deduplicated, metadata-enriched pool of [RadioCandidate]s tailored to the
 * active [StationType] while gracefully absorbing individual provider endpoint failures.
 */
class CandidateGenerator(
    private val provider: YouRadioProvider,
) {
    data class GenerationResult(
        val candidates: List<RadioCandidate>,
        val errors: List<String>,
    )

    suspend fun generate(
        station: RadioStation,
        profile: UserTasteProfile,
        seedTrackId: String,
        recentlyPlayedIds: Set<String>,
        excludedIds: Set<String>,
    ): GenerationResult {
        val pool = LinkedHashMap<String, RadioCandidate>()
        val errors = mutableListOf<String>()

        fun addAll(items: List<RadioCandidate>) {
            for (c in items) {
                if (!c.playable || c.trackId.isBlank() || c.trackId in excludedIds) continue
                // Keep the first (highest-priority source) entry for each unique track ID.
                pool.putIfAbsent(c.trackId, c)
            }
        }

        suspend fun safe(label: String, block: suspend () -> List<RadioCandidate>) {
            try {
                addAll(block())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                errors += "$label: ${t.message ?: t.javaClass.simpleName}"
            }
        }

        val likedPool = mutableListOf<RadioCandidate>()
        safe("liked") {
            provider.likedTracks(limit = 60).also { likedPool.addAll(it) }
        }
        val topTrackPool = mutableListOf<RadioCandidate>()
        safe("topTracks") {
            provider.topTracks(limit = 35).also { topTrackPool.addAll(it) }
        }

        // Choose artist seeds based on affinity + provider top artists.
        val profileArtists = profile.artistAffinity.entries
            .filter { it.value > 0.1 }
            .sortedByDescending { it.value }
            .map { it.key }
        val providerArtists = try {
            provider.topArtistIds(limit = 12)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            errors += "topArtists: ${t.message ?: t.javaClass.simpleName}"
            emptyList()
        }
        val coreArtists = (profileArtists + providerArtists).distinct().take(6)

        // Choose track radio seeds from active seed, top tracks, or liked tracks.
        val radioSeeds = buildList {
            if (seedTrackId.isNotBlank()) add(seedTrackId)
            addAll(profile.likedTrackIds.toList().takeLast(3))
            addAll(topTrackPool.take(3).map { it.trackId })
            addAll(likedPool.take(2).map { it.trackId })
        }.distinct().filterNot { it in profile.dislikedTrackIds }.take(
            when (station.type) {
                StationType.MY_UNIVERSE -> 3
                StationType.FAMILIAR_GROUND -> 2
                StationType.RABBIT_HOLE -> 3
                StationType.NEW_HORIZONS -> 2
            },
        )

        when (station.type) {
            StationType.FAMILIAR_GROUND -> {
                addAll(likedPool.map { it.copy(source = CandidateSource.LIKED_LIBRARY) })
                addAll(topTrackPool.map { it.copy(source = CandidateSource.RECENTLY_ENJOYED) })
                coreArtists.take(4).forEach { artistId ->
                    safe("artistTop:$artistId") {
                        provider.artistTopTracks(artistId).map { it.copy(source = CandidateSource.FREQUENT_ARTIST) }
                    }
                }
                radioSeeds.take(1).forEach { seed ->
                    safe("radio:$seed") {
                        provider.trackRadio(seed).map { it.copy(source = CandidateSource.PROVIDER_RADIO) }
                    }
                }
            }

            StationType.MY_UNIVERSE -> {
                radioSeeds.forEach { seed ->
                    safe("radio:$seed") {
                        provider.trackRadio(seed).map { it.copy(source = CandidateSource.PROVIDER_RADIO) }
                    }
                }
                coreArtists.take(3).forEach { artistId ->
                    safe("artistTop:$artistId") {
                        provider.artistTopTracks(artistId).map { it.copy(source = CandidateSource.FREQUENT_ARTIST) }
                    }
                    safe("related:$artistId") {
                        val rel = provider.relatedArtistIds(artistId).take(2)
                        rel.flatMap { rId ->
                            provider.artistTopTracks(rId).take(5).map { it.copy(source = CandidateSource.RELATED_ARTIST) }
                        }
                    }
                }
                addAll(likedPool.take(25).map { it.copy(source = CandidateSource.LIKED_LIBRARY) })
                addAll(topTrackPool.take(20).map { it.copy(source = CandidateSource.RECENTLY_ENJOYED) })
            }

            StationType.RABBIT_HOLE -> {
                // Lead with related artists & radio so deeper cuts take priority over familiar hits.
                coreArtists.take(3).forEach { artistId ->
                    safe("related:$artistId") {
                        val rel = provider.relatedArtistIds(artistId)
                            .filterNot { it in coreArtists }
                            .take(4)
                        rel.flatMap { rId ->
                            provider.artistTopTracks(rId).take(5).map { it.copy(source = CandidateSource.RELATED_ARTIST) }
                        }
                    }
                }
                radioSeeds.forEach { seed ->
                    safe("radio:$seed") {
                        provider.trackRadio(seed)
                            .filterNot { it.trackId in recentlyPlayedIds }
                            .map { it.copy(source = CandidateSource.RELATED_TRACK) }
                    }
                }
                val topGenres = topGenresOf(profile)
                topGenres.take(2).forEach { genre ->
                    safe("genre:$genre") {
                        provider.genreSearchTracks(genre, limit = 15)
                            .map { it.copy(source = CandidateSource.GENRE_EXPLORE) }
                    }
                }
                safe("newReleases") {
                    provider.newReleaseTracks(limit = 12).map { it.copy(source = CandidateSource.NEW_RELEASE) }
                }
            }

            StationType.NEW_HORIZONS -> {
                safe("newReleases") {
                    provider.newReleaseTracks(limit = 22).map { it.copy(source = CandidateSource.NEW_RELEASE) }
                }
                val knownGenres = topGenresOf(profile)
                val exploreGenres = EXPLORE_GENRES.filterNot { it in knownGenres }.take(3)
                    .ifEmpty { EXPLORE_GENRES.take(3) }
                exploreGenres.forEach { genre ->
                    safe("genre:$genre") {
                        provider.genreSearchTracks(genre, limit = 15)
                            .map { it.copy(source = CandidateSource.GENRE_EXPLORE) }
                    }
                }
                coreArtists.take(2).forEach { artistId ->
                    safe("related:$artistId") {
                        val rel = provider.relatedArtistIds(artistId)
                            .filterNot { it in coreArtists }
                            .take(4)
                        rel.flatMap { rId ->
                            provider.artistTopTracks(rId).take(4).map { it.copy(source = CandidateSource.RELATED_ARTIST) }
                        }
                    }
                }
                radioSeeds.take(1).forEach { seed ->
                    safe("radio:$seed") {
                        provider.trackRadio(seed)
                            .filterNot { it.trackId in recentlyPlayedIds }
                            .map { it.copy(source = CandidateSource.PROVIDER_RADIO) }
                    }
                }
            }
        }

        // Enrich artists with genres in one bounded lookup when metadata is available.
        val missingGenreArtists = pool.values.flatMap { it.artistIds }.distinct().take(50)
        val genreMap = if (missingGenreArtists.isEmpty()) emptyMap() else try {
            provider.artistGenres(missingGenreArtists)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            errors += "genres: ${t.message ?: t.javaClass.simpleName}"
            emptyMap()
        }

        val enriched = pool.values.map { candidate ->
            if (candidate.genres.isNotEmpty() || candidate.artistIds.isEmpty()) candidate
            else {
                val genres = candidate.artistIds.flatMap { genreMap[it].orEmpty() }.toSet()
                if (genres.isEmpty()) candidate else candidate.copy(genres = genres)
            }
        }
        return GenerationResult(enriched, errors)
    }

    private fun topGenresOf(profile: UserTasteProfile): List<String> =
        profile.genreAffinity.entries
            .filter { it.value > 0.05 }
            .sortedByDescending { it.value }
            .map { it.key }

    companion object {
        private val EXPLORE_GENRES = listOf(
            "indie electronic",
            "neo soul",
            "afrobeats",
            "shoegaze",
            "ambient jazz",
            "bossa nova",
            "alt r&b",
            "post punk",
            "dream pop",
            "nu jazz",
        )
    }
}
