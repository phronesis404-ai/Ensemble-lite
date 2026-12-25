/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

/**
 * Occasional, restrained DJ commentary policy. EL is not a conversational chatbot: it speaks
 * roughly every 3–5 songs, adapts to session conditions, avoids repeating lines, and never
 * narrates every recommendation. Voice volume is controlled independently of music volume.
 */
class DjVoiceEngine {

    private var tracksSincePrompt = 0
    private var tracksTotal = 0
    private var nextInterval = 4
    private val recentLines = ArrayDeque<String>()
    private var lastCategory: ElCommentaryCategory? = null

    fun reset() {
        tracksSincePrompt = 0
        tracksTotal = 0
        nextInterval = 4
        recentLines.clear()
        lastCategory = null
    }

    /** Called for each track that starts; advances the commentary cadence. */
    fun onTrackStarted() {
        tracksSincePrompt++
        tracksTotal++
    }

    /** Adaptive interval 3..5 songs, rotating with session progression. */
    fun intervalFor(tracksTotal: Int): Int = 3 + Math.floorMod(tracksTotal, 3)

    fun maybePrompt(
        settings: ElVoiceSettings,
        session: ElSessionProfile,
        role: ElTrackRole,
        discoveryKind: ElDiscoveryKind?,
        discoveryChanged: Boolean = false,
    ): ElCommentaryPrompt? {
        if (!settings.enabled || settings.volume <= 0f) return null
        val forced = discoveryChanged
        if (!forced && tracksSincePrompt < nextInterval) return null
        // A setting change should not fire twice in a row without any song in between.
        if (forced && tracksSincePrompt == 0 && tracksTotal > 0) return null

        val category = when {
            discoveryChanged -> ElCommentaryCategory.DISCOVERY_SETTING_CHANGE
            role == ElTrackRole.FAVOURITE -> ElCommentaryCategory.FAVOURITE_AHEAD
            role == ElTrackRole.BRIDGE -> ElCommentaryCategory.DIRECTION_CHANGE
            discoveryKind == ElDiscoveryKind.ADJACENT_GENRE ||
                discoveryKind == ElDiscoveryKind.ADVENTUROUS_DIRECTION -> ElCommentaryCategory.DISCOVERY
            role == ElTrackRole.DISCOVERY -> ElCommentaryCategory.DISCOVERY
            discoveryKind == ElDiscoveryKind.REDISCOVERY -> ElCommentaryCategory.TRANSITION
            else -> ElCommentaryCategory.SESSION_OBSERVATION
        }

        val pool = linesFor(category, session)
        val line = pool.firstOrNull { it !in recentLines }
            ?: pool.firstOrNull { it != recentLines.lastOrNull() }
            ?: pool.first()
        recentLines.addLast(line)
        while (recentLines.size > MAX_RECENT_LINES) recentLines.removeFirst()

        tracksSincePrompt = 0
        // Slightly more frequent after discoveries or direction shifts, calmer in steady passages.
        val baseNext = intervalFor(tracksTotal)
        nextInterval = when {
            discoveryChanged -> maxOf(3, baseNext - 1)
            session.explorationTendency >= 0.65f -> maxOf(3, baseNext - 1)
            else -> baseNext.coerceIn(3, 5)
        }
        lastCategory = category
        return ElCommentaryPrompt(category, line)
    }

    private fun linesFor(category: ElCommentaryCategory, session: ElSessionProfile): List<String> = when (category) {
        ElCommentaryCategory.DISCOVERY -> listOf(
            "Something new for you here. I think it fits where we are.",
            "Trying a fresh direction that still sits in the pocket.",
            "A discovery that keeps the thread of the last few tracks.",
        )
        ElCommentaryCategory.DIRECTION_CHANGE -> listOf(
            "Let's turn the sound a little and keep the energy.",
            "Shifting gear here while we stay in the groove.",
            "A small change of scenery before we settle back in.",
        )
        ElCommentaryCategory.TRANSITION -> listOf(
            "Pulling one back from your rotation for a moment.",
            "Here is one you have not heard in a while.",
        )
        ElCommentaryCategory.FAVOURITE_AHEAD -> listOf(
            "Bringing back a favourite to anchor the session.",
            "You know this one. Keeping it close for a moment.",
        )
        ElCommentaryCategory.DISCOVERY_SETTING_CHANGE -> listOf(
            "Got it. Adjusting how far we wander from your usual taste.",
            "Dialling the mix in where you want it.",
        )
        ElCommentaryCategory.SESSION_OBSERVATION -> listOf(
            "Keeping this run moving.",
            "Still finding the right shape for this session.",
            "Holding the mood steady for now.",
        )
    }

    companion object {
        private const val MAX_RECENT_LINES = 8
    }
}
