/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

import kotlin.math.abs
import kotlin.math.tanh
import kotlin.random.Random

/**
 * YouRadio's independent recommendation scoring engine.
 * Deliberately does NOT use Zeek's BPM/key DJ sequencing algorithm.
 *
 * Default weights:
 * - 30% Taste similarity
 * - 20% Artist affinity
 * - 15% Familiarity suitability
 * - 15% Discovery suitability
 * - 10% Energy suitability
 * - 10% Contextual suitability
 */
object RecommendationScoringEngine {
    /**
     * Deduplicates, filters unavailable/excluded tracks, scores remaining candidates using the
     * active station's config + weights + isolated station overlay, applies penalties, adds
     * controlled deterministic variation, and spaces out repeated artists.
     */
    fun rank(
        candidates: List<RadioCandidate>,
        profile: UserTasteProfile,
        station: RadioStation,
        stationOverlay: StationTasteOverlay? = null,
        weights: ScoringWeights = station.type.defaultWeights,
        recentlyPlayedIds: Set<String> = emptySet(),
        upcomingQueueIds: Set<String> = emptySet(),
        sessionGenres: Set<String> = emptySet(),
        existingArtistCounts: Map<String, Int> = emptyMap(),
        limit: Int = 18,
        batchSeed: Long = 0L,
    ): List<ScoredRadioTrack> {
        val w = weights.normalized()
        val cfg = station.config.clamped()
        val unique = candidates
            .filter { it.playable && it.trackId.isNotBlank() }
            .distinctBy { it.trackId }
            .filter { it.trackId !in upcomingQueueIds }
            // Hard suppression: global dislikes apply everywhere; station dislikes apply ONLY here.
            .filter { it.trackId !in profile.dislikedTrackIds }
            .filter { it.trackId !in stationOverlay?.dislikedTrackIds.orEmpty() }

        if (unique.isEmpty()) return emptyList()

        val rng = Random(batchSeed xor station.id.hashCode().toLong())
        val jitterAmp = 0.04 + 0.10 * cfg.discovery

        val scored = unique.map { c ->
            val taste = computeTasteSimilarity(c, profile, stationOverlay)
            val artist = computeArtistAffinity(c, profile, stationOverlay)
            val familiarityScore = computeFamiliarityScore(c, profile, stationOverlay)
            val familiarityFit = 1.0 - abs(familiarityScore - cfg.familiarity)
            val novelty = 1.0 - familiarityScore
            val discoveryFit = 1.0 - abs(novelty - cfg.discovery)
            val energyFit = computeEnergySuitability(c, cfg.energy)
            val contextFit = computeContextSuitability(c, station.type, sessionGenres, stationOverlay)

            var total = (w.taste * taste) +
                (w.artistAffinity * artist) +
                (w.familiarity * familiarityFit) +
                (w.discovery * discoveryFit) +
                (w.energy * energyFit) +
                (w.context * contextFit)

            // Station-specific explicit like stays strong inside this station only.
            if (stationOverlay != null && c.trackId in stationOverlay.likedTrackIds) total += 0.28
            if (c.trackId in profile.likedTrackIds && cfg.familiarity >= 0.40) total += 0.10

            // Penalties
            if (c.trackId in recentlyPlayedIds) total -= 0.65
            val skips = profile.trackSkipCounts[c.trackId] ?: 0
            if (skips > 0) total -= 0.18 * skips.coerceAtMost(4)
            val priorArtistRepeats = c.artistIds.maxOfOrNull { existingArtistCounts[it] ?: 0 } ?: 0
            if (priorArtistRepeats > 0) total -= 0.22 * priorArtistRepeats.coerceAtMost(3)

            // Controlled deterministic variation keeps radio lively while staying reproducible.
            val jitter = (rng.nextDouble() * 2.0 - 1.0) * jitterAmp
            total += jitter

            val components = mapOf(
                "taste" to taste,
                "artist" to artist,
                "familiarity" to familiarityFit,
                "discovery" to discoveryFit,
                "energy" to energyFit,
                "context" to contextFit,
            )
            ScoredRadioTrack(
                candidate = c,
                score = total,
                reason = explain(c, station, components, profile, stationOverlay, familiarityScore),
                componentScores = components,
            )
        }.sortedByDescending { it.score }

        return diversifyByArtist(scored, limit)
    }

