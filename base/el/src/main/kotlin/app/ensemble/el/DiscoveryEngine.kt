/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

import kotlin.math.abs

/**
 * Finds unfamiliar and rediscoverable tracks, and classifies how far each candidate sits from
 * the listener's established territory. Discovery is track-level and is steered by the
 * familiarity/discovery slider; slider values are tendencies, never a literal track percentage.
 */
class DiscoveryEngine(private val sonic: SonicEngine = SonicEngine()) {

    /** Novelty 0..1: 0 = deeply familiar, 1 = completely unseen. */
    fun novelty(track: ElTrack, profile: ElTasteProfile): Float {
        if (track.id in profile.favouriteTrackIds || track.isFavourite) return 0.03f
        if (track.id in profile.likedTrackIds) return 0.12f
        val plays = maxOf(track.playCount, profile.playCounts[track.id] ?: 0)
        val knownTrack = track.known || plays > 0 || profile.trackAffinity.containsKey(track.id)
        val trackNovelty = when {
            plays >= 5 -> 0.05f
            plays >= 2 -> 0.22f
            plays == 1 -> 0.42f
            knownTrack -> 0.30f
            track.isPreviouslyDiscovered -> 0.55f
            else -> 0.85f
        }
        val artistKnown = track.artistKeys.any { (profile.artistAffinity[it] ?: 0f) > 0.05f }
        val artistFactor = if (artistKnown) 0.15f else 0.0f
        return (trackNovelty - artistFactor * (1f - trackNovelty)).coerceIn(0f, 1f)
    }

    /** True when the listener has heard this track enough to treat it as known. */
    fun isKnown(track: ElTrack, profile: ElTasteProfile): Boolean =
        track.id in profile.favouriteTrackIds || track.id in profile.likedTrackIds ||
            track.known || track.playCount > 0 || (profile.playCounts[track.id] ?: 0) > 0 ||
            profile.trackAffinity.containsKey(track.id)

    /** Classifies a candidate into a discovery category using track-level metadata. */
    fun classify(track: ElTrack, profile: ElTasteProfile, session: ElSessionProfile): ElDiscoveryKind {
        if (track.id in profile.favouriteTrackIds || track.id in profile.likedTrackIds || track.isFavourite) {
            return ElDiscoveryKind.FAVOURITE_ANCHOR
        }
        val known = isKnown(track, profile)
        if (known) return ElDiscoveryKind.REDISCOVERY

        val artistKnown = track.artistKeys.any { (profile.artistAffinity[it] ?: 0f) > 0.05f }
        if (artistKnown) return ElDiscoveryKind.UNHEARD_FAMILIAR_ARTIST

        val candidateGenres = track.sonic.genre.keys.map { normalizeGenre(it) }.filter(String::isNotBlank).toSet()
        val profileGenres = (profile.genreAffinity.filterValues { it > 0.05 }.keys +
            profile.subgenreAffinity.filterValues { it > 0.05 }.keys).map { normalizeGenre(it) }.toSet()
        val sessionGenres = session.directionGenres.filterValues { it > 0.02f }.keys.map { normalizeGenre(it) }.toSet()

        // A genre bridge is possible when the candidate shares a token or parent genre with
        // the listener's taste or the current session direction.
        val sharesKnown = sharesGenreToken(candidateGenres, profileGenres)
        val sharesSession = sharesGenreToken(candidateGenres, sessionGenres)
        val hasAdjacentGenres = sharesKnown || sharesSession

        // Also allow a sonic bridge without genre labels: a compatible profile reached through
        // shared mood/energy/instrumentation can be an adjacent direction even when the label differs.
        // A purely sonic bridge needs some exploration tendency already in the session:
        // at the familiar end an unknown genre stays an adventurous direction.
        val sonicBridge = session.explorationTendency >= 0.35f && (session.recentTracks.lastOrNull()?.let { recent ->
            val sim = sonic.similarity(recent.sonic, track.sonic, session.explorationTendency)
            sim.confidence >= 0.35f && sim.score >= 0.62f
        } ?: false)

        return when {
            hasAdjacentGenres -> ElDiscoveryKind.ADJACENT_GENRE
            sonicBridge -> ElDiscoveryKind.UNFAMILIAR_ARTIST_COMPATIBLE
            track.isPreviouslyDiscovered -> ElDiscoveryKind.UNFAMILIAR_ARTIST_COMPATIBLE
            else -> ElDiscoveryKind.ADVENTUROUS_DIRECTION
        }
    }

