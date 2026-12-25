/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

import kotlin.math.abs

/**
 * Dopamine and fatigue management: prevents excessive repetition of tracks, artists, genres,
 * production textures and favourites. Cooldowns are adaptive, never permanent blacklists.
 */
class FatigueEngine(
    /** Default number of recently played positions before a non-favourite track can return. */
    val trackCooldownPositions: Int = 6,
    /** Favourites can return earlier when musically appropriate. */
    val favouriteCooldownPositions: Int = 3,
    /** Positions before the same artist may play again. */
    val artistCooldownPositions: Int = 3,
    /** Window used for genre and texture repetition checks. */
    val genreWindow: Int = 6,
) {
    fun trackCooldown(track: ElTrack, profile: ElTasteProfile): Int =
        if (track.isFavourite || track.id in profile.favouriteTrackIds || track.id in profile.likedTrackIds) {
            favouriteCooldownPositions
        } else {
            trackCooldownPositions
        }

    /** Positions since the track last played in this session, or null when it has not played. */
    fun positionsSincePlayed(trackId: String, session: ElSessionProfile): Int? {
        val idx = session.recentTrackIds.lastIndexOf(trackId)
        if (idx < 0) return null
        return session.recentTrackIds.size - idx
    }

    fun isTrackInCooldown(track: ElTrack, profile: ElTasteProfile, session: ElSessionProfile): Boolean {
        val since = positionsSincePlayed(track.id, session) ?: return false
        return since <= trackCooldown(track, profile)
    }

    /** Positions since any of the track's artists played, or null when none played recently. */
    fun positionsSinceArtistPlayed(track: ElTrack, session: ElSessionProfile): Int? {
        val keys = track.artistKeys.toSet()
        if (keys.isEmpty()) return null
        for (i in session.recentTracks.indices.reversed()) {
            val recent = session.recentTracks[i]
            if (recent.artistKeys.any { it in keys }) {
                return session.recentTracks.size - i
            }
        }
        return null
    }

    fun isArtistInCooldown(track: ElTrack, session: ElSessionProfile): Boolean {
        val since = positionsSinceArtistPlayed(track, session) ?: return false
        return since <= artistCooldownPositions
    }

    /** Fatigue suitability 0..1: 1 = completely fresh, 0 = heavily fatigued. */
    fun evaluate(
        track: ElTrack,
        role: ElTrackRole,
        profile: ElTasteProfile,
        session: ElSessionProfile,
        queue: ElQueueState,
        discoveryLevel: Int,
        recentSelectionIds: Set<String> = emptySet(),
    ): ElTraitScore {
        var penalty = 0f
        val notes = mutableListOf<String>()

        // Exact track repetition, with a shorter adaptive cooldown for favourites.
        val sinceTrack = positionsSincePlayed(track.id, session)
        if (sinceTrack != null) {
            val cooldown = trackCooldown(track, profile)
            if (sinceTrack <= cooldown) {
                val strength = 0.40f + 0.60f * ((cooldown - sinceTrack + 1f) / cooldown)
                penalty += 0.55f * strength
                notes += "track heard very recently"
            } else if (sinceTrack <= cooldown * 2) {
                penalty += 0.12f
            }
        }

        // Artist repetition across recent session tracks.
        val artistKeys = track.artistKeys.toSet()
        if (artistKeys.isNotEmpty()) {
            val recentArtistHits = session.recentTracks.takeLast(genreWindow).count { recent ->
                recent.artistKeys.any { it in artistKeys }
            }
            val sinceArtist = positionsSinceArtistPlayed(track, session)
            if (sinceArtist != null && sinceArtist <= 1) {
                penalty += 0.62f
                notes += "same artist is playing now"
            } else if (sinceArtist != null && sinceArtist <= artistCooldownPositions) {
                penalty += 0.38f
                notes += "artist played recently"
            } else if (recentArtistHits >= 2) {
                penalty += 0.22f * (recentArtistHits - 1)
                notes += "artist repeats in this session"
            }
            // An artist already waiting in the EL queue should not be duplicated either.
            if (queue.elUpcoming.any { entry -> entry.track.artistKeys.any { it in artistKeys } }) {
                penalty += 0.20f
            }
        }

        // Genre repetition in the recent window.
        val candidateGenres = track.sonic.genre.keys.map { it.lowercase().trim() }.filter(String::isNotBlank).toSet()
        if (candidateGenres.isNotEmpty() && session.recentTracks.isNotEmpty()) {
            val window = session.recentTracks.takeLast(genreWindow)
            val genreMatches = window.count { recent ->
                val g = recent.genres.keys.map { it.lowercase().trim() }.filter(String::isNotBlank).toSet()
                g.any { it in candidateGenres }
            }
            val ratio = genreMatches.toFloat() / window.size
            if (ratio >= 0.75f) {
                penalty += 0.14f
                notes += "same genre for several tracks"
            } else if (ratio >= 0.5f) {
                penalty += 0.07f
            }
        }

        // Repeated production texture / arrangement over the last couple of tracks.
        val recentSonic = session.recentTracks.takeLast(2).map { it.sonic }
        if (recentSonic.isNotEmpty() && (track.sonic.production.isNotEmpty() || track.sonic.instrumentation.isNotEmpty())) {
            val textureHits = recentSonic.count { recent ->
                val prod = similarityOrNull(track.sonic.production, recent.production)
                val inst = similarityOrNull(track.sonic.instrumentation, recent.instrumentation)
                (prod != null && prod >= 0.88f) || (inst != null && inst >= 0.85f)
            }
            if (textureHits == recentSonic.size) {
                penalty += 0.10f
                notes += "similar production texture"
            }
        }

        // Favourite recycling: favourites are not an unlimited resource.
        if (track.id in profile.favouriteTrackIds || track.isFavourite) {
            val recentFavourites = session.recentRoles.count { it == ElTrackRole.FAVOURITE }
            if (recentFavourites >= 2) {
                penalty += 0.18f
                notes += "favourites returned recently"
            }
        }

        // Predictability: avoid the same role pattern for too long.
        if (session.recentRoles.size >= 3 && session.recentRoles.takeLast(3).all { it == role }) {
            penalty += 0.08f
            notes += "vary the role pattern"
        }

        // Candidates recently evaluated and left behind get a small freshness penalty.
        if (track.id in recentSelectionIds) penalty += 0.06f

        // Energy context: during quiet listening, very high-energy tracks feel fatiguing.
        if (track.sonic.energy != null && session.energy != null) {
            val jump = abs(track.sonic.energy - session.energy)
            if (jump > 0.55f && discoveryLevel < 70) {
                penalty += 0.08f
            }
        }

        val score = (1f - penalty).coerceIn(0f, 1f)
        return ElTraitScore(score, 0.85f, notes)
    }

    private fun similarityOrNull(a: Map<String, Float>, b: Map<String, Float>): Float? {
        if (a.isEmpty() || b.isEmpty()) return null
        val keys = a.keys + b.keys
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (k in keys) {
            val va = a[k] ?: 0f
            val vb = b[k] ?: 0f
            dot += va * vb
            na += va * va
            nb += vb * vb
        }
        val denom = kotlin.math.sqrt(na) * kotlin.math.sqrt(nb)
        return if (denom <= 1e-6f) null else (dot / denom).coerceIn(0f, 1f)
    }

    private fun similarityOrNull(a: Set<String>, b: Set<String>): Float? {
        if (a.isEmpty() || b.isEmpty()) return null
        val inter = a.count { it in b }
        val union = a.size + b.size - inter
        return if (union <= 0) null else inter.toFloat() / union
    }
}
