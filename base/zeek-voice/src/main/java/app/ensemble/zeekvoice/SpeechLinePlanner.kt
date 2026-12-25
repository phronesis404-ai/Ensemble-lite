/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

/** Preferences snapshot used to plan a speech request. */
internal data class VoicePrefsSnapshot(
    val enabled: Boolean,
    val provider: TtsProvider,
    val style: VoiceStyle,
    val rate: Float,
    val pitch: Float,
    val allowFallback: Boolean,
)

/**
 * Pure planning for speech requests. Caller-provided lines (such as EL DJ commentary) are
 * independent of Zeek's own on/off switch, while event commentary still checks it.
 */
internal object SpeechLinePlanner {
    data class DirectPlan(
        val text: String,
        val provider: TtsProvider,
        val style: VoiceStyle,
        val rate: Float,
        val pitch: Float,
        val allowFallback: Boolean,
        val volumeOverride: Float?,
    )

    /** Plans a direct line. [prefs]`[VoicePrefsSnapshot.enabled]` is intentionally not checked. */
    fun planDirect(text: String, volumeOverride: Float?, prefs: VoicePrefsSnapshot): DirectPlan? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        return DirectPlan(
            text = clean,
            provider = prefs.provider,
            style = prefs.style,
            rate = (prefs.rate * prefs.style.rateMultiplier)
                .coerceIn(VoiceRepository.MIN_RATE, VoiceRepository.MAX_RATE),
            pitch = (prefs.pitch * prefs.style.pitchMultiplier)
                .coerceIn(VoiceRepository.MIN_PITCH, VoiceRepository.MAX_PITCH),
            allowFallback = prefs.allowFallback,
            volumeOverride = volumeOverride?.let(SpeechVolume::clamp),
        )
    }

    /** Event commentary (journey triggers) remains gated by Zeek's own enabled switch. */
    fun eventsAllowed(enabled: Boolean): Boolean = enabled
}

/** Resolves the speech output volume from a per-line override and the saved preference. */
internal object SpeechVolume {
    fun clamp(volume: Float): Float = volume.coerceIn(0f, 1f)

    fun resolve(volumeOverride: Float?, savedVolume: Float): Float =
        clamp(volumeOverride ?: savedVolume)
}
