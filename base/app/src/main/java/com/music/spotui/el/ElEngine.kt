package com.music.spotui.el

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Role a track plays inside an El continuous radio session. */
enum class ElTrackRole {
    FAVOURITE,
    REDISCOVERY,
    DISCOVERY,
    BRIDGE,
}

enum class ElBpmSource {
    EMBEDDED_METADATA,
    PROVIDER_METADATA,
    LOCAL_ANALYSIS,
    CACHED_ANALYSIS,
    UNAVAILABLE,
}

data class ElBpmInfo(
    val bpm: Float?,
    val confidence: Float = 0f,
    val source: ElBpmSource = ElBpmSource.UNAVAILABLE,
)

/**
 * Song-level representation used by the El Engine.
 * Track-level genres and sonic attributes are always prioritized over artist-level tags.
 */
data class ElTrack(
    val id: String,
    val title: String,
    val artist: String,
    val genres: Map<String, Float> = emptyMap(),
    val energy: Float = 0.5f,
    val valence: Float = 0.5f,
    val electronicRatio: Float = 0.5f,
    val bpmInfo: ElBpmInfo = ElBpmInfo(null),
    val preferenceScore: Float = 0.5f, // 0..1 combined lifetime/recent/like/finish score
    val noveltyScore: Float = 0.5f,    // 0 = deeply familiar, 1 = completely unheard
    val playCount: Int = 0,
    val lastPlayedMs: Long = 0L,
    val isFavourite: Boolean = false,
)

data class ElScoreWeights(
    val sonicSimilarity: Float = 0.25f,
    val listenerPreference: Float = 0.20f,
    val sessionCoherence: Float = 0.15f,
    val discoveryCompatibility: Float = 0.15f,
    val energyCompatibility: Float = 0.10f,
    val bpmCompatibility: Float = 0.10f,
    val genreCompatibility: Float = 0.05f,
)

data class ElScoreBreakdown(
    val total: Float,
    val sonic: Float,
    val preference: Float,
    val session: Float,
    val discovery: Float,
    val energy: Float,
    val bpm: Float,
    val genre: Float,
    val role: ElTrackRole,
)

data class ElScoredCandidate(
    val track: ElTrack,
    val score: ElScoreBreakdown,
)

enum class ElCommentaryCategory {
    TRACK_INTRO,
    REDISCOVERY,
    GENRE_TRANSITION,
    DISCOVERY,
    SESSION_COMMENTARY,
    FAMILIARITY_ADJUSTMENT,
}

data class ElCommentaryPrompt(
    val category: ElCommentaryCategory,
    val line: String,
)

/**
 * Lightweight, local-first El DJ algorithm for Ensemble Carbon Zero (C₀).
 *
 * Combines:
 * - Familiarity anchors (every 5–7 songs with cooldown rotation)
 * - Song-level multi-genre & sonic distance scoring
 * - Adaptive BPM compatibility (including half/double-time)
 * - Dual-context vibe preservation (local + session)
 * - Contextual DJ commentary scheduling (every 3–5 songs)
 */
