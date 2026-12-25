/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

/**
 * Keeps recognisable favourite anchors in the session without mechanical insertion.
 * Design target: about one favourite or strongly liked anchor every 5–7 tracks, adapting to
 * the discovery setting and session behaviour. An anchor must still be compatible and fresh.
 */
class FamiliarityEngine {

    /** Anchor interval 5..7, adapting to the discovery slider (flexible tendency, not a rule). */
    fun anchorInterval(discoveryLevel: Int): Int = when {
        discoveryLevel <= 33 -> 5
        discoveryLevel <= 66 -> 6
        else -> 7
    }

    /** Rotates 5, 6, 7 with the played count so anchors never feel metronomic. */
    fun nextAnchorInterval(playedCount: Int): Int = 5 + Math.floorMod(playedCount, 3)

    fun currentInterval(discoveryLevel: Int, playedCount: Int): Int {
        val base = anchorInterval(discoveryLevel)
        val rotated = nextAnchorInterval(playedCount)
        return ((base + rotated) / 2).coerceIn(5, 7)
    }

    fun anchorDue(session: ElSessionProfile, discoveryLevel: Int): Boolean {
        val interval = currentInterval(discoveryLevel, session.tracksPlayed)
        // [interval] is the distance between anchors, so the next anchor is due once
        // (interval - 1) non-anchor tracks have played since the last one.
        return session.tracksSinceFavouriteAnchor >= (interval - 1).coerceAtLeast(1)
    }

    /** True when the track is a legitimate anchor candidate (actual listener preference). */
    fun isAnchorEligible(track: ElTrack, profile: ElTasteProfile, fatigue: ElTraitScore): Boolean {
        val preferred = track.isFavourite || track.id in profile.favouriteTrackIds ||
            track.id in profile.likedTrackIds || (profile.trackAffinity[track.id] ?: 0f) >= 0.35f
        return preferred && fatigue.score >= 0.45f
    }

    /**
     * Familiarity / reward component 0..1. Rewards familiar picks when an anchor is due and
     * penalises them when novelty is the goal; discovery picks get reward when they land well.
     */
    fun familiarityReward(
        track: ElTrack,
        role: ElTrackRole,
        profile: ElTasteProfile,
        session: ElSessionProfile,
        discoveryKind: ElDiscoveryKind,
        anchorDue: Boolean,
        discoveryLevel: Int,
    ): ElTraitScore {
        val isFavourite = track.isFavourite || track.id in profile.favouriteTrackIds
        val isLiked = track.id in profile.likedTrackIds
        val base = when {
            isFavourite -> 1.0f
            isLiked -> 0.88f
            discoveryKind == ElDiscoveryKind.REDISCOVERY -> 0.66f
            discoveryKind == ElDiscoveryKind.UNHEARD_FAMILIAR_ARTIST -> 0.38f
            discoveryKind == ElDiscoveryKind.UNFAMILIAR_ARTIST_COMPATIBLE -> 0.30f
            discoveryKind == ElDiscoveryKind.ADJACENT_GENRE -> 0.26f
            else -> 0.18f
        }
        val d = discoveryLevel.coerceIn(0, 100) / 100f
        val favouriteLike = isFavourite || isLiked
        val effectiveBase = if (favouriteLike && role != ElTrackRole.FAVOURITE) 0.25f else base
        val anchorFit = when {
            anchorDue && role == ElTrackRole.FAVOURITE ->
                if (favouriteLike) 1f else 0.35f
            anchorDue && role != ElTrackRole.FAVOURITE ->
                if (favouriteLike) 0.55f else 0.30f
            role == ElTrackRole.FAVOURITE && favouriteLike -> 0.55f
            else -> 1f - 0.20f * d * (1f - effectiveBase) // at high discovery, novel picks are rewarded too
        }
        val score = (0.65f * effectiveBase + 0.35f * anchorFit).coerceIn(0f, 1f)
        val notes = buildList {
            if (isFavourite) add("a favourite return")
            if (anchorDue && role == ElTrackRole.FAVOURITE) add("anchor due")
        }
        return ElTraitScore(score, 0.9f, notes)
    }

    /** Anchor spacing in the recent session: returns the gap since the last favourite role. */
    fun gapSinceLastAnchor(session: ElSessionProfile): Int {
        val roles = session.recentRoles
        val idx = roles.indexOfLast { it == ElTrackRole.FAVOURITE }
        return if (idx < 0) session.tracksPlayed else roles.size - idx
    }
}
