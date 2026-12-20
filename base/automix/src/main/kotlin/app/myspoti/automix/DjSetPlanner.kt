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

    /** Steady mode a gradual ramp hands off to once it completes, or null for steady modes. */
    val settledVibe: DjVibe?
        get() = when (this) {
            ASCEND -> WORKOUT
            DESCEND -> CHILL
            else -> null
        }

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

/**
 * Compound-first, word-boundary-aware genre energy hints.
 * Specific subgenres (e.g. "deep house", "lo fi hip hop", "bedroom pop") are checked before
 * coarse parent tokens ("house", "hip hop", "pop") so a mellow subgenre never scores as peak EDM.
 * These are discovery heuristics, never audio-analysis claims.
 */
private val COMPOUND_LOW_GENRES = listOf(
    "lo fi hip hop", "lofi hip hop", "chillhop", "chill rap", "ambient techno", "ambient pop",
    "dream pop", "bedroom pop", "deep house", "soft rock", "acoustic rock", "piano jazz",
    "smooth jazz", "bossa nova", "neo soul", "alt r&b", "slowcore", "quiet storm",
)
private val COMPOUND_MID_GENRES = listOf(
    "post rock", "alt rock", "alternative rock", "indie rock", "city pop", "electro swing",
    "synth pop", "synthwave", "darkwave", "trip hop", "post punk", "shoegaze", "grunge", "afro soul",
)
private val LOW_GENRE_TOKENS = listOf(
    "ambient", "chill", "downtempo", "lo fi", "lofi", "acoustic", "folk", "sleep", "lounge",
    "mellow", "new age", "classical", "soundtrack", "instrumental", "meditation", "singer songwriter",
)
private val HIGH_GENRE_TOKENS = listOf(
    "dance", "edm", "house", "techno", "hardstyle", "metal", "punk", "hard rock", "drum and bass",
    "dnb", "dubstep", "trance", "workout", "reggaeton", "afrobeats", "amapiano", "rap", "hip hop",
    "trap", "drill", "phonk", "garage", "hardcore", "electronic dance",
)
private val MID_GENRE_TOKENS = listOf(
    "pop", "indie", "soul", "funk", "jazz", "alternative", "r&b", "rnb", "synth", "gospel",
    "k pop", "kpop", "disco", "rock", "blues", "reggae", "latin", "afro pop", "afropop",
)

private fun normalizeGenre(genre: String): String =
    genre.lowercase().replace('-', ' ').replace('_', ' ').replace(Regex("\\s+"), " ").trim()

private fun containsPhrase(text: String, phrase: String): Boolean {
    if (text == phrase) return true
    val paddedText = " $text "
    val paddedPhrase = " $phrase "
    return paddedText.contains(paddedPhrase)
}

internal fun genreEnergyHint(genre: String): Double? {
    val value = normalizeGenre(genre)
    if (value.isEmpty()) return null
    return when {
        COMPOUND_LOW_GENRES.any { containsPhrase(value, it) } -> 0.28
        COMPOUND_MID_GENRES.any { containsPhrase(value, it) } -> 0.50
        LOW_GENRE_TOKENS.any { containsPhrase(value, it) } -> 0.20
        HIGH_GENRE_TOKENS.any { containsPhrase(value, it) } -> 0.84
        MID_GENRE_TOKENS.any { containsPhrase(value, it) } -> 0.52
        else -> null
    }
}

private fun DjVibe.genreFit(genres: Set<String>, progress: Double): Double? {
    if (genres.isEmpty()) return null
    val terms = when (this) {
        DjVibe.CHILL -> listOf("ambient", "chill", "downtempo", "lo fi", "lofi", "chillhop", "acoustic", "folk", "lounge", "mellow", "bossa nova", "classical", "dream pop", "bedroom pop")
        DjVibe.WORKOUT -> listOf("workout", "dance", "edm", "hardstyle", "metal", "punk", "drum and bass", "dnb", "dubstep", "trance", "rap", "trap", "drill", "phonk")
        DjVibe.ASCEND, DjVibe.DESCEND -> emptyList()
        DjVibe.NIGHT_DRIVE -> listOf("synthwave", "synth pop", "darkwave", "trip hop", "dream pop", "deep house", "post punk", "shoegaze", "city pop", "neo soul", "alt r&b")
        DjVibe.PARTY -> listOf("party", "dance", "edm", "house", "disco", "reggaeton", "afrobeats", "amapiano", "hip hop", "funk", "k pop")
        DjVibe.GROOVE -> listOf("funk", "soul", "neo soul", "disco", "r&b", "groove", "city pop")
        DjVibe.PEAK -> listOf("dance", "edm", "house", "metal", "punk", "trance", "dubstep", "dnb")
        DjVibe.WIND_DOWN -> listOf("ambient", "chill", "downtempo", "acoustic", "folk", "lounge", "classical")
    }
    val normalized = genres.map(::normalizeGenre).filter(String::isNotEmpty)
    val hintedEnergy = normalized.mapNotNull(::genreEnergyHint)
    val energyFit = hintedEnergy.takeIf { it.isNotEmpty() }
        ?.map { (1.0 - abs(it - energyAt(progress))).coerceIn(0.0, 1.0) }
        ?.average()
    val explicitMoodFit = if (terms.any { term -> normalized.any { containsPhrase(it, term) } }) 0.94 else null
    return listOfNotNull(energyFit, explicitMoodFit).maxOrNull()
}