class ElEngine(
    private val baseWeights: ElScoreWeights = ElScoreWeights(),
) {
    private val playedOrder = mutableListOf<String>()
    private val sessionSkips = mutableMapOf<String, Int>()
    private val recentCommentary = ArrayDeque<String>()
    private var tracksSinceAnchor = 0
    private var nextAnchorInterval = 6
    private var tracksSinceCommentary = 0
    private var nextCommentaryInterval = 4

    /** Decide which role the next track should fill based on anchor cadence and discovery level. */
    fun nextTrackRole(discoveryLevel: Float, needsBridge: Boolean = false): ElTrackRole {
        if (needsBridge) return ElTrackRole.BRIDGE
        if (tracksSinceAnchor >= nextAnchorInterval) {
            return ElTrackRole.FAVOURITE
        }
        val d = discoveryLevel.coerceIn(0f, 1f)
        return when {
            d < 0.35f -> ElTrackRole.REDISCOVERY
            d < 0.65f -> if (tracksSinceAnchor % 2 == 0) ElTrackRole.REDISCOVERY else ElTrackRole.DISCOVERY
            else -> ElTrackRole.DISCOVERY
        }
    }

    /** Record a track being queued/played to maintain cooldowns and anchor cadence. */
    fun recordPlayed(track: ElTrack, role: ElTrackRole) {
        playedOrder.add(track.id)
        if (role == ElTrackRole.FAVOURITE) {
            tracksSinceAnchor = 0
            nextAnchorInterval = 5 + (playedOrder.size % 3) // rotates 5, 6, 7
        } else {
            tracksSinceAnchor++
        }
        tracksSinceCommentary++
    }

    /** Temporary session skip (influences current session without erasing long-term taste). */
    fun recordSkip(trackId: String) {
        sessionSkips[trackId] = (sessionSkips[trackId] ?: 0) + 1
    }

    /** Weighted cosine similarity between two song-level multi-genre maps. */
    fun genreSimilarity(a: Map<String, Float>, b: Map<String, Float>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0.5f
        val keys = a.keys + b.keys
        var dot = 0f
        var normA = 0f
        var normB = 0f
        for (k in keys) {
            val va = a[k] ?: 0f
            val vb = b[k] ?: 0f
            dot += va * vb
            normA += va * va
            normB += vb * vb
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom <= 1e-6f) 0f else (dot / denom).coerceIn(0f, 1f)
    }

    /**
     * Adaptive BPM compatibility including half-time / double-time matching.
     * Returns 0.5f (neutral) when BPM data is unavailable or unreliable.
     */
    fun bpmCompatibility(current: ElBpmInfo, candidate: ElBpmInfo): Float {
        val a = current.bpm ?: return 0.5f
        val b = candidate.bpm ?: return 0.5f
        if (a <= 0f || b <= 0f || current.confidence < 0.25f || candidate.confidence < 0.25f) {
            return 0.5f
        }
        val directDiff = abs(a - b)
        val halfDiff = abs(a - b * 0.5f)
        val doubleDiff = abs(a - b * 2f)
        val bestDiff = min(directDiff, min(halfDiff, doubleDiff))
        val rawScore = when {
            bestDiff <= 4f -> 1.0f
            bestDiff <= 10f -> 0.85f
            bestDiff <= 20f -> 0.65f
            bestDiff <= 35f -> 0.40f
            else -> 0.15f
        }
        val conf = min(current.confidence, candidate.confidence).coerceIn(0f, 1f)
        return (0.5f * (1f - conf)) + (rawScore * conf)
    }

    /** Evaluate a candidate against local context, session context, and discovery level. */
    fun scoreCandidate(
        candidate: ElTrack,
        currentTrack: ElTrack,
        sessionGenres: Map<String, Float>,
        sessionEnergy: Float,
        discoveryLevel: Float,
        role: ElTrackRole,
    ): ElScoredCandidate {
        val d = discoveryLevel.coerceIn(0f, 1f)
        val genreSim = genreSimilarity(currentTrack.genres, candidate.genres)
        val sessionGenreSim = genreSimilarity(sessionGenres, candidate.genres)

        val energyCompat = (1f - abs(currentTrack.energy - candidate.energy)).coerceIn(0f, 1f)
        val sessionEnergyCompat = (1f - abs(sessionEnergy - candidate.energy)).coerceIn(0f, 1f)
        val valenceCompat = (1f - abs(currentTrack.valence - candidate.valence)).coerceIn(0f, 1f)
        val electronicCompat = (1f - abs(currentTrack.electronicRatio - candidate.electronicRatio)).coerceIn(0f, 1f)

        val sonicSim = (0.4f * genreSim + 0.25f * energyCompat + 0.2f * valenceCompat + 0.15f * electronicCompat)
        val sessionCoherence = (0.6f * sessionGenreSim + 0.4f * sessionEnergyCompat)
        val bpmCompat = bpmCompatibility(currentTrack.bpmInfo, candidate.bpmInfo)

        // Discovery compatibility: novelty is separate from sonic distance.
        val targetNovelty = when (role) {
            ElTrackRole.FAVOURITE -> 0.1f
            ElTrackRole.REDISCOVERY -> 0.35f
            ElTrackRole.BRIDGE -> 0.5f
            ElTrackRole.DISCOVERY -> (0.5f + 0.5f * d).coerceIn(0f, 1f)
        }
        val discoveryCompat = (1f - abs(candidate.noveltyScore - targetNovelty)).coerceIn(0f, 1f)

        // Dynamic weight adjustments
        val bpmScale = if (currentTrack.bpmInfo.bpm != null && candidate.bpmInfo.bpm != null) {
            min(currentTrack.bpmInfo.confidence, candidate.bpmInfo.confidence).coerceIn(0.2f, 1f)
        } else {
            0.2f
        }
        val wSonic = baseWeights.sonicSimilarity
        val wPref = baseWeights.listenerPreference * (1.25f - 0.5f * d)
        val wSession = baseWeights.sessionCoherence
        val wDisc = baseWeights.discoveryCompatibility * (0.6f + 0.8f * d)
        val wEnergy = baseWeights.energyCompatibility
        val wBpm = baseWeights.bpmCompatibility * bpmScale
        val wGenre = baseWeights.genreCompatibility

        val totalWeight = max(0.01f, wSonic + wPref + wSession + wDisc + wEnergy + wBpm + wGenre)
        var total = (
            sonicSim * wSonic +
                candidate.preferenceScore * wPref +
                sessionCoherence * wSession +
                discoveryCompat * wDisc +
                energyCompat * wEnergy +
                bpmCompat * wBpm +
                genreSim * wGenre
            ) / totalWeight

        // Cooldown penalty for recently played tracks
        val recentIdx = playedOrder.lastIndexOf(candidate.id)
        if (recentIdx >= 0) {
            val ago = playedOrder.size - recentIdx
            if (ago <= 10) total *= (0.3f + 0.06f * ago)
        }
        // Session skip penalty
        val skips = sessionSkips[candidate.id] ?: 0
        if (skips > 0) total *= max(0.15f, 1f - 0.35f * skips)

        return ElScoredCandidate(
            track = candidate,
            score = ElScoreBreakdown(
                total = total.coerceIn(0f, 1f),
                sonic = sonicSim,
                preference = candidate.preferenceScore,
                session = sessionCoherence,
                discovery = discoveryCompat,
                energy = energyCompat,
                bpm = bpmCompat,
                genre = genreSim,
                role = role,
            ),
        )
    }

    /** Optionally produce a short, non-repetitive contextual DJ line every 3–5 songs. */
    fun maybeSpeak(
        role: ElTrackRole,
        discoveryChanged: Boolean = false,
        enabled: Boolean = true,
    ): ElCommentaryPrompt? {
        if (!enabled) return null
        if (!discoveryChanged && tracksSinceCommentary < nextCommentaryInterval) return null

        val category = when {
            discoveryChanged -> ElCommentaryCategory.FAMILIARITY_ADJUSTMENT
            role == ElTrackRole.FAVOURITE -> ElCommentaryCategory.TRACK_INTRO
            role == ElTrackRole.REDISCOVERY -> ElCommentaryCategory.REDISCOVERY
            role == ElTrackRole.BRIDGE -> ElCommentaryCategory.GENRE_TRANSITION
            role == ElTrackRole.DISCOVERY -> ElCommentaryCategory.DISCOVERY
            else -> ElCommentaryCategory.SESSION_COMMENTARY
        }

        val pool = when (category) {
            ElCommentaryCategory.TRACK_INTRO -> listOf(
                "You know this one. Let's bring it back.",
                "Keeping it familiar for a minute with a favourite.",
            )
            ElCommentaryCategory.REDISCOVERY -> listOf(
                "Here's one you haven't spun in a while.",
                "Pulling something back from your rotation.",
            )
            ElCommentaryCategory.GENRE_TRANSITION -> listOf(
                "Shifting the sound a little, same energy though.",
                "Let's take a smooth turn here.",
            )
            ElCommentaryCategory.DISCOVERY -> listOf(
                "A little something new for you. I think this fits the vibe.",
                "Trying something fresh that stays right in the pocket.",
            )
            ElCommentaryCategory.FAMILIARITY_ADJUSTMENT -> listOf(
                "Got it — adjusting how far we wander.",
                "Dialing in the mix just how you like it.",
            )
            ElCommentaryCategory.SESSION_COMMENTARY -> listOf(
                "Keeping this late-night energy rolling.",
            )
        }

        val line = pool.firstOrNull { it !in recentCommentary } ?: pool.first()
        recentCommentary.addLast(line)
        while (recentCommentary.size > 6) recentCommentary.removeFirst()

        tracksSinceCommentary = 0
        nextCommentaryInterval = 3 + (playedOrder.size % 3) // rotates 3, 4, 5
        return ElCommentaryPrompt(category, line)
    }
}
