/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

/**
 * EL — autonomous DJ / radio feature inside Ensemble C⁰.
 *
 * This module is deliberately independent from C⁰'s general recommendation infrastructure
 * (YouRadio), Zeek DJ sequencing and the AutoMix planner. It holds its own candidate model,
 * taste profile, session profile, scoring pipeline, queue policy and DJ commentary policy.
 */

/** Role a track fills inside an EL session. */
enum class ElTrackRole {
    FAVOURITE,
    REDISCOVERY,
    DISCOVERY,
    BRIDGE,
}

/** How far a candidate sits from the listener's established territory. */
enum class ElDiscoveryKind {
    /** A favourite or strongly liked track the listener knows well. */
    FAVOURITE_ANCHOR,
    /** A heard track returning after a healthy pause. */
    REDISCOVERY,
    /** An unheard track from an artist the listener already knows. */
    UNHEARD_FAMILIAR_ARTIST,
    /** An unfamiliar artist whose music is compatible with the listener. */
    UNFAMILIAR_ARTIST_COMPATIBLE,
    /** A neighbouring genre or subgenre reached by a sonic bridge. */
    ADJACENT_GENRE,
    /** A more adventurous direction, offered only as the discovery setting allows. */
    ADVENTUROUS_DIRECTION,
}

/** Where the candidate came from. Discovery works at track level across every source. */
enum class ElCandidateSource {
    LOCAL_LIBRARY,
    PREVIOUSLY_DISCOVERED,
    CATALOG,
    EXTERNAL,
}

enum class ElBpmSource {
    EMBEDDED_METADATA,
    PROVIDER_METADATA,
    LOCAL_ANALYSIS,
    CACHED_ANALYSIS,
    UNAVAILABLE,
}

data class ElBpmInfo(
    val bpm: Float? = null,
    val confidence: Float = 0f,
    val source: ElBpmSource = ElBpmSource.UNAVAILABLE,
)

/**
 * Track-level sonic description.
 *
 * Every attribute is optional on purpose: missing metadata is unknown, never a negative match.
 * Confidence-aware scoring treats an unknown attribute as neutral and reports the fallback.
 */
data class ElSonicProfile(
    val bpm: ElBpmInfo = ElBpmInfo(),
    /** Camelot notation, e.g. "8A" or "11B". Null when the key is unknown. */
    val camelot: String? = null,
    /** Normalised intensity 0..1. */
    val energy: Float? = null,
    /** Emotional atmosphere, e.g. "melancholic" -> 0.8, "uplifting" -> 0.2. */
    val mood: Map<String, Float> = emptyMap(),
    /** Musical identity, with strength weights (track-level, never only an artist tag). */
    val genre: Map<String, Float> = emptyMap(),
    /** Sound sources, e.g. "synth", "piano", "drum machine". */
    val instrumentation: Set<String> = emptySet(),
    /** Vocal texture/delivery, e.g. "instrumental" -> 1.0, "female" -> 0.5. */
    val vocal: Map<String, Float> = emptyMap(),
    /** Groove and rhythmic density. */
    val rhythm: Map<String, Float> = emptyMap(),
    /** Tonality, space and production texture. */
    val production: Map<String, Float> = emptyMap(),
) {
    /** Every genre label present, for discovery classification and explanations. */
    val genreLabels: Set<String> get() = genre.keys
}

/**
 * A track as EL sees it. Preferences are evaluated at this track level: liking one song by an
 * artist does not imply liking the artist's whole catalogue.
 */
data class ElTrack(
    val id: String,
    val title: String = "",
    val artist: String = "",
    val artistIds: List<String> = emptyList(),
    val album: String = "",
    val coverUrl: String = "",
    val durationMs: Long = 0L,
    val sonic: ElSonicProfile = ElSonicProfile(),
    val source: ElCandidateSource = ElCandidateSource.CATALOG,
    val playable: Boolean = true,
    /** Marked as a favourite by the listener (strong explicit signal). */
    val isFavourite: Boolean = false,
    /** Heard at least once before. */
    val known: Boolean = false,
    val playCount: Int = 0,
    val lastPlayedAtMs: Long = 0L,
    /** True when EL (or C⁰) discovered the track before, so it can be rediscovered. */
    val isPreviouslyDiscovered: Boolean = false,
    val isLocal: Boolean = false,
    /** Original playback URL when known (needed for local files); empty for catalogue tracks. */
    val playbackUrl: String = "",
    /** Original C⁰ row id when the track came from the library/player; 0 when unknown. */
    val songsRowId: Int = 0,
) {
    /** Stable artist key used for checks when provider artist IDs are missing. */
    val artistKeys: List<String>
        get() = artistIds.filter(String::isNotBlank).ifEmpty {
            val lead = leadArtist(artist)
            if (lead.isBlank()) emptyList() else listOf("name:$lead")
        }

    companion object {
        fun sameArtist(a: ElTrack, b: ElTrack): Boolean {
            val keysA = a.artistKeys.toSet()
            val keysB = b.artistKeys.toSet()
            return keysA.isNotEmpty() && keysA.any { it in keysB }
        }

        fun leadArtist(raw: String): String =
            raw.substringBefore(',').substringBefore('&').trim().lowercase()
    }
}

