/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Sonic analysis: similarity (how alike two tracks are) and compatibility (how well one track
 * follows another). Genre and BPM are only two of many dimensions; missing metadata is neutral,
 * never a negative match.
 */
class SonicEngine {

    private data class Dim(val key: String, val weight: Float, val value: Float?)

    /** Weighted cosine similarity of two weighted label maps; null when either side is missing. */
    fun mapSimilarity(a: Map<String, Float>, b: Map<String, Float>): Float? {
        if (a.isEmpty() || b.isEmpty()) return null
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
        if (denom <= 1e-6f) return null
        return (dot / denom).coerceIn(0f, 1f)
    }

    /** Jaccard overlap for sets; null when either side has no metadata. */
    fun setSimilarity(a: Set<String>, b: Set<String>): Float? {
        if (a.isEmpty() || b.isEmpty()) return null
        val inter = a.count { it in b }
        val union = a.size + b.size - inter
        return if (union <= 0) null else inter.toFloat() / union
    }

    /** Cosine similarity of two feature maps, padded with zero for missing keys; null if empty. */
    fun featureSimilarity(a: Map<String, Float>, b: Map<String, Float>): Float? {
        if (a.isEmpty() && b.isEmpty()) return null
        val keys = a.keys + b.keys
        if (keys.isEmpty()) return null
        var dot = 0f
        var normA = 0f
        var normB = 0f
        for (k in keys) {
            val va = a[k]
            val vb = b[k]
            if (va == null || vb == null) {
                // A feature map that only one track carries is knowledge about that track, not a
                // contradiction. Compare only shared features when both have some.
                continue
            }
            dot += va * vb
            normA += va * va
            normB += vb * vb
        }
        if (normA > 1e-6f && normB > 1e-6f) {
            return (dot / (sqrt(normA) * sqrt(normB))).coerceIn(0f, 1f)
        }
        // No shared keys: both sides have values, so a lack of overlap is real dissimilarity.
        return if (a.isNotEmpty() && b.isNotEmpty()) 0f else null
    }

    /**
     * Tempo compatibility with half-time / double-time matching and confidence blending.
     * Unknown or low-confidence BPM returns a neutral score with low confidence.
     */
    fun bpmCompatibility(a: ElBpmInfo, b: ElBpmInfo, exploration: Float = 0f, maxStep: Float = 35f): ElTraitScore {
        val x = a.bpm
        val y = b.bpm
        if (x == null || y == null || x <= 0f || y <= 0f) {
            return ElTraitScore(NEUTRAL, 0f, listOf("BPM not available for one track"))
        }
        val conf = (min(a.confidence, b.confidence).takeIf { it > 0f } ?: 0.6f).coerceIn(0f, 1f)
        val best = minOf(abs(x - y), abs(x - y * 0.5f), abs(x - y * 2f))
        val tolerance = 4f + exploration.coerceIn(0f, 1f) * 8f
        val raw = when {
            best <= tolerance -> 1f
            best <= tolerance + 6f -> 0.85f
            best <= 20f -> 0.65f
            best <= maxStep -> 0.40f
            else -> 0.12f
        }
        val blended = NEUTRAL * (1f - conf) + raw * conf
        return ElTraitScore(blended, conf, listOf("BPM distance ${best.toInt()}"))
    }

    /** Camelot harmonic compatibility: same key, adjacent wheel, or relative major/minor. */
    fun harmonicCompatibility(a: String?, b: String?, exploration: Float = 0f): ElTraitScore {
        val x = parseCamelot(a)
        val y = parseCamelot(b)
        if (x == null || y == null) {
            return ElTraitScore(NEUTRAL, 0f, listOf("Key not available for one track"))
        }
        val numberDiff = minOf(Math.floorMod(x.first - y.first, 12), Math.floorMod(y.first - x.first, 12))
        val modeDiff = if (x.second == y.second) 0 else 1
        val raw = when {
            numberDiff == 0 && modeDiff == 0 -> 1f
            numberDiff == 0 && modeDiff == 1 -> 0.92f // relative major/minor
            numberDiff == 1 && modeDiff == 0 -> 0.88f // neighbouring wheel
            numberDiff == 1 && modeDiff == 1 -> 0.72f
            numberDiff == 2 && modeDiff == 0 -> 0.56f
            else -> 0.22f
        }
        val relaxed = raw + (1f - raw) * (exploration.coerceIn(0f, 1f) * 0.35f)
        return ElTraitScore(relaxed, 0.9f, listOf(if (raw >= 0.88f) "harmonically compatible" else "key movement"))
    }

    /** Intrinsic similarity across all available dimensions, weighted by confidence. */
    fun similarity(a: ElSonicProfile, b: ElSonicProfile, exploration: Float = 0f): ElTraitScore {
        val dims = listOf(
            Dim("bpm", 0.18f, bpmCompatibility(a.bpm, b.bpm, exploration).score.takeIf { hasBpm(a) && hasBpm(b) }),
            Dim("key", 0.08f, harmonicCompatibility(a.camelot, b.camelot, exploration).let { if (hasKey(a) && hasKey(b)) it.score else null }),
            Dim("energy", 0.16f, energyScore(a.energy, b.energy)),
            Dim("mood", 0.14f, mapSimilarity(a.mood, b.mood)),
            Dim("genre", 0.14f, mapSimilarity(a.genre, b.genre)),
            Dim("instrumentation", 0.10f, setSimilarity(a.instrumentation, b.instrumentation)),
            Dim("vocal", 0.08f, featureSimilarity(a.vocal, b.vocal)),
            Dim("rhythm", 0.06f, mapSimilarity(a.rhythm, b.rhythm)),
            Dim("production", 0.06f, mapSimilarity(a.production, b.production)),
        )
        return combineDimensions(dims, "sonic similarity")
    }

