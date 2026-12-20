/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Separated TTS providers supported by Zeek.
 *
 * Each provider keeps its own voice catalog, credentials, and configuration;
 * voices are never merged into one synthetic list.
 */
enum class TtsProvider(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val subtitle: String,
    val isOnline: Boolean,
) {
    EDGE_TTS(
        id = "edge",
        displayName = "Microsoft Edge TTS",
        shortLabel = "Edge TTS",
        subtitle = "Primary online neural voices · no API key",
        isOnline = true,
    ),
    EIST_TTS(
        id = "eist",
        displayName = "Éist TTS",
        shortLabel = "Éist TTS",
        subtitle = "Secondary online API · free personal key",
        isOnline = true,
    ),
    ;

    companion object {
        fun fromId(id: String?): TtsProvider =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: EDGE_TTS
    }
}

/** Supported output formats for Éist (`POST https://speech.eist.app/v1/audio/speech`). */
enum class EistAudioFormat(
    val apiValue: String,
    val fileExtension: String,
    val mimeType: String,
    val displayLabel: String,
) {
    MP3("mp3", "mp3", "audio/mpeg", "MP3 (64 kbps)"),
    OPUS("opus", "ogg", "audio/ogg; codecs=opus", "Opus (compact)"),
    WAV("wav", "wav", "audio/wav", "WAV (lossless)"),
    PCM("pcm", "pcm", "audio/pcm", "PCM (24 kHz raw)"),
    ;

    companion object {
        fun fromApiValue(value: String?): EistAudioFormat =
            entries.firstOrNull { it.apiValue.equals(value?.trim(), ignoreCase = true) } ?: MP3
    }
}

/** Metadata for a Microsoft Edge neural voice returned by the live Edge voice list. */
data class EdgeTtsVoice(
    val shortName: String,
    val friendlyName: String,
    val locale: String,
    val gender: String,
    val categories: List<String> = emptyList(),
) {
    val languageCode: String
        get() = locale.substringBefore('-').lowercase(Locale.ROOT)

    val displayName: String
        get() {
            val cleaned = friendlyName
                .removePrefix("Microsoft ")
                .substringBefore(" Online")
                .trim()
            return if (cleaned.isNotBlank()) cleaned else shortName
        }

    val isMale: Boolean
        get() = gender.equals("Male", ignoreCase = true)
}

/** Persisted settings specific to Microsoft Edge TTS. */
data class EdgeTtsSettings(
    val voice: String = DEFAULT_VOICE,
    val language: String = "en-US",
    val ratePercent: Int = 0,
    val pitchHz: Int = 0,
) {
    fun normalized(): EdgeTtsSettings = copy(
        voice = voice.trim().ifBlank { DEFAULT_VOICE },
        language = language.trim().ifBlank { deriveLocaleFromVoice(voice) },
        ratePercent = ratePercent.coerceIn(MIN_RATE_PERCENT, MAX_RATE_PERCENT),
        pitchHz = pitchHz.coerceIn(MIN_PITCH_HZ, MAX_PITCH_HZ),
    )

    companion object {
        const val DEFAULT_VOICE = "en-US-AndrewMultilingualNeural"
        const val MIN_RATE_PERCENT = -50
        const val MAX_RATE_PERCENT = 100
        const val MIN_PITCH_HZ = -50
        const val MAX_PITCH_HZ = 50

        fun deriveLocaleFromVoice(shortName: String): String {
            val parts = shortName.trim().split('-')
            return if (parts.size >= 2) "${parts[0]}-${parts[1]}" else "en-US"
        }

        fun formatRatePercent(percent: Int): String {
            val clamped = percent.coerceIn(MIN_RATE_PERCENT, MAX_RATE_PERCENT)
            return if (clamped >= 0) "+${clamped}%" else "${clamped}%"
        }

        fun formatPitchHz(hz: Int): String {
            val clamped = hz.coerceIn(MIN_PITCH_HZ, MAX_PITCH_HZ)
            return if (clamped >= 0) "+${clamped}Hz" else "${clamped}Hz"
        }

        /** Converts a global/style rate multiplier (e.g. 1.08f) into an Edge prosody percentage offset. */
        fun ratePercentDelta(multiplier: Float): Int =
            ((multiplier.coerceIn(0.5f, 1.8f) - 1f) * 100f).toInt()

        /** Converts a global/style pitch multiplier (e.g. 0.96f) into an Edge prosody Hz offset. */
        fun pitchHzDelta(multiplier: Float): Int =
            ((multiplier.coerceIn(0.5f, 1.6f) - 1f) * 50f).toInt()
    }
}