/** Mood alignment score using ReccoBeats/GetSongBPM audio features (danceability, valence, acousticness). */
private fun DjVibe.moodFeatureFit(
    danceability: Double?,
    valence: Double?,
    acousticness: Double?,
): Double? {
    val scores = mutableListOf<Double>()
    when (this) {
        DjVibe.CHILL, DjVibe.WIND_DOWN -> {
            acousticness?.let { scores += it }
            danceability?.let { scores += (1.0 - abs(it - 0.40)).coerceIn(0.0, 1.0) }
            valence?.let { scores += (1.0 - abs(it - 0.42)).coerceIn(0.0, 1.0) }
        }
        DjVibe.PARTY -> {
            danceability?.let { scores += it }
            valence?.let { scores += (0.35 + 0.65 * it).coerceIn(0.0, 1.0) }
            acousticness?.let { scores += (1.0 - it).coerceIn(0.0, 1.0) }
        }
        DjVibe.WORKOUT, DjVibe.PEAK -> {
            danceability?.let { scores += (0.25 + 0.75 * it).coerceIn(0.0, 1.0) }
            acousticness?.let { scores += (1.0 - it).coerceIn(0.0, 1.0) }
        }
        DjVibe.NIGHT_DRIVE -> {
            valence?.let { scores += (1.0 - abs(it - 0.34)).coerceIn(0.0, 1.0) }
            danceability?.let { scores += (1.0 - abs(it - 0.58)).coerceIn(0.0, 1.0) }
        }
        DjVibe.GROOVE -> {
            danceability?.let { scores += it }
            valence?.let { scores += (1.0 - abs(it - 0.62)).coerceIn(0.0, 1.0) }
        }
        DjVibe.ASCEND, DjVibe.DESCEND -> Unit
    }
    return scores.takeIf { it.isNotEmpty() }?.average()
}

/**
 * Optional user-defined vibe curve for [DjSetPlanner.rankNext].
 * [discoveryBias] shifts familiarity vs novelty: negative leans familiar, positive leans obscure.
 */
data class DjVibeSpec(
    val id: String,
    val displayName: String,
    val startEnergy: Double,
    val targetEnergy: Double,
    val startBpm: Double,
    val targetBpm: Double,
    val discoveryBias: Double = 0.0,
    val focusGenres: Set<String> = emptySet(),
) {
    val isGradual: Boolean
        get() = abs(targetEnergy - startEnergy) >= 0.15 || abs(targetBpm - startBpm) >= 12.0

    fun energyAt(progress: Double): Double = interpolate(startEnergy.coerceIn(0.0, 1.0), targetEnergy.coerceIn(0.0, 1.0), progress)
    fun bpmAt(progress: Double): Double = interpolate(startBpm.coerceIn(60.0, 200.0), targetBpm.coerceIn(60.0, 200.0), progress)
}

/** Spotify's Web Player audio is not available to the local analyzer; its tracks remain handoffs. */
enum class DjTrackSource { LOCAL_AUDIO, SPOTIFY_STREAM }

enum class DjTransitionCapability { LOCAL_AUTOMIX_ELIGIBLE, SPOTIFY_HANDOFF }

