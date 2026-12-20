/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import app.myspoti.automix.DjVibe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZeekFeaturesTest {
    @Test fun timeAwareMapsHoursToConsistentVibesAndLabels() {
        assertEquals(DjVibe.ASCEND, ZeekTimeAware.suggestedVibe(7))
        assertEquals(DjVibe.WORKOUT, ZeekTimeAware.suggestedVibe(18))
        assertEquals(DjVibe.NIGHT_DRIVE, ZeekTimeAware.suggestedVibe(22))
        assertEquals(DjVibe.CHILL, ZeekTimeAware.suggestedVibe(2))
        assertTrue(ZeekTimeAware.shortLabel(22).contains("Night"))
    }

    @Test fun customVibeJsonRoundTripsCleanly() {
        val sample = app.myspoti.automix.DjVibeSpec(
            id = "custom-1234",
            displayName = "Late Studio",
            startEnergy = 0.3,
            targetEnergy = 0.78,
            startBpm = 96.0,
            targetBpm = 124.0,
            discoveryBias = 0.25,
            focusGenres = setOf("synthwave", "indie"),
        )
        val encoded = CustomVibeStore.toJsonArray(listOf(sample)).toString()
        val decoded = CustomVibeStore.parseList(encoded)
        assertEquals(1, decoded.size)
        assertEquals(sample.id, decoded[0].id)
        assertEquals(sample.displayName, decoded[0].displayName)
        assertEquals(sample.startBpm, decoded[0].startBpm, 0.001)
        assertEquals(sample.targetBpm, decoded[0].targetBpm, 0.001)
        assertEquals(sample.discoveryBias, decoded[0].discoveryBias, 0.001)
        assertEquals(sample.focusGenres, decoded[0].focusGenres)
    }

    @Test fun compactReasonTagsPickAtMostTwoScannablePills() {
        val tags = compactReasonTags(
            listOf(
                "moves toward the ascend tempo (118 BPM, Deezer)",
                "artist connection",
                "you've liked this track before",
            ),
        )
        assertEquals(listOf("Curve fit", "Seed match"), tags)
    }
}
