/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/** A listener's set-level direction. Energy is a relative 0..1 estimate, not a genre label. */
enum class DjVibe(
    val targetEnergy: Double,
    val targetBpm: Double,
    private val startEnergy: Double = targetEnergy,
    private val startBpm: Double = targetBpm,
) {
    CHILL(targetEnergy = 0.24, targetBpm = 88.0),
    WORKOUT(targetEnergy = 0.86, targetBpm = 132.0),
    ASCEND(targetEnergy = 0.90, targetBpm = 128.0, startEnergy = 0.22, startBpm = 88.0),
    DESCEND(targetEnergy = 0.22, targetBpm = 88.0, startEnergy = 0.90, startBpm = 128.0),
    NIGHT_DRIVE(targetEnergy = 0.48, targetBpm = 108.0),
    PARTY(targetEnergy = 0.82, targetBpm = 124.0),

    /** Kept for existing planner callers/tests; Zeek's selector now presents the six modes above. */
    GROOVE(targetEnergy = 0.55, targetBpm = 116.0),
    PEAK(targetEnergy = 0.86, targetBpm = 128.0),
    WIND_DOWN(targetEnergy = 0.36, targetBpm = 88.0);

    fun energyAt(progress: Double): Double = interpolate(startEnergy, targetEnergy, progress)
    fun bpmAt(progress: Double): Double = interpolate(startBpm, targetBpm, progress)

    val displayName: String
        get() = when (this) {
            CHILL -> "Chill"
            WORKOUT -> "Workout"
            ASCEND -> "Ascend"
            DESCEND -> "Descend"
            NIGHT_DRIVE -> "Night drive"
            PARTY -> "Party"
            GROOVE -> "Groove"
            PEAK -> "Peak"
            WIND_DOWN -> "Wind down"
        }

    companion object {
        val zeekModes = listOf(CHILL, WORKOUT, ASCEND, DESCEND, NIGHT_DRIVE, PARTY)
    }
}

private fun interpolate(start: Double, end: Double, progress: Double): Double {
    val t = progress.coerceIn(0.0, 1.0)
    // Smoothstep spreads a gradual mode's change across the full set instead of jumping early.
    val smooth = t * t * (3.0 - 2.0 * t)
    return start + (end - start) * smooth
}

/** Coarse genre-only energy hints; these are discovery heuristics, never audio-analysis claims. */
private fun genreEnergyHint(genre: String): Double? {
    val value = genre.lowercase().replace('-', ' ').replace('_', ' ')
    val low = listOf("ambient", "chill", "downtempo", "lo fi", "acoustic", "folk", "sleep", "lounge", "mellow", "new age")
    val high = listOf("dance", "edm", "house", "techno", "hardstyle", "metal", "punk", "hard rock", "drum and bass", "trance", "workout", "reggaeton", "afrobeats", "rap", "hip hop")
    val middle = listOf("pop", "indie", "soul", "funk", "jazz", "alternative", "r&b", "synth")
    return when {
        low.any(value::contains) -> 0.20
        high.any(value::contains) -> 0.84
        middle.any(value::contains) -> 0.52
        else -> null
    }
}

private fun DjVibe.genreFit(genres: Set<String>, progress: Double): Double? {
    if (genres.isEmpty()) return null
    val terms = when (this) {
        DjVibe.CHILL -> listOf("ambient", "chill", "downtempo", "lo fi", "acoustic", "folk", "lounge", "mellow")
        DjVibe.WORKOUT -> listOf("workout", "dance", "edm", "hardstyle", "metal", "punk", "drum and bass", "trance", "rap")
        DjVibe.ASCEND, DjVibe.DESCEND -> emptyList()
        DjVibe.NIGHT_DRIVE -> listOf("synthwave", "synth pop", "darkwave", "trip hop", "dream pop", "deep house", "post punk")
        DjVibe.PARTY -> listOf("party", "dance", "edm", "house", "disco", "reggaeton", "afrobeats", "hip hop", "funk")
        DjVibe.GROOVE -> listOf("funk", "soul", "disco", "r&b", "groove")
        DjVibe.PEAK -> listOf("dance", "edm", "house", "metal", "punk", "trance")
        DjVibe.WIND_DOWN -> listOf("ambient", "chill", "downtempo", "acoustic", "folk", "lounge")
    }
    val normalized = genres.map { it.lowercase().replace('-', ' ').replace('_', ' ') }
    val hintedEnergy = normalized.mapNotNull(::genreEnergyHint)
    val energyFit = hintedEnergy.takeIf { it.isNotEmpty() }
        ?.map { (1.0 - kotlin.math.abs(it - energyAt(progress))).coerceIn(0.0, 1.0) }
        ?.average()
    val explicitMoodFit = if (terms.any { term -> normalized.any { term in it } }) 0.96 else null
    return listOfNotNull(energyFit, explicitMoodFit).maxOrNull()
}

