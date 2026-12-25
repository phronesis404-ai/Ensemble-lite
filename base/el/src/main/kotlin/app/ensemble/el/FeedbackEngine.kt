/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

/** Result of contextual feedback interpretation. */
data class ElFeedbackInterpretation(
    val kind: ElFeedbackKind,
    val explicit: Boolean,
    /** 0..1 strength of a negative signal; explicit dislike is strongest. */
    val negativeWeight: Float,
    /** True when the event is allowed to change long-term taste. */
    val longTermEligible: Boolean,
    val notes: List<String>,
)

data class ElFeedbackOutcome(
    val tasteProfile: ElTasteProfile,
    val sessionProfile: ElSessionProfile,
    val interpretation: ElFeedbackInterpretation,
)

/**
 * Interprets explicit and implicit listening behaviour. A skip is read in context: early, late,
 * after continuous listening, and whether it followed a discovery. An explicit dislike is much
 * stronger than an ordinary skip. Short-term and long-term updates stay separate.
 */
class FeedbackEngine(
    private val tasteEngine: TasteEngine,
    private val sessionEngine: SessionEngine,
) {

    /** Classifies the end of a track's playback. */
    fun classifyPlaybackEnd(playedMs: Long, durationMs: Long, skipped: Boolean): ElFeedbackKind {
        if (durationMs <= 0L) {
            if (skipped && playedMs < 60_000L) return ElFeedbackKind.EARLY_SKIP
            return if (skipped) ElFeedbackKind.SKIP else ElFeedbackKind.COMPLETE
        }
        val pct = playedMs.toFloat() / durationMs.toFloat()
        return when {
            !skipped && pct >= 0.85f -> ElFeedbackKind.COMPLETE
            skipped && pct <= 0.20f -> ElFeedbackKind.EARLY_SKIP
            skipped && pct >= 0.60f -> ElFeedbackKind.LATE_SKIP
            skipped -> ElFeedbackKind.SKIP
            pct >= 0.35f -> ElFeedbackKind.PARTIAL_LISTEN
            else -> ElFeedbackKind.EARLY_SKIP
        }
    }

    /** Interprets one event without changing any state. */
    fun interpret(event: ElFeedbackEvent): ElFeedbackInterpretation {
        val pct = if (event.durationMs > 0L) event.playedMs.toFloat() / event.durationMs.toFloat() else 0f
        return when (event.kind) {
            ElFeedbackKind.LIKE -> ElFeedbackInterpretation(
                kind = ElFeedbackKind.LIKE,
                explicit = true,
                negativeWeight = 0f,
                longTermEligible = true,
                notes = listOf("explicit like"),
            )
            ElFeedbackKind.DISLIKE -> ElFeedbackInterpretation(
                kind = ElFeedbackKind.DISLIKE,
                explicit = true,
                negativeWeight = 1f,
                longTermEligible = true,
                notes = listOf("explicit dislike — stronger than a skip"),
            )
            ElFeedbackKind.REPLAY -> ElFeedbackInterpretation(
                kind = ElFeedbackKind.REPLAY,
                explicit = true,
                negativeWeight = 0f,
                longTermEligible = true,
                notes = listOf("replay requested"),
            )
            ElFeedbackKind.MANUAL_SELECT -> ElFeedbackInterpretation(
                kind = ElFeedbackKind.MANUAL_SELECT,
                explicit = true,
                negativeWeight = 0f,
                longTermEligible = true,
                notes = listOf("listener chose this track"),
            )
            ElFeedbackKind.SKIP -> interpretSkip(event, pct)
            ElFeedbackKind.EARLY_SKIP -> interpretSkip(event, pct.coerceAtMost(0.20f))
            ElFeedbackKind.LATE_SKIP -> interpretSkip(event, pct.coerceAtLeast(0.60f))
            ElFeedbackKind.COMPLETE -> ElFeedbackInterpretation(
                kind = ElFeedbackKind.COMPLETE,
                explicit = false,
                negativeWeight = 0f,
                longTermEligible = true,
                notes = listOf("listened to the end"),
            )
            ElFeedbackKind.PARTIAL_LISTEN -> ElFeedbackInterpretation(
                kind = ElFeedbackKind.PARTIAL_LISTEN,
                explicit = false,
                negativeWeight = 0f,
                longTermEligible = pct >= 0.5f,
                notes = listOf("continued listening"),
            )
        }
    }

    private fun interpretSkip(event: ElFeedbackEvent, pct: Float): ElFeedbackInterpretation {
        val kind = when {
            pct <= 0.20f -> ElFeedbackKind.EARLY_SKIP
            pct >= 0.60f -> ElFeedbackKind.LATE_SKIP
            else -> ElFeedbackKind.SKIP
        }
        val explicitSkip = true
        val weight = when (kind) {
            ElFeedbackKind.EARLY_SKIP -> 0.28f
            ElFeedbackKind.SKIP -> 0.18f
            else -> 0.06f
        }
        val notes = mutableListOf<String>()
        when (kind) {
            ElFeedbackKind.EARLY_SKIP -> notes += "early skip"
            ElFeedbackKind.LATE_SKIP -> notes += "late skip — weak evidence"
            else -> notes += "skip mid-track"
        }
        if (event.fromEl && kind == ElFeedbackKind.EARLY_SKIP) {
            notes += "may be novelty fatigue rather than dislike"
        }
        if (event.discoveryKind == ElDiscoveryKind.ADVENTUROUS_DIRECTION || event.discoveryKind == ElDiscoveryKind.ADJACENT_GENRE) {
            if (kind == ElFeedbackKind.EARLY_SKIP) notes += "skipped a discovery"
        }
        return ElFeedbackInterpretation(
            kind = kind,
            explicit = explicitSkip,
            negativeWeight = weight,
            // A single skip is session context. Long-term changes need repeated evidence; the
            // taste engine applies its own threshold, so one skip never makes a lasting dislike.
            longTermEligible = false,
            notes = notes,
        )
    }

    /** Applies the event to session immediately and to long-term taste only when justified. */
    fun apply(
        tasteProfile: ElTasteProfile,
        sessionProfile: ElSessionProfile,
        event: ElFeedbackEvent,
        nowMs: Long = event.timestampMs,
    ): ElFeedbackOutcome {
        val interpretation = interpret(event)
        val resolvedKind = interpretation.kind

        var session = sessionEngine.onFeedback(sessionProfile, event.trackId, resolvedKind, nowMs)
        if (resolvedKind == ElFeedbackKind.COMPLETE || resolvedKind == ElFeedbackKind.REPLAY) {
            session = session.copy(
                recentSkips = session.recentSkips.filterNot { it == event.trackId },
            )
        }

        val resolvedEvent = event.copy(kind = resolvedKind, timestampMs = nowMs)
        var taste = tasteProfile
        val explicit = interpretation.kind == ElFeedbackKind.LIKE ||
            interpretation.kind == ElFeedbackKind.DISLIKE ||
            interpretation.kind == ElFeedbackKind.REPLAY ||
            interpretation.kind == ElFeedbackKind.MANUAL_SELECT
        val enoughEvidence = when (resolvedKind) {
            ElFeedbackKind.EARLY_SKIP -> (tasteProfile.earlySkipCounts[event.trackId] ?: 0) + 1 >= TasteEngine.LONG_TERM_SKIP_THRESHOLD
            else -> true
        }
        if (event.track != null && (explicit || interpretation.longTermEligible || enoughEvidence || resolvedKind == ElFeedbackKind.EARLY_SKIP || resolvedKind == ElFeedbackKind.LATE_SKIP || resolvedKind == ElFeedbackKind.SKIP)) {
            // Skip counts are recorded as history even when affinity is unchanged; the taste
            // engine applies its own threshold so a single skip cannot create a lasting dislike.
            taste = tasteEngine.applyFeedback(taste, resolvedEvent)
        }
        return ElFeedbackOutcome(taste, session, interpretation)
    }
}

/** Builds an event with an optional discovery tag. */
fun elFeedbackEvent(
    trackId: String,
    kind: ElFeedbackKind,
    track: ElTrack? = null,
    playedMs: Long = 0L,
    durationMs: Long = 0L,
    fromEl: Boolean = false,
    discoveryKind: ElDiscoveryKind? = null,
    timestampMs: Long = 0L,
): ElFeedbackEvent = ElFeedbackEvent(
    trackId = trackId,
    kind = kind,
    track = track,
    playedMs = playedMs,
    durationMs = durationMs,
    fromEl = fromEl,
    discoveryKind = discoveryKind,
    timestampMs = timestampMs,
)
