/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import app.myspoti.automix.DjVibe
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZeekDjStateTest {
    private fun queueItem(id: String, uid: String = id) = SongPlayer.QueueItem(
        song = SongsModel(
            id = id.hashCode(),
            title = "Track $id",
            album = "Album $id",
            singer = "Artist $id",
            coverUri = "",
            url = "spotify:track:$id",
            spotifyTrackId = id,
        ),
        uri = "spotify:track:$id",
        uid = uid,
        provider = "",
    )

    @Test fun doesNotRefreshOnTrackChangeWhileDjModeActive() {
        assertFalse(ZeekSetStore.shouldRefreshOnTrackChange(djActive = true))
        assertTrue(ZeekSetStore.shouldRefreshOnTrackChange(djActive = false))
    }

    @Test fun skipsRefillWhenOutOfQueueTrackIsSelectedInDjMode() {
        assertTrue(ZeekSetStore.shouldRefillQueue(djActive = true, currentId = "seed", externalId = "", inDjQueue = true))
        assertFalse(ZeekSetStore.shouldRefillQueue(djActive = true, currentId = "outside", externalId = "outside", inDjQueue = false))
        assertTrue(ZeekSetStore.shouldRefillQueue(djActive = true, currentId = "queued1", externalId = "outside", inDjQueue = true))
        assertFalse(ZeekSetStore.shouldRefillQueue(djActive = false, currentId = "queued1", externalId = "", inDjQueue = true))
    }

    @Test fun buildUpcomingDjRowsAssignsUniqueStableKeysForDuplicateUris() {
        val rows = buildUpcomingDjRows(
            queued = listOf(queueItem("a", uid = "1"), queueItem("a", uid = "1"), queueItem("b", uid = "2")),
            nextUp = listOf(queueItem("c", uid = "3")),
            limit = 8,
        )
        assertEquals(4, rows.size)
        assertEquals(4, rows.map { it.key }.distinct().size)
        assertEquals(listOf(true, true, true, false), rows.map { it.queued })
    }

    @Test fun arcProgressAdvancesBehindQueuedTracksAndCapsAtOne() {
        assertEquals(0.25, ZeekSetStore.arcProgressForAppend(playedInArc = 0, upcoming = 1, maxSetSize = 8), 0.0001)
        assertEquals(0.50, ZeekSetStore.arcProgressForAppend(playedInArc = 2, upcoming = 1, maxSetSize = 8), 0.0001)
        assertEquals(1.0, ZeekSetStore.arcProgressForAppend(playedInArc = 1, upcoming = 7, maxSetSize = 8), 0.0001)
        assertEquals(1.0, ZeekSetStore.arcProgressForAppend(playedInArc = 9, upcoming = 0, maxSetSize = 8), 0.0001)
    }

    @Test fun settledVibeSwapsOnlyAfterFullRampCompletes() {
        assertNull(ZeekSetStore.settledVibeIfComplete(DjVibe.ASCEND, playedInArc = 0, maxSetSize = 8))
        assertNull(ZeekSetStore.settledVibeIfComplete(DjVibe.ASCEND, playedInArc = 7, maxSetSize = 8))
        assertEquals(DjVibe.WORKOUT, ZeekSetStore.settledVibeIfComplete(DjVibe.ASCEND, playedInArc = 8, maxSetSize = 8))
        assertEquals(DjVibe.CHILL, ZeekSetStore.settledVibeIfComplete(DjVibe.DESCEND, playedInArc = 8, maxSetSize = 8))
        assertNull(ZeekSetStore.settledVibeIfComplete(DjVibe.PARTY, playedInArc = 12, maxSetSize = 8))
    }

    @Test fun startingDjModeResumesPausedLoadedTrack() {
        assertTrue(ZeekSetStore.shouldResumeOnStart(isPlaying = false, hasLoadedTrack = true))
        assertFalse(ZeekSetStore.shouldResumeOnStart(isPlaying = true, hasLoadedTrack = true))
        assertFalse(ZeekSetStore.shouldResumeOnStart(isPlaying = false, hasLoadedTrack = false))
    }

    @Test fun steadyModesAlwaysRefetchFreshQueueWhileRampModesDoNot() {
        assertTrue(ZeekSetStore.shouldRefetchForVibe(DjVibe.CHILL))
        assertTrue(ZeekSetStore.shouldRefetchForVibe(DjVibe.WORKOUT))
        assertTrue(ZeekSetStore.shouldRefetchForVibe(DjVibe.NIGHT_DRIVE))
        assertTrue(ZeekSetStore.shouldRefetchForVibe(DjVibe.PARTY))
        assertFalse(ZeekSetStore.shouldRefetchForVibe(DjVibe.ASCEND))
        assertFalse(ZeekSetStore.shouldRefetchForVibe(DjVibe.DESCEND))
    }

    @Test fun resolveCurrentSpotifyIdPrefersLocalTrackWhenLocalPlayerIsActive() {
        val localId = "2CGNAOSuO1MEFCbBRgUzjd"
        val staleSpotifyId = "0VjIjW4GlUZAMYd2vXMi3b"
        assertEquals(
            localId,
            ZeekSetActions.resolveCurrentSpotifyId(localActive = true, localSpotifyId = localId, engineTrackId = staleSpotifyId),
        )
        assertEquals(
            staleSpotifyId,
            ZeekSetActions.resolveCurrentSpotifyId(localActive = true, localSpotifyId = "", engineTrackId = staleSpotifyId),
        )
        assertEquals(
            staleSpotifyId,
            ZeekSetActions.resolveCurrentSpotifyId(localActive = false, localSpotifyId = localId, engineTrackId = staleSpotifyId),
        )
        assertEquals(
            "",
            ZeekSetActions.resolveCurrentSpotifyId(localActive = true, localSpotifyId = "local:123", engineTrackId = "bad"),
        )
    }

    @Test fun upcomingDjCountIgnoresHiddenPlaylistTailInStandaloneMode() {
        assertEquals(6, ZeekSetActions.upcomingDjCount(standalone = true, queuedCount = 6, nextUpCount = 19))
        assertEquals(25, ZeekSetActions.upcomingDjCount(standalone = false, queuedCount = 6, nextUpCount = 19))
    }

    @Test fun isSameSetAlreadyQueuedChecksActiveAndOrderedQueuePrefix() {
        val expected = listOf("2CGNAOSuO1MEFCbBRgUzjd", "0VjIjW4GlUZAMYd2vXMi3b")
        assertTrue(ZeekSetActions.isSameSetAlreadyQueued(wasActive = true, expectedIds = expected, queuedIds = expected + "4uLU6hMCjMI75M1A2tKUQC"))
        assertFalse(ZeekSetActions.isSameSetAlreadyQueued(wasActive = false, expectedIds = expected, queuedIds = expected))
        assertFalse(ZeekSetActions.isSameSetAlreadyQueued(wasActive = true, expectedIds = expected, queuedIds = expected.reversed()))
        assertFalse(ZeekSetActions.isSameSetAlreadyQueued(wasActive = true, expectedIds = emptyList(), queuedIds = expected))
    }

    @Test fun autoRebuildTriggersWhenSelectingTrackOutsideDjQueue() {
        assertTrue(ZeekSetStore.shouldAutoRebuildForTrack(djActive = true, currentId = "outside", externalId = "outside", inDjQueue = false, hasSession = false))
        assertTrue(ZeekSetStore.shouldAutoRebuildForTrack(djActive = true, currentId = "outside", externalId = "", inDjQueue = false, hasSession = true))
        assertFalse(ZeekSetStore.shouldAutoRebuildForTrack(djActive = true, currentId = "queued1", externalId = "outside", inDjQueue = true, hasSession = true))
        assertFalse(ZeekSetStore.shouldAutoRebuildForTrack(djActive = false, currentId = "outside", externalId = "outside", inDjQueue = false, hasSession = true))
        assertFalse(ZeekSetStore.shouldAutoRebuildForTrack(djActive = true, currentId = "outside", externalId = "", inDjQueue = false, hasSession = false))
        assertFalse(ZeekSetStore.shouldAutoRebuildForTrack(djActive = true, currentId = "", externalId = "", inDjQueue = false, hasSession = true))
    }

    @Test fun chooseMixPoolAvoidsPreviousMixCardsBeforeBackfilling() {
        val base = listOf("a", "b", "c", "d", "e", "f")
        val freshOnly = chooseMixPool(base, idOf = { it }, softExclude = setOf("a", "b"), previousMixIds = setOf("c"), targetSize = 3)
        assertEquals(listOf("d", "e", "f"), freshOnly)

        val relaxSoftKeepFresh = chooseMixPool(base, idOf = { it }, softExclude = setOf("a", "b"), previousMixIds = setOf("c", "d"), targetSize = 4)
        assertEquals(listOf("e", "f", "a", "b"), relaxSoftKeepFresh)

        val backfillTinyPool = chooseMixPool(listOf("a", "b", "c"), idOf = { it }, softExclude = setOf("a"), previousMixIds = setOf("a", "b"), targetSize = 3)
        assertEquals(listOf("c", "a", "b"), backfillTinyPool)
    }

    @Test fun pickMixRankIndexRotatesOpeningPickAcrossRounds() {
        assertEquals(0, pickMixRankIndex(size = 5, position = 0, mixRound = 0))
        assertEquals(1, pickMixRankIndex(size = 5, position = 0, mixRound = 1))
        assertEquals(2, pickMixRankIndex(size = 5, position = 0, mixRound = 2))
        assertEquals(0, pickMixRankIndex(size = 5, position = 0, mixRound = 3))
        assertEquals(0, pickMixRankIndex(size = 5, position = 1, mixRound = 2))
        assertEquals(0, pickMixRankIndex(size = 1, position = 0, mixRound = 2))
    }

    @Test fun rotateRelatedArtistsStartHandlesSmallRelatedLists() {
        assertEquals(0, rotateRelatedArtistsStart(relatedSize = 0, mixRound = 2, perMix = 3))
        assertEquals(0, rotateRelatedArtistsStart(relatedSize = 3, mixRound = 0, perMix = 3))
        assertEquals(1, rotateRelatedArtistsStart(relatedSize = 3, mixRound = 1, perMix = 3))
        assertEquals(2, rotateRelatedArtistsStart(relatedSize = 3, mixRound = 2, perMix = 3))
        assertEquals(3, rotateRelatedArtistsStart(relatedSize = 10, mixRound = 1, perMix = 3))
        assertEquals(6, rotateRelatedArtistsStart(relatedSize = 10, mixRound = 2, perMix = 3))
    }

    @Test fun chooseMixPoolReleasesOldestSuggestionsGradually() {
        val base = listOf("fresh1", "fresh2", "newest", "middle", "oldest")
        // suggestedOrdered is newest-first; targetSize=3 keeps fresh1/fresh2 + ONLY oldest (not newest/middle).
        val chosen = chooseMixPool(
            basePool = base,
            idOf = { it },
            suggestedOrdered = listOf("newest", "middle", "oldest"),
            previousMixIds = emptySet(),
            targetSize = 3,
        )
        assertEquals(listOf("fresh1", "fresh2", "oldest"), chosen)
    }

    @Test fun interleaveBySourceBalancesAllSourcesRoundRobin() {
        val out = interleaveBySource(listOf("a1", "a2", "a3"), listOf("b1", "b2"), listOf("c1"))
        assertEquals(listOf("a1", "b1", "c1", "a2", "b2", "a3"), out)
    }

    @Test fun recentHistoryMatchesIncludesLocalEntriesBySignature() {
        val listens = listOf(
            com.music.spotui.data.local.ListenHistory.Listen(
                atMs = 1L,
                key = "local:42",
                title = "Midnight City (Remastered)",
                artist = "M83 feat. Someone",
                album = "",
                cover = "",
                playedMs = 45_000L,
                source = com.music.spotui.data.local.ListenHistory.Source.DOWNLOAD,
            ),
            com.music.spotui.data.local.ListenHistory.Listen(
                atMs = 2L,
                key = "spotify:track:2CGNAOSuO1MEFCbBRgUzjd",
                title = "Blinding Lights",
                artist = "The Weeknd",
                album = "",
                cover = "",
                playedMs = 60_000L,
                source = com.music.spotui.data.local.ListenHistory.Source.SPOTIFY,
            ),
        )
        val (ids, sigs) = ZeekSetStore.recentHistoryMatches(listens)
        assertTrue("2CGNAOSuO1MEFCbBRgUzjd" in ids)
        assertTrue(trackSignature("Midnight City", "M83") in sigs)
    }

    @Test fun pickWeightedCandidateRespectsDeterministicFallbackAndBand() {
        val items = listOf("a" to 0.90, "b" to 0.88, "far" to 0.40)
        assertEquals("a", pickWeightedCandidate(items, { it.second }, spread = 0.0, random = kotlin.random.Random(1))?.first)
        val picks = (1..40).mapNotNull { seed ->
            pickWeightedCandidate(items, { it.second }, spread = 0.08, random = kotlin.random.Random(seed))?.first
        }.toSet()
        assertTrue("a" in picks && "b" in picks)
        assertFalse("far" in picks)
    }
}
