/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

/**
 * Decides whether a candidate belongs after a preceding track. Evaluates BPM, harmonic
 * compatibility, energy and mood continuity, genre bridging, rhythm, instrumentation and
 * production. Controlled sonic drift follows the discovery slider; deliberate contrast is
 * allowed when it makes musical sense.
 */
class TransitionEngine(private val sonic: SonicEngine = SonicEngine()) {

    fun evaluate(
        from: ElTrack?,
        candidate: ElTrack,
        discoveryLevel: Int,
    ): ElTraitScore {
        if (from == null) {
            return ElTraitScore(SonicEngine.NEUTRAL, 0f, listOf("no previous track yet — neutral transition"))
        }
        val exploration = discoveryLevel.coerceIn(0, 100) / 100f
        val base = sonic.compatibility(from.sonic, candidate.sonic, exploration)
        val notes = mutableListOf<String>()

        if (base.confidence < 0.05f) {
            return ElTraitScore(SonicEngine.NEUTRAL, 0f, listOf("too little sonic metadata — neutral transition"))
        }

        val bpm = sonic.bpmCompatibility(from.sonic.bpm, candidate.sonic.bpm, exploration)
        if (bpm.confidence > 0f) {
            if (bpm.score >= 0.85f) notes += "tempo flows from the previous track"
            else if (bpm.score <= 0.35f) notes += "large tempo jump"
        }
        val key = sonic.harmonicCompatibility(from.sonic.camelot, candidate.sonic.camelot, exploration)
        if (key.confidence > 0f && key.score >= 0.88f) notes += "harmonically compatible"

        val fromGenres = from.sonic.genre.keys.map { it.lowercase().trim() }.toSet()
        val toGenres = candidate.sonic.genre.keys.map { it.lowercase().trim() }.toSet()
        if (fromGenres.isNotEmpty() && toGenres.isNotEmpty()) {
            val shared = fromGenres.any { it in toGenres }
            if (shared) notes += "shares a genre with the previous track"
            else if (base.score >= 0.6f) notes += "genre bridge with a matching vibe"
            else if (exploration >= 0.5f) notes += "controlled drift to a new direction"
        }
        return ElTraitScore(base.score, base.confidence, notes.ifEmpty { base.notes })
    }
}
