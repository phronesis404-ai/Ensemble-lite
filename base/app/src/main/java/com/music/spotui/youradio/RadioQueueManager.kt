/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

/**
 * Pure continuous queue state machine for YouRadio.
 * Handles initial 15–20 track batch sizing, replenishment thresholds, deduplication,
 * non-interrupting control rebuilds, and exponential retry backoff on provider errors.
 */
class RadioQueueManager(
    val initialQueueSize: Int = DEFAULT_INITIAL_QUEUE_SIZE,
    val replenishThreshold: Int = DEFAULT_REPLENISH_THRESHOLD,
    val maxRecentlyPlayed: Int = DEFAULT_MAX_RECENT,
) {
    data class BackoffState(
        val consecutiveFailures: Int = 0,
        val nextRetryAtMs: Long = 0L,
        val lastError: String? = null,
    )

    private var backoff = BackoffState()

    fun shouldReplenish(upcomingCount: Int, nowMs: Long): Boolean {
        if (upcomingCount >= replenishThreshold) return false
        return nowMs >= backoff.nextRetryAtMs
    }

    fun neededCount(upcomingCount: Int): Int = (initialQueueSize - upcomingCount).coerceAtLeast(0)

    fun recordSuccess() {
        backoff = BackoffState()
    }

    fun recordFailure(error: String, nowMs: Long): BackoffState {
        val count = backoff.consecutiveFailures + 1
        val delayMs = (BASE_RETRY_MS * (1L shl (count - 1).coerceAtMost(4))).coerceAtMost(MAX_RETRY_MS)
        backoff = BackoffState(
            consecutiveFailures = count,
            nextRetryAtMs = nowMs + delayMs,
            lastError = error.take(160),
        )
        return backoff
    }

    fun backoffState(): BackoffState = backoff

    fun buildQueueItems(
        sessionId: String,
        scored: List<ScoredRadioTrack>,
        existingUpcomingIds: Set<String>,
        startPosition: Int,
        limit: Int,
    ): List<RadioQueueItem> {
        val seen = existingUpcomingIds.toMutableSet()
        val out = mutableListOf<RadioQueueItem>()
        for (item in scored) {
            if (out.size >= limit) break
            val id = item.candidate.trackId
            if (id.isBlank() || !item.candidate.playable || !seen.add(id)) continue
            out += RadioQueueItem(
                sessionId = sessionId,
                trackId = id,
                title = item.candidate.title,
                artist = item.candidate.artist,
                album = item.candidate.album,
                albumId = item.candidate.albumId,
                coverUri = item.candidate.coverUri,
                durationMs = item.candidate.durationMs,
                artistIds = item.candidate.artistIds,
                queuePosition = startPosition + out.size,
                score = item.score,
                reason = item.reason,
                status = QueueStatus.PENDING,
            )
        }
        return out
    }

    /** Appends [trackId] into a bounded recently-played list, moving repeats to the end. */
    fun pushRecent(recent: List<String>, trackId: String): List<String> {
        if (trackId.isBlank()) return recent
        return (recent.filterNot { it == trackId } + trackId).takeLast(maxRecentlyPlayed)
    }

    companion object {
        const val DEFAULT_INITIAL_QUEUE_SIZE = 18
        const val DEFAULT_REPLENISH_THRESHOLD = 6
        const val DEFAULT_MAX_RECENT = 80
        const val BASE_RETRY_MS = 5_000L
        const val MAX_RETRY_MS = 80_000L
    }
}