    /**
     * Compatibility for a transition, including controlled sonic drift. At high exploration the
     * acceptable distance grows and a deliberate contrast (different genre, matching vibe) can
     * score well; continuity never hard-locks the listener into one genre.
     */
    fun compatibility(from: ElSonicProfile, to: ElSonicProfile, exploration: Float = 0f): ElTraitScore {
        val d = exploration.coerceIn(0f, 1f)
        val bpm = if (hasBpm(from) && hasBpm(to)) {
            bpmCompatibility(from.bpm, to.bpm, d, maxStep = 35f + d * 35f).score
        } else null
        val key = if (hasKey(from) && hasKey(to)) {
            harmonicCompatibility(from.camelot, to.camelot, d).score
        } else null

        // Energy continuity: the acceptable step grows as discovery rises.
        val energy = energyTransition(from.energy, to.energy, d)
        val mood = mapSimilarity(from.mood, to.mood)
        val rhythm = mapSimilarity(from.rhythm, to.rhythm)
        val instrumentation = setSimilarity(from.instrumentation, to.instrumentation)
        val production = featureSimilarity(from.production, to.production)
        val vocal = featureSimilarity(from.vocal, to.vocal)

        // Genre similarity is softened with exploration, and a genre bridge with a matching
        // mood/energy receives a modest lift (deliberate contrast).
        val rawGenre = mapSimilarity(from.genre, to.genre)
        val genre = rawGenre?.let { g ->
            val soft = (g * (1f - 0.55f * d)) + (0.5f * 0.55f * d)
            val sameVibe = (energy ?: NEUTRAL) >= 0.65f && (mood ?: NEUTRAL) >= 0.55f
            val contrastBonus = if (g < 0.35f && sameVibe) 0.18f * d else 0f
            (soft + contrastBonus).coerceIn(0f, 1f)
        }

        val dims = listOf(
            Dim("bpm", 0.24f, bpm),
            Dim("key", 0.10f, key),
            Dim("energy", 0.18f, energy),
            Dim("mood", 0.14f, mood),
            Dim("genre", 0.12f, genre),
            Dim("rhythm", 0.08f, rhythm),
            Dim("instrumentation", 0.06f, instrumentation),
            Dim("production", 0.05f, production),
            Dim("vocal", 0.03f, vocal),
        )
        return combineDimensions(dims, "transition compatibility")
    }

    private fun energyScore(a: Float?, b: Float?): Float? {
        if (a == null || b == null) return null
        return (1f - abs(a.coerceIn(0f, 1f) - b.coerceIn(0f, 1f))).coerceIn(0f, 1f)
    }

    private fun energyTransition(a: Float?, b: Float?, exploration: Float): Float? {
        if (a == null || b == null) return null
        val diff = abs(a.coerceIn(0f, 1f) - b.coerceIn(0f, 1f))
        val allowance = 0.12f + exploration * 0.25f
        val excess = max(0f, diff - allowance)
        val span = (1f - allowance).coerceAtLeast(0.1f)
        return (1f - excess / span).coerceIn(0f, 1f)
    }

    private fun combineDimensions(dims: List<Dim>, label: String): ElTraitScore {
        var weighted = 0f
        var totalWeight = 0f
        for (dim in dims) {
            val v = dim.value ?: continue
            weighted += v * dim.weight
            totalWeight += dim.weight
        }
        if (totalWeight <= 1e-6f) {
            return ElTraitScore(NEUTRAL, 0f, listOf("No sonic metadata yet — neutral $label"))
        }
        val confidence = (totalWeight / MAX_DIMENSION_WEIGHT).coerceIn(0f, 1f)
        return ElTraitScore((weighted / totalWeight).coerceIn(0f, 1f), confidence)
    }

    private fun hasBpm(p: ElSonicProfile): Boolean {
        val b = p.bpm.bpm ?: return false
        return b > 0f && p.bpm.confidence >= MIN_KEY_CONFIDENCE
    }

    private fun hasKey(p: ElSonicProfile): Boolean = parseCamelot(p.camelot) != null

    private fun parseCamelot(value: String?): Pair<Int, Int>? {
        val v = value?.trim()?.uppercase() ?: return null
        if (v.length < 2 || v.length > 3) return null
        val mode = when (v.last()) {
            'A' -> 0
            'B' -> 1
            else -> return null
        }
        val number = v.dropLast(1).toIntOrNull() ?: return null
        if (number !in 1..12) return null
        return number to mode
    }

    companion object {
        const val NEUTRAL = 0.5f
        private const val MIN_KEY_CONFIDENCE = 0.2f
        private const val MAX_DIMENSION_WEIGHT = 1.0f
    }
}
