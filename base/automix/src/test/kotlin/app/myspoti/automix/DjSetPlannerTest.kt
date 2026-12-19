/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DjSetPlannerTest {
    @Test fun zeekExposesTheSixRequestedModes() {
        assertEquals(listOf("Chill", "Workout", "Ascend", "Descend", "Night drive", "Party"), DjVibe.zeekModes.map { it.displayName })
    }

    @Test fun ascendAndDescendMoveTheirTargetsGraduallyAcrossTheSet() {
        assertTrue(DjVibe.ASCEND.energyAt(0.2) < DjVibe.ASCEND.energyAt(0.8))
        assertTrue(DjVibe.DESCEND.energyAt(0.2) > DjVibe.DESCEND.energyAt(0.8))
        assertTrue(DjVibe.ASCEND.bpmAt(0.2) < DjVibe.ASCEND.bpmAt(0.8))
        assertTrue(DjVibe.DESCEND.bpmAt(0.2) > DjVibe.DESCEND.bpmAt(0.8))
    }

    @Test fun ascendAndDescendUseGenreHintsWhenSpotifyAudioFeaturesAreUnavailable() {
        val calm = DjTrackCandidate("calm", "Calm", "Artist", DjTrackSource.SPOTIFY_STREAM, genres = setOf("ambient"))
        val vibrant = DjTrackCandidate("vibrant", "Vibrant", "Artist", DjTrackSource.SPOTIFY_STREAM, genres = setOf("edm"))

        val risingStart = DjSetPlanner.rankNext(null, listOf(vibrant, calm), DjVibe.ASCEND, modeProgress = 0.1)
        val risingEnd = DjSetPlanner.rankNext(null, listOf(vibrant, calm), DjVibe.ASCEND, modeProgress = 0.9)
        val fallingStart = DjSetPlanner.rankNext(null, listOf(vibrant, calm), DjVibe.DESCEND, modeProgress = 0.1)
        val fallingEnd = DjSetPlanner.rankNext(null, listOf(vibrant, calm), DjVibe.DESCEND, modeProgress = 0.9)

        assertEquals("calm", risingStart.first().track.id)
        assertEquals("vibrant", risingEnd.first().track.id)
        assertEquals("vibrant", fallingStart.first().track.id)
        assertEquals("calm", fallingEnd.first().track.id)
    }

    @Test fun peakVibePrefersAnEnergeticCandidate() {
        val current = local("now", energy = 0.45, bpm = 120.0, key = 0)
        val mellow = local("mellow", energy = 0.18, bpm = 120.0, key = 0)
        val peak = local("peak", energy = 0.88, bpm = 120.0, key = 0)

        val ranked = DjSetPlanner.rankNext(current, listOf(mellow, peak), DjVibe.PEAK)

        assertEquals("peak", ranked.first().track.id)
        assertTrue(ranked.first().reasons.any { it.contains("energy") })
    }

    @Test fun candidateCanNudgeSetTowardVibeWithoutJumpingToIt() {
        val current = local("now", energy = 0.20, bpm = 110.0, key = 0)
        val abrupt = local("abrupt", energy = 0.95, bpm = 110.0, key = 0)
        val gradual = local("gradual", energy = 0.48, bpm = 110.0, key = 0)

        val ranked = DjSetPlanner.rankNext(current, listOf(abrupt, gradual), DjVibe.PEAK)

        assertEquals("gradual", ranked.first().track.id)
        assertTrue(ranked.first().reasons.any { it.contains("moves toward") })
    }

    @Test fun tempoContinuityBreaksAnOtherwiseEqualTie() {
        val current = local("now", energy = 0.8, bpm = 120.0, key = 0)
        val distant = local("distant", energy = 0.8, bpm = 170.0, key = 0)
        val aligned = local("aligned", energy = 0.8, bpm = 123.0, key = 0)

        val ranked = DjSetPlanner.rankNext(current, listOf(distant, aligned), DjVibe.PEAK)

        assertEquals("aligned", ranked.first().track.id)
        assertTrue(ranked.first().reasons.any { it.contains("tempo") })
    }

    @Test fun compatibleKeyWinsWhenOtherFeaturesMatch() {
        val current = local("now", energy = 0.8, bpm = 120.0, key = 0)
        val distant = local("distant", energy = 0.8, bpm = 120.0, key = 11)
        val compatible = local("compatible", energy = 0.8, bpm = 120.0, key = 7)

        val ranked = DjSetPlanner.rankNext(current, listOf(distant, compatible), DjVibe.PEAK)

        assertEquals("compatible", ranked.first().track.id)
        assertTrue(ranked.first().reasons.contains("harmonically compatible"))
    }

    @Test fun listenerFeedbackCanPromoteOrSuppressTracks() {
        val current = local("now", energy = 0.7, bpm = 120.0, key = 0)
        val liked = local("liked", energy = 0.7, bpm = 120.0, key = 0)
        val disliked = local("disliked", energy = 0.7, bpm = 120.0, key = 0)

        val ranked = DjSetPlanner.rankNext(
            current, listOf(disliked, liked), DjVibe.GROOVE,
            feedback = ZeekFeedback(likedTracks = setOf("liked"), dislikedTracks = setOf("disliked")),
        )

        assertEquals("liked", ranked.first().track.id)
        assertTrue(ranked.last().score < ranked.first().score)
    }

    @Test fun genreFitAndMixItUpFavorVariety() {
        val current = local("now", energy = 0.55, bpm = 116.0, key = 0, genres = setOf("soul"))
        val similarArtist = local("same", energy = 0.55, bpm = 116.0, key = 0, genres = setOf("soul"), artistIds = setOf("artist-a"))
        val freshArtist = local("fresh", energy = 0.55, bpm = 116.0, key = 0, genres = setOf("soul"), artistIds = setOf("artist-b"))

        val ranked = DjSetPlanner.rankNext(
            current, listOf(similarArtist, freshArtist), DjVibe.GROOVE,
            recentArtistIds = setOf("artist-a"), mixItUp = true,
        )

        assertEquals("fresh", ranked.first().track.id)
    }

    @Test fun halfTimeTempoCountsAsCompatibleAndEvidenceIsLabeled() {
        val current = local("now", energy = 0.55, bpm = 120.0, key = 0)
        val halfTime = local("half", energy = 0.55, bpm = 60.0, key = 0, bpmVerified = true)

        val recommendation = DjSetPlanner.rankNext(current, listOf(halfTime), DjVibe.GROOVE).single()

        assertTrue(recommendation.reasons.any { it.contains("60 BPM, verified") })
    }

    @Test fun spotifyCandidateIsExplicitlyAStandardHandoff() {
        val now = local("now", energy = 0.8, bpm = 124.0, key = 0)
        val stream = DjTrackCandidate("stream", "Spotify song", "Artist", DjTrackSource.SPOTIFY_STREAM, energy = 0.82)

        val recommendation = DjSetPlanner.rankNext(now, listOf(stream), DjVibe.PEAK).single()

        assertEquals(DjTransitionCapability.SPOTIFY_HANDOFF, recommendation.capability)
        assertTrue(recommendation.reasons.any { it.contains("not locally analyzed") })
    }

    @Test fun skipsPlayedAndDuplicateCandidatesAndKeepsStableOrdering() {
        val first = local("b", energy = 0.55, bpm = 116.0, key = 0)
        val duplicate = local("b", energy = 0.9, bpm = 130.0, key = 7)
        val second = local("a", energy = 0.55, bpm = 116.0, key = 0)

        val played = local("played", energy = 0.55, bpm = 116.0, key = 0)
        val ranked = DjSetPlanner.rankNext(null, listOf(first, duplicate, played, second), DjVibe.GROOVE, alreadyPlayed = setOf("played"))

        assertEquals(listOf("a", "b"), ranked.map { it.track.id })
        assertFalse(ranked.any { it.track.id == "played" })
    }

    @Test fun unknownFeaturesAreNeutralRatherThanFabricated() {
        val unknown = DjTrackCandidate("unknown", "Unknown", "Artist", DjTrackSource.LOCAL_AUDIO)

        val recommendation = DjSetPlanner.rankNext(null, listOf(unknown), DjVibe.CHILL).single()

        assertEquals(0.5, recommendation.score, 0.0)
        assertTrue(recommendation.reasons.single().contains("unscored"))
        assertEquals(DjTransitionCapability.LOCAL_AUTOMIX_ELIGIBLE, recommendation.capability)
    }

    @Test(expected = IllegalArgumentException::class)
    fun spotifyTrackCannotClaimAnalyzedBpm() {
        DjTrackCandidate("stream", "Spotify song", "Artist", DjTrackSource.SPOTIFY_STREAM, bpm = 120.0)
    }

    private fun local(
        id: String,
        energy: Double,
        bpm: Double,
        key: Int,
        bpmVerified: Boolean = false,
        genres: Set<String> = emptySet(),
        artistIds: Set<String> = emptySet(),
    ) = DjTrackCandidate(
        id, id, "Artist", DjTrackSource.LOCAL_AUDIO, energy, bpm, key,
        bpmVerified = bpmVerified, genres = genres, artistIds = artistIds,
    )
}