/** Spotify's Web Player audio is not available to the local analyzer; its tracks remain handoffs. */
enum class DjTrackSource { LOCAL_AUDIO, SPOTIFY_STREAM }

enum class DjTransitionCapability { LOCAL_AUTOMIX_ELIGIBLE, SPOTIFY_HANDOFF }

/**
 * Features the DJ can use for a candidate. BPM/key must come from audio the app can analyze.
 * [energy] is a normalized 0..1 estimate; callers may also pass a user-provided hint for a Spotify
 * track, but must not present that as measured audio analysis.
 */
data class DjTrackCandidate(
    val id: String,
    val title: String,
    val artist: String,
    val source: DjTrackSource,
    val energy: Double? = null,
    val bpm: Double? = null,
    /** 0..23, matching TrackAnalysis.key; null means unknown. */
    val key: Int? = null,
    /** True only when the source explicitly verified this tempo; analyzer estimates remain false. */
    val bpmVerified: Boolean = false,
    val artistIds: Set<String> = emptySet(),
    val genres: Set<String> = emptySet(),
    /** Optional related-artist/catalogue affinity, 0..1; absent means unknown, not dissimilar. */
    val artistAffinity: Double? = null,
) {
    init {
        require(id.isNotBlank()) { "track id must not be blank" }
        require(energy == null || (energy.isFinite() && energy in 0.0..1.0)) { "energy must be in 0..1" }
        require(bpm == null || (bpm.isFinite() && bpm > 0.0)) { "BPM must be positive" }
        require(bpm != null || !bpmVerified) { "cannot verify an unavailable BPM" }
        require(key == null || key in 0..23) { "key must be in 0..23" }
        require(artistAffinity == null || (artistAffinity.isFinite() && artistAffinity in 0.0..1.0)) { "artist affinity must be in 0..1" }
        require(source == DjTrackSource.LOCAL_AUDIO || (bpm == null && key == null)) {
            "Spotify audio features are not available to the local analyzer"
        }
    }
}

/** Explicit listener signals, kept locally. Artist and genre ids are normalized by the caller. */
data class ZeekFeedback(
    val likedTracks: Set<String> = emptySet(),
    val dislikedTracks: Set<String> = emptySet(),
    val likedArtists: Set<String> = emptySet(),
    val dislikedArtists: Set<String> = emptySet(),
    val likedGenres: Set<String> = emptySet(),
    val dislikedGenres: Set<String> = emptySet(),
)

data class DjRecommendation(
    val track: DjTrackCandidate,
    /** 0..1; only comparable for candidates scored in the same request. */
    val score: Double,
    val capability: DjTransitionCapability,
    /** Short, user-facing reasons; Spotify recommendations explicitly disclose unknown audio features. */
    val reasons: List<String>,
)

/**
 * Ranks the unplayed candidates supplied by the caller. This is the local DJ's *selection* layer;
 * the existing AutoMix analyzer and playback decks remain responsible for analysis and transitions.
 * Spotify tracks can appear in the set, but their unavailable audio features are never fabricated:
 * the planner uses catalogue genres, artist affinity and listener feedback, then requires a normal
 * player handoff rather than AutoMix.
 */
