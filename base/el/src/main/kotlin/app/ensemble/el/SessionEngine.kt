/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

import kotlin.math.abs

/**
 * Short-term awareness of the listening session: current direction, energy, recent transitions,
 * discoveries, skips, likes and exploration tendency. Session updates never rewrite long-term
 * taste; that separation is enforced by keeping [ElSessionProfile] and [ElTasteProfile] apart.
 */
class SessionEngine(private val sonic: SonicEngine = SonicEngine()) {

    /** Session compatibility 0..1 with confidence. Empty sessions are neutral. */
    fun compatibility(
        track: ElTrack,
        session: ElSessionProfile,
        discoveryLevel: Int,
    ): ElTraitScore {
        if (session.recentTracks.isEmpty()) {
            return ElTraitScore(SonicEngine.NEUTRAL, 0f, listOf("new session — neutral context"))
        }
        val parts = mutableListOf<Pair<Float, Float>>()
        val notes = mutableListOf<String>()

        // Energy continuity with the session's rolling energy.
        if (track.sonic.energy != null && session.energy != null) {
            val fit = (1f - abs(track.sonic.energy - session.energy)).coerceIn(0f, 1f)
            parts += fit to 0.35f
            if (fit >= 0.82f) notes += "keeps the session energy"
        }

        // Alignment with the current musical direction (decayed recent genres).
        val candidateGenres = track.sonic.genre.keys.map { it.lowercase().trim() }.filter(String::isNotBlank)
        if (candidateGenres.isNotEmpty() && session.directionGenres.isNotEmpty()) {
            val best = candidateGenres.maxOfOrNull { g -> session.directionGenres[g] ?: 0f } ?: 0f
            val fit = best.coerceIn(0f, 1f)
            parts += fit to 0.35f
            if (fit >= 0.35f) notes += "stays in the session direction"
        }

        // Sonic centroid over the last few tracks.
        val recent = session.recentTracks.takeLast(4)
        val sims = recent.mapNotNull { recentTrack ->
            val s = sonic.similarity(recentTrack.sonic, track.sonic, discoveryLevel.coerceIn(0, 100) / 100f)
            if (s.confidence >= 0.1f) s.score to s.confidence else null
        }
        if (sims.isNotEmpty()) {
            val w = sims.sumOf { it.second.toDouble() }.toFloat()
            val fit = sims.sumOf { (it.first * it.second).toDouble() }.toFloat() / w
            parts += fit to 0.30f
            if (fit >= 0.72f) notes += "matches the recent sound"
        }

        // Recently skipped tracks lower the comfort of very similar candidates.
        if (session.recentSkips.isNotEmpty()) {
            val skippedRecent = session.recentTracks.filter { it.trackId in session.recentSkips }.takeLast(2)
            if (skippedRecent.isNotEmpty()) {
                val tooClose = skippedRecent.any { skipped ->
                    val s = sonic.similarity(skipped.sonic, track.sonic)
                    s.confidence >= 0.3f && s.score >= 0.88f
                }
                if (tooClose) {
                    parts += 0.25f to 0.10f
                    notes += "similar to something skipped recently"
                }
            }
        }

        if (parts.isEmpty()) {
            return ElTraitScore(SonicEngine.NEUTRAL, 0f, listOf("session context is still sparse — neutral"))
        }
        val weight = parts.sumOf { it.second.toDouble() }.toFloat()
        val score = parts.sumOf { (it.first * it.second).toDouble() }.toFloat() / weight
        return ElTraitScore(score.coerceIn(0f, 1f), (weight / 1.0f).coerceIn(0f, 1f), notes)
    }

