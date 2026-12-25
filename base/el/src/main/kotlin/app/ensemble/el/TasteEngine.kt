/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.tanh

/**
 * Long-term taste model at track level. Explicit preferences (like, dislike, favourite) are kept
 * apart from inferred preferences (repeated listening, skips). A single skip never becomes a
 * dislike, and affirmative long-term changes need repeated evidence.
 */
class TasteEngine(
    private val maxTracks: Int = 800,
    private val maxArtists: Int = 400,
    private val maxGenres: Int = 200,
) {
    /** Listener taste compatibility for one track: 0..1 with confidence and notes. */
    fun tasteCompatibility(track: ElTrack, profile: ElTasteProfile): ElTraitScore {
        val parts = mutableListOf<Pair<Float, Float>>() // score to weight
        val notes = mutableListOf<String>()

        // Track-level explicit and inferred preference. Explicit track signals dominate so that
        // liking one song never implies liking the rest of the artist's catalogue.
        when {
            track.id in profile.favouriteTrackIds || track.isFavourite -> {
                parts += 1.0f to 1.02f
                notes += "a favourite track"
            }
            track.id in profile.likedTrackIds -> {
                parts += 0.98f to 1.02f
                notes += "you liked this track"
            }
            track.id in profile.dislikedTrackIds -> {
                parts += 0.0f to 0.95f
                notes += "you disliked this track"
            }
            else -> {
                val explicitTrack = affinityToUnit(profile.trackAffinity[track.id])
                if (profile.trackAffinity.containsKey(track.id)) {
                    parts += explicitTrack.first to (0.35f * explicitTrack.second)
                    if (explicitTrack.first > 0.62f) notes += "track affinity"
                }
                val inferred = profile.inferredTrackAffinity[track.id]
                if (inferred != null) {
                    parts += ((inferred.coerceIn(-1f, 1f) + 1f) / 2f) to (0.20f * minOf(1f, abs(inferred) + 0.2f))
                }
            }
        }

        // Artist affinity is only one signal and never overrides track-level preference.
        val artistKeys = track.artistKeys
        val artistValues = artistKeys.mapNotNull { profile.artistAffinity[it] }
        if (artistValues.isNotEmpty()) {
            val best = artistValues.maxOf { tanh(it * 0.8f) }.let { (it + 1f) / 2f }
            parts += best to 0.15f
            if (best > 0.65f) notes += "artist affinity"
        }

        // Genre and subgenre affinity from the candidate's track-level labels.
        val genreKeys = track.sonic.genre.keys.map { it.lowercase().trim() }.filter(String::isNotBlank)
        if (genreKeys.isNotEmpty()) {
            val genreScores = genreKeys.mapNotNull { g ->
                val v = (profile.genreAffinity[g] ?: profile.subgenreAffinity[g])
                v?.let { tanh(it * 0.8f).let { t -> (t + 1f) / 2f } }
            }
            if (genreScores.isNotEmpty()) {
                parts += genreScores.average().toFloat() to 0.25f
                if (genreScores.average() > 0.62) notes += "genre affinity"
            }
        }

        if (parts.isEmpty()) {
            return ElTraitScore(SonicEngine.NEUTRAL, 0f, listOf("No taste signal yet — neutral"))
        }
        val weight = parts.sumOf { it.second.toDouble() }.toFloat()
        val score = parts.sumOf { (it.first * it.second).toDouble() }.toFloat() / weight
        val confidence = (weight / MAX_TASTE_WEIGHT).coerceIn(0f, 1f)
        return ElTraitScore(score.coerceIn(0f, 1f), confidence, notes)
    }

    /**
     * Sonic compatibility with the listener's established sonic preferences. Kept separate from
     * [tasteCompatibility] so the same preference is not counted in two scoring components.
     */
    fun sonicTasteFit(sonic: ElSonicProfile, profile: ElTasteProfile): ElTraitScore {
        val parts = mutableListOf<Pair<Float, Float>>()
        val notes = mutableListOf<String>()

        val bpm = sonic.bpm.bpm
        if (bpm != null && bpm > 0f && profile.bpmMean != null && profile.bpmSamples >= MIN_BPM_SAMPLES) {
            val mean = profile.bpmMean
            val dist = minOf(abs(bpm - mean), abs(bpm - mean * 2f), abs(bpm * 2f - mean))
            val score = exp(-dist / (18f + mean * 0.12f)).coerceIn(0f, 1f)
            parts += score to 0.22f
            if (score > 0.75f) notes += "close to your usual tempo"
        }
        if (sonic.energy != null && profile.energyMean != null && profile.energySamples >= MIN_ENERGY_SAMPLES) {
            val score = (1f - abs(sonic.energy - profile.energyMean)).coerceIn(0f, 1f)
            parts += score to 0.24f
            if (score > 0.8f) notes += "fits your usual energy"
        }
        addLabelPreference(parts, sonic.mood, profile.moodAffinity, 0.18f)
        addLabelPreference(parts, sonic.vocal, profile.vocalAffinity, 0.10f)
        addLabelPreference(parts, sonic.rhythm, profile.rhythmAffinity, 0.08f)
        addLabelPreference(parts, sonic.production, profile.productionAffinity, 0.08f)
        addInstrumentationPreference(parts, sonic.instrumentation, profile.instrumentationAffinity, 0.10f)

        if (parts.isEmpty()) {
            return ElTraitScore(SonicEngine.NEUTRAL, 0f, listOf("No sonic preference yet — neutral"))
        }
        val weight = parts.sumOf { it.second.toDouble() }.toFloat()
        val score = parts.sumOf { (it.first * it.second).toDouble() }.toFloat() / weight
        return ElTraitScore(score.coerceIn(0f, 1f), (weight / MAX_SONIC_WEIGHT).coerceIn(0f, 1f), notes)
    }

    /**
     * Applies one feedback event to the long-term profile. Explicit likes/dislikes always apply.
     * Inferred changes use confidence thresholds so a single skip cannot create a lasting dislike.
     */
    fun applyFeedback(profile: ElTasteProfile, event: ElFeedbackEvent): ElTasteProfile {
        val track = event.track ?: return profile
        val now = event.timestampMs.takeIf { it > 0L } ?: profile.lastUpdatedMs
        val liked = profile.likedTrackIds.toMutableSet()
        val disliked = profile.dislikedTrackIds.toMutableSet()
        val favourites = profile.favouriteTrackIds.toMutableSet()
        val trackAffinity = profile.trackAffinity.toMutableMap()
        val inferredTrack = profile.inferredTrackAffinity.toMutableMap()
        val artistAffinity = profile.artistAffinity.toMutableMap()
        val genreAffinity = profile.genreAffinity.toMutableMap()
        val subgenreAffinity = profile.subgenreAffinity.toMutableMap()
        val playCounts = profile.playCounts.toMutableMap()
        val skipCounts = profile.skipCounts.toMutableMap()
        val earlySkips = profile.earlySkipCounts.toMutableMap()
        val completions = profile.completionCounts.toMutableMap()
        var bpmMean = profile.bpmMean
        var bpmSamples = profile.bpmSamples
        var energyMean = profile.energyMean
        var energySamples = profile.energySamples
        val mood = profile.moodAffinity.toMutableMap()
        val instrumentation = profile.instrumentationAffinity.toMutableMap()
        val vocal = profile.vocalAffinity.toMutableMap()
        val rhythm = profile.rhythmAffinity.toMutableMap()
        val production = profile.productionAffinity.toMutableMap()

        fun add(map: MutableMap<String, Float>, key: String, delta: Float, cap: Float = AFFINITY_CAP) {
            if (key.isBlank() || delta == 0f) return
            val next = ((map[key] ?: 0f) + delta).coerceIn(-cap, cap)
            if (abs(next) < 0.005f) map.remove(key) else map[key] = next
        }

        fun addSonic(delta: Float) {
            track.sonic.mood.forEach { (k, v) -> add(mood, k.lowercase().trim(), delta * v) }
            track.sonic.instrumentation.forEach { add(instrumentation, it.lowercase().trim(), delta) }
            track.sonic.vocal.forEach { (k, v) -> add(vocal, k.lowercase().trim(), delta * v) }
            track.sonic.rhythm.forEach { (k, v) -> add(rhythm, k.lowercase().trim(), delta * v) }
            track.sonic.production.forEach { (k, v) -> add(production, k.lowercase().trim(), delta * v) }
            val bpm = track.sonic.bpm.bpm
            if (bpm != null && bpm > 0f && delta > 0f) {
                val n = bpmSamples + 1
                bpmMean = ((bpmMean ?: 0f) * bpmSamples + bpm) / n
                bpmSamples = n
            }
            val e = track.sonic.energy
            if (e != null && delta > 0f) {
                val n = energySamples + 1
                energyMean = ((energyMean ?: 0f) * energySamples + e) / n
                energySamples = n
            }
        }

        fun addGenres(delta: Float) {
            val genres = track.sonic.genre
            genres.forEach { (raw, strength) ->
                val key = raw.lowercase().trim()
                if (key.isEmpty()) return@forEach
                val s = strength.coerceIn(0.2f, 1f)
                add(genreAffinity, key, delta * s)
                // Multi-word or specific labels also inform the subgenre layer.
                if (key.contains(' ') || key.contains('-')) add(subgenreAffinity, key, delta * s)
            }
        }

        fun addArtists(delta: Float) {
            track.artistKeys.forEach { add(artistAffinity, it, delta) }
        }

        when (event.kind) {
            ElFeedbackKind.LIKE -> {
                liked += track.id
                disliked -= track.id
                add(trackAffinity, track.id, 0.40f)
                add(inferredTrack, track.id, 0.25f, 1f)
                // One liked track gives only a small artist nudge; the track affinity is stronger.
                addArtists(0.12f)
                addGenres(0.20f)
                addSonic(0.18f)
            }
            ElFeedbackKind.DISLIKE -> {
                disliked += track.id
                liked -= track.id
                favourites -= track.id
                add(trackAffinity, track.id, -0.60f)
                add(inferredTrack, track.id, -0.40f, 1f)
                // An explicit dislike is strong and immediate. It hits the track hard, the artist
                // and genre gently: one disliked song does not ban a whole catalogue.
                addArtists(-0.10f)
                addGenres(-0.05f)
            }
            ElFeedbackKind.REPLAY, ElFeedbackKind.MANUAL_SELECT -> {
                val base = if (event.kind == ElFeedbackKind.REPLAY) 0.30f else 0.12f
                add(trackAffinity, track.id, base)
                add(inferredTrack, track.id, base * 0.5f, 1f)
                addArtists(base * 0.5f)
                addGenres(base * 0.35f)
            }
            ElFeedbackKind.COMPLETE, ElFeedbackKind.PARTIAL_LISTEN -> {
                val completed = event.kind == ElFeedbackKind.COMPLETE
                playCounts[track.id] = (playCounts[track.id] ?: 0) + 1
                if (completed) completions[track.id] = (completions[track.id] ?: 0) + 1
                val strength = if (completed) 0.16f else 0.05f
                add(trackAffinity, track.id, strength)
                addArtists(strength * 0.5f)
                addGenres(strength * 0.35f)
                addSonic(strength)
            }
            ElFeedbackKind.SKIP, ElFeedbackKind.EARLY_SKIP, ElFeedbackKind.LATE_SKIP -> {
                skipCounts[track.id] = (skipCounts[track.id] ?: 0) + 1
                val early = event.kind == ElFeedbackKind.EARLY_SKIP ||
                    (event.kind == ElFeedbackKind.SKIP && event.durationMs > 0L && event.playedMs * 5L < event.durationMs)
                if (early) {
                    earlySkips[track.id] = (earlySkips[track.id] ?: 0) + 1
                    val count = earlySkips[track.id] ?: 0
                    // A single skip is session context only: it does not change long-term affinity.
                    // Repeated early skips lower inferred affinity gradually, and still never add
                    // the track to the explicit dislike set.
                    if (count >= LONG_TERM_SKIP_THRESHOLD) {
                        add(inferredTrack, track.id, -0.05f * (count - 1), 1f)
                        add(trackAffinity, track.id, -0.04f * (count - 1))
                        addGenres(-0.012f * (count - 1))
                    }
                }
                // Late skips and single skips stay in the short-term session layer. A skip never
                // removes a track from liked/disliked sets and never permanently blacklists it.
            }
        }

        return ElTasteProfile(
            favouriteTrackIds = favourites,
            likedTrackIds = liked,
            dislikedTrackIds = disliked,
            trackAffinity = prune(trackAffinity, maxTracks),
            artistAffinity = prune(artistAffinity, maxArtists),
            genreAffinity = prune(genreAffinity, maxGenres),
            subgenreAffinity = prune(subgenreAffinity, maxGenres),
            inferredTrackAffinity = prune(inferredTrack, maxTracks, byAbs = true),
            bpmMean = bpmMean,
            bpmSamples = bpmSamples,
            energyMean = energyMean,
            energySamples = energySamples,
            moodAffinity = prune(mood, maxGenres),
            instrumentationAffinity = prune(instrumentation, maxGenres),
            vocalAffinity = prune(vocal, maxGenres),
            rhythmAffinity = prune(rhythm, maxGenres),
            productionAffinity = prune(production, maxGenres),
            playCounts = pruneCounts(playCounts, maxTracks),
            skipCounts = pruneCounts(skipCounts, maxTracks),
            earlySkipCounts = pruneCounts(earlySkips, maxTracks),
            completionCounts = pruneCounts(completions, maxTracks),
            lastUpdatedMs = maxOf(profile.lastUpdatedMs, now),
        )
    }

    /** Time decay with a floor: old taste loses intensity without being erased. */
    fun decayFactor(previousMs: Long, nowMs: Long): Float {
        if (previousMs <= 0L || nowMs <= previousMs) return 1f
        val halfLife = 30.0 * 24.0 * 60.0 * 60.0 * 1000.0
        val raw = exp(-ln(2.0) * (nowMs - previousMs) / halfLife)
        return (0.25 + 0.75 * raw).toFloat()
    }

    private fun addLabelPreference(
        parts: MutableList<Pair<Float, Float>>,
        values: Map<String, Float>,
        affinity: Map<String, Float>,
        weight: Float,
    ) {
        if (values.isEmpty() || affinity.isEmpty()) return
        val matched = values.entries.mapNotNull { (k, v) ->
            val a = affinity[k.lowercase().trim()] ?: return@mapNotNull null
            val unit = (tanh(a * 0.8f) + 1f) / 2f
            (v.coerceIn(0f, 1f) * unit) to v.coerceIn(0f, 1f)
        }
        if (matched.isEmpty()) return
        val w = matched.sumOf { it.second.toDouble() }.toFloat().coerceAtLeast(1e-4f)
        val score = matched.sumOf { (s, ww) -> (s * ww).toDouble() }.toFloat() / w
        parts += score to weight
    }

    private fun addInstrumentationPreference(
        parts: MutableList<Pair<Float, Float>>,
        values: Set<String>,
        affinity: Map<String, Float>,
        weight: Float,
    ) {
        if (values.isEmpty() || affinity.isEmpty()) return
        val matched = values.mapNotNull { affinity[it.lowercase().trim()] }
        if (matched.isEmpty()) return
        val avg = matched.map { (tanh(it * 0.8f) + 1f) / 2f }.average().toFloat()
        parts += avg to weight
    }

    private fun affinityToUnit(value: Float?): Pair<Float, Float> {
        if (value == null) return SonicEngine.NEUTRAL to 0f
        val unit = (tanh(value * 0.8f) + 1f) / 2f
        return unit to minOf(1f, abs(value) + 0.3f)
    }

    private fun prune(map: Map<String, Float>, limit: Int, byAbs: Boolean = false): Map<String, Float> {
        if (map.size <= limit) return map
        val sorted = if (byAbs) map.entries.sortedByDescending { abs(it.value) }
        else map.entries.sortedByDescending { it.value }
        return sorted.take(limit).associate { it.key to it.value }
    }

    private fun pruneCounts(map: Map<String, Int>, limit: Int): Map<String, Int> {
        if (map.size <= limit) return map
        return map.entries.sortedByDescending { it.value }.take(limit).associate { it.key to it.value }
    }

    companion object {
        const val AFFINITY_CAP = 3f
        const val LONG_TERM_SKIP_THRESHOLD = 2
        private const val MIN_BPM_SAMPLES = 2
        private const val MIN_ENERGY_SAMPLES = 2
        private const val MAX_TASTE_WEIGHT = 1.0f
        private const val MAX_SONIC_WEIGHT = 1.0f
    }
}