/** Configurable baseline weights. Starting values from the EL specification, not constants. */
data class ElWeights(
    val taste: Float = 0.25f,
    val sonic: Float = 0.20f,
    val session: Float = 0.15f,
    val discovery: Float = 0.15f,
    val transition: Float = 0.10f,
    val familiarity: Float = 0.10f,
    val fatigue: Float = 0.05f,
) {
    fun normalized(): ElWeights {
        val sum = total().coerceAtLeast(1e-6f)
        return ElWeights(taste / sum, sonic / sum, session / sum, discovery / sum, transition / sum, familiarity / sum, fatigue / sum)
    }

    fun total(): Float = taste + sonic + session + discovery + transition + familiarity + fatigue
}

/** A trait score with explicit confidence so missing metadata is explainable. */
data class ElTraitScore(
    val score: Float,
    val confidence: Float,
    val notes: List<String> = emptyList(),
)

data class ElScoreComponents(
    val taste: Float,
    val sonic: Float,
    val session: Float,
    val discovery: Float,
    val transition: Float,
    val familiarity: Float,
    val fatigue: Float,
    val total: Float,
    val confidence: Float,
    val notes: List<String>,
)

data class ElScoredCandidate(
    val track: ElTrack,
    val role: ElTrackRole,
    val discoveryKind: ElDiscoveryKind,
    val components: ElScoreComponents,
    /** Short listener-facing reasons, derived from the component scores. */
    val reasons: List<String>,
) {
    val reason: String get() = reasons.firstOrNull() ?: "Tuned by EL"
}

enum class ElCommentaryCategory {
    DISCOVERY,
    DIRECTION_CHANGE,
    TRANSITION,
    FAVOURITE_AHEAD,
    SESSION_OBSERVATION,
    DISCOVERY_SETTING_CHANGE,
}

data class ElCommentaryPrompt(
    val category: ElCommentaryCategory,
    val line: String,
)

/** User-controlled EL session settings. */
data class ElSessionConfig(
    /** Familiarity/discovery slider, 0 = maximum familiarity, 50 = balanced, 100 = maximum discovery. */
    val discoveryLevel: Int = 50,
    /** Target count of prepared EL tracks ahead of the current track (rolling horizon). */
    val preparedHorizon: Int = 3,
    /** Replenish when EL has fewer than this many prepared tracks left. */
    val replenishThreshold: Int = 2,
    /** Soft cap on remembered recent tracks for session context. */
    val maxSessionRecent: Int = 20,
    /** Upper bound on candidates scored in one request, protecting low-memory phones. */
    val maxCandidatesPerRequest: Int = 2500,
) {
    val discoveryFraction: Float get() = discoveryLevel.coerceIn(0, 100) / 100f
}

/** Separate voice controls: DJ commentary volume is independent from the music volume. */
data class ElVoiceSettings(
    val enabled: Boolean = true,
    val volume: Float = 0.85f,
)

/** Long-term listener profile. Explicit and inferred preferences stay distinct. */
data class ElTasteProfile(
    val favouriteTrackIds: Set<String> = emptySet(),
    /** Explicit likes only. */
    val likedTrackIds: Set<String> = emptySet(),
    /** Explicit dislikes only. A single skip never lands here. */
    val dislikedTrackIds: Set<String> = emptySet(),
    val trackAffinity: Map<String, Float> = emptyMap(),
    val artistAffinity: Map<String, Float> = emptyMap(),
    val genreAffinity: Map<String, Float> = emptyMap(),
    val subgenreAffinity: Map<String, Float> = emptyMap(),
    /** Inferred preferences carry their own confidence; they never masquerade as explicit facts. */
    val inferredTrackAffinity: Map<String, Float> = emptyMap(),
    val bpmMean: Float? = null,
    val bpmSamples: Int = 0,
    val energyMean: Float? = null,
    val energySamples: Int = 0,
    val moodAffinity: Map<String, Float> = emptyMap(),
    val instrumentationAffinity: Map<String, Float> = emptyMap(),
    val vocalAffinity: Map<String, Float> = emptyMap(),
    val rhythmAffinity: Map<String, Float> = emptyMap(),
    val productionAffinity: Map<String, Float> = emptyMap(),
    val playCounts: Map<String, Int> = emptyMap(),
    val skipCounts: Map<String, Int> = emptyMap(),
    val earlySkipCounts: Map<String, Int> = emptyMap(),
    val completionCounts: Map<String, Int> = emptyMap(),
    val lastUpdatedMs: Long = 0L,
) {
    val explicitLikedIds: Set<String> get() = likedTrackIds
    val explicitDislikedIds: Set<String> get() = dislikedTrackIds
}

