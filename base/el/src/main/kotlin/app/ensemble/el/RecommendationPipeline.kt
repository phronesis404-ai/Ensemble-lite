/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

import kotlin.math.exp
import kotlin.random.Random

/**
 * The EL recommendation pipeline. Steps:
 * 1. collect eligible candidates
 * 2. filter unavailable tracks
 * 3. exclude explicit dislikes
 * 4. apply repetition and cooldown constraints
 * 5. apply familiarity/discovery preferences
 * 6-11. score taste, sonic, novelty, fatigue, transition, session compatibility
 * 12. shortlist strong candidates
 * 13. select with weighted ranking and controlled variation
 *
 * Each scoring component uses a distinct signal to avoid double counting: taste is long-term
 * relational affinity, sonic is the listener's sonic-attribute preference, session is the
 * short-term context, transition is pairwise with the preceding track, discovery is novelty,
 * familiarity is the anchor reward, fatigue is repetition pressure.
 */
class RecommendationPipeline(
    private val tasteEngine: TasteEngine,
    private val sonicEngine: SonicEngine,
    private val discoveryEngine: DiscoveryEngine,
    private val fatigueEngine: FatigueEngine,
    private val transitionEngine: TransitionEngine,
    private val sessionEngine: SessionEngine,
    private val familiarityEngine: FamiliarityEngine,
) {
    data class Context(
        val profile: ElTasteProfile,
        val session: ElSessionProfile,
        val queue: ElQueueState,
        val current: ElTrack?,
        val plannedPrevious: ElTrack?,
        val role: ElTrackRole,
        val discoveryLevel: Int,
        val weights: ElWeights,
        val nowMs: Long,
        val recentSelectionIds: Set<String> = emptySet(),
        val maxCandidates: Int = 2500,
    )

    /** Steps 1-5: availability, dedupe, explicit dislikes, repetition and discovery gate. */
    fun eligibleCandidates(
        candidates: Sequence<ElTrack>,
        context: Context,
        excludeIds: Set<String>,
    ): List<ElTrack> {
        val lastPlayedIds = context.session.recentTrackIds.takeLast(2).toSet()
        val hardExcluded = HashSet<String>()
        hardExcluded += excludeIds
        hardExcluded += context.profile.dislikedTrackIds
        hardExcluded += lastPlayedIds
        context.current?.let { hardExcluded += it.id }
        context.queue.allUpcomingIds().let { hardExcluded += it }
        val seen = HashSet<String>()
        val out = ArrayList<ElTrack>()
        for (track in candidates) {
            if (out.size >= context.maxCandidates) break
            if (track.id.isBlank() || !track.playable) continue
            if (track.id in hardExcluded) continue
            if (!seen.add(track.id)) continue
            out += track
        }
        return out
    }

    /** Applies the soft discovery-direction gate, falling back to the full set if that empties it. */
    fun applyDiscoveryGate(candidates: List<ElTrack>, context: Context): List<ElTrack> {
        if (candidates.isEmpty()) return candidates
        val gated = candidates.filter {
            discoveryEngine.passesDiscoveryGate(it, context.discoveryLevel, context.profile, context.session)
        }
        return if (gated.isNotEmpty()) gated else candidates
    }

    /** Steps 6-11: score one candidate. */
    fun score(candidate: ElTrack, context: Context): ElScoredCandidate {
        val role = context.role
        val level = context.discoveryLevel
        val d = level.coerceIn(0, 100) / 100f

        val taste = tasteEngine.tasteCompatibility(candidate, context.profile)
        val sonic = tasteEngine.sonicTasteFit(candidate.sonic, context.profile)
        val session = sessionEngine.compatibility(candidate, context.session, level)
        val discovery = discoveryEngine.discoveryCompatibility(candidate, role, level, context.profile, context.session)
        val transition = transitionEngine.evaluate(context.plannedPrevious, candidate, level)
        val fatigue = fatigueEngine.evaluate(
            track = candidate,
            role = role,
            profile = context.profile,
            session = context.session,
            queue = context.queue,
            discoveryLevel = level,
            recentSelectionIds = context.recentSelectionIds,
        )
        val kind = discoveryEngine.classify(candidate, context.profile, context.session)
        val anchorDue = familiarityEngine.anchorDue(context.session, level)
        val familiarity = familiarityEngine.familiarityReward(
            track = candidate,
            role = role,
            profile = context.profile,
            session = context.session,
            discoveryKind = kind,
            anchorDue = anchorDue,
            discoveryLevel = level,
        )

        // The familiarity/discovery setting adjusts scoring contributions; it is not a literal
        // share of unfamiliar tracks.
        val base = context.weights.normalized()
        val wTaste = base.taste
        val wSonic = base.sonic
        val wSession = base.session
        val wDiscovery = base.discovery * (0.35f + 1.30f * d)
        val wTransition = base.transition * (0.90f + 0.20f * d)
        val wFamiliarity = base.familiarity * (1.35f - 0.90f * d)
        val wFatigue = base.fatigue * 1.05f
        val weightSum = (wTaste + wSonic + wSession + wDiscovery + wTransition + wFamiliarity + wFatigue).coerceAtLeast(1e-6f)

        // Confidence-aware: low-confidence components are pulled toward neutral, so missing
        // metadata neither rewards nor punishes a track.
        fun eff(t: ElTraitScore): Float = neutralBlend(t.score, t.confidence)
        val tasteScore = eff(taste)
        val sonicScore = eff(sonic)
        val sessionScore = eff(session)
        val discoveryScore = eff(discovery)
        val transitionScore = eff(transition)
        val familiarityScore = eff(familiarity)
        val fatigueScore = eff(fatigue)

        var total = (
            tasteScore * wTaste +
                sonicScore * wSonic +
                sessionScore * wSession +
                discoveryScore * wDiscovery +
                transitionScore * wTransition +
                familiarityScore * wFamiliarity +
                fatigueScore * wFatigue
            ) / weightSum

        // Favourites belong in the periodic anchor slot. Outside it they are heavily discounted
        // so they return through the anchor cadence rather than winning every ordinary pick.
        val favouriteLike = candidate.isFavourite || candidate.id in context.profile.favouriteTrackIds ||
            candidate.id in context.profile.likedTrackIds
        if (favouriteLike && role != ElTrackRole.FAVOURITE) {
            total *= 0.35f
        }

        val confidence = (
            taste.confidence * wTaste +
                sonic.confidence * wSonic +
                session.confidence * wSession +
                discovery.confidence * wDiscovery +
                transition.confidence * wTransition +
                familiarity.confidence * wFamiliarity +
                fatigue.confidence * wFatigue
            ) / weightSum

        val notes = buildList {
            addAll(transition.notes)
            addAll(discovery.notes)
            addAll(session.notes)
            addAll(taste.notes)
            addAll(sonic.notes)
            addAll(familiarity.notes)
            addAll(fatigue.notes)
        }

        val reasons = buildReasons(
            track = candidate,
            role = role,
            kind = kind,
            notes = notes,
            discoveryNotes = discovery.notes,
            transitionNotes = transition.notes,
            later = listOf(
                "matching your taste",
                "Tuned by EL",
            ),
        )
        return ElScoredCandidate(
            track = candidate,
            role = role,
            discoveryKind = kind,
            components = ElScoreComponents(
                taste = tasteScore,
                sonic = sonicScore,
                session = sessionScore,
                discovery = discoveryScore,
                transition = transitionScore,
                familiarity = familiarityScore,
                fatigue = fatigueScore,
                total = total.coerceIn(0f, 1f),
                confidence = confidence.coerceIn(0f, 1f),
                notes = notes.distinct(),
            ),
            reasons = reasons,
        )
    }

    private fun neutralBlend(score: Float, confidence: Float): Float {
        val c = confidence.coerceIn(0f, 1f)
        return (SonicEngine.NEUTRAL + (score - SonicEngine.NEUTRAL) * (0.40f + 0.60f * c)).coerceIn(0f, 1f)
    }

    private fun buildReasons(
        track: ElTrack,
        role: ElTrackRole,
        kind: ElDiscoveryKind,
        notes: List<String>,
        discoveryNotes: List<String>,
        transitionNotes: List<String>,
        later: List<String>,
    ): List<String> {
        val out = mutableListOf<String>()
        if (role == ElTrackRole.FAVOURITE && (track.isFavourite || kind == ElDiscoveryKind.FAVOURITE_ANCHOR)) {
            out += "a favourite return to keep the session grounded"
        }
        if (role == ElTrackRole.BRIDGE) out += "a bridge into the next musical direction"
        transitionNotes.firstOrNull()?.let { out += it }
        discoveryNotes.firstOrNull()?.let { out += it }
        notes.firstOrNull { it !in out }?.let { out += it }
        for (fallback in later) {
            if (out.size >= 3) break
            if (fallback !in out) out += fallback
        }
        return out.distinct().take(3)
    }

    /** Step 12: shortlist strong candidates. Weak candidates never enter the random pool. */
    fun shortlist(scored: List<ElScoredCandidate>, shortlistSize: Int = 5, minScore: Float = 0.25f, margin: Float = 0.16f): List<ElScoredCandidate> {
        if (scored.isEmpty()) return emptyList()
        val sorted = scored.sortedWith(
            compareByDescending<ElScoredCandidate> { it.components.total }
                .thenBy { it.track.id },
        )
        val best = sorted.first().components.total
        if (best < minScore) return listOf(sorted.first())
        val cut = maxOf(minScore, best - margin)
        return sorted.asSequence()
            .takeWhile { it.components.total >= cut }
            .take(shortlistSize)
            .toList()
            .ifEmpty { listOf(sorted.first()) }
    }

    /**
     * Step 13: weighted selection with controlled variation. Randomness only chooses among
     * strong candidates from the shortlist; a clearly better candidate keeps most of the weight.
     */
    fun select(scored: List<ElScoredCandidate>, random: Random, shortlistSize: Int = 5): ElScoredCandidate? {
        val shortlist = shortlist(scored, shortlistSize)
        if (shortlist.isEmpty()) return null
        if (shortlist.size == 1) return shortlist.first()
        val best = shortlist.first().components.total
        val temperature = 0.075f
        val weights = shortlist.map { exp(((it.components.total - best) / temperature).toDouble()) }
        val total = weights.sum()
        var roll = random.nextFloat() * total.toFloat()
        for (i in shortlist.indices) {
            roll -= weights[i].toFloat()
            if (roll <= 0f) return shortlist[i]
        }
        return shortlist.first()
    }

    /** Convenience: filter, gate, score and select one candidate. */
    fun selectBest(
        pool: List<ElTrack>,
        context: Context,
        excludeIds: Set<String>,
        random: Random,
    ): ElScoredCandidate? {
        val eligible = applyDiscoveryGate(eligibleCandidates(pool.asSequence(), context, excludeIds), context)
        if (eligible.isEmpty()) return null
        val scored = eligible.map { score(it, context) }
        return select(scored, random)
    }

    /** Convenience: score a pool for inspection, reasoning or tests. */
    fun scorePool(
        pool: List<ElTrack>,
        context: Context,
        excludeIds: Set<String> = emptySet(),
    ): List<ElScoredCandidate> {
        val eligible = applyDiscoveryGate(eligibleCandidates(pool.asSequence(), context, excludeIds), context)
        return eligible.map { score(it, context) }.sortedByDescending { it.components.total }
    }
}