object DjSetPlanner {
    /**
     * @param current the track currently playing, if known
     * @param candidates eligible tracks from the user's queue/library; never fetches recommendations
     * @param alreadyPlayed ids to avoid repeating during this DJ session
     * @param recentEnergy recent measured values, oldest first, used to soften energy changes
     * @param modeProgress position through the set, 0..1; drives gradual Ascend/Descend profiles
     */
    fun rankNext(
        current: DjTrackCandidate?,
        candidates: List<DjTrackCandidate>,
        vibe: DjVibe,
        alreadyPlayed: Set<String> = emptySet(),
        recentEnergy: List<Double> = emptyList(),
        recentArtistIds: Set<String> = emptySet(),
        feedback: ZeekFeedback = ZeekFeedback(),
        mixItUp: Boolean = false,
        modeProgress: Double = 1.0,
    ): List<DjRecommendation> {
        val targetEnergy = vibe.energyAt(modeProgress)
        val targetBpm = vibe.bpmAt(modeProgress)
        val history = (recentEnergy + listOfNotNull(current?.energy))
            .filter { it.isFinite() }.map { it.coerceIn(0.0, 1.0) }.takeLast(HISTORY_WINDOW)
        val referenceEnergy = history.lastOrNull() ?: current?.energy
        val recentMean = history.takeLast(3).takeIf { it.isNotEmpty() }?.average()
        val seen = HashSet<String>()
        val eligible = candidates.filter { it.id !in alreadyPlayed && seen.add(it.id) }

        return eligible.map { candidate ->
            val reasons = mutableListOf<String>()
            val parts = mutableListOf<Pair<Double, Double>>() // score, weight

            candidate.energy?.let { energy ->
                val targetFit = (1.0 - abs(energy - targetEnergy)).coerceIn(0.0, 1.0)
                parts += targetFit to 0.35
                reasons += when {
                    abs(energy - targetEnergy) < 0.14 -> "fits the ${vibe.displayName.lowercase()} energy"
                    referenceEnergy != null && abs(energy - targetEnergy) < abs(referenceEnergy - targetEnergy) -> "moves toward the ${vibe.displayName.lowercase()} energy"
                    else -> "keeps the set near the ${vibe.displayName.lowercase()} energy"
                }
                if (recentMean != null) {
                    val smoothness = (1.0 - abs(energy - recentMean)).coerceIn(0.0, 1.0)
                    parts += smoothness to 0.33
                }
                if (referenceEnergy != null) {
                    val direction = (targetEnergy - referenceEnergy).compareTo(0.0)
                    val stepToward = if (direction == 0) 0.5 else (direction * (energy - referenceEnergy) / MAX_ENERGY_STEP).coerceIn(0.0, 1.0)
                    parts += stepToward to 0.07
                }
            }

            candidate.bpm?.let { bpm ->
                val priorBpm = current?.bpm
                val continuity = if (priorBpm != null) tempoFit(priorBpm, bpm) else 0.5
                val vibeTempo = tempoFit(targetBpm, bpm)
                parts += continuity to 0.15
                parts += vibeTempo to 0.06
                val evidence = if (candidate.bpmVerified) "verified" else "estimated"
                reasons += if (priorBpm != null && continuity >= 0.78)
                    "tempo sits close to the current track (${bpm.toInt()} BPM, $evidence)"
                else "tempo suits the ${vibe.displayName.lowercase()} set (${bpm.toInt()} BPM, $evidence)"
            }

            val priorKey = current?.key
            if (candidate.key != null && priorKey != null) {
                val harmonicFit = (1.0 - keyDistance(candidate.key, priorKey) / 2.0).coerceIn(0.0, 1.0)
                parts += harmonicFit to 0.12
                if (harmonicFit >= 0.9) reasons += "harmonically compatible"
            }

            candidate.artistAffinity?.let { affinity ->
                parts += affinity to if (mixItUp) 0.04 else 0.10
                if (affinity >= 0.65) reasons += "artist connection"
            }
            val currentArtists = current?.artistIds.orEmpty()
            if (currentArtists.isNotEmpty() && candidate.artistIds.isNotEmpty()) {
                val overlap = currentArtists.intersect(candidate.artistIds).size.toDouble() / currentArtists.union(candidate.artistIds).size
                parts += overlap to 0.08
            }
            val currentGenres = current?.genres.orEmpty().map { it.lowercase() }.toSet()
            val candidateGenres = candidate.genres.map { it.lowercase() }.toSet()
            vibe.genreFit(candidateGenres, modeProgress)?.let { fit ->
                parts += fit to 0.18
                reasons += "artist genre hints suit the ${vibe.displayName.lowercase()} mood"
            }
            if (currentGenres.isNotEmpty() && candidateGenres.isNotEmpty()) {
                val overlap = currentGenres.intersect(candidateGenres).size.toDouble() / currentGenres.union(candidateGenres).size
                parts += overlap to if (mixItUp) 0.03 else 0.10
                if (overlap >= 0.5) reasons += "shares a genre with what's playing"
            }

            feedbackFit(setOf(candidate.id), feedback.likedTracks, feedback.dislikedTracks)?.let { parts += it to 0.22 }
            feedbackFit(candidate.artistIds, feedback.likedArtists, feedback.dislikedArtists)?.let { parts += it to 0.12 }
            feedbackFit(candidateGenres, feedback.likedGenres.map { it.lowercase() }.toSet(), feedback.dislikedGenres.map { it.lowercase() }.toSet())?.let { parts += it to 0.10 }
            if (candidate.id in feedback.likedTracks) reasons += "you've liked this track before"
            if (candidate.id in feedback.dislikedTracks) reasons += "you've downvoted this track before"
            if (candidate.artistIds.any { it in feedback.dislikedArtists }) reasons += "artist feedback applied"

            // Missing measurements are unknown, not evidence of a bad fit. Normalize by available
            // weights so Spotify candidates can still rank on metadata or listener feedback.
            val weight = parts.sumOf { it.second }
            val baseScore = if (weight > 0.0) parts.sumOf { it.first * it.second } / weight else UNKNOWN_FEATURE_SCORE
            val recentArtistPenalty = when {
                candidate.artistIds.intersect(recentArtistIds).isEmpty() -> 0.0
                mixItUp -> 0.24
                else -> 0.10
            }
            if (recentArtistPenalty > 0.0) reasons += "variety: artist heard recently"
            val score = (baseScore - recentArtistPenalty).coerceIn(0.0, 1.0)
            if (candidate.source == DjTrackSource.SPOTIFY_STREAM) {
                reasons += "Spotify audio is not locally analyzed; playback will hand off normally"
            }
            if (reasons.isEmpty()) reasons += "no audio profile yet; kept as an unscored option"

            DjRecommendation(
                track = candidate,
                score = score,
                capability = if (candidate.source == DjTrackSource.SPOTIFY_STREAM || current?.source == DjTrackSource.SPOTIFY_STREAM)
                    DjTransitionCapability.SPOTIFY_HANDOFF else DjTransitionCapability.LOCAL_AUTOMIX_ELIGIBLE,
                reasons = reasons,
            )
        }.sortedWith(compareByDescending<DjRecommendation> { it.score }.thenBy { it.track.id })
    }