    /** Normalized `0..1` taste similarity across track affinity, genre overlap, and station overlay. */
    private fun computeTasteSimilarity(
        c: RadioCandidate,
        profile: UserTasteProfile,
        overlay: StationTasteOverlay?,
    ): Double {
        val trackGlobal = profile.trackAffinity[c.trackId] ?: 0.0
        val trackStation = overlay?.trackAffinity?.get(c.trackId) ?: 0.0
        val genreAvg = if (c.genres.isEmpty()) 0.0 else c.genres.map { g ->
            val key = g.lowercase().trim()
            (profile.genreAffinity[key] ?: 0.0) * 0.65 + (overlay?.genreAffinity?.get(key) ?: 0.0) * 0.85
        }.average()
        val albumGlobal = if (c.albumId.isBlank()) 0.0 else (profile.albumAffinity[c.albumId] ?: 0.0) * 0.35
        val combined = trackGlobal * 0.45 + trackStation * 0.85 + genreAvg * 0.75 + albumGlobal
        return normalizeAffinity(combined)
    }

    private fun computeArtistAffinity(
        c: RadioCandidate,
        profile: UserTasteProfile,
        overlay: StationTasteOverlay?,
    ): Double {
        if (c.artistIds.isEmpty()) return 0.5
        val best = c.artistIds.maxOf { id ->
            (profile.artistAffinity[id] ?: 0.0) * 0.75 + (overlay?.artistAffinity?.get(id) ?: 0.0) * 0.95
        }
        return normalizeAffinity(best)
    }

    /** Estimates how familiar a track is (`0.0` completely new -> `1.0` heavily played/liked). */
    internal fun computeFamiliarityScore(
        c: RadioCandidate,
        profile: UserTasteProfile,
        overlay: StationTasteOverlay?,
    ): Double {
        val plays = profile.trackPlayCounts[c.trackId] ?: 0
        val trackKnown = when {
            c.trackId in profile.likedTrackIds -> 1.0
            c.trackId in overlay?.likedTrackIds.orEmpty() -> 0.85
            plays >= 5 -> 1.0
            plays >= 2 -> 0.75
            plays == 1 -> 0.45
            c.source == CandidateSource.RECENTLY_ENJOYED || c.source == CandidateSource.LIKED_LIBRARY -> 0.80
            else -> 0.0
        }
        val artistKnown = c.artistIds.maxOfOrNull { id ->
            val aff = (profile.artistAffinity[id] ?: 0.0) + (overlay?.artistAffinity?.get(id) ?: 0.0) * 0.5
            when {
                aff >= 1.2 -> 0.95
                aff >= 0.4 -> 0.65
                aff > 0.05 -> 0.35
                else -> 0.0
            }
        } ?: 0.0
        return (trackKnown * 0.65 + artistKnown * 0.35).coerceIn(0.0, 1.0)
    }

    /** Uses provider energy when genuinely available; stays neutral (`0.5`) when metadata is missing. */
    private fun computeEnergySuitability(c: RadioCandidate, desiredEnergy: Double): Double {
        val energy = c.providerEnergy?.coerceIn(0.0, 1.0) ?: return 0.5
        return (1.0 - abs(energy - desiredEnergy)).coerceIn(0.0, 1.0)
    }

