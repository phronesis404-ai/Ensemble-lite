/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouRadioEngineTest {
    private val now = 1_765_800_000_000L

    @Test fun listeningEventClassificationDistinguishesCompleteAndSkips() {
        val (compType, compPct) = ListeningEventTracker.classifyListenEnd(185_000L, 200_000L, wasSkipped = true)
        assertEquals(ListeningEventType.COMPLETE, compType)
        assertTrue(compPct >= 0.90)

        val (earlyType, earlyPct) = ListeningEventTracker.classifyListenEnd(12_000L, 200_000L, wasSkipped = true)
        assertEquals(ListeningEventType.SKIP_EARLY, earlyType)
        assertTrue(earlyPct < 0.10)

        val (lateType, latePct) = ListeningEventTracker.classifyListenEnd(110_000L, 200_000L, wasSkipped = true)
        assertEquals(ListeningEventType.SKIP_LATE, lateType)
        assertTrue(latePct in 0.50..0.60)
    }

    @Test fun repeatDetectionEmitsBonusSignalWithinWindow() {
        val tracker = ListeningEventTracker()
        val first = tracker.record(
            ListeningEvent("t1", listOf("a1"), eventType = ListeningEventType.COMPLETE, completionPct = 0.95, timestampMs = now),
        )
        assertEquals(listOf(ListeningEventType.COMPLETE), first.map { it.eventType })

        val second = tracker.record(
            ListeningEvent("t1", listOf("a1"), eventType = ListeningEventType.COMPLETE, completionPct = 0.90, timestampMs = now + 60_000L),
        )
        assertEquals(listOf(ListeningEventType.COMPLETE, ListeningEventType.REPEAT), second.map { it.eventType })
    }

    @Test fun skipsDoNotBecomeExplicitDislikesAndLateSkipIsWeaker() {
        var profile = UserTasteProfile()
        profile = TasteProfileManager.applyEvent(
            profile,
            ListeningEvent("t-early", listOf("a1"), eventType = ListeningEventType.SKIP_EARLY, completionPct = 0.05, timestampMs = now),
        )
        profile = TasteProfileManager.applyEvent(
            profile,
            ListeningEvent("t-late", listOf("a2"), eventType = ListeningEventType.SKIP_LATE, completionPct = 0.60, timestampMs = now),
        )
        assertFalse("Early skip must not be stored as explicit dislike", "t-early" in profile.dislikedTrackIds)
        assertTrue((profile.trackAffinity["t-early"] ?: 0.0) < (profile.trackAffinity["t-late"] ?: 0.0))
        assertEquals(1, profile.trackSkipCounts["t-early"])
    }

    @Test fun timeDecayWeakensOldSignalsWithoutErasingLongTermTaste() {
        val thirtyDaysMs = 30L * 24L * 60L * 60L * 1000L
        val factor = TasteProfileManager.decayFactor(now, now + thirtyDaysMs)
        assertTrue("30-day decay factor $factor should sit between 0.25 and 0.8", factor in 0.25..0.8)

        val tenYearsFactor = TasteProfileManager.decayFactor(now, now + thirtyDaysMs * 120)
        assertTrue("Floor keeps long-term taste alive ($tenYearsFactor)", tenYearsFactor >= 0.20)
    }

    @Test fun stationFeedbackRemainsIsolatedWhileGlobalDislikeAppliesEverywhere() {
        val base = UserTasteProfile(
            artistAffinity = mapOf("a-main" to 1.0),
            genreAffinity = mapOf("pop" to 0.8),
        )
        val res = FeedbackProcessor.process(
            profile = base,
            overlays = emptyMap(),
            stationId = StationType.RABBIT_HOLE.stationId,
            trackId = "t-exp",
            artistIds = listOf("a-exp"),
            albumId = "",
            genres = setOf("idm"),
            feedbackType = FeedbackType.LIKE,
            scope = FeedbackScope.STATION,
            timestampMs = now,
        )
        // Global profile untouched
        assertFalse("t-exp" in res.globalProfile.likedTrackIds)
        assertFalse("a-exp" in res.globalProfile.artistAffinity)
        // Rabbit Hole overlay updated
        val rabbitOverlay = res.stationOverlay!!
        assertTrue("t-exp" in rabbitOverlay.likedTrackIds)
        assertTrue((rabbitOverlay.artistAffinity["a-exp"] ?: 0.0) > 0.0)

        // Station dislike hides only inside Rabbit Hole, NOT My Universe
        val dislikeRes = FeedbackProcessor.process(
            profile = base,
            overlays = mapOf(StationType.RABBIT_HOLE.stationId to rabbitOverlay),
            stationId = StationType.RABBIT_HOLE.stationId,
            trackId = "t-hide",
            artistIds = listOf("a-hide"),
            albumId = "",
            genres = emptySet(),
            feedbackType = FeedbackType.DISLIKE,
            scope = FeedbackScope.STATION,
            timestampMs = now,
        )
        val candidate = RadioCandidate("t-hide", "Hidden", "Artist", artistIds = listOf("a-hide"))
        val manager = StationManager()
        val inRabbit = RecommendationScoringEngine.rank(
            candidates = listOf(candidate),
            profile = dislikeRes.globalProfile,
            station = manager.stationOf(StationType.RABBIT_HOLE),
            stationOverlay = dislikeRes.stationOverlay,
        )
        val inUniverse = RecommendationScoringEngine.rank(
            candidates = listOf(candidate),
            profile = dislikeRes.globalProfile,
            station = manager.stationOf(StationType.MY_UNIVERSE),
            stationOverlay = null,
        )
        assertTrue("Station dislike must suppress track in Rabbit Hole", inRabbit.isEmpty())
        assertEquals("Station dislike must NOT suppress track in My Universe", 1, inUniverse.size)

        // Global dislike suppresses everywhere
        val globalDislike = FeedbackProcessor.process(
            profile = base,
            overlays = emptyMap(),
            stationId = StationType.MY_UNIVERSE.stationId,
            trackId = "t-hide",
            artistIds = listOf("a-hide"),
            albumId = "",
            genres = emptySet(),
            feedbackType = FeedbackType.DISLIKE,
            scope = FeedbackScope.GLOBAL,
            timestampMs = now,
        )
        StationType.entries.forEach { st ->
            assertTrue(
                RecommendationScoringEngine.rank(
                    listOf(candidate),
                    globalDislike.globalProfile,
                    manager.stationOf(st),
                ).isEmpty(),
            )
        }
    }

    @Test fun stationsRankFamiliarAndDiscoveryCandidatesDifferently() {
        val profile = UserTasteProfile(
            artistAffinity = mapOf("a-fav" to 2.0),
            genreAffinity = mapOf("indie" to 1.4),
            trackAffinity = mapOf("t-fav" to 1.8),
            trackPlayCounts = mapOf("t-fav" to 12),
            likedTrackIds = setOf("t-fav"),
        )
        val fav = RadioCandidate(
            "t-fav", "Old Favorite", "Fav Artist",
            artistIds = listOf("a-fav"),
            genres = setOf("indie"),
            source = CandidateSource.LIKED_LIBRARY,
        )
        val fresh = RadioCandidate(
            "t-new", "Brand New Cut", "New Artist",
            artistIds = listOf("a-new"),
            genres = setOf("jazz"),
            source = CandidateSource.NEW_RELEASE,
        )
        val manager = StationManager()

        val familiarRanked = RecommendationScoringEngine.rank(
            listOf(fav, fresh), profile, manager.stationOf(StationType.FAMILIAR_GROUND), batchSeed = 42L,
        )
        val newHorizonsRanked = RecommendationScoringEngine.rank(
            listOf(fav, fresh), profile, manager.stationOf(StationType.NEW_HORIZONS), batchSeed = 42L,
        )
        assertEquals("t-fav", familiarRanked.first().candidate.trackId)
        assertEquals("t-new", newHorizonsRanked.first().candidate.trackId)

        // Default weights sum accurately to 1.0
        val w = ScoringWeights().normalized()
        val sum = w.taste + w.artistAffinity + w.familiarity + w.discovery + w.energy + w.context
        assertEquals(1.0, sum, 1e-9)
    }

    @Test fun scoringRespectsEnergyControlsDeterminismAndDeduplication() {
        val manager = StationManager()
        val lowEnergy = RadioCandidate("t-low", "Soft Rain", "A", artistIds = listOf("a1"), providerEnergy = 0.15)
        val highEnergy = RadioCandidate("t-high", "Sprint", "B", artistIds = listOf("a2"), providerEnergy = 0.92)
        val unavailable = RadioCandidate("t-off", "Removed", "C", playable = false)

        val chillStation = manager.updateConfig(StationType.MY_UNIVERSE, StationConfig(0.5, 0.5, energy = 0.15))
        val chillRanked = RecommendationScoringEngine.rank(
            listOf(lowEnergy, lowEnergy, highEnergy, unavailable),
            UserTasteProfile(),
            chillStation,
            batchSeed = 7L,
        )
        assertEquals(2, chillRanked.size)
        assertEquals("t-low", chillRanked.first().candidate.trackId)

        val hypeStation = manager.updateConfig(StationType.MY_UNIVERSE, StationConfig(0.5, 0.5, energy = 0.95))
        val hypeRanked = RecommendationScoringEngine.rank(
            listOf(lowEnergy, highEnergy),
            UserTasteProfile(),
            hypeStation,
            batchSeed = 7L,
        )
        assertEquals("t-high", hypeRanked.first().candidate.trackId)

        // Same seed produces deterministic ordering
        val replay = RecommendationScoringEngine.rank(
            listOf(lowEnergy, highEnergy),
            UserTasteProfile(),
            hypeStation,
            batchSeed = 7L,
        )
        assertEquals(hypeRanked.map { it.candidate.trackId }, replay.map { it.candidate.trackId })
    }

    @Test fun queueManagerReplenishmentDedupAndBackoffWork() {
        val qm = RadioQueueManager(initialQueueSize = 18, replenishThreshold = 6)
        assertFalse(qm.shouldReplenish(upcomingCount = 7, nowMs = now))
        assertTrue(qm.shouldReplenish(upcomingCount = 5, nowMs = now))
        assertEquals(13, qm.neededCount(5))

        val b1 = qm.recordFailure("HTTP 503", nowMs = now)
        assertFalse(qm.shouldReplenish(upcomingCount = 2, nowMs = now + 1_000L))
        assertTrue(qm.shouldReplenish(upcomingCount = 2, nowMs = b1.nextRetryAtMs))

        qm.recordSuccess()
        assertEquals(0, qm.backoffState().consecutiveFailures)

        val scored = (1..4).map { i ->
            ScoredRadioTrack(
                RadioCandidate("t$i", "Song $i", "Artist $i", playable = i != 3),
                score = 1.0 - i * 0.1,
                reason = "Test",
                componentScores = emptyMap(),
            )
        }
        val items = qm.buildQueueItems("s1", scored, existingUpcomingIds = setOf("t1"), startPosition = 0, limit = 10)
        // t1 already queued, t3 unplayable -> only t2 and t4 added
        assertEquals(listOf("t2", "t4"), items.map { it.trackId })
    }

    @Test fun candidateGeneratorAbsorbsPartialProviderFailuresAndDeduplicates() = runBlocking {
        val failingProvider = object : YouRadioProvider {
            override suspend fun likedTracks(limit: Int) = listOf(
                RadioCandidate("t1", "Song 1", "A1", artistIds = listOf("a1")),
            )
            override suspend fun topTracks(limit: Int) = throw RuntimeException("network timeout")
            override suspend fun topArtistIds(limit: Int) = listOf("a1")
            override suspend fun artistTopTracks(artistId: String) = listOf(
                RadioCandidate("t1", "Song 1 dup", "A1", artistIds = listOf("a1")),
                RadioCandidate("t2", "Song 2", "A1", artistIds = listOf("a1")),
            )
            override suspend fun relatedArtistIds(artistId: String) = listOf("a2")
            override suspend fun trackRadio(seedTrackId: String) = listOf(
                RadioCandidate("t3", "Song 3", "A2", artistIds = listOf("a2")),
            )
            override suspend fun newReleaseTracks(limit: Int) = emptyList<RadioCandidate>()
            override suspend fun genreSearchTracks(genre: String, limit: Int) = emptyList<RadioCandidate>()
            override suspend fun artistGenres(artistIds: List<String>) = mapOf("a1" to setOf("indie"), "a2" to setOf("synthpop"))
        }
        val gen = CandidateGenerator(failingProvider)
        val res = gen.generate(
            station = StationManager().stationOf(StationType.MY_UNIVERSE),
            profile = UserTasteProfile(),
            seedTrackId = "seed1",
            recentlyPlayedIds = emptySet(),
            excludedIds = emptySet(),
        )
        assertTrue("Partial failure should be recorded", res.errors.any { it.contains("topTracks") })
        assertEquals(setOf("t1", "t2", "t3"), res.candidates.map { it.trackId }.toSet())
        assertEquals(setOf("indie"), res.candidates.first { it.trackId == "t1" }.genres)
    }

    @Test fun profileAndSessionRoundTripJsonCleanly() {
        val profile = UserTasteProfile(
            artistAffinity = mapOf("a1" to 1.2),
            genreAffinity = mapOf("indie" to 0.9),
            trackAffinity = mapOf("t1" to 1.5),
            trackPlayCounts = mapOf("t1" to 4),
            trackSkipCounts = mapOf("t2" to 1),
            likedTrackIds = setOf("t1"),
            dislikedTrackIds = setOf("t9"),
            lastUpdatedMs = now,
        )
        val restoredProfile = UserTasteProfile.fromJson(JSONObject(profile.toJson().toString()))
        assertEquals(profile.likedTrackIds, restoredProfile.likedTrackIds)
        assertEquals(profile.dislikedTrackIds, restoredProfile.dislikedTrackIds)
        assertEquals(profile.trackPlayCounts, restoredProfile.trackPlayCounts)
        assertEquals(1.2, restoredProfile.artistAffinity["a1"] ?: 0.0, 1e-6)

        val session = RadioSession(
            sessionId = "sess-1",
            activeStationId = StationType.RABBIT_HOLE.stationId,
            activeStationType = StationType.RABBIT_HOLE,
            currentTrackId = "t1",
            recentlyPlayedIds = listOf("t0", "t1"),
            queue = listOf(RadioQueueItem("sess-1", "t2", "Next", "Art", queuePosition = 0, score = 0.88, reason = "Deep cut")),
            config = StationConfig(0.25, 0.85, 0.60),
            startedAtMs = now,
            lastUpdatedMs = now,
            active = true,
        )
        val restoredSession = RadioSession.fromJson(JSONObject(session.toJson().toString()))
        assertNotNull(restoredSession)
        assertEquals(StationType.RABBIT_HOLE, restoredSession!!.activeStationType)
        assertEquals("t2", restoredSession.queue.single().trackId)
        assertEquals(0.85, restoredSession.config.discovery, 1e-6)
        assertTrue(restoredSession.active)
    }

    @Test
    fun startingStationOnlyAutoPlaysWhenNothingIsLoaded() {
        assertFalse(YouRadioController.shouldPlayFirstTrack(playImmediately = true, hasLoadedTrack = true))
        assertFalse(YouRadioController.shouldPlayFirstTrack(playImmediately = false, hasLoadedTrack = false))
        assertFalse(YouRadioController.shouldPlayFirstTrack(playImmediately = false, hasLoadedTrack = true))
        assertTrue(YouRadioController.shouldPlayFirstTrack(playImmediately = true, hasLoadedTrack = false))

        assertTrue(YouRadioController.shouldResumeCurrentTrack(playImmediately = true, hasLoadedTrack = true, isPlaying = false))
        assertFalse(YouRadioController.shouldResumeCurrentTrack(playImmediately = true, hasLoadedTrack = true, isPlaying = true))
        assertFalse(YouRadioController.shouldResumeCurrentTrack(playImmediately = true, hasLoadedTrack = false, isPlaying = false))
        assertFalse(YouRadioController.shouldResumeCurrentTrack(playImmediately = false, hasLoadedTrack = true, isPlaying = false))
    }

    @Test
    fun neutralFeedbackRevertsPriorLikeAndDislikeWithoutRatcheting() {
        val now = 1_700_000_000_000L
        var profile = UserTasteProfile(lastUpdatedMs = now)
        var overlays = emptyMap<String, StationTasteOverlay>()
        val stId = StationType.RABBIT_HOLE.stationId

        // Toggle LIKE -> NEUTRAL five times globally: affinity must return near 0, not ratchet toward 3.0.
        repeat(5) { i ->
            val liked = FeedbackProcessor.process(
                profile = profile,
                overlays = overlays,
                stationId = stId,
                trackId = "t-global",
                artistIds = listOf("a1"),
                albumId = "alb1",
                genres = setOf("indie"),
                feedbackType = FeedbackType.LIKE,
                scope = FeedbackScope.GLOBAL,
                timestampMs = now + i * 2L,
            )
            profile = liked.globalProfile
            val cleared = FeedbackProcessor.process(
                profile = profile,
                overlays = overlays,
                stationId = stId,
                trackId = "t-global",
                artistIds = listOf("a1"),
                albumId = "alb1",
                genres = setOf("indie"),
                feedbackType = FeedbackType.NEUTRAL,
                scope = FeedbackScope.GLOBAL,
                timestampMs = now + i * 2L + 1L,
            )
            profile = cleared.globalProfile
        }
        assertEquals(0.0, profile.trackAffinity["t-global"] ?: 0.0, 1e-6)
        assertEquals(0.0, profile.artistAffinity["a1"] ?: 0.0, 1e-6)
        assertFalse("t-global" in profile.likedTrackIds)

        // Same invariant for station-scoped DISLIKE -> NEUTRAL.
        repeat(3) { i ->
            val disliked = FeedbackProcessor.process(
                profile = profile,
                overlays = overlays,
                stationId = stId,
                trackId = "t-station",
                artistIds = listOf("a2"),
                albumId = "",
                genres = setOf("jazz"),
                feedbackType = FeedbackType.DISLIKE,
                scope = FeedbackScope.STATION,
                timestampMs = now + 100L + i * 2L,
            )
            overlays = mapOf(stId to disliked.stationOverlay!!)
            val cleared = FeedbackProcessor.process(
                profile = profile,
                overlays = overlays,
                stationId = stId,
                trackId = "t-station",
                artistIds = listOf("a2"),
                albumId = "",
                genres = setOf("jazz"),
                feedbackType = FeedbackType.NEUTRAL,
                scope = FeedbackScope.STATION,
                timestampMs = now + 100L + i * 2L + 1L,
            )
            overlays = mapOf(stId to cleared.stationOverlay!!)
        }
        val overlay = overlays[stId]!!
        assertEquals(0.0, overlay.trackAffinity["t-station"] ?: 0.0, 1e-6)
        assertFalse("t-station" in overlay.dislikedTrackIds)
    }
}
