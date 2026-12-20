/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.api

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportReminderAccentTest {
    @Test fun adaptiveUsesLiveCoverAccentWhenPresent() {
        val cover = Color(0xFF3FA9F5)
        val fallback = Color(0xFFFF4F7B)
        assertEquals(cover, SupportReminder.resolveAccentColor(SupportReminder.Accent.ADAPTIVE, cover, fallback))
    }

    @Test fun adaptiveFallsBackWhenNoCoverAccentIsAvailable() {
        val fallback = Color(0xFF1ED760)
        assertEquals(fallback, SupportReminder.resolveAccentColor(SupportReminder.Accent.ADAPTIVE, null, fallback))
    }

    @Test fun staticAccentIgnoresLiveCoverAccent() {
        val cover = Color(0xFF3FA9F5)
        val fallback = Color(0xFFFF4F7B)
        assertEquals(
            SupportReminder.Accent.PINK.color,
            SupportReminder.resolveAccentColor(SupportReminder.Accent.PINK, cover, fallback),
        )
    }

    @Test fun adaptiveIsExcludedFromLauncherIconAliases() {
        assertTrue(SupportReminder.Accent.ADAPTIVE.isAdaptive)
        assertFalse(SupportReminder.Accent.iconEntries.contains(SupportReminder.Accent.ADAPTIVE))
        assertFalse(SupportReminder.Accent.iconEntries.contains(SupportReminder.Accent.TEAL))
        assertEquals(5, SupportReminder.Accent.iconEntries.size)
        assertEquals(13, SupportReminder.Accent.entries.size)
    }

    @Test fun hexFormattingAndParsingRoundTrip() {
        assertEquals("#2DD4BF", SupportReminder.formatHex(Color(0xFF2DD4BF)))
        assertEquals("#FF4F7B", SupportReminder.formatHex(Color(0xFFFF4F7B)))
        assertEquals(Color(0xFF2DD4BF), SupportReminder.parseHexColor("#2dd4bf"))
        assertEquals(Color(0xFFE5C158), SupportReminder.parseHexColor(" e5c158 "))
        assertEquals(null, SupportReminder.parseHexColor("#FFF"))
        assertEquals(null, SupportReminder.parseHexColor("#12345678"))
        assertEquals(null, SupportReminder.parseHexColor("not-hex"))
    }

    @Test fun customCoverHexOverridesSelectedAccent() {
        val cover = Color(0xFF3FA9F5)
        val pinned = Color(0xFF2DD4BF)
        val fallback = Color(0xFFFF4F7B)
        assertEquals(
            pinned,
            SupportReminder.resolveAccentColor(SupportReminder.Accent.ADAPTIVE, cover, fallback, customColor = pinned),
        )
        assertEquals(
            pinned,
            SupportReminder.resolveAccentColor(SupportReminder.Accent.PINK, cover, fallback, customColor = pinned),
        )
    }
}
