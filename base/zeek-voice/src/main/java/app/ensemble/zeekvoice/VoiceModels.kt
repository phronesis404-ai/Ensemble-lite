/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

/** Supported online speech synthesis runtimes. */
enum class VoiceEngineType(val displayLabel: String) {
    EDGE_TTS("Microsoft Edge TTS"),
    EIST_TTS("Éist TTS"),
}

/** Delivery tone & energy preset applied to both spoken phrasing and prosody tuning. */
enum class VoiceStyle(
    val displayName: String,
    val description: String,
    val rateMultiplier: Float,
    val pitchMultiplier: Float,
) {
    NEUTRAL(
        displayName = "Neutral",
        description = "Calm, steady, understated delivery.",
        rateMultiplier = 0.88f,
        pitchMultiplier = 0.90f,
    ),
    BALANCED(
        displayName = "Balanced",
        description = "Natural conversational radio-host flow.",
        rateMultiplier = 1.00f,
        pitchMultiplier = 1.00f,
    ),
    ENERGETIC(
        displayName = "Energetic",
        description = "Upbeat, faster, punchier DJ energy.",
        rateMultiplier = 1.18f,
        pitchMultiplier = 1.12f,
    ),
}

/** How often Zeek is allowed to jump in with short commentary. */
enum class CommentaryFrequency(
    val displayName: String,
    val description: String,
    val minGapMs: Long,
    val allowTrackIntro: Boolean,
    val allowQueueChange: Boolean,
    val allowLikeReaction: Boolean,
    val trackIntroEveryN: Int,
) {
    OFF(
        displayName = "Off",
        description = "No spoken commentary.",
        minGapMs = Long.MAX_VALUE,
        allowTrackIntro = false,
        allowQueueChange = false,
        allowLikeReaction = false,
        trackIntroEveryN = Int.MAX_VALUE,
    ),
    LOW(
        displayName = "Rare",
        description = "At most once every 10 songs.",
        minGapMs = 360_000L,
        allowTrackIntro = true,
        allowQueueChange = false,
        allowLikeReaction = false,
        trackIntroEveryN = 10,
    ),
    MEDIUM(
        displayName = "Balanced",
        description = "At most once every 6 songs.",
        minGapMs = 240_000L,
        allowTrackIntro = true,
        allowQueueChange = false,
        allowLikeReaction = false,
        trackIntroEveryN = 6,
    ),
    HIGH(
        displayName = "Regular",
        description = "At most once every 3 songs.",
        minGapMs = 180_000L,
        allowTrackIntro = true,
        allowQueueChange = false,
        allowLikeReaction = false,
        trackIntroEveryN = 3,
    ),
}

enum class CommentaryTrigger {
    SESSION_START,
    TRACK_START,
    VIBE_SHIFT,
    QUEUE_CHANGE,
    TRACK_LIKED,
    TRACK_DISLIKED,
    DISCOVERY,
    STYLE_SHIFT,
    SLEEP_WIND_DOWN,
    TEST_PREVIEW,
}

/** Live status exposed to Voice Studio and Zeek screens. */
data class SpeechStatus(
    val runtimeReady: Boolean = true,
    val activeVoiceName: String = "",
    val activeEngine: VoiceEngineType = VoiceEngineType.EDGE_TTS,
    val activeProvider: TtsProvider = TtsProvider.EDGE_TTS,
    val speaking: Boolean = false,
    val synthesizing: Boolean = false,
    val fromCache: Boolean = false,
    val fallbackFrom: TtsProvider? = null,
    val lastError: String? = null,
    val lastLine: String? = null,
    val lastLatencyMs: Long? = null,
)

/** Context snapshot handed to [ZeekCommentaryPolicy] when deciding what Zeek says. */
data class CommentaryContext(
    val trigger: CommentaryTrigger,
    val trackTitle: String = "",
    val artistName: String = "",
    val previousTrackTitle: String = "",
    val vibeName: String = "",
    val previousVibeName: String = "",
    val bpm: Int? = null,
    val previousBpm: Int? = null,
    val styleLabel: String = "",
    val queueCount: Int = 0,
    val sleepMinutes: Int = 0,
    val trackNumberInSession: Int = 0,
    val isPaused: Boolean = false,
    val isSeeking: Boolean = false,
    val isUserInteracting: Boolean = false,
    val nowMs: Long = System.currentTimeMillis(),
)
