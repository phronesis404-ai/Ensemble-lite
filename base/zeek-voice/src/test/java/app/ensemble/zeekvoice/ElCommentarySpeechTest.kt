/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** focused tests for the caller-provided speech path used by EL DJ commentary. */
class ElCommentarySpeechTest {
    private fun prefs(
        enabled: Boolean = true,
        provider: TtsProvider = TtsProvider.EDGE_TTS,
        style: VoiceStyle = VoiceStyle.BALANCED,
        rate: Float = 1.0f,
        pitch: Float = 1.0f,
        allowFallback: Boolean = true,
    ) = VoicePrefsSnapshot(
        enabled = enabled,
        provider = provider,
        style = style,
        rate = rate,
        pitch = pitch,
        allowFallback = allowFallback,
    )

    @Test fun directLineSpeaksEvenWhenZeekIsDisabled() {
        val plan = SpeechLinePlanner.planDirect(
            text = "Keeping this run moving.",
            volumeOverride = 0.4f,
            prefs = prefs(enabled = false),
        )
        assertNotNull("speakLine must not depend on Zeek's enabled flag", plan)
        assertEquals("Keeping this run moving.", plan!!.text)
        assertEquals(0.4f, plan.volumeOverride!!, 0.0001f)
        // Event commentary keeps the Zeek switch, so the two paths stay distinct.
        assertFalse(SpeechLinePlanner.eventsAllowed(false))
        assertTrue(SpeechLinePlanner.eventsAllowed(true))
    }

    @Test fun directLineKeepsActiveProviderStyleAndFallback() {
        val plan = SpeechLinePlanner.planDirect(
            text = "  Something new for you here.  ",
            volumeOverride = 0.7f,
            prefs = prefs(
                enabled = false,
                provider = TtsProvider.EIST_TTS,
                style = VoiceStyle.ENERGETIC,
                allowFallback = false,
            ),
        )!!
        assertEquals("Something new for you here.", plan.text)
        assertEquals(TtsProvider.EIST_TTS, plan.provider)
        assertEquals(VoiceStyle.ENERGETIC, plan.style)
        assertFalse(plan.allowFallback)
        assertEquals(0.7f, plan.volumeOverride!!, 0.0001f)
    }

    @Test fun volumeOverrideIsRespectedAndClamped() {
        val base = prefs(enabled = false)
        assertEquals(0.25f, SpeechLinePlanner.planDirect("Line", 0.25f, base)!!.volumeOverride!!, 0.0001f)
        assertEquals(0.0f, SpeechLinePlanner.planDirect("Line", -0.5f, base)!!.volumeOverride!!, 0.0001f)
        assertEquals(1.0f, SpeechLinePlanner.planDirect("Line", 2.5f, base)!!.volumeOverride!!, 0.0001f)
        // No override means the saved Zeek voice volume applies at playback time.
        assertNull(SpeechLinePlanner.planDirect("Line", null, base)!!.volumeOverride)
    }

    @Test fun outputVolumePrefersLiveOverrideOverSavedVolume() {
        assertEquals(0.3f, SpeechVolume.resolve(0.3f, 1.0f), 0.0001f)
        assertEquals(0.8f, SpeechVolume.resolve(null, 0.8f), 0.0001f)
        assertEquals(1.0f, SpeechVolume.resolve(null, 1.7f), 0.0001f)
        assertEquals(0.0f, SpeechVolume.resolve(null, -0.2f), 0.0001f)
        assertEquals(0.6f, SpeechVolume.resolve(0.6f, 0.2f), 0.0001f)
    }

    @Test fun blankLineIsNotSpoken() {
        assertNull(SpeechLinePlanner.planDirect("", 0.5f, prefs(enabled = false)))
        assertNull(SpeechLinePlanner.planDirect("   \n\t ", 0.5f, prefs(enabled = false)))
        assertNotNull(SpeechLinePlanner.planDirect("Hello", 0f, prefs(enabled = false)))
    }

    @Test fun directLineAppliesStyleRateAndPitchWithinLimits() {
        val fast = SpeechLinePlanner.planDirect(
            text = "Go",
            volumeOverride = 0.5f,
            prefs = prefs(style = VoiceStyle.ENERGETIC, rate = 1.0f, pitch = 1.0f),
        )!!
        assertEquals(1.18f, fast.rate, 0.0001f)
        assertEquals(1.12f, fast.pitch, 0.0001f)

        val clamped = SpeechLinePlanner.planDirect(
            text = "Go",
            volumeOverride = 0.5f,
            prefs = prefs(style = VoiceStyle.ENERGETIC, rate = 1.8f, pitch = 1.6f),
        )!!
        assertEquals(VoiceRepository.MAX_RATE, clamped.rate, 0.0001f)
        assertEquals(VoiceRepository.MAX_PITCH, clamped.pitch, 0.0001f)
    }
}
