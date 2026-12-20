/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

/**
 * Interprets playback completion and skip behaviour into weighted [ListeningEvent]s.
 * Keeps a bounded in-memory ring of recent events for repeat detection and persistence.
 */
class ListeningEventTracker(
    private val maxEvents: Int = DEFAULT_MAX_EVENTS,
    initialEvents: List<ListeningEvent> = emptyList(),
) {
    private val events = ArrayDeque<ListeningEvent>(maxEvents)
    private val lock = Any()

    init {
        initialEvents.takeLast(maxEvents).forEach(events::addLast)
    }

    /** Records an event and automatically promotes repeated recent listens to include a REPEAT signal. */
    fun record(event: ListeningEvent): List<ListeningEvent> = synchronized(lock) {
        val emitted = mutableListOf(event)
        val isPositiveListen = event.eventType == ListeningEventType.PLAY || event.eventType == ListeningEventType.COMPLETE
        if (isPositiveListen && event.completionPct >= 0.35) {
            val recentSame = events.count { prev ->
                prev.trackId == event.trackId &&
                    (prev.eventType == ListeningEventType.PLAY || prev.eventType == ListeningEventType.COMPLETE) &&
                    event.timestampMs - prev.timestampMs in 1..REPEAT_WINDOW_MS
            }
            if (recentSame >= 1) {
                emitted += event.copy(eventType = ListeningEventType.REPEAT)
            }
        }
        emitted.forEach { e ->
            events.addLast(e)
            while (events.size > maxEvents) events.removeFirst()
        }
        emitted
    }

    fun snapshot(): List<ListeningEvent> = synchronized(lock) { events.toList() }

    companion object {
        const val DEFAULT_MAX_EVENTS = 500
        private const val REPEAT_WINDOW_MS = 24L * 60L * 60L * 1000L

        /**
         * Classifies a finished/changed track accurately:
         * - >= 80% completion -> `COMPLETE`
         * - skipped before 20% (or < 30s) -> `SKIP_EARLY` (moderate negative, never an explicit dislike)
         * - skipped between 20% and 79% -> `SKIP_LATE` (weaker negative)
         * - natural partial play -> `PLAY`
         */
        fun classifyListenEnd(
            playedMs: Long,
            durationMs: Long,
            wasSkipped: Boolean,
        ): Pair<ListeningEventType, Double> {
            val safePlayed = playedMs.coerceAtLeast(0L)
            val pct = if (durationMs > 0L) (safePlayed.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0)
            else if (safePlayed >= 150_000L) 0.85
            else if (safePlayed >= 45_000L) 0.45
            else 0.10

            val type = when {
                pct >= 0.80 -> ListeningEventType.COMPLETE
                wasSkipped && (pct < 0.20 || safePlayed < 30_000L) -> ListeningEventType.SKIP_EARLY
                wasSkipped -> ListeningEventType.SKIP_LATE
                else -> ListeningEventType.PLAY
            }
            return type to pct
        }
    }
}