/** One recent entry of the short-term session, used for sonic continuity. */
data class ElSessionTrack(
    val trackId: String,
    val artistKeys: List<String>,
    val genres: Map<String, Float>,
    val energy: Float?,
    val sonic: ElSonicProfile,
    val role: ElTrackRole? = null,
    val discoveryKind: ElDiscoveryKind? = null,
    val fromEl: Boolean = false,
    val playedAtMs: Long = 0L,
)

/** Short-term listening-session state. It never rewrites the long-term profile on its own. */
data class ElSessionProfile(
    val recentTracks: List<ElSessionTrack> = emptyList(),
    val recentTrackIds: List<String> = emptyList(),
    val recentArtistKeys: List<String> = emptyList(),
    val recentSkips: List<String> = emptyList(),
    val recentLikes: List<String> = emptyList(),
    val recentDislikes: List<String> = emptyList(),
    val recentDiscoveries: List<String> = emptyList(),
    val directionGenres: Map<String, Float> = emptyMap(),
    val energy: Float? = null,
    val explorationTendency: Float = 0f,
    val tracksPlayed: Int = 0,
    val tracksSinceFavouriteAnchor: Int = 0,
    val recentRoles: List<ElTrackRole> = emptyList(),
    val lastUpdatedMs: Long = 0L,
)

/** Contextual feedback kinds. Explicit signals and implicit listening behaviour stay distinct. */
enum class ElFeedbackKind {
    LIKE,
    DISLIKE,
    SKIP,
    REPLAY,
    MANUAL_SELECT,
    COMPLETE,
    EARLY_SKIP,
    LATE_SKIP,
    PARTIAL_LISTEN,
}

data class ElFeedbackEvent(
    val trackId: String,
    val kind: ElFeedbackKind,
    val track: ElTrack? = null,
    val playedMs: Long = 0L,
    val durationMs: Long = 0L,
    /** True when the track was proposed by EL and the listener skipped it. */
    val fromEl: Boolean = false,
    /** Discovery category of the track when it was proposed, for contextual skip notes. */
    val discoveryKind: ElDiscoveryKind? = null,
    val timestampMs: Long = 0L,
)

enum class ElQueueSource { EL, MANUAL }

/** One committed queue entry. Manual entries are never deleted by EL. */
data class ElQueueEntry(
    val track: ElTrack,
    val source: ElQueueSource,
    val role: ElTrackRole? = null,
    val discoveryKind: ElDiscoveryKind? = null,
    val score: Float = 0f,
    val reason: String = "",
    val insertedAtMs: Long = 0L,
)

/** Queue categories: current, EL-injected entries, manual entries. Uncommitted candidates stay outside. */
data class ElQueueState(
    val current: ElTrack? = null,
    val elUpcoming: List<ElQueueEntry> = emptyList(),
    val manualUpcoming: List<ElQueueEntry> = emptyList(),
) {
    /**
     * Playback order. While EL is active, EL-injected tracks take priority over manual entries.
     * When EL is disabled, C⁰'s normal manual-first queue behaviour applies.
     */
    fun playbackOrder(elActive: Boolean): List<ElQueueEntry> =
        if (elActive) elUpcoming + manualUpcoming else manualUpcoming + elUpcoming

    fun allUpcomingIds(): Set<String> =
        (elUpcoming + manualUpcoming).mapTo(HashSet()) { it.track.id }
}

/** Complete persisted EL state. Small on purpose: bounded recent lists and small maps. */
data class ElPersistedState(
    val active: Boolean = false,
    val discoveryLevel: Int = 50,
    val tasteProfile: ElTasteProfile = ElTasteProfile(),
    val sessionProfile: ElSessionProfile = ElSessionProfile(),
    val queue: ElQueueState = ElQueueState(),
    val voiceSettings: ElVoiceSettings = ElVoiceSettings(),
    val weights: ElWeights = ElWeights(),
)

data class ElReplenishResult(
    val added: List<ElQueueEntry>,
    val queue: ElQueueState,
    val reassessed: Boolean,
    val skippedReason: String? = null,
)
