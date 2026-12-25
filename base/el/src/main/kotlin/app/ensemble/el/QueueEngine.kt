/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

/**
 * Queue management for EL. The recommendation pipeline decides WHAT deserves to play; this
 * engine decides WHEN and IN WHAT ORDER it plays.
 *
 * Queue categories:
 * 1. the currently playing track
 * 2. EL-injected tracks (priority while EL is active)
 * 3. manually queued tracks (always preserved, never silently deleted)
 * 4. uncommitted candidates (held outside the queue until committed)
 */
class QueueEngine {

    /** Playback order: EL-injected tracks take priority over manual entries while EL is active. */
    fun playbackOrder(queue: ElQueueState, elActive: Boolean): List<ElQueueEntry> =
        queue.playbackOrder(elActive)

    fun nextUpcoming(queue: ElQueueState, elActive: Boolean): ElQueueEntry? =
        playbackOrder(queue, elActive).firstOrNull()

    fun desiredCount(queue: ElQueueState, config: ElSessionConfig): Int =
        (config.preparedHorizon - queue.elUpcoming.size).coerceAtLeast(0)

    fun needsReplenish(queue: ElQueueState, config: ElSessionConfig, elActive: Boolean): Boolean =
        elActive && queue.elUpcoming.size < config.replenishThreshold

    /**
     * Commits EL entries behind the existing EL-injected block but ahead of every manual entry.
     * Existing manual entries keep their order. Duplicate tracks are never inserted.
     */
    fun injectEl(queue: ElQueueState, entries: List<ElQueueEntry>, nowMs: Long = 0L): ElQueueState {
        val seen = HashSet<String>()
        queue.current?.let { seen += it.id }
        queue.elUpcoming.forEach { seen += it.track.id }
        queue.manualUpcoming.forEach { seen += it.track.id }
        val accepted = mutableListOf<ElQueueEntry>()
        for (entry in entries) {
            val id = entry.track.id
            if (id.isBlank() || !entry.track.playable || !seen.add(id)) continue
            accepted += entry.copy(
                source = ElQueueSource.EL,
                insertedAtMs = if (entry.insertedAtMs == 0L) nowMs else entry.insertedAtMs,
            )
        }
        return queue.copy(elUpcoming = queue.elUpcoming + accepted)
    }

    /** Stores manual entries exactly as the listener queued them, preserving EL entries. */
    fun setManual(queue: ElQueueState, tracks: List<ElTrack>, nowMs: Long = 0L): ElQueueState {
        val currentId = queue.current?.id
        val elIds = queue.elUpcoming.mapTo(HashSet()) { it.track.id }
        val seen = HashSet<String>()
        val manual = mutableListOf<ElQueueEntry>()
        for (track in tracks) {
            if (track.id.isBlank() || !track.playable) continue
            if (track.id == currentId) continue
            if (!seen.add(track.id)) continue
            manual += ElQueueEntry(
                track = track,
                source = ElQueueSource.MANUAL,
                insertedAtMs = nowMs,
            )
        }
        // Manual entries stay even when an EL entry holds the same track: the listener owns them.
        // EL will simply avoid inserting a duplicate of anything in the manual queue.
        return queue.copy(manualUpcoming = manual)
    }

    fun addManual(queue: ElQueueState, track: ElTrack, nowMs: Long = 0L): ElQueueState {
        if (track.id.isBlank() || !track.playable || track.id == queue.current?.id) return queue
        if (queue.manualUpcoming.any { it.track.id == track.id }) return queue
        val entry = ElQueueEntry(track = track, source = ElQueueSource.MANUAL, insertedAtMs = nowMs)
        return queue.copy(manualUpcoming = queue.manualUpcoming + entry)
    }

    fun removeManual(queue: ElQueueState, trackId: String): ElQueueState =
        queue.copy(manualUpcoming = queue.manualUpcoming.filterNot { it.track.id == trackId })

    fun removeEl(queue: ElQueueState, trackId: String): ElQueueState =
        queue.copy(elUpcoming = queue.elUpcoming.filterNot { it.track.id == trackId })

    data class StartedResult(
        val queue: ElQueueState,
        val consumed: ElQueueEntry?,
        val fromEl: Boolean,
        val fromManual: Boolean,
    )

    /**
     * Marks a track as started. A matching upcoming entry is consumed from its category; the
     * other category stays untouched. A track started outside the queue simply becomes current.
     */
    fun onTrackStarted(queue: ElQueueState, track: ElTrack): StartedResult {
        val elEntry = queue.elUpcoming.firstOrNull { it.track.id == track.id }
        val manualEntry = queue.manualUpcoming.firstOrNull { it.track.id == track.id }
        val consumed = elEntry ?: manualEntry
        var next = queue.copy(current = consumed?.track ?: track)
        if (elEntry != null) next = next.copy(elUpcoming = next.elUpcoming.filterNot { it.track.id == track.id })
        if (manualEntry != null) next = next.copy(manualUpcoming = next.manualUpcoming.filterNot { it.track.id == track.id })
        return StartedResult(
            queue = next,
            consumed = consumed,
            fromEl = elEntry != null,
            fromManual = manualEntry != null,
        )
    }

    /** Current + upcoming in playback order, for saving a set as a playlist. */
    fun orderedTracks(queue: ElQueueState, elActive: Boolean): List<ElTrack> =
        listOfNotNull(queue.current) + playbackOrder(queue, elActive).map { it.track }
}