    /**
     * Scores how well a candidate's novelty and category fit the current role and slider.
     * At low values the target is familiar; at high values it moves toward the unfamiliar.
     * The mapping is soft and never turns the slider into a literal percentage of tracks.
     */
    fun discoveryCompatibility(
        track: ElTrack,
        role: ElTrackRole,
        discoveryLevel: Int,
        profile: ElTasteProfile,
        session: ElSessionProfile,
    ): ElTraitScore {
        val d = discoveryLevel.coerceIn(0, 100) / 100f
        val kind = classify(track, profile, session)
        val novelty = novelty(track, profile)

        val targetNovelty = when (role) {
            ElTrackRole.FAVOURITE -> 0.05f
            ElTrackRole.BRIDGE -> (0.35f + 0.25f * d)
            ElTrackRole.REDISCOVERY -> (0.18f + 0.25f * d)
            ElTrackRole.DISCOVERY -> (0.55f + 0.40f * d) - 0.35f * (1f - d)
        }.coerceIn(0f, 1f)

        val noveltyFit = (1f - abs(novelty - targetNovelty)).coerceIn(0f, 1f)

        val categoryFit = when (kind) {
            ElDiscoveryKind.FAVOURITE_ANCHOR ->
                // Favourites belong in the periodic anchor slot, not in every ordinary pick.
                if (role == ElTrackRole.FAVOURITE) 1f else 0.08f
            ElDiscoveryKind.REDISCOVERY ->
                if (role == ElTrackRole.FAVOURITE) 0.9f else 0.50f + 0.30f * (1f - abs(d - 0.35f))
            ElDiscoveryKind.UNHEARD_FAMILIAR_ARTIST ->
                0.72f + 0.25f * (1f - abs(d - 0.55f))
            ElDiscoveryKind.UNFAMILIAR_ARTIST_COMPATIBLE ->
                0.55f + 0.40f * d
            ElDiscoveryKind.ADJACENT_GENRE ->
                // Adjacent genres are the core bridge for controlled discovery at every level
                // above the purely familiar end.
                0.38f + 0.58f * d.coerceAtLeast(0.25f)
            ElDiscoveryKind.ADVENTUROUS_DIRECTION ->
                // Strongly gated by the slider: at low discovery this is not a good fit at all.
                if (d < 0.2f) 0.05f else (0.15f + 0.85f * ((d - 0.2f) / 0.8f))
        }.coerceIn(0f, 1f)

        val score = (0.55f * noveltyFit + 0.45f * categoryFit).coerceIn(0f, 1f)
        val notes = when (kind) {
            ElDiscoveryKind.FAVOURITE_ANCHOR -> listOf("familiar favourite")
            ElDiscoveryKind.REDISCOVERY -> listOf("a track you have heard before")
            ElDiscoveryKind.UNHEARD_FAMILIAR_ARTIST -> listOf("an unheard track from an artist you know")
            ElDiscoveryKind.UNFAMILIAR_ARTIST_COMPATIBLE -> listOf("a new artist that fits your sound")
            ElDiscoveryKind.ADJACENT_GENRE -> listOf("a nearby genre, reached through a sonic bridge")
            ElDiscoveryKind.ADVENTUROUS_DIRECTION -> listOf("a more adventurous direction")
        }
        return ElTraitScore(score, 0.85f, notes)
    }

    /**
     * Hard gate for discovery direction: at a low slider, adventurous directions are suppressed
     * unless nothing else exists. This keeps the slider meaningful without converting it into a
     * fixed ratio.
     */
    fun passesDiscoveryGate(track: ElTrack, discoveryLevel: Int, profile: ElTasteProfile, session: ElSessionProfile): Boolean {
        val kind = classify(track, profile, session)
        return when (kind) {
            ElDiscoveryKind.ADVENTUROUS_DIRECTION -> discoveryLevel >= 50
            ElDiscoveryKind.UNFAMILIAR_ARTIST_COMPATIBLE -> discoveryLevel >= 18
            else -> true
        }
    }

    private fun sharesGenreToken(a: Set<String>, b: Set<String>): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        for (x in a) {
            val tokensX = x.split(' ', '-', '/').filter { it.length >= 3 }
            for (y in b) {
                if (x == y) return true
                val tokensY = y.split(' ', '-', '/').filter { it.length >= 3 }
                if (tokensX.any { it in tokensY }) return true
                if (x.contains(y) || y.contains(x)) return true
            }
        }
        return false
    }

    private fun normalizeGenre(g: String): String = g.lowercase().replace('_', ' ').replace('-', ' ').trim()
}
