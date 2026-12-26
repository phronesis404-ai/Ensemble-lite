/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

import kotlin.random.Random

/**
 * EL's central coordinator. It initialises sessions, carries listener preferences and session
 * state, reads the familiarity/discovery setting, coordinates the specialised engines, requests
 * and evaluates candidates, coordinates queue insertion, monitors playback, triggers
 * reassessment, coordinates feedback updates and manages DJ commentary.
 *
 * The orchestrator does not duplicate scoring or queue logic: it calls the specialised engines.
 * It is stateless with respect to C⁰'s general recommendations and playback; the app layer
 * supplies candidates and applies the committed queue to C⁰'s player.
 */
class ElSessionOrchestrator(
    initialConfig: ElSessionConfig = ElSessionConfig(),
    initialWeights: ElWeights = ElWeights(),
    initialVoiceSettings: ElVoiceSettings = ElVoiceSettings(),
    private val random: Random = Random.Default,
    private val sonicEngine: SonicEngine = SonicEngine(),
) {
    private val tasteEngine = TasteEngine()
    private val discoveryEngine = DiscoveryEngine(sonicEngine)
    private val fatigueEngine = FatigueEngine()
    private val transitionEngine = TransitionEngine(sonicEngine)
    private val sessionEngine = SessionEngine(sonicEngine)
    private val familiarityEngine = FamiliarityEngine()
    private val feedbackEngine = FeedbackEngine(tasteEngine, sessionEngine)
    private val queueEngine = QueueEngine()
    private val voiceEngine = DjVoiceEngine()
    private val pipeline = RecommendationPipeline(
        tasteEngine = tasteEngine,
        sonicEngine = sonicEngine,
        discoveryEngine = discoveryEngine,
        fatigueEngine = fatigueEngine,
        transitionEngine = transitionEngine,
        sessionEngine = sessionEngine,
        familiarityEngine = familiarityEngine,
    )

    var active: Boolean = false
        private set
    var config: ElSessionConfig = initialConfig.copy(discoveryLevel = initialConfig.discoveryLevel.coerceIn(0, 100))
        private set
    val discoveryLevel: Int get() = config.discoveryLevel
    var weights: ElWeights = initialWeights
        private set
    var voiceSettings: ElVoiceSettings = initialVoiceSettings
        private set
    var tasteProfile: ElTasteProfile = ElTasteProfile()
        private set
    var sessionProfile: ElSessionProfile = ElSessionProfile()
        private set
    var queue: ElQueueState = ElQueueState()
        private set

    /** True when a slider or feedback change asks the next replenish to reassess future picks. */
    var pendingReassessment: Boolean = false
        private set
    private var pendingDiscoveryCommentary = false
    private val recentSelectionIds = LinkedHashSet<String>()

    /** Activates EL. Manual queue entries stay in place. No currently playing track is interrupted. */
    fun activate(current: ElTrack? = null, nowMs: Long = 0L, newSession: Boolean = false): ElQueueState {
        active = true
        if (newSession) {
            sessionProfile = ElSessionProfile()
            queue = queue.copy(elUpcoming = emptyList())
            voiceEngine.reset()
            pendingReassessment = true
            pendingDiscoveryCommentary = false
            recentSelectionIds.clear()
        }
        if (current != null) queue = queue.copy(current = current)
        return queue
    }

    /**
     * Deactivates EL. Manual entries stay untouched and C⁰'s manual-first playback order is
     * restored by [nextUpcoming]; no EL commentary or queue policy is applied while inactive.
     */
    fun deactivate(): ElQueueState {
        active = false
        pendingReassessment = false
        pendingDiscoveryCommentary = false
        // EL-injected future picks belong to EL; remove them so no EL queue policy leaks into
        // C⁰'s playback. Manual entries, the current track and long-term taste stay intact.
        queue = queue.copy(elUpcoming = emptyList())
        return queue
    }

    /**
     * Updates the familiarity/discovery slider (0..100). Returns true when the value changed.
     * The currently playing track is not interrupted; future picks are reassessed on the next
     * [replenish] (or immediately when called with reassess = true).
     */
    fun setDiscoveryLevel(level: Int, nowMs: Long = 0L): Boolean {
        val clamped = level.coerceIn(0, 100)
        if (clamped == config.discoveryLevel) return false
        config = config.copy(discoveryLevel = clamped)
        pendingReassessment = true
        pendingDiscoveryCommentary = true
        return true
    }

    fun setConfig(newConfig: ElSessionConfig, nowMs: Long = 0L): Boolean {
        val clamped = newConfig.copy(discoveryLevel = newConfig.discoveryLevel.coerceIn(0, 100))
        val levelChanged = clamped.discoveryLevel != config.discoveryLevel
        config = clamped
        if (levelChanged) {
            pendingReassessment = true
            pendingDiscoveryCommentary = true
        }
        return levelChanged
    }

    fun setWeights(newWeights: ElWeights) {
        weights = newWeights
        pendingReassessment = true
    }

    fun setVoiceSettings(settings: ElVoiceSettings) {
        voiceSettings = settings.copy(volume = settings.volume.coerceIn(0f, 1f))
    }

    /** Stores the listener's manual queue. EL entries stay in their own category. */
    fun setManualQueue(tracks: List<ElTrack>, nowMs: Long = 0L): ElQueueState {
        queue = queueEngine.setManual(queue, tracks, nowMs)
        return queue
    }

    fun addManualTrack(track: ElTrack, nowMs: Long = 0L): ElQueueState {
        queue = queueEngine.addManual(queue, track, nowMs)
        return queue
    }

    /** Applies persisted state (session restoration). */
    fun restore(state: ElPersistedState) {
        active = state.active
        config = config.copy(discoveryLevel = state.discoveryLevel.coerceIn(0, 100))
        tasteProfile = state.tasteProfile
        sessionProfile = state.sessionProfile
        queue = state.queue
        voiceSettings = state.voiceSettings
        weights = state.weights
        pendingReassessment = false
        pendingDiscoveryCommentary = false
        recentSelectionIds.clear()
    }

    /** Small snapshot for local persistence. */
    fun snapshot(): ElPersistedState = ElPersistedState(
        active = active,
        discoveryLevel = config.discoveryLevel,
        tasteProfile = tasteProfile,
        sessionProfile = sessionProfile,
        queue = queue,
        voiceSettings = voiceSettings,
        weights = weights,
    )

    /**
     * Records a track starting playback. Consumes the matching upcoming entry (from EL or manual)
     * and updates the short-term session. Long-term taste is untouched.
     */
    fun onTrackStarted(track: ElTrack, nowMs: Long = 0L, fromElHint: Boolean? = null): ElQueueEntry? {
        val started = queueEngine.onTrackStarted(queue, track)
        queue = started.queue
        val entry = started.consumed
        val role = entry?.role
        val kind = entry?.discoveryKind ?: discoveryEngine.classify(track, tasteProfile, sessionProfile)
        val fromEl = fromElHint ?: started.fromEl
        sessionProfile = sessionEngine.onTrackStarted(
            session = sessionProfile,
            track = track,
            role = role,
            discoveryKind = kind,
            fromEl = fromEl,
            discoveryLevel = discoveryLevel,
            maxRecent = config.maxSessionRecent,
            nowMs = nowMs,
        )
        voiceEngine.onTrackStarted()
        return entry
    }

    /** Explicit or implicit feedback. Updates session and, when justified, long-term taste. */
    fun submitFeedback(event: ElFeedbackEvent, nowMs: Long = 0L): ElFeedbackOutcome {
        val ts = if (event.timestampMs > 0L) event.timestampMs else nowMs
        val resolved = event.copy(timestampMs = ts)
        val outcome = feedbackEngine.apply(tasteProfile, sessionProfile, resolved, ts)
        tasteProfile = outcome.tasteProfile
        sessionProfile = outcome.sessionProfile
        when (outcome.interpretation.kind) {
            ElFeedbackKind.DISLIKE -> {
                // Explicit dislike removes the track from EL's own future picks. Manual entries
                // stay in the queue: the listener owns them.
                queue = queueEngine.removeEl(queue, event.trackId)
                pendingReassessment = true
            }
            ElFeedbackKind.LIKE, ElFeedbackKind.REPLAY, ElFeedbackKind.EARLY_SKIP -> {
                pendingReassessment = true
            }
            else -> Unit
        }
        return outcome
    }

    /** Interprets the end of playback (skip timing, completion) and applies it as feedback. */
    fun onPlaybackEnded(
        trackId: String,
        track: ElTrack?,
        playedMs: Long,
        durationMs: Long,
        skipped: Boolean,
        fromEl: Boolean,
        nowMs: Long = 0L,
        discoveryKind: ElDiscoveryKind? = null,
    ): ElFeedbackOutcome? {
        if (trackId.isBlank() && track == null) return null
        val id = trackId.ifBlank { track!!.id }
        val kind = feedbackEngine.classifyPlaybackEnd(playedMs, durationMs, skipped)
        val event = ElFeedbackEvent(
            trackId = id,
            kind = kind,
            track = track,
            playedMs = playedMs,
            durationMs = durationMs,
            fromEl = fromEl,
            discoveryKind = discoveryKind,
            timestampMs = nowMs,
        )
        return submitFeedback(event, nowMs)
    }

    /** Chooses the role the next track should fill, using anchor cadence and session direction. */
    fun chooseRole(
        pool: List<ElTrack>,
        current: ElTrack?,
        previous: ElTrack?,
        session: ElSessionProfile = sessionProfile,
        queueState: ElQueueState = queue,
    ): ElTrackRole {
        val level = discoveryLevel
        if (familiarityEngine.anchorDue(session, level)) {
            val anchorAvailable = pool.any { track ->
                if (track.id == current?.id || track.id in tasteProfile.dislikedTrackIds || !track.playable) return@any false
                if (track.id in queueState.allUpcomingIds()) return@any false
                val fatigue = fatigueEngine.evaluate(track, ElTrackRole.FAVOURITE, tasteProfile, session, queueState, level, recentSelectionIds)
                familiarityEngine.isAnchorEligible(track, tasteProfile, fatigue)
            }
            if (anchorAvailable) return ElTrackRole.FAVOURITE
        }
        val d = level / 100f
        val recentRoles = session.recentRoles.takeLast(3)
        val discoveryHeavy = recentRoles.count { it == ElTrackRole.DISCOVERY || it == ElTrackRole.BRIDGE } >= 2
        if (discoveryHeavy && session.explorationTendency >= 0.55f) {
            // Return toward familiar territory after an adventurous sequence.
            return ElTrackRole.BRIDGE
        }
        val lastRole = recentRoles.lastOrNull()
        return when {
            d < 0.35f -> ElTrackRole.REDISCOVERY
            d < 0.65f -> if (lastRole == ElTrackRole.DISCOVERY) ElTrackRole.REDISCOVERY else ElTrackRole.DISCOVERY
            else -> if (lastRole == ElTrackRole.DISCOVERY && recentRoles.count { it == ElTrackRole.DISCOVERY } >= 3) {
                ElTrackRole.BRIDGE
            } else {
                ElTrackRole.DISCOVERY
            }
        }
    }

    /** Scores a pool for the current or supplied role, sorted best first. */
    fun scorePool(
        pool: List<ElTrack>,
        current: ElTrack? = queue.current,
        previous: ElTrack? = current,
        roleOverride: ElTrackRole? = null,
        nowMs: Long = 0L,
        excludeIds: Set<String> = emptySet(),
    ): List<ElScoredCandidate> {
        val capped = pool.take(config.maxCandidatesPerRequest)
        val role = roleOverride ?: chooseRole(capped, current, previous)
        val context = RecommendationPipeline.Context(
            profile = tasteProfile,
            session = sessionProfile,
            queue = queue,
            current = current,
            plannedPrevious = previous,
            role = role,
            discoveryLevel = discoveryLevel,
            weights = weights,
            nowMs = nowMs,
            recentSelectionIds = recentSelectionIds.toSet(),
            maxCandidates = config.maxCandidatesPerRequest,
        )
        return pipeline.scorePool(capped, context, excludeIds)
    }

    /** Scores and selects one candidate using the weighted shortlist. */
    fun proposeCandidate(
        pool: List<ElTrack>,
        current: ElTrack? = queue.current,
        previous: ElTrack? = current,
        roleOverride: ElTrackRole? = null,
        nowMs: Long = 0L,
        excludeIds: Set<String> = emptySet(),
    ): ElScoredCandidate? {
        val scored = scorePool(pool, current, previous, roleOverride, nowMs, excludeIds)
        return pipeline.select(scored, random)
    }

    /**
     * Maintains the rolling recommendation horizon. Called on track start, queue consumption,
     * feedback, slider change or a timer. Incremental when possible; reassesses EL's upcoming
     * block when the slider or feedback changed. The current track and manual entries are never
     * interrupted or deleted.
     */
    fun replenish(
        pool: List<ElTrack>,
        current: ElTrack? = queue.current,
        nowMs: Long = 0L,
    ): ElReplenishResult {
        if (!active) {
            return ElReplenishResult(emptyList(), queue, false, "EL is not active")
        }
        val reassess = pendingReassessment
        val workQueue = if (current != null) queue.copy(current = current) else queue
        val belowThreshold = workQueue.elUpcoming.size < config.replenishThreshold
        if (!reassess && !belowThreshold) {
            return ElReplenishResult(emptyList(), queue, false, null)
        }
        val cappedPool = pool.take(config.maxCandidatesPerRequest)
        val existingEl = if (reassess) emptyList() else workQueue.elUpcoming
        var planned = existingEl.toMutableList()
        // Replay the already planned EL entries into the simulated session so anchor cadence
        // and direction stay consistent across incremental refills. The real session is untouched.
        var simSession = sessionProfile
        for (entry in existingEl) {
            simSession = sessionEngine.onTrackStarted(
                session = simSession,
                track = entry.track,
                role = entry.role,
                discoveryKind = entry.discoveryKind,
                fromEl = true,
                discoveryLevel = discoveryLevel,
                maxRecent = config.maxSessionRecent,
                nowMs = nowMs,
            )
        }
        var previous: ElTrack? = planned.lastOrNull()?.track ?: current
        var slots = (config.preparedHorizon - planned.size).coerceAtLeast(0)
        val added = mutableListOf<ElQueueEntry>()
        val baseQueue = workQueue.copy(elUpcoming = existingEl)
        val extraExcluded = mutableSetOf<String>()

        while (slots > 0) {
            val role = chooseRole(cappedPool, current, previous, simSession, baseQueue.copy(elUpcoming = planned))
            val context = RecommendationPipeline.Context(
                profile = tasteProfile,
                session = simSession,
                queue = baseQueue.copy(elUpcoming = planned),
                current = current,
                plannedPrevious = previous,
                role = role,
                discoveryLevel = discoveryLevel,
                weights = weights,
                nowMs = nowMs,
                recentSelectionIds = recentSelectionIds.toSet(),
                maxCandidates = config.maxCandidatesPerRequest,
            )
            val eligible = pipeline.applyDiscoveryGate(
                pipeline.eligibleCandidates(cappedPool.asSequence(), context, extraExcluded),
                context,
            )
            if (eligible.isEmpty()) break
            val scored = eligible.map { pipeline.score(it, context) }
            val selected = pipeline.select(scored, random) ?: break
            val entry = ElQueueEntry(
                track = selected.track,
                source = ElQueueSource.EL,
                role = selected.role,
                discoveryKind = selected.discoveryKind,
                score = selected.components.total,
                reason = selected.reason,
                insertedAtMs = nowMs,
            )
            planned += entry
            added += entry
            extraExcluded += selected.track.id
            rememberSelection(selected.track.id)
            // Advance the simulated planning session only (actual session updates on playback).
            simSession = sessionEngine.onTrackStarted(
                session = simSession,
                track = selected.track,
                role = selected.role,
                discoveryKind = selected.discoveryKind,
                fromEl = true,
                discoveryLevel = discoveryLevel,
                maxRecent = config.maxSessionRecent,
                nowMs = nowMs,
            )
            previous = selected.track
            slots--
        }

        if (added.isNotEmpty()) {
            val base = if (reassess) workQueue.copy(elUpcoming = emptyList()) else workQueue
            queue = queueEngine.injectEl(base, added, nowMs)
        } else if (reassess && existingEl.isNotEmpty()) {
            // Nothing new found: keep the existing EL entries rather than leaving a hole.
            queue = workQueue
        }
        pendingReassessment = false
        return ElReplenishResult(added, queue, reassess, if (added.isEmpty()) "No suitable candidate found" else null)
    }

    /** Tracks left before the next favourite anchor is due (at least 1) for the UI. */
    fun nextFavouriteAnchorIn(): Int {
        val interval = familiarityEngine.currentInterval(discoveryLevel, sessionProfile.tracksPlayed)
        return (interval - sessionProfile.tracksSinceFavouriteAnchor).coerceAtLeast(1)
    }

    /** Upcoming order according to the active queue policy (EL-first only while active). */
    fun upcoming(nowMs: Long = 0L): List<ElQueueEntry> = queueEngine.playbackOrder(queue, active)

    fun nextUpcoming(nowMs: Long = 0L): ElQueueEntry? = queueEngine.nextUpcoming(queue, active)

    /** Current + upcoming in playback order, for saving the set as a playlist. */
    fun orderedTracks(): List<ElTrack> = queueEngine.orderedTracks(queue, active)

    fun reasonFor(trackId: String): String =
        (queue.elUpcoming + queue.manualUpcoming).firstOrNull { it.track.id == trackId }?.reason.orEmpty()

    /** Optional DJ commentary. Returns null while inactive, disabled, or between prompts. */
    fun maybeCommentary(
        role: ElTrackRole? = null,
        discoveryKind: ElDiscoveryKind? = null,
        nowMs: Long = 0L,
    ): ElCommentaryPrompt? {
        if (!active) return null
        val changed = pendingDiscoveryCommentary
        val resolvedRole = role ?: sessionProfile.recentRoles.lastOrNull() ?: ElTrackRole.DISCOVERY
        val prompt = voiceEngine.maybePrompt(
            settings = voiceSettings,
            session = sessionProfile,
            role = resolvedRole,
            discoveryKind = discoveryKind,
            discoveryChanged = changed,
        )
        if (prompt != null && changed) pendingDiscoveryCommentary = false
        return prompt
    }

    private fun rememberSelection(id: String) {
        recentSelectionIds.remove(id)
        recentSelectionIds.add(id)
        while (recentSelectionIds.size > MAX_RECENT_SELECTIONS) {
            recentSelectionIds.remove(recentSelectionIds.first())
        }
    }

    companion object {
        private const val MAX_RECENT_SELECTIONS = 20
    }
}