    /** Records a track starting in the session. Does not touch long-term taste. */
    fun onTrackStarted(
        session: ElSessionProfile,
        track: ElTrack,
        role: ElTrackRole?,
        discoveryKind: ElDiscoveryKind?,
        fromEl: Boolean,
        discoveryLevel: Int,
        maxRecent: Int = 20,
        nowMs: Long = 0L,
    ): ElSessionProfile {
        val entry = ElSessionTrack(
            trackId = track.id,
            artistKeys = track.artistKeys,
            genres = track.sonic.genre,
            energy = track.sonic.energy,
            sonic = track.sonic,
            role = role,
            discoveryKind = discoveryKind,
            fromEl = fromEl,
            playedAtMs = nowMs,
        )
        val recent = (session.recentTracks + entry).takeLast(maxRecent)
        val recentIds = (session.recentTrackIds + track.id).takeLast(maxRecent * 3)
        val recentArtists = (session.recentArtistKeys + track.artistKeys).takeLast(maxRecent * 3)
        val recentRoles = (session.recentRoles + listOfNotNull(role)).takeLast(8)

        val direction = session.directionGenres.toMutableMap()
        // Decay existing direction then add this track's genres.
        direction.entries.forEach { (k, v) -> direction[k] = v * 0.82f }
        track.sonic.genre.forEach { (raw, strength) ->
            val key = raw.lowercase().trim()
            if (key.isNotEmpty()) direction[key] = ((direction[key] ?: 0f) + strength.coerceIn(0.2f, 1f) * 0.45f).coerceAtMost(1f)
        }
        val trimmedDirection = if (direction.size > 40) {
            direction.entries.sortedByDescending { it.value }.take(40).associate { it.key to it.value }
        } else direction.filterValues { it > 0.01f }

        // Rolling session energy over recent tracks that carry an energy value.
        val energies = recent.mapNotNull { it.energy }.takeLast(6)
        val nextEnergy = if (energies.isNotEmpty()) energies.average().toFloat() else session.energy

        val discoveryish = discoveryKind == ElDiscoveryKind.ADJACENT_GENRE ||
            discoveryKind == ElDiscoveryKind.ADVENTUROUS_DIRECTION ||
            discoveryKind == ElDiscoveryKind.UNFAMILIAR_ARTIST_COMPATIBLE ||
            discoveryKind == ElDiscoveryKind.UNHEARD_FAMILIAR_ARTIST
        val d = discoveryLevel.coerceIn(0, 100) / 100f
        val nextExploration = if (discoveryish) {
            (session.explorationTendency * 0.7f + d * 0.3f)
        } else {
            session.explorationTendency * 0.95f
        }

        val recentDiscoveries = if (discoveryish) {
            (session.recentDiscoveries + track.id).distinct().takeLast(10)
        } else session.recentDiscoveries

        val tracksSinceAnchor = if (role == ElTrackRole.FAVOURITE) 0 else session.tracksSinceFavouriteAnchor + 1

        return session.copy(
            recentTracks = recent,
            recentTrackIds = recentIds,
            recentArtistKeys = recentArtists,
            recentDiscoveries = recentDiscoveries,
            directionGenres = trimmedDirection,
            energy = nextEnergy,
            explorationTendency = nextExploration.coerceIn(0f, 1f),
            tracksPlayed = session.tracksPlayed + 1,
            tracksSinceFavouriteAnchor = tracksSinceAnchor,
            recentRoles = recentRoles,
            lastUpdatedMs = maxOf(session.lastUpdatedMs, nowMs),
        )
    }

    /** Records explicit or implicit feedback in the short-term layer only. */
    fun onFeedback(
        session: ElSessionProfile,
        trackId: String,
        kind: ElFeedbackKind,
        nowMs: Long = 0L,
    ): ElSessionProfile {
        fun add(list: List<String>, max: Int = 12): List<String> = (list + trackId).distinct().takeLast(max)
        val next = when (kind) {
            ElFeedbackKind.LIKE, ElFeedbackKind.REPLAY, ElFeedbackKind.MANUAL_SELECT ->
                session.copy(recentLikes = add(session.recentLikes))
            ElFeedbackKind.DISLIKE ->
                session.copy(recentDislikes = add(session.recentDislikes))
            ElFeedbackKind.SKIP, ElFeedbackKind.EARLY_SKIP, ElFeedbackKind.LATE_SKIP ->
                session.copy(recentSkips = add(session.recentSkips))
            else -> session
        }
        return next.copy(lastUpdatedMs = maxOf(session.lastUpdatedMs, nowMs))
    }

    /** A short human-readable description of the current session direction. */
    fun directionLabel(session: ElSessionProfile): String {
        val top = session.directionGenres.entries.sortedByDescending { it.value }.take(2)
        if (top.isEmpty()) return "finding a direction"
        return top.joinToString(" · ") { it.key.replaceFirstChar { c -> c.uppercase() } }
    }
}