    private fun feedbackFit(ids: Set<String>, liked: Set<String>, disliked: Set<String>): Double? {
        if (ids.isEmpty()) return null
        val positive = ids.intersect(liked).size
        val negative = ids.intersect(disliked).size
        if (positive == 0 && negative == 0) return null
        return (0.5 + (positive - negative).toDouble() / (2.0 * ids.size)).coerceIn(0.0, 1.0)
    }

    private fun tempoFit(a: Double, b: Double): Double {
        if (!a.isFinite() || !b.isFinite() || a <= 0.0 || b <= 0.0) return 0.0
        val octaveAwareDistance = listOf(0.5, 1.0, 2.0).minOf { ratio -> abs(ln(a / (b * ratio))) }
        return exp(-3.2 * octaveAwareDistance).coerceIn(0.0, 1.0)
    }

    /** Same/neighbouring Camelot keys score as compatible, two steps as near, others as distant. */
    private fun keyDistance(a: Int, b: Int): Double {
        val (na, la) = MixPlanner.camelot(a)
        val (nb, lb) = MixPlanner.camelot(b)
        val distance = minOf(Math.floorMod(na - nb, 12), Math.floorMod(nb - na, 12)) + if (la != lb) 1 else 0
        return when {
            distance <= 1 -> 0.0
            distance == 2 -> 1.0
            else -> 2.0
        }
    }

    private const val HISTORY_WINDOW = 6
    private const val MAX_ENERGY_STEP = 0.35
    private const val UNKNOWN_FEATURE_SCORE = 0.5
}
