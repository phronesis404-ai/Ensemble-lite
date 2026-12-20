/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZeekCommentaryPolicyTest {
    @Test fun respectsOffFrequencyExceptTestPreview() {
        val policy = ZeekCommentaryPolicy()
        assertNull(policy.decide(CommentaryContext(CommentaryTrigger.VIBE_SHIFT, vibeName = "Workout", nowMs = 1_000L), CommentaryFrequency.OFF))
        assertNotNull(policy.decide(CommentaryContext(CommentaryTrigger.TEST_PREVIEW, trackTitle = "Starboy", nowMs = 2_000L), CommentaryFrequency.OFF))
    }

    @Test fun suppressesDuringPauseSeekOrUserInteraction() {
        val policy = ZeekCommentaryPolicy()
        assertNull(policy.decide(CommentaryContext(CommentaryTrigger.VIBE_SHIFT, vibeName = "Chill", isPaused = true, nowMs = 1_000L), CommentaryFrequency.HIGH))
        assertNull(policy.decide(CommentaryContext(CommentaryTrigger.VIBE_SHIFT, vibeName = "Chill", isSeeking = true, nowMs = 2_000L), CommentaryFrequency.HIGH))
        assertNull(policy.decide(CommentaryContext(CommentaryTrigger.VIBE_SHIFT, vibeName = "Chill", isUserInteracting = true, nowMs = 3_000L), CommentaryFrequency.HIGH))
        assertTrue(policy.shouldSuppressForInteraction(lastInteractionAtMs = 10_000L, nowMs = 15_000L))
        assertFalse(policy.shouldSuppressForInteraction(lastInteractionAtMs = 10_000L, nowMs = 20_000L))
    }

    @Test fun enforcesThreeToTenSongCadenceAndMinGap() {
        val policy = ZeekCommentaryPolicy()
        // Regular (HIGH) waits at least 3 tracks before speaking.
        assertNull(policy.decide(CommentaryContext(CommentaryTrigger.TRACK_START, trackTitle = "1", artistName = "A", nowMs = 100_000L), CommentaryFrequency.HIGH))
        assertNull(policy.decide(CommentaryContext(CommentaryTrigger.TRACK_START, trackTitle = "2", artistName = "A", nowMs = 101_000L), CommentaryFrequency.HIGH))
        val spoken = policy.decide(CommentaryContext(CommentaryTrigger.TRACK_START, trackTitle = "3", artistName = "A", nowMs = 102_000L), CommentaryFrequency.HIGH)
        assertNotNull(spoken)
        // Too soon after previous announcement even after 3 more tracks.
        assertNull(policy.decide(CommentaryContext(CommentaryTrigger.TRACK_START, trackTitle = "4", artistName = "A", nowMs = 110_000L), CommentaryFrequency.HIGH))
        assertNull(policy.decide(CommentaryContext(CommentaryTrigger.TRACK_START, trackTitle = "5", artistName = "A", nowMs = 120_000L), CommentaryFrequency.HIGH))
        assertNull(policy.decide(CommentaryContext(CommentaryTrigger.TRACK_START, trackTitle = "6", artistName = "A", nowMs = 130_000L), CommentaryFrequency.HIGH))
        // After cooldown (>= 180s) and >= 3 tracks, next line speaks without repeating back-to-back.
        val next = policy.decide(CommentaryContext(CommentaryTrigger.TRACK_START, trackTitle = "7", artistName = "A", nowMs = 310_000L), CommentaryFrequency.HIGH)
        assertNotNull(next)
        assertNotEquals(spoken, next)

        // Balanced (MEDIUM) waits 6 songs; Rare (LOW) waits 10 songs.
        assertEquals(10, CommentaryFrequency.LOW.trackIntroEveryN)
        assertEquals(6, CommentaryFrequency.MEDIUM.trackIntroEveryN)
        assertEquals(3, CommentaryFrequency.HIGH.trackIntroEveryN)
    }

    @Test fun neverSpeaksOnLikesDislikesOrRoutineQueueChurn() {
        val policy = ZeekCommentaryPolicy()
        listOf(CommentaryFrequency.LOW, CommentaryFrequency.MEDIUM, CommentaryFrequency.HIGH).forEach { freq ->
            assertNull(policy.decide(CommentaryContext(CommentaryTrigger.TRACK_LIKED, nowMs = 100_000L), freq))
            assertNull(policy.decide(CommentaryContext(CommentaryTrigger.TRACK_DISLIKED, nowMs = 200_000L), freq))
            assertNull(policy.decide(CommentaryContext(CommentaryTrigger.QUEUE_CHANGE, queueCount = 8, nowMs = 400_000L), freq))
            assertNull(policy.decide(CommentaryContext(CommentaryTrigger.DISCOVERY, trackTitle = "X", nowMs = 500_000L), freq))
        }
    }

    @Test fun sessionStartSpeaksOnceBypassesInteractionAndRespectsShortGuard() {
        val policy = ZeekCommentaryPolicy(sessionStartCooldownMs = 20_000L)
        assertNull(
            policy.decide(
                CommentaryContext(CommentaryTrigger.SESSION_START, vibeName = "Chill", nowMs = 1_000L),
                CommentaryFrequency.OFF,
            ),
        )
        assertNull(
            policy.decide(
                CommentaryContext(CommentaryTrigger.SESSION_START, vibeName = "Chill", isPaused = true, nowMs = 2_000L),
                CommentaryFrequency.MEDIUM,
            ),
        )
        // Bypasses interaction suppression because the user just tapped Start DJ.
        val first = policy.decide(
            CommentaryContext(
                CommentaryTrigger.SESSION_START,
                trackTitle = "Midnight City",
                vibeName = "Chill",
                isUserInteracting = true,
                nowMs = 10_000L,
            ),
            CommentaryFrequency.MEDIUM,
        )
        assertNotNull(first)
        // Rapid toggle spam inside cooldown is suppressed.
        assertNull(
            policy.decide(
                CommentaryContext(CommentaryTrigger.SESSION_START, vibeName = "Chill", nowMs = 15_000L),
                CommentaryFrequency.MEDIUM,
            ),
        )
        // After short guard, speaks again even though frequency.minGapMs (240s) hasn't elapsed.
        val second = policy.decide(
            CommentaryContext(CommentaryTrigger.SESSION_START, vibeName = "Focus", nowMs = 35_000L),
            CommentaryFrequency.MEDIUM,
        )
        assertNotNull(second)
    }

    @Test fun vibeAndStyleShiftsRespectCooldownAndSuppression() {
        val policy = ZeekCommentaryPolicy()
        val vibeLine = policy.decide(
            CommentaryContext(
                CommentaryTrigger.VIBE_SHIFT,
                previousVibeName = "Chill",
                vibeName = "Workout",
                nowMs = 100_000L,
            ),
            CommentaryFrequency.HIGH,
        )
        assertNotNull(vibeLine)
        // Inside HIGH minGapMs (180s), both STYLE_SHIFT and VIBE_SHIFT are suppressed.
        assertNull(
            policy.decide(
                CommentaryContext(CommentaryTrigger.STYLE_SHIFT, styleLabel = "higher energy", nowMs = 150_000L),
                CommentaryFrequency.HIGH,
            ),
        )
        assertNull(
            policy.decide(
                CommentaryContext(CommentaryTrigger.VIBE_SHIFT, vibeName = "Focus", nowMs = 200_000L),
                CommentaryFrequency.HIGH,
            ),
        )
        // After minGapMs, STYLE_SHIFT speaks (and stays quiet when paused/seeking/OFF).
        assertNull(
            policy.decide(
                CommentaryContext(CommentaryTrigger.STYLE_SHIFT, styleLabel = "a calmer pace", isSeeking = true, nowMs = 300_000L),
                CommentaryFrequency.HIGH,
            ),
        )
        assertNotNull(
            policy.decide(
                CommentaryContext(CommentaryTrigger.STYLE_SHIFT, styleLabel = "a calmer pace", trackTitle = "Dawn", nowMs = 300_000L),
                CommentaryFrequency.HIGH,
            ),
        )
    }

    @Test fun stripsRemasterClutterAndEnsuresPunctuation() {
        assertEquals("Midnight City", ZeekCommentaryPolicy.cleanTrackTitle("Midnight City (2023 Remaster)"))
        assertEquals("Starboy featuring Daft Punk", ZeekCommentaryPolicy.cleanTrackTitle("Starboy feat. Daft Punk"))
        assertEquals("Switching the mood to Chill.", ZeekCommentaryPolicy.formatForSpeech("Switching the mood to Chill"))
    }

    @Test fun voiceStylesProduceDistinctScriptsAndProsodyMultipliers() {
        val ctx = CommentaryContext(CommentaryTrigger.TEST_PREVIEW, trackTitle = "Starboy")
        val neutral = ZeekCommentaryPolicy().decide(ctx, CommentaryFrequency.MEDIUM, VoiceStyle.NEUTRAL)
        val balanced = ZeekCommentaryPolicy().decide(ctx, CommentaryFrequency.MEDIUM, VoiceStyle.BALANCED)
        val energetic = ZeekCommentaryPolicy().decide(ctx, CommentaryFrequency.MEDIUM, VoiceStyle.ENERGETIC)
        assertNotEquals(neutral, energetic)
        assertNotEquals(balanced, energetic)
        assertTrue(VoiceStyle.NEUTRAL.rateMultiplier < VoiceStyle.BALANCED.rateMultiplier)
        assertTrue(VoiceStyle.ENERGETIC.rateMultiplier > VoiceStyle.BALANCED.rateMultiplier)
        assertTrue(VoiceStyle.NEUTRAL.pitchMultiplier < VoiceStyle.BALANCED.pitchMultiplier)
        assertTrue(VoiceStyle.ENERGETIC.pitchMultiplier > VoiceStyle.BALANCED.pitchMultiplier)
    }
}