/**
 * Features the DJ can use for a candidate. BPM/key/energy measured locally stay in [bpm]/[key]/[energy].
 * Catalogue-sourced values (Deezer, ReccoBeats, GetSongBPM, SonoVault) live in the `external*` fields
 * so they never impersonate waveform analysis, while giving Spotify tracks real BPM, harmonic key,
 * energy, danceability, valence, and acousticness signals.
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
    /** Catalogue tempo (Deezer, ReccoBeats, GetSongBPM, SonoVault). */
    val externalBpm: Double? = null,
    val externalBpmSource: String? = null,
    /** Optional album title used to soften back-to-back picks from the same release. */
    val album: String = "",
    /** Catalogue audio features (ReccoBeats / GetSongBPM), separate from local analysis. */
    val externalEnergy: Double? = null,
    val externalKey: Int? = null,
    val externalDanceability: Double? = null,
    val externalValence: Double? = null,
    val externalAcousticness: Double? = null,
    val externalFeaturesSource: String? = null,
) {
    /** The tempo to rank on: the analyzer's when there is one, else the catalogue's. */
    val tempo: Double? get() = bpm ?: externalBpm

    /** Energy to rank on: local measurement first, else catalogue estimate. */
    val effectiveEnergy: Double? get() = energy ?: externalEnergy

    /** Musical key (0..23) to rank on: local measurement first, else catalogue key. */
    val effectiveKey: Int? get() = key ?: externalKey

    init {
        require(id.isNotBlank()) { "track id must not be blank" }
        require(energy == null || (energy.isFinite() && energy in 0.0..1.0)) { "energy must be in 0..1" }
        require(bpm == null || (bpm.isFinite() && bpm > 0.0)) { "BPM must be positive" }
        require(bpm != null || !bpmVerified) { "cannot verify an unavailable BPM" }
        require(key == null || key in 0..23) { "key must be in 0..23" }
        require(artistAffinity == null || (artistAffinity.isFinite() && artistAffinity in 0.0..1.0)) { "artist affinity must be in 0..1" }
        require(externalBpm == null || (externalBpm.isFinite() && externalBpm > 0.0)) { "external BPM must be positive" }
        require(externalBpm == null || !externalBpmSource.isNullOrBlank()) { "an external BPM needs its source" }
        require(externalEnergy == null || (externalEnergy.isFinite() && externalEnergy in 0.0..1.0)) { "external energy must be in 0..1" }
        require(externalKey == null || externalKey in 0..23) { "external key must be in 0..23" }
        require(externalDanceability == null || (externalDanceability.isFinite() && externalDanceability in 0.0..1.0)) { "external danceability must be in 0..1" }
        require(externalValence == null || (externalValence.isFinite() && externalValence in 0.0..1.0)) { "external valence must be in 0..1" }
        require(externalAcousticness == null || (externalAcousticness.isFinite() && externalAcousticness in 0.0..1.0)) { "external acousticness must be in 0..1" }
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
 *
 * Refinements applied after direct algorithmic simulation:
 *  - Bayesian confidence smoothing (`PRIOR_WEIGHT`) prevents sparse single-tag tracks from
 *    outscoring well-evidenced tracks matched on tempo, energy, and key.
 *  - Custom vibes isolate scoring from the previously active built-in [DjVibe]'s mood terms.
 *  - Steady modes apply a gentle octave-aware BPM step penalty so large jarring drops step down
 *    through closer intermediate tracks.
 *  - Genre energy hints use compound-first, word-boundary-aware matching, and genre overlap
 *    yields when the previous track's genre conflicts with the target vibe's energy.
 *  - Catalogue audio features from ReccoBeats/GetSongBPM enrich Spotify ranking with real energy,
 *    Camelot harmonic matching, danceability, valence, and acousticness.
 */
object DjSetPlanner {
    /**
     * @param current the track currently playing, if known
     * @param candidates eligible tracks from the user's queue/library; never fetches recommendations
     * @param alreadyPlayed ids to avoid repeating during this DJ session
     * @param recentEnergy recent measured or catalogue energy values, oldest first
     * @param modeProgress position through the set, 0..1; drives gradual Ascend/Descend profiles
     */
    fun rankNext(
        current: DjTrackCandidate?,
        candidates: List<DjTrackCandidate>,
        vibe: DjVibe,
        alreadyPlayed: Set<String> = emptySet(),
        recentEnergy: List<Double> = emptyList(),
        recentArtistIds: Set<String> = emptySet(),
        olderArtistIds: Set<String> = emptySet(),
        feedback: ZeekFeedback = ZeekFeedback(),
        mixItUp: Boolean = false,
        modeProgress: Double = 1.0,
        allowHalfDouble: Boolean = true,
        customVibe: DjVibeSpec? = null,
        discoveryBias: Double = 0.0,
        jitter: Double = 0.0,
        random: kotlin.random.Random? = null,
    ): List<DjRecommendation> {
        val targetEnergy = customVibe?.energyAt(modeProgress) ?: vibe.energyAt(modeProgress)
        val targetBpm = customVibe?.bpmAt(modeProgress) ?: vibe.bpmAt(modeProgress)
        val labelName = (customVibe?.displayName ?: vibe.displayName).lowercase()
        val isGradual = customVibe?.isGradual ?: (vibe.settledVibe != null)
        val effectiveBias = ((customVibe?.discoveryBias ?: 0.0) + discoveryBias).coerceIn(-0.6, 0.6)
        val focusGenres = customVibe?.focusGenres?.map { normalizeGenre(it) }?.filter(String::isNotBlank)?.toSet().orEmpty()
        val history = (recentEnergy + listOfNotNull(current?.effectiveEnergy))
            .filter { it.isFinite() }.map { it.coerceIn(0.0, 1.0) }.takeLast(HISTORY_WINDOW)
        val referenceEnergy = history.lastOrNull() ?: current?.effectiveEnergy
        val recentMean = history.takeLast(3).takeIf { it.isNotEmpty() }?.average()
        val currentAlbum = current?.album?.trim()?.lowercase().orEmpty()
        val seen = HashSet<String>()
        val eligible = candidates.filter {
            it.id !in alreadyPlayed && it.id !in feedback.dislikedTracks && seen.add(it.id)
        }

        return eligible.map { candidate ->
            val reasons = mutableListOf<String>()
            val parts = mutableListOf<Pair<Double, Double>>() // score, weight
            var energyJumpPenalty = 0.0

            candidate.effectiveEnergy?.let { energy ->
                val targetFit = (1.0 - abs(energy - targetEnergy)).coerceIn(0.0, 1.0)
                val isExternalEnergy = candidate.energy == null
                val energyScale = if (isExternalEnergy) EXTERNAL_FEATURE_SCALE else 1.0
                parts += targetFit to ((if (isGradual) 0.44 else 0.35) * energyScale)
                val energySourceNote = if (isExternalEnergy && !candidate.externalFeaturesSource.isNullOrBlank()) {
                    " (${candidate.externalFeaturesSource})"
                } else ""
                reasons += when {
                    abs(energy - targetEnergy) < 0.14 -> "fits the $labelName energy$energySourceNote"
                    referenceEnergy != null && abs(energy - targetEnergy) < abs(referenceEnergy - targetEnergy) ->
                        "moves toward the $labelName energy$energySourceNote"
                    else -> "keeps the set near the $labelName energy$energySourceNote"
                }
                if (recentMean != null) {
                    val smoothness = (1.0 - abs(energy - recentMean)).coerceIn(0.0, 1.0)
                    parts += smoothness to (0.33 * energyScale)
                }
                if (referenceEnergy != null) {
                    val direction = (targetEnergy - referenceEnergy).compareTo(0.0)
                    val stepToward = if (direction == 0) 0.5 else (direction * (energy - referenceEnergy) / MAX_ENERGY_STEP).coerceIn(0.0, 1.0)
                    parts += stepToward to ((if (isGradual) 0.14 else 0.07) * energyScale)
                    val rawEnergyJump = abs(energy - referenceEnergy)
                    if (rawEnergyJump > MAX_ENERGY_JUMP) {
                        energyJumpPenalty = ((rawEnergyJump - MAX_ENERGY_JUMP) / 0.65).coerceAtMost(0.10)
                    }
                }
            }

            if (customVibe == null) {
                vibe.moodFeatureFit(
                    danceability = candidate.externalDanceability,
                    valence = candidate.externalValence,
                    acousticness = candidate.externalAcousticness,
                )?.let { moodFit ->
                    parts += moodFit to MOOD_FEATURE_WEIGHT
                }
            }

            var stepJumpPenalty = 0.0
            candidate.tempo?.let { bpm ->
                val priorBpm = current?.tempo
                // A catalogue tempo is the only tempo evidence a Spotify track has, so it counts for more.
                val boost = if (candidate.bpm == null) EXTERNAL_TEMPO_BOOST else 1.0
                val continuity = if (priorBpm != null) {
                    if (allowHalfDouble) tempoFit(priorBpm, bpm) else feelFit(priorBpm, bpm)
                } else 0.5
                // The set's feel is not octave-agnostic: 64 BPM is not a workout track even though it
                // is "half time" of 128, so only the continuity with the current track may fold octaves.
                val vibeTempo = feelFit(targetBpm, bpm)
                val vibeTempoWeight = if (isGradual) GRADUAL_TEMPO_WEIGHT else STEADY_TEMPO_WEIGHT
                parts += continuity to (0.15 * boost)
                parts += vibeTempo to (vibeTempoWeight * boost)
                if (priorBpm != null) {
                    val effectiveJump = if (allowHalfDouble && !isGradual) {
                        minOf(abs(bpm - priorBpm), abs(bpm * 2.0 - priorBpm), abs(bpm / 2.0 - priorBpm))
                    } else {
                        abs(bpm - priorBpm)
                    }
                    val limit = if (isGradual) MAX_GRADUAL_BPM_STEP else MAX_STEADY_BPM_STEP
                    if (effectiveJump > limit) {
                        val cap = if (isGradual) 0.16 else 0.10
                        stepJumpPenalty = ((effectiveJump - limit) / 45.0).coerceAtMost(cap)
                    }
                }
                val evidence = when {
                    candidate.bpm == null -> candidate.externalBpmSource ?: "catalogue"
                    candidate.bpmVerified -> "verified"
                    else -> "estimated"
                }
                reasons += when {
                    priorBpm != null && isGradual && abs(bpm - targetBpm) < abs(priorBpm - targetBpm) ->
                        "moves toward the $labelName tempo (${bpm.toInt()} BPM, $evidence)"
                    priorBpm != null && continuity >= 0.78 ->
                        "tempo sits close to the current track (${bpm.toInt()} BPM, $evidence)"
                    else ->
                        "tempo suits the $labelName set (${bpm.toInt()} BPM, $evidence)"
                }
            }

            val priorKey = current?.effectiveKey
            val candKey = candidate.effectiveKey
            if (candKey != null && priorKey != null) {
                val harmonicFit = (1.0 - keyDistance(candKey, priorKey) / 2.0).coerceIn(0.0, 1.0)
                val keyWeight = if (candidate.key != null) 0.12 else 0.10
                parts += harmonicFit to keyWeight
                if (harmonicFit >= 0.9) reasons += "harmonically compatible"
            }

            candidate.artistAffinity?.let { affinity ->
                val adjustedAffinity = if (effectiveBias > 0.0) 1.0 - affinity * effectiveBias.coerceAtMost(1.0) else affinity
                // Keep meaningful weight when steering more obscure so deeper cuts actually rise.
                val affinityWeight = when {
                    effectiveBias >= 0.15 -> 0.14
                    mixItUp -> 0.05
                    else -> 0.10
                }
                parts += adjustedAffinity.coerceIn(0.0, 1.0) to affinityWeight
                if (effectiveBias >= 0.25 && affinity < 0.45) reasons += "deeper cut discovery"
                else if (affinity >= 0.65) reasons += "artist connection"
            }
            val currentGenres = current?.genres.orEmpty().map(::normalizeGenre).filter(String::isNotEmpty).toSet()
            val candidateGenres = candidate.genres.map(::normalizeGenre).filter(String::isNotEmpty).toSet()
            if (customVibe == null) {
                vibe.genreFit(candidateGenres, modeProgress)?.let { fit ->
                    parts += fit to 0.18
                    reasons += "artist genre hints suit the $labelName mood"
                }
            } else if (candidateGenres.isNotEmpty() && focusGenres.isEmpty()) {
                val hintedEnergy = candidateGenres.mapNotNull(::genreEnergyHint)
                if (hintedEnergy.isNotEmpty()) {
                    val customFit = hintedEnergy.map { (1.0 - abs(it - targetEnergy)).coerceIn(0.0, 1.0) }.average()
                    parts += customFit to 0.16
                    if (customFit >= 0.72) reasons += "artist genre hints suit the $labelName mood"
                }
            }
            if (focusGenres.isNotEmpty() && candidateGenres.isNotEmpty()) {
                val focusHit = candidateGenres.any { cg -> focusGenres.any { fg -> containsPhrase(cg, fg) || containsPhrase(fg, cg) } }
                parts += (if (focusHit) 1.0 else 0.15) to 0.22
                if (focusHit) reasons += "matches focus genre"
            }
            if (currentGenres.isNotEmpty() && candidateGenres.isNotEmpty()) {
                val overlap = currentGenres.intersect(candidateGenres).size.toDouble() / currentGenres.union(candidateGenres).size
                // Avoid trapping the DJ in a genre whose energy clashes with the selected vibe.
                val candidateHintedEnergy = candidateGenres.mapNotNull(::genreEnergyHint).takeIf { it.isNotEmpty() }?.average()
                val vibeAligned = candidateHintedEnergy == null || abs(candidateHintedEnergy - targetEnergy) <= 0.35
                val baseOverlapWeight = if (mixItUp) 0.03 else 0.10
                val overlapWeight = (baseOverlapWeight * (if (vibeAligned) 1.0 else 0.25) * (1.0 - effectiveBias * 0.5))
                    .coerceIn(0.015, 0.16)
                parts += overlap to overlapWeight
                if (vibeAligned && overlap >= 0.5) reasons += "shares a genre with what's playing"
            }

            feedbackFit(setOf(candidate.id), feedback.likedTracks, feedback.dislikedTracks)?.let { parts += it to 0.16 }
            feedbackFit(candidate.artistIds, feedback.likedArtists, feedback.dislikedArtists)?.let { parts += it to 0.08 }
            feedbackFit(candidateGenres, feedback.likedGenres.map(::normalizeGenre).toSet(), feedback.dislikedGenres.map(::normalizeGenre).toSet())?.let { parts += it to 0.10 }
            if (candidate.id in feedback.likedTracks) reasons += "you've liked this track before"
            if (candidate.artistIds.any { it in feedback.dislikedArtists }) reasons += "artist feedback applied"

            // Bayesian shrinkage toward UNKNOWN_FEATURE_SCORE: tracks with zero evidence sit at 0.5,
            // while sparse single-tag tracks cannot inflate past richly evidenced BPM/energy matches.
            val weight = parts.sumOf { it.second }
            val baseScore = if (weight > 0.0) {
                (parts.sumOf { it.first * it.second } + UNKNOWN_FEATURE_SCORE * PRIOR_WEIGHT) / (weight + PRIOR_WEIGHT)
            } else UNKNOWN_FEATURE_SCORE
            val recentPenaltyScale = (1.0 + effectiveBias * 0.5).coerceIn(0.5, 1.5)
            val recentArtistPenalty = when {
                candidate.artistIds.intersect(recentArtistIds).isNotEmpty() -> (if (mixItUp) 0.24 else 0.14) * recentPenaltyScale
                candidate.artistIds.intersect(olderArtistIds).isNotEmpty() -> OLDER_ARTIST_PENALTY * recentPenaltyScale
                else -> 0.0
            }
            val albumPenalty = if (currentAlbum.isNotEmpty() && candidate.album.trim().lowercase() == currentAlbum) {
                SAME_ALBUM_PENALTY
            } else 0.0
            if (recentArtistPenalty > OLDER_ARTIST_PENALTY) reasons += "variety: artist heard recently"
            if (albumPenalty > 0.0) reasons += "variety: same album"
            val noise = if (random != null && jitter > 0.0) (random.nextDouble() - 0.5) * jitter else 0.0
            val score = (baseScore - recentArtistPenalty - albumPenalty - stepJumpPenalty - energyJumpPenalty + noise).coerceIn(0.0, 1.0)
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

    /** Like [tempoFit] but without folding half/double time: how close a tempo feels to a target. */
    private fun feelFit(target: Double, bpm: Double): Double {
        if (!target.isFinite() || !bpm.isFinite() || target <= 0.0 || bpm <= 0.0) return 0.0
        return exp(-3.2 * abs(ln(target / bpm))).coerceIn(0.0, 1.0)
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
    private const val MAX_ENERGY_JUMP = 0.42
    private const val UNKNOWN_FEATURE_SCORE = 0.5
    private const val PRIOR_WEIGHT = 0.12
    private const val EXTERNAL_TEMPO_BOOST = 1.6
    private const val EXTERNAL_FEATURE_SCALE = 0.90
    private const val MOOD_FEATURE_WEIGHT = 0.12
    private const val GRADUAL_TEMPO_WEIGHT = 0.18
    private const val STEADY_TEMPO_WEIGHT = 0.12
    private const val MAX_GRADUAL_BPM_STEP = 18.0
    private const val MAX_STEADY_BPM_STEP = 22.0
    private const val OLDER_ARTIST_PENALTY = 0.04
    private const val SAME_ALBUM_PENALTY = 0.08
}