/** Metadata for an Éist voice returned by `GET https://speech.eist.app/v1/voices`. */
data class EistTtsVoice(
    val id: String,
    val name: String,
    val language: String,
    val accent: String,
    val gender: String,
) {
    val displayName: String
        get() = listOf(name, accent.takeIf(String::isNotBlank)).filterNotNull().joinToString(" · ")

    val isMale: Boolean
        get() = gender.equals("male", ignoreCase = true)
}

/** Daily allowance snapshot returned by `GET https://speech.eist.app/v1/usage`. */
data class EistUsageInfo(
    val usedSeconds: Double,
    val leftSeconds: Double,
    val limitSeconds: Double,
    val extraReadySeconds: Double = 0.0,
    val resetsAt: String = "",
    val resetsAtMs: Long? = null,
)

/** Persisted settings specific to Éist TTS. The API key is device-local and excluded from backups. */
data class EistTtsSettings(
    val apiKey: String = "",
    val voice: String = DEFAULT_VOICE,
    val format: EistAudioFormat = EistAudioFormat.MP3,
    val model: String = MODEL_ID,
) {
    val isConfigured: Boolean
        get() = apiKey.trim().isNotBlank() && voice.trim().isNotBlank()

    fun normalized(): EistTtsSettings = copy(
        apiKey = apiKey.trim(),
        voice = voice.trim().ifBlank { DEFAULT_VOICE },
        model = MODEL_ID,
    )

    companion object {
        const val ENDPOINT = "https://speech.eist.app/v1/audio/speech"
        const val VOICES_ENDPOINT = "https://speech.eist.app/v1/voices"
        const val USAGE_ENDPOINT = "https://speech.eist.app/v1/usage"
        const val SIGNUP_URL = "https://eist.app/text-to-speech"
        const val MODEL_ID = "eist-1"
        const val DEFAULT_VOICE = "am_michael"
        const val MAX_INPUT_CHARS = 4096
        const val ATTRIBUTION_LINE = "AI voice by Éist (eist.app)"
    }
}

/** Request passed to a remote TTS provider. */
data class TtsSynthesisRequest(
    val text: String,
    val rateMultiplier: Float = 1.0f,
    val pitchMultiplier: Float = 1.0f,
    /** Ephemeral provider settings override used for non-destructive voice previews. */
    val edgeSettingsOverride: EdgeTtsSettings? = null,
    val eistSettingsOverride: EistTtsSettings? = null,
)

/** Audio output ready for non-blocking playback. */
data class TtsAudioFile(
    val file: File,
    val format: String,
    val provider: TtsProvider,
    val fromCache: Boolean = false,
    val contentType: String? = null,
)

/** Typed provider error preserving HTTP status, rate-limit Retry-After, and Éist error codes. */
class TtsProviderException(
    message: String,
    val provider: TtsProvider,
    val httpCode: Int? = null,
    val errorCode: String? = null,
    val retryAfterSeconds: Long? = null,
    val resetsAtMs: Long? = null,
    val userActionRequired: Boolean = false,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/** Engine-agnostic interface implemented by remote online TTS providers. */
interface RemoteTtsProvider {
    val provider: TtsProvider
    val isConfigured: Boolean
    val outputExtension: String

    /** Effective file extension for [request], accounting for per-request overrides (e.g. previews). */
    fun outputExtensionFor(request: TtsSynthesisRequest): String = outputExtension

    fun cacheKeyFor(request: TtsSynthesisRequest): String
    suspend fun synthesizeToFile(request: TtsSynthesisRequest, targetFile: File): Result<TtsAudioFile>
    fun cancelActive()
}

internal fun sha256Hex(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    val out = StringBuilder(digest.size * 2)
    for (b in digest) {
        val v = b.toInt() and 0xFF
        out.append("0123456789abcdef"[v ushr 4])
        out.append("0123456789abcdef"[v and 0x0F])
    }
    return out.toString()
}