    private fun computeContextSuitability(
        c: RadioCandidate,
        stationType: StationType,
        sessionGenres: Set<String>,
        overlay: StationTasteOverlay?,
    ): Double {
        val sourceMatch = when (stationType) {
            StationType.MY_UNIVERSE -> when (c.source) {
                CandidateSource.PROVIDER_RADIO, CandidateSource.RELATED_TRACK, CandidateSource.FREQUENT_ARTIST -> 0.85
                CandidateSource.LIKED_LIBRARY, CandidateSource.RELATED_ARTIST -> 0.78
                else -> 0.68
            }
            StationType.FAMILIAR_GROUND -> when (c.source) {
                CandidateSource.RECENTLY_ENJOYED, CandidateSource.LIKED_LIBRARY, CandidateSource.FREQUENT_ARTIST -> 0.95
                CandidateSource.RELATED_TRACK -> 0.60
                CandidateSource.NEW_RELEASE, CandidateSource.GENRE_EXPLORE -> 0.25
                else -> 0.50
            }
            StationType.RABBIT_HOLE -> when (c.source) {
                CandidateSource.RELATED_ARTIST, CandidateSource.RELATED_TRACK, CandidateSource.PROVIDER_RADIO -> 0.92
                CandidateSource.GENRE_EXPLORE -> 0.82
                CandidateSource.NEW_RELEASE -> 0.70
                else -> 0.35
            }
            StationType.NEW_HORIZONS -> when (c.source) {
                CandidateSource.NEW_RELEASE, CandidateSource.GENRE_EXPLORE -> 0.98
                CandidateSource.RELATED_ARTIST -> 0.80
                CandidateSource.PROVIDER_RADIO -> 0.65
                CandidateSource.RECENTLY_ENJOYED, CandidateSource.LIKED_LIBRARY -> 0.15
                else -> 0.45
            }
        }
        val genreOverlap = if (sessionGenres.isEmpty() || c.genres.isEmpty()) 0.5 else {
            val shared = c.genres.count { it.lowercase().trim() in sessionGenres }
            if (shared > 0) (0.6 + 0.4 * (shared.toDouble() / c.genres.size)).coerceAtMost(1.0) else 0.4
        }
        val stationBonus = if (overlay != null && c.artistIds.any { (overlay.artistAffinity[it] ?: 0.0) > 0.2 }) 0.15 else 0.0
        return (sourceMatch * 0.65 + genreOverlap * 0.35 + stationBonus).coerceIn(0.0, 1.0)
    }

    /** Softly spreads artists across consecutive slots so the same artist never repeats back-to-back. */
    private fun diversifyByArtist(ranked: List<ScoredRadioTrack>, limit: Int): List<ScoredRadioTrack> {
        val remaining = ranked.toMutableList()
        val picked = mutableListOf<ScoredRadioTrack>()
        val counts = HashMap<String, Int>()
        while (picked.size < limit && remaining.isNotEmpty()) {
            val prevArtists = picked.lastOrNull()?.candidate?.artistIds?.toSet().orEmpty()
            val bestIdx = remaining.indices.maxByOrNull { idx ->
                val item = remaining[idx]
                val backToBackPenalty = if (item.candidate.artistIds.any { it in prevArtists }) 0.45 else 0.0
                val repeatPenalty = (item.candidate.artistIds.maxOfOrNull { counts[it] ?: 0 } ?: 0) * 0.16
                item.score - backToBackPenalty - repeatPenalty
            } ?: break
            val chosen = remaining.removeAt(bestIdx)
            picked += chosen
            chosen.candidate.artistIds.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        return picked
    }

    private fun explain(
        c: RadioCandidate,
        station: RadioStation,
        components: Map<String, Double>,
        profile: UserTasteProfile,
        overlay: StationTasteOverlay?,
        familiarityScore: Double,
    ): String {
        val leadArtist = c.artist.substringBefore(",").trim().ifBlank { "this artist" }
        val topGenre = c.genres.firstOrNull()?.replaceFirstChar { it.uppercaseChar() }
        return when {
            overlay != null && c.trackId in overlay.likedTrackIds -> "Loved on ${station.name}"
            station.type == StationType.FAMILIAR_GROUND && c.trackId in profile.likedTrackIds -> "One of your favorites"
            station.type == StationType.NEW_HORIZONS && c.source == CandidateSource.NEW_RELEASE -> "New release to explore"
            station.type == StationType.NEW_HORIZONS && familiarityScore < 0.25 ->
                if (topGenre != null) "Fresh $topGenre discovery" else "Outside your usual rotation"
            station.type == StationType.RABBIT_HOLE && c.source == CandidateSource.RELATED_ARTIST -> "Deep cut via related artists"
            (components["artist"] ?: 0.0) >= 0.72 -> "Because you play $leadArtist"
            (components["discovery"] ?: 0.0) >= 0.80 && topGenre != null -> "Fresh pick in $topGenre"
            (components["familiarity"] ?: 0.0) >= 0.82 && familiarityScore >= 0.65 -> "Familiar favorite"
            c.source == CandidateSource.RELATED_TRACK -> "Similar vibe to your taste"
            else -> "Tuned for ${station.name}"
        }
    }

    private fun normalizeAffinity(value: Double): Double = ((tanh(value * 0.9) + 1.0) * 0.5).coerceIn(0.0, 1.0)
}
