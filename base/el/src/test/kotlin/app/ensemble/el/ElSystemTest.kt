/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.el

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

class ElSystemTest {

    // ── Fixtures ─────────────────────────────────────────────────────────────

    private fun sonic(
        genres: List<String> = listOf("rnb"),
        energy: Float? = 0.5f,
        bpm: Float? = 100f,
        camelot: String? = "8A",
        mood: Map<String, Float> = mapOf("atmospheric" to 0.8f),
        instrumentation: Set<String> = setOf("synth", "pads"),
    ): ElSonicProfile = ElSonicProfile(
        bpm = if (bpm != null) ElBpmInfo(bpm = bpm, confidence = 0.9f, source = ElBpmSource.PROVIDER_METADATA) else ElBpmInfo(),
        camelot = camelot,
        energy = energy,
        mood = mood,
        genre = genres.associateWith { 1f },
        instrumentation = instrumentation,
        vocal = mapOf("soulful" to 0.6f),
        rhythm = mapOf("laidback" to 0.7f),
        production = mapOf("warm" to 0.7f),
    )

    private fun track(
        id: String,
        artist: String = "Artist $id",
        genres: List<String> = listOf("rnb"),
        energy: Float? = 0.5f,
        bpm: Float? = 100f,
        camelot: String? = "8A",
        favourite: Boolean = false,
        known: Boolean = false,
        playCount: Int = 0,
        previousDiscovered: Boolean = false,
        source: ElCandidateSource = ElCandidateSource.CATALOG,
        sonicProfile: ElSonicProfile = sonic(genres, energy, bpm, camelot),
    ): ElTrack = ElTrack(
        id = id,
        title = "Title $id",
        artist = artist,
        artistIds = listOf("artist-${artist.lowercase()}"),
        album = "Album $artist",
        coverUrl = "cover/$id",
        durationMs = 210_000L,
        sonic = sonicProfile,
        source = source,
        playable = true,
        isFavourite = favourite,
        known = known,
        playCount = playCount,
        isPreviouslyDiscovered = previousDiscovered,
    )

    private fun bareTrack(id: String, artist: String = "Bare $id"): ElTrack = ElTrack(
        id = id,
        title = "Bare $id",
        artist = artist,
        artistIds = listOf("artist-${artist.lowercase()}"),
        playable = true,
        sonic = ElSonicProfile(),
    )

    private fun profileWithLike(track: ElTrack): ElTasteProfile =
        TasteEngine().applyFeedback(
            ElTasteProfile(),
            ElFeedbackEvent(trackId = track.id, kind = ElFeedbackKind.LIKE, track = track, timestampMs = 1_000L),
        )

    private fun orchestrator(
        seed: Int = 7,
        profile: ElTasteProfile = ElTasteProfile(),
        level: Int = 50,
        voice: ElVoiceSettings = ElVoiceSettings(),
    ): ElSessionOrchestrator {
        val o = ElSessionOrchestrator(
            initialConfig = ElSessionConfig(discoveryLevel = level),
            initialVoiceSettings = voice,
            random = Random(seed),
        )
        o.restore(ElPersistedState(active = true, discoveryLevel = level, tasteProfile = profile))
        return o
    }

    // ── 1. Track-level preference scoring ──────────────────────────────────

    @Test
    fun trackLevelPreferenceScoresTheTrackNotTheWholeArtist() {
        val engine = TasteEngine()
        val loved = track("loved", artist = "Nova", genres = listOf("rnb"))
        val sameArtistOtherTrack = track("other", artist = "Nova", genres = listOf("metal"))
        val sameGenreOtherArtist = track("genre-peer", artist = "Echo", genres = listOf("rnb"))
        val profile = engine.applyFeedback(
            ElTasteProfile(),
            ElFeedbackEvent(trackId = loved.id, kind = ElFeedbackKind.LIKE, track = loved, timestampMs = 10L),
        )

        val lovedScore = engine.tasteCompatibility(loved, profile).score
        val sameArtistScore = engine.tasteCompatibility(sameArtistOtherTrack, profile).score
        val sameGenreScore = engine.tasteCompatibility(sameGenreOtherArtist, profile).score

        assertTrue("Liked track must score highest ($lovedScore)", lovedScore > 0.85f)
        assertTrue("An unheard track by the same artist must not inherit full preference", lovedScore > sameArtistScore + 0.15f)
        assertTrue("Genre affinity should still help a compatible track ($sameGenreScore)", sameGenreScore > 0.5f)
        assertTrue("Another artist in the liked genre should beat a disliked-genre track by the same artist", sameGenreScore > sameArtistScore)
    }

    // ── 2. Familiarity/discovery slider behaviour ──────────────────────────

    @Test
    fun sliderShiftsSelectionFromFamiliarTowardNovelAndIsNotALiteralPercentage() {
        val familiar = track("familiar", artist = "Known", known = true, playCount = 2)
        val novel = track("novel", artist = "Newcomer")
        val profile = ElTasteProfile(
            genreAffinity = mapOf("rnb" to 1.0f),
            trackAffinity = mapOf("familiar" to 0.3f),
        )
        val low = orchestrator(seed = 3, profile = profile, level = 0)
        val high = orchestrator(seed = 3, profile = profile, level = 100)

        val lowFamiliar = low.scorePool(listOf(familiar, novel), roleOverride = ElTrackRole.DISCOVERY).first { it.track.id == "familiar" }
        val lowNovel = low.scorePool(listOf(familiar, novel), roleOverride = ElTrackRole.DISCOVERY).first { it.track.id == "novel" }
        assertTrue("At 0 the familiar track should lead", lowFamiliar.components.total > lowNovel.components.total)

        val highFamiliar = high.scorePool(listOf(familiar, novel), roleOverride = ElTrackRole.DISCOVERY).first { it.track.id == "familiar" }
        val highNovel = high.scorePool(listOf(familiar, novel), roleOverride = ElTrackRole.DISCOVERY).first { it.track.id == "novel" }
        assertTrue("At 100 the novel track should lead", highNovel.components.total > highFamiliar.components.total)
        assertTrue("Novelty component rises with the slider", highNovel.components.discovery > lowNovel.components.discovery + 0.2f)
        assertTrue("Familiarity reward falls with the slider", highFamiliar.components.discovery < lowFamiliar.components.discovery)

        // The slider is not a literal percentage: at 80 a much stronger familiar track still
        // beats a poor unfamiliar one, because candidate quality and compatibility still matter.
        val d80 = orchestrator(seed = 5, level = 80, profile = ElTasteProfile(
            genreAffinity = mapOf("rnb" to 1.2f),
            trackAffinity = mapOf("strong-known" to 0.4f),
            energyMean = 0.4f,
            energySamples = 5,
            bpmMean = 100f,
            bpmSamples = 5,
        ))
        val strongKnown = track("strong-known", artist = "Home", known = true, playCount = 3, energy = 0.4f, bpm = 102f, camelot = "8A")
        val poorNovel = track(
            "poor-novel",
            artist = "Faraway",
            genres = listOf("metal"),
            energy = 0.95f,
            bpm = 176f,
            camelot = "2A",
        )
        val scored = d80.scorePool(listOf(strongKnown, poorNovel), roleOverride = ElTrackRole.DISCOVERY)
        assertTrue("Quality still matters at a high discovery level", scored.first().track.id == "strong-known")

        // Changing the slider marks future picks for reassessment and keeps the current track untouched.
        val o = orchestrator(seed = 9, profile = profile, level = 20)
        val current = track("current", known = true)
        o.onTrackStarted(current, nowMs = 1L)
        assertTrue(o.setDiscoveryLevel(90, nowMs = 2L))
        assertTrue(o.pendingReassessment)
        assertEquals("current", o.queue.current?.id)
        assertEquals(90, o.discoveryLevel)
    }

    // ── 3. Favourite-anchor frequency ──────────────────────────────────────

    @Test
    fun favouriteAnchorsReturnAboutEveryFiveToSevenTracks() {
        val favourites = (0 until 3).map { i ->
            track("fav-$i", artist = "Fav$i", favourite = true, known = true, playCount = 4, bpm = 100f, camelot = "8A")
        }
        val others = (0 until 18).map { i ->
            track(
                id = "other-$i",
                artist = "Other$i",
                genres = if (i % 2 == 0) listOf("rnb") else listOf("downtempo electronic"),
                known = i % 3 == 0,
                playCount = if (i % 3 == 0) 1 else 0,
                bpm = 100f + (i % 4),
                camelot = if (i % 2 == 0) "8A" else "9A",
            )
        }
        val pool = favourites + others
        val profile = ElTasteProfile(
            favouriteTrackIds = favourites.map { it.id }.toSet(),
            likedTrackIds = favourites.map { it.id }.toSet(),
            genreAffinity = mapOf("rnb" to 1.0f, "downtempo electronic" to 0.4f),
        )
        val o = orchestrator(seed = 11, profile = profile, level = 50)
        var current = others.first()
        o.onTrackStarted(current, nowMs = 1L)
        val favouritePositions = mutableListOf<Int>()
        var step = 0
        while (step < 45) {
            o.replenish(pool, current, nowMs = 100L + step)
            val next = o.nextUpcoming() ?: break
            if (next.track.isFavourite || next.role == ElTrackRole.FAVOURITE) favouritePositions += step
            o.onTrackStarted(next.track, nowMs = 200L + step)
            current = next.track
            step++
        }
        assertTrue("Favourites should return repeatedly (${favouritePositions.size} in 45)", favouritePositions.size >= 4)
        val gaps = favouritePositions.zipWithNext { a, b -> b - a }
        assertTrue("Anchor gaps must stay in the flexible 5–7 range: $gaps", gaps.all { it in 5..7 })
        assertTrue("Anchors must not dominate the session", favouritePositions.size <= 12)
    }

    // ── 4. Artist and track cooldowns ──────────────────────────────────────

    @Test
    fun artistAndTrackCooldownsAreAdaptiveNotPermanent() {
        val fatigue = FatigueEngine()
        val engine = TasteEngine()
        val played = track("played", artist = "Nova")
        val sameArtist = track("sibling", artist = "Nova")
        val other = track("fresh", artist = "Echo")
        val session = ElSessionProfile(
            recentTrackIds = listOf("played"),
            recentTracks = listOf(
                ElSessionTrack("played", played.artistKeys, played.sonic.genre, played.sonic.energy, played.sonic, ElTrackRole.DISCOVERY, ElDiscoveryKind.ADJACENT_GENRE, true, 1L),
            ),
            tracksPlayed = 1,
        )
        val profile = ElTasteProfile()

        assertTrue(fatigue.isTrackInCooldown(played, profile, session))
        assertTrue(fatigue.isArtistInCooldown(sameArtist, session))

        val queue = ElQueueState(current = played)
        val playedScore = fatigue.evaluate(played, ElTrackRole.DISCOVERY, profile, session, queue, 50)
        val siblingScore = fatigue.evaluate(sameArtist, ElTrackRole.DISCOVERY, profile, session, queue, 50)
        val freshScore = fatigue.evaluate(other, ElTrackRole.DISCOVERY, profile, session, queue, 50)
        assertTrue("Same artist just after playing should be penalised", siblingScore.score < freshScore.score - 0.2f)
        assertTrue("Exact recent track should be penalised strongly", playedScore.score < freshScore.score - 0.3f)

        // Favourites have a shorter cooldown than ordinary tracks.
        assertTrue(fatigue.trackCooldown(track("f", favourite = true), profile) < fatigue.trackCooldown(other, profile))

        // After the cooldown the same track and artist are eligible again (rediscovery, not blacklist).
        val oldSession = ElSessionProfile(
            recentTrackIds = listOf("played") + (0 until 12).map { "x$it" },
            recentTracks = listOf(
                ElSessionTrack("played", played.artistKeys, played.sonic.genre, played.sonic.energy, played.sonic, null, null, true, 0L),
            ) + (0 until 12).map { i ->
                val t = track("x$i", artist = "Someone$i")
                ElSessionTrack(t.id, t.artistKeys, t.sonic.genre, t.sonic.energy, t.sonic, ElTrackRole.DISCOVERY, ElDiscoveryKind.ADJACENT_GENRE, true, (i + 1).toLong())
            },
            tracksPlayed = 13,
        )
        assertFalse(fatigue.isTrackInCooldown(played, profile, oldSession))
        assertFalse(fatigue.isArtistInCooldown(sameArtist, oldSession))
        val recovered = fatigue.evaluate(played, ElTrackRole.REDISCOVERY, profile, oldSession, ElQueueState(), 50)
        assertTrue("Rediscovery after cooldown stays possible (${recovered.score})", recovered.score >= 0.7f)
        // A single early skip is not an explicit dislike.
        val skipped = engine.applyFeedback(profile, ElFeedbackEvent("played", ElFeedbackKind.EARLY_SKIP, played, 5_000L, 200_000L, true, timestampMs = 5L))
        assertFalse("played" in skipped.dislikedTrackIds)
    }

    // ── 5. Controlled genre drift ──────────────────────────────────────────

    @Test
    fun discoveryDriftsAcrossNearbyGenresAndCanReturn() {
        val sonic = SonicEngine()
        val discovery = DiscoveryEngine(sonic)
        val altRnb = track("alt-rnb", artist = "Nova", genres = listOf("alternative rnb"), energy = 0.45f, bpm = 98f, camelot = "8A")
        val electronicRnb = track("elec-rnb", artist = "Signal", genres = listOf("electronic rnb"), energy = 0.48f, bpm = 100f, camelot = "8A")
        val experimental = track("exp", artist = "Lab", genres = listOf("harsh noise"), energy = 0.5f, bpm = 102f, camelot = "9A")
        val metal = track("metal", artist = "Iron", genres = listOf("metal"), energy = 0.95f, bpm = 170f, camelot = "2A")
        val profile = ElTasteProfile(genreAffinity = mapOf("alternative rnb" to 1.0f, "electronic rnb" to 0.2f))
        val session = ElSessionProfile(
            recentTracks = listOf(ElSessionTrack(altRnb.id, altRnb.artistKeys, altRnb.sonic.genre, altRnb.sonic.energy, altRnb.sonic, null, null, false, 1L)),
            directionGenres = mapOf("alternative rnb" to 0.9f, "electronic rnb" to 0.2f),
            energy = 0.45f,
        )

        assertEquals(ElDiscoveryKind.ADJACENT_GENRE, discovery.classify(electronicRnb, profile, session))
        assertTrue("Adjacent bridge allowed at a low discovery setting", discovery.passesDiscoveryGate(electronicRnb, 25, profile, session))
        assertFalse("Adventurous direction blocked at a low discovery setting", discovery.passesDiscoveryGate(experimental, 25, profile, session))
        assertTrue("Adventurous direction allowed at a high setting", discovery.passesDiscoveryGate(experimental, 85, profile, session))

        // A bridge shares tempo, energy and mood even though the genre label differs.
        val bridgeCompat = sonic.compatibility(altRnb.sonic, electronicRnb.sonic, 0.4f)
        val metalCompat = sonic.compatibility(altRnb.sonic, metal.sonic, 0.4f)
        assertTrue("Genre-adjacent compatible track scores well (${bridgeCompat.score})", bridgeCompat.score > 0.8f)
        assertTrue("A musically incompatible track scores lower (${metalCompat.score})", metalCompat.score < bridgeCompat.score - 0.15f)

        // The same genre can still have poor compatibility when tempo and energy clash.
        val sameGenreClash = track("rnb-fast", artist = "Rush", genres = listOf("rnb"), energy = 0.95f, bpm = 170f, camelot = "2A")
        val clashCompat = sonic.compatibility(altRnb.sonic, sameGenreClash.sonic, 0.2f)
        assertTrue("Same genre alone must not guarantee compatibility", clashCompat.score < bridgeCompat.score)

        // After an adventurous sequence EL can turn back toward familiar territory.
        val o = orchestrator(seed = 2, level = 85, profile = profile)
        val sim = ElSessionProfile(
            recentRoles = listOf(ElTrackRole.DISCOVERY, ElTrackRole.DISCOVERY, ElTrackRole.DISCOVERY),
            explorationTendency = 0.8f,
            recentDiscoveries = listOf("exp", "exp2"),
        )
        assertEquals(ElTrackRole.BRIDGE, o.chooseRole(listOf(altRnb, electronicRnb, experimental), altRnb, altRnb, sim))
    }

    // ── 6. BPM and harmonic compatibility ──────────────────────────────────

    @Test
    fun bpmAndHarmonicCompatibilityHandleHalfDoubleTimeAndMissingData() {
        val sonic = SonicEngine()
        val a = ElBpmInfo(120f, 0.9f, ElBpmSource.PROVIDER_METADATA)
        val close = ElBpmInfo(123f, 0.9f, ElBpmSource.PROVIDER_METADATA)
        val half = ElBpmInfo(60f, 0.9f, ElBpmSource.PROVIDER_METADATA)
        val double = ElBpmInfo(240f, 0.9f, ElBpmSource.PROVIDER_METADATA)
        val far = ElBpmInfo(92f, 0.9f, ElBpmSource.PROVIDER_METADATA)
        val unknown = ElBpmInfo(null, 0f, ElBpmSource.UNAVAILABLE)
        val lowConfidence = ElBpmInfo(123f, 0.1f, ElBpmSource.LOCAL_ANALYSIS)

        assertTrue(sonic.bpmCompatibility(a, close).score > 0.9f)
        assertTrue("Half-time match", sonic.bpmCompatibility(a, half).score > 0.9f)
        assertTrue("Double-time match", sonic.bpmCompatibility(a, double).score > 0.9f)
        assertTrue("Far BPM scores low", sonic.bpmCompatibility(a, far).score < 0.5f)
        val missing = sonic.bpmCompatibility(a, unknown)
        assertEquals(0.5f, missing.score, 0.001f)
        assertEquals(0f, missing.confidence, 0.001f)
        val low = sonic.bpmCompatibility(a, lowConfidence)
        assertTrue("Low confidence blends toward neutral", low.score in 0.5f..0.9f)

        assertTrue(sonic.harmonicCompatibility("8A", "8A").score > 0.95f)
        assertTrue("Relative major/minor", sonic.harmonicCompatibility("8A", "8B").score > 0.85f)
        assertTrue("Neighbouring wheel key", sonic.harmonicCompatibility("8A", "9A").score > 0.8f)
        assertTrue("Distant key scores lower", sonic.harmonicCompatibility("8A", "2A").score < 0.5f)
        val unknownKey = sonic.harmonicCompatibility("8A", null)
        assertEquals(0.5f, unknownKey.score, 0.001f)
        assertEquals(0f, unknownKey.confidence, 0.001f)
    }

    // ── 7. Session continuity and session/taste separation ─────────────────

    @Test
    fun sessionMaintainsContinuityWithoutRewritingLongTermTaste() {
        val sessionEngine = SessionEngine()
        val t1 = track("s1", genres = listOf("downtempo"), energy = 0.35f, bpm = 90f, camelot = "5A")
        val t2 = track("s2", genres = listOf("downtempo"), energy = 0.40f, bpm = 92f, camelot = "5A")
        val fitting = track("s3", genres = listOf("downtempo"), energy = 0.38f, bpm = 90f, camelot = "6A")
        val clashing = track("s4", genres = listOf("metal"), energy = 0.95f, bpm = 175f, camelot = "11A")

        var session = sessionEngine.onTrackStarted(ElSessionProfile(), t1, ElTrackRole.DISCOVERY, ElDiscoveryKind.ADJACENT_GENRE, true, 50, 20, 1L)
        session = sessionEngine.onTrackStarted(session, t2, ElTrackRole.DISCOVERY, ElDiscoveryKind.ADJACENT_GENRE, true, 50, 20, 2L)
        assertTrue("Session energy tracks the recent average", session.energy != null && kotlin.math.abs(session.energy!! - 0.375f) < 0.02f)
        assertTrue(session.directionGenres.containsKey("downtempo"))
        val fit = sessionEngine.compatibility(fitting, session, 50)
        val clash = sessionEngine.compatibility(clashing, session, 50)
        assertTrue("Continuity favours the fitting track (${fit.score} vs ${clash.score})", fit.score > clash.score + 0.15f)

        // A temporary exploration in the session must not rewrite the long-term profile.
        val o = orchestrator(seed = 4, level = 90, profile = ElTasteProfile(genreAffinity = mapOf("rnb" to 0.9f)))
        val before = o.tasteProfile
        var current: ElTrack? = null
        repeat(5) { i ->
            val t = track("exp-$i", artist = "Exp$i", genres = listOf("experimental electronic"), energy = 0.7f, bpm = 120f, camelot = "3A")
            o.onTrackStarted(t, nowMs = 10L + i)
            current = t
        }
        assertEquals(before, o.tasteProfile)
        assertTrue("Session remembers the exploration", o.sessionProfile.recentTrackIds.isNotEmpty())
        assertTrue("Established genre affinity is unchanged", (o.tasteProfile.genreAffinity["rnb"] ?: 0f) >= 0.9f)
        assertNull("Experimental genre was not added to long-term taste", o.tasteProfile.genreAffinity["experimental electronic"])
        assertNotNull(current)
    }

    // ── 8. Explicit dislikes ───────────────────────────────────────────────

    @Test
    fun explicitDislikesExcludeTrackAndOutweighSkips() {
        val engine = TasteEngine()
        val feedback = FeedbackEngine(engine, SessionEngine())
        val track = track("bad", artist = "Nova")
        val profile = engine.applyFeedback(
            ElTasteProfile(),
            ElFeedbackEvent("bad", ElFeedbackKind.LIKE, track, timestampMs = 1L),
        )
        assertTrue("bad" in profile.likedTrackIds)

        val dislike = ElFeedbackEvent("bad", ElFeedbackKind.DISLIKE, track, timestampMs = 2L)
        val skip = ElFeedbackEvent("bad", ElFeedbackKind.EARLY_SKIP, track, 5_000L, 200_000L, fromEl = true, timestampMs = 3L)
        assertTrue(feedback.interpret(dislike).negativeWeight > feedback.interpret(skip).negativeWeight * 2f)
        assertTrue(feedback.interpret(dislike).longTermEligible)
        assertFalse(feedback.interpret(skip).longTermEligible)

        val afterDislike = engine.applyFeedback(profile, dislike)
        assertTrue("bad" in afterDislike.dislikedTrackIds)
        assertFalse("bad" in afterDislike.likedTrackIds)
        assertTrue(engine.tasteCompatibility(track, afterDislike).score < 0.2f)

        // Pipeline hard-excludes explicit dislikes.
        val sonic = SonicEngine()
        val pipeline = RecommendationPipeline(
            TasteEngine(), sonic, DiscoveryEngine(sonic), FatigueEngine(), TransitionEngine(sonic), SessionEngine(sonic), FamiliarityEngine(),
        )
        val ctx = RecommendationPipeline.Context(
            profile = afterDislike,
            session = ElSessionProfile(),
            queue = ElQueueState(),
            current = null,
            plannedPrevious = null,
            role = ElTrackRole.DISCOVERY,
            discoveryLevel = 50,
            weights = ElWeights(),
            nowMs = 10L,
        )
        assertTrue(pipeline.eligibleCandidates(listOf(track, bareTrack("ok")).asSequence(), ctx, emptySet()).none { it.id == "bad" })

        // Orchestrator removes an explicit dislike from EL's queue but keeps manual entries.
        val o = orchestrator(seed = 1, profile = afterDislike, level = 50)
        o.setManualQueue(listOf(track), nowMs = 1L)
        val outcome = o.submitFeedback(dislike, nowMs = 1L)
        assertTrue("bad" in o.tasteProfile.dislikedTrackIds)
        assertTrue(outcome.interpretation.explicit)
        assertTrue("Manual entry is preserved", o.queue.manualUpcoming.any { it.track.id == "bad" })
    }

    // ── 9. Contextual skip interpretation ──────────────────────────────────

    @Test
    fun skipsAreInterpretedInContextAndSingleSkipsDoNotBecomeDislikes() {
        val taste = TasteEngine()
        val feedback = FeedbackEngine(taste, SessionEngine())
        assertEquals(ElFeedbackKind.EARLY_SKIP, feedback.classifyPlaybackEnd(10_000L, 200_000L, skipped = true))
        assertEquals(ElFeedbackKind.LATE_SKIP, feedback.classifyPlaybackEnd(150_000L, 200_000L, skipped = true))
        assertEquals(ElFeedbackKind.COMPLETE, feedback.classifyPlaybackEnd(190_000L, 200_000L, skipped = false))
        assertEquals(ElFeedbackKind.PARTIAL_LISTEN, feedback.classifyPlaybackEnd(80_000L, 200_000L, skipped = false))
        assertEquals(ElFeedbackKind.SKIP, feedback.classifyPlaybackEnd(70_000L, 200_000L, skipped = true))

        val discovery = track("disc", artist = "Newcomer", genres = listOf("downtown jazz"))
        val early = feedback.interpret(ElFeedbackEvent("disc", ElFeedbackKind.EARLY_SKIP, discovery, 6_000L, 200_000L, fromEl = true, discoveryKind = ElDiscoveryKind.ADVENTUROUS_DIRECTION))
        assertTrue(early.notes.any { it.contains("novelty fatigue") })
        assertTrue("Late skip is weaker than early skip",
            feedback.interpret(ElFeedbackEvent("disc", ElFeedbackKind.LATE_SKIP, discovery, 150_000L, 200_000L)).negativeWeight <
                feedback.interpret(ElFeedbackEvent("disc", ElFeedbackKind.EARLY_SKIP, discovery, 6_000L, 200_000L)).negativeWeight,
        )

        // First early skip: session only; long-term taste is not given an inferred dislike.
        val base = ElTasteProfile(genreAffinity = mapOf("downtown jazz" to 0.8f))
        var out = feedback.apply(base, ElSessionProfile(), ElFeedbackEvent("disc", ElFeedbackKind.EARLY_SKIP, discovery, 6_000L, 200_000L, fromEl = true, timestampMs = 1L), 1L)
        assertFalse("disc" in out.tasteProfile.dislikedTrackIds)
        assertTrue("No inferred track dislike after one skip", out.tasteProfile.inferredTrackAffinity.isEmpty())
        assertEquals("Genre affinity is untouched by one skip", base.genreAffinity, out.tasteProfile.genreAffinity)
        assertTrue(out.sessionProfile.recentSkips.contains("disc"))
        assertTrue(out.sessionProfile.recentTracks.isEmpty())

        // Repeated early skips: mild inferred preference drop, still not an explicit dislike.
        out = feedback.apply(out.tasteProfile, ElSessionProfile(), ElFeedbackEvent("disc", ElFeedbackKind.EARLY_SKIP, discovery, 6_000L, 200_000L, fromEl = true, timestampMs = 2L), 2L)
        assertFalse("disc" in out.tasteProfile.dislikedTrackIds)
        assertTrue("Repeated skips lower inferred affinity gradually", (out.tasteProfile.inferredTrackAffinity["disc"] ?: 0f) < 0f)
        assertTrue("A repeated skip stays far weaker than an explicit dislike",
            kotlin.math.abs(out.tasteProfile.inferredTrackAffinity["disc"] ?: 0f) < 0.2f)
    }

    // ── 10. Queue injection priority ───────────────────────────────────────

    @Test
    fun elInjectedTracksTakePriorityOverManualEntriesWithoutDuplicates() {
        val engine = QueueEngine()
        val current = track("current")
        val manual1 = track("manual-1")
        val manual2 = track("manual-2")
        val el1 = ElQueueEntry(track("el-1"), ElQueueSource.EL, role = ElTrackRole.DISCOVERY, reason = "fresh pick")
        val el2 = ElQueueEntry(track("el-2"), ElQueueSource.EL, role = ElTrackRole.REDISCOVERY, reason = "returning")

        var queue = ElQueueState(current = current)
        queue = engine.setManual(queue, listOf(manual1, manual2), nowMs = 1L)
        queue = engine.injectEl(queue, listOf(el1, el2), nowMs = 2L)

        val activeOrder = engine.playbackOrder(queue, elActive = true)
        assertEquals(listOf("el-1", "el-2", "manual-1", "manual-2"), activeOrder.map { it.track.id })
        assertEquals("el-1", engine.nextUpcoming(queue, elActive = true)?.track?.id)

        // Duplicate insertion is rejected: current, existing EL and manual IDs.
        val dup = engine.injectEl(queue, listOf(
            ElQueueEntry(current, ElQueueSource.EL),
            ElQueueEntry(manual1, ElQueueSource.EL),
            ElQueueEntry(el1.track, ElQueueSource.EL),
            ElQueueEntry(track("el-3"), ElQueueSource.EL),
        ), nowMs = 3L)
        assertEquals(listOf("el-1", "el-2", "el-3"), dup.elUpcoming.map { it.track.id })
        assertEquals(listOf("manual-1", "manual-2"), dup.manualUpcoming.map { it.track.id })

        // Orchestrator replenish places EL picks before manual entries.
        val o = orchestrator(seed = 6, level = 50)
        o.setManualQueue(listOf(manual1, manual2), nowMs = 1L)
        o.onTrackStarted(current, nowMs = 1L)
        val pool = listOf(el1.track, el2.track, track("el-3"), track("el-4"))
        val result = o.replenish(pool, current, nowMs = 5L)
        assertTrue(result.added.isNotEmpty())
        val ids = o.upcoming().map { it.track.id }
        val firstManual = ids.indexOf("manual-1")
        val elCount = ids.count { it.startsWith("el-") }
        assertTrue("EL entries must come before manual entries: $ids", elCount > 0 && firstManual == elCount)
        assertTrue(ids.containsAll(listOf("manual-1", "manual-2")))
    }

    // ── 11. Manual queue preservation ──────────────────────────────────────

    @Test
    fun manualQueueEntriesAreNeverSilentlyDeleted() {
        val engine = QueueEngine()
        val current = track("current")
        val manual1 = track("manual-1")
        val manual2 = track("manual-2")
        val el1 = ElQueueEntry(track("el-1"), ElQueueSource.EL, role = ElTrackRole.DISCOVERY)
        var queue = ElQueueState(current = current)
        queue = engine.setManual(queue, listOf(manual1, manual2), nowMs = 1L)
        queue = engine.injectEl(queue, listOf(el1), nowMs = 2L)

        // Starting an EL track consumes only that EL entry.
        val afterEl = engine.onTrackStarted(queue, el1.track)
        assertTrue(afterEl.fromEl)
        assertTrue(afterEl.queue.elUpcoming.isEmpty())
        assertEquals(listOf("manual-1", "manual-2"), afterEl.queue.manualUpcoming.map { it.track.id })

        // Starting a manually queued track consumes only that manual entry; EL entries stay.
        val manualStart = engine.onTrackStarted(queue, manual1)
        assertTrue(manualStart.fromManual)
        assertEquals(listOf("manual-2"), manualStart.queue.manualUpcoming.map { it.track.id })
        assertEquals(listOf("el-1"), manualStart.queue.elUpcoming.map { it.track.id })

        // Re-assessing/replacing EL entries never touches manual entries.
        val reassessed = queue.copy(elUpcoming = listOf(ElQueueEntry(track("el-new"), ElQueueSource.EL)))
        assertEquals(listOf("manual-1", "manual-2"), reassessed.manualUpcoming.map { it.track.id })

        // Orchestrator: explicit dislike of an EL track removes only EL entries.
        val o = orchestrator(seed = 3, level = 50)
        o.setManualQueue(listOf(manual1, manual2), nowMs = 1L)
        o.onTrackStarted(current, nowMs = 1L)
        o.replenish(listOf(el1.track, manual1, manual2), current, nowMs = 4L)
        assertTrue(o.queue.manualUpcoming.map { it.track.id } == listOf("manual-1", "manual-2"))
        val dislikedId = o.queue.elUpcoming.first().track.id
        o.submitFeedback(ElFeedbackEvent(dislikedId, ElFeedbackKind.DISLIKE, o.queue.elUpcoming.first().track, timestampMs = 5L), 5L)
        assertEquals(listOf("manual-1", "manual-2"), o.queue.manualUpcoming.map { it.track.id })
        assertTrue(o.queue.elUpcoming.none { it.track.id == dislikedId })
    }

    // ── 12. Dynamic queue replenishment ────────────────────────────────────

    @Test
    fun queueReplenishesIncrementallyAndReassessesOnSliderChange() {
        val pool = (0 until 20).map { i ->
            track("p$i", artist = "Artist$i", genres = if (i % 2 == 0) listOf("rnb") else listOf("downtempo"), bpm = 98f + i, camelot = "8A")
        }
        val profile = ElTasteProfile(genreAffinity = mapOf("rnb" to 1f, "downtempo" to 0.5f))
        val o = orchestrator(seed = 12, profile = profile, level = 50)
        val current = track("p0", artist = "Artist0")
        o.onTrackStarted(current, nowMs = 1L)

        val first = o.replenish(pool, current, nowMs = 2L)
        assertEquals(3, first.added.size)
        assertEquals(3, o.queue.elUpcoming.size)
        assertEquals("Ordered horizon is filled", 3, o.queue.elUpcoming.map { it.track.id }.distinct().size)

        // Still full: no unnecessary rebuild.
        val noop = o.replenish(pool, current, nowMs = 3L)
        assertTrue(noop.added.isEmpty())
        val idsBefore = o.queue.elUpcoming.map { it.track.id }

        // Consume one: two remain, threshold is 2, so no refill yet.
        val firstEntry = o.queue.elUpcoming.first()
        o.onTrackStarted(firstEntry.track, nowMs = 4L)
        assertEquals(2, o.queue.elUpcoming.size)
        assertTrue(o.replenish(pool, firstEntry.track, nowMs = 5L).added.isEmpty())

        // Consume another: one remains, refill two incrementally, keeping existing EL order.
        val secondEntry = o.queue.elUpcoming.first()
        o.onTrackStarted(secondEntry.track, nowMs = 6L)
        val remainingBefore = o.queue.elUpcoming.map { it.track.id }
        assertEquals(1, remainingBefore.size)
        val refill = o.replenish(pool, secondEntry.track, nowMs = 7L)
        assertEquals(2, refill.added.size)
        assertEquals(3, o.queue.elUpcoming.size)
        assertEquals("Existing EL entries stay in front", remainingBefore, o.queue.elUpcoming.take(1).map { it.track.id })
        val all = listOfNotNull(o.queue.current?.id) + o.queue.elUpcoming.map { it.track.id }
        assertEquals("No duplicates anywhere in the queue", all.size, all.distinct().size)
        assertTrue("Old entries were not rebuilt", o.queue.elUpcoming.map { it.track.id }.containsAll(remainingBefore))
        assertTrue(idsBefore.isNotEmpty())

        // A discovery-slider change marks future picks for reassessment and the next replenish rebuilds EL's block only.
        o.setManualQueue(listOf(track("manual-x")), nowMs = 8L)
        val currentBefore = o.queue.current?.id
        assertTrue(o.setDiscoveryLevel(95, nowMs = 9L))
        assertTrue(o.pendingReassessment)
        assertEquals("Current track is not interrupted", currentBefore, o.queue.current?.id)
        val reassessed = o.replenish(pool, o.queue.current, nowMs = 10L)
        assertTrue(reassessed.reassessed)
        assertEquals(3, o.queue.elUpcoming.size)
        assertEquals("manual-x", o.queue.manualUpcoming.single().track.id)
        assertFalse(o.pendingReassessment)
    }

    // ── 13. Activation, deactivation and session restoration ───────────────

    @Test
    fun activationDeactivationRestoresManualQueueAndSessionStateRestores() {
        val manual1 = track("m1", artist = "M1")
        val manual2 = track("m2", artist = "M2")
        val pool = (0 until 10).map { i -> track("c$i", artist = "C$i", genres = listOf("rnb", "downtempo"), bpm = 100f) }
        val current = track("current", known = true)
        val o = ElSessionOrchestrator(
            initialConfig = ElSessionConfig(discoveryLevel = 40),
            initialVoiceSettings = ElVoiceSettings(enabled = true, volume = 0.6f),
            random = Random(4),
        )
        o.restore(
            ElPersistedState(
                active = false,
                discoveryLevel = 40,
                voiceSettings = ElVoiceSettings(enabled = true, volume = 0.6f),
                queue = ElQueueState(current = current),
            ),
        )
        o.setManualQueue(listOf(manual1, manual2), nowMs = 1L)

        // Inactive: no EL behaviour, no injection, no commentary; C⁰'s manual-first order applies.
        assertFalse(o.active)
        assertTrue(o.replenish(pool, current, nowMs = 2L).added.isEmpty())
        assertNull(o.maybeCommentary(nowMs = 2L))
        assertEquals(listOf("m1", "m2"), o.upcoming().map { it.track.id })

        // Activate: EL can inject, and its picks move ahead of manual entries.
        o.activate(current, nowMs = 3L)
        assertTrue(o.active)
        val added = o.replenish(pool, current, nowMs = 4L)
        assertTrue(added.added.isNotEmpty())
        val activeOrder = o.upcoming().map { it.track.id }
        assertEquals("Manual entries still exist after activation", listOf("m1", "m2"), activeOrder.takeLast(2))
        assertTrue(activeOrder.dropLast(2).none { it in setOf("m1", "m2", "current") })

        // Some progress to persist.
        o.onTrackStarted(added.added.first().track, nowMs = 5L)
        o.setVoiceSettings(ElVoiceSettings(enabled = false, volume = 0.25f))
        val snapshot = o.snapshot()
        assertEquals(0.25f, snapshot.voiceSettings.volume, 0.001f)

        // Deactivate: legacy queue policy returns, manual entries preserved, EL stops.
        val afterDeactivate = o.deactivate()
        assertFalse(o.active)
        assertEquals(listOf("m1", "m2"), afterDeactivate.manualUpcoming.map { it.track.id })
        assertEquals(listOf("m1", "m2"), o.upcoming().map { it.track.id })
        assertNull("No DJ commentary when inactive", o.maybeCommentary(nowMs = 6L))
        assertTrue("No EL inject when inactive", o.replenish(pool, current, nowMs = 7L).added.isEmpty())

        // Restore into a fresh instance.
        val restored = ElSessionOrchestrator(random = Random(4))
        restored.restore(snapshot)
        assertTrue(restored.active)
        assertEquals(40, restored.discoveryLevel)
        assertEquals(o.tasteProfile, restored.tasteProfile)
        assertEquals(o.sessionProfile, restored.sessionProfile)
        assertEquals(snapshot.queue.elUpcoming.map { it.track.id }, restored.queue.elUpcoming.map { it.track.id })
        assertEquals(snapshot.queue.manualUpcoming.map { it.track.id }, restored.queue.manualUpcoming.map { it.track.id })
        assertEquals(0.25f, restored.voiceSettings.volume, 0.001f)
    }

    // ── 14. Separation from C⁰ general recommendations ─────────────────────

    @Test
    fun elModuleIsIsolatedFromCoreGeneralRecommendationSystems() {
        val forbidden = listOf(
            "com.music.spotui.youradio",
            "com.music.spotui.zeek",
            "app.myspoti.automix",
            "com.music.spotui.di.SongPlayer",
        )
        val roots = listOf(File("src/main/kotlin"), File("base/el/src/main/kotlin")).filter { it.isDirectory }
        assertTrue("EL source root must exist", roots.isNotEmpty())
        val files = roots.first().walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(files.size >= 8)
        for (file in files) {
            val text = file.readText()
            for (token in forbidden) {
                assertFalse("${file.name} must not reference $token", text.contains(token))
            }
        }
        // C⁰'s normal queue policy is restored by the pure policy function.
        val engine = QueueEngine()
        val queue = ElQueueState(
            current = track("now"),
            elUpcoming = listOf(ElQueueEntry(track("el"), ElQueueSource.EL)),
            manualUpcoming = listOf(ElQueueEntry(track("manual"), ElQueueSource.MANUAL)),
        )
        assertEquals(listOf("manual", "el"), engine.playbackOrder(queue, elActive = false).map { it.track.id })
        assertEquals(listOf("el", "manual"), engine.playbackOrder(queue, elActive = true).map { it.track.id })
    }

    // ── 15. Low-memory performance ─────────────────────────────────────────

    @Test
    fun scoringStaysBoundedAndFastForLargeLibraries() {
        val profile = ElTasteProfile(
            genreAffinity = mapOf("rnb" to 1f, "downtempo" to 0.7f, "electronic" to 0.4f),
            artistAffinity = (0 until 50).associate { "artist-artist$it" to 0.5f },
            likedTrackIds = (0 until 20).map { "lib-$it" }.toSet(),
            energyMean = 0.5f,
            energySamples = 10,
            bpmMean = 105f,
            bpmSamples = 10,
        )
        val pool = (0 until 3000).map { i ->
            track(
                id = "lib-$i",
                artist = "Artist${i % 80}",
                genres = when (i % 3) { 0 -> listOf("rnb"); 1 -> listOf("downtempo"); else -> listOf("electronic") },
                energy = 0.3f + (i % 7) * 0.05f,
                bpm = 90f + (i % 30),
                camelot = "${1 + (i % 12)}A",
            )
        }
        val o = orchestrator(seed = 8, profile = profile, level = 60)
        val current = pool.first()
        o.onTrackStarted(current, nowMs = 1L)
        val start = System.nanoTime()
        val scored = o.scorePool(pool, current, current, ElTrackRole.DISCOVERY, nowMs = 2L)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        assertTrue("Candidate pool is capped for low-memory devices (${scored.size})", scored.size <= 2500)
        assertTrue("Scoring 2500 candidates should stay fast on a low-end phone (${elapsedMs}ms)", elapsedMs < 5_000L)

        // Long-term maps are pruned; session and selection buffers stay bounded.
        var p = ElTasteProfile()
        val taste = TasteEngine(maxTracks = 50, maxArtists = 30, maxGenres = 20)
        repeat(120) { i ->
            val t = track("cap-$i", artist = "Artist${i % 60}", genres = listOf("genre${i % 40}"))
            p = taste.applyFeedback(p, ElFeedbackEvent(t.id, ElFeedbackKind.LIKE, t, timestampMs = i.toLong()))
        }
        assertTrue("track map bounded", p.trackAffinity.size <= 50)
        assertTrue("artist map bounded", p.artistAffinity.size <= 30)
        assertTrue("genre map bounded", p.genreAffinity.size <= 20)

        var session = ElSessionProfile()
        val sessionEngine = SessionEngine()
        repeat(100) { i ->
            val t = track("s-$i", artist = "A${i % 7}")
            session = sessionEngine.onTrackStarted(session, t, null, null, false, 50, maxRecent = 20, nowMs = i.toLong())
        }
        assertTrue("session recent tracks bounded", session.recentTracks.size <= 20)
        assertTrue("session recent ids bounded", session.recentTrackIds.size <= 60)
        assertTrue("session artist history bounded", session.recentArtistKeys.size <= 60)
    }

    // ── 16. Missing and incomplete metadata ────────────────────────────────

    @Test
    fun missingMetadataIsNeutralNotNegativeAndExplainable() {
        val sonic = SonicEngine()
        val taste = TasteEngine()
        val bare = bareTrack("bare")
        val profile = ElTasteProfile()

        val tasteScore = taste.tasteCompatibility(bare, profile)
        assertEquals(SonicEngine.NEUTRAL, tasteScore.score, 0.001f)
        assertEquals(0f, tasteScore.confidence, 0.001f)
        assertTrue(tasteScore.notes.any { it.contains("neutral") })

        val sonicPref = taste.sonicTasteFit(bare.sonic, profile)
        assertEquals(SonicEngine.NEUTRAL, sonicPref.score, 0.001f)
        assertEquals(0f, sonicPref.confidence, 0.001f)

        val similarity = sonic.similarity(bare.sonic, bare.sonic)
        assertEquals(SonicEngine.NEUTRAL, similarity.score, 0.001f)
        assertEquals(0f, similarity.confidence, 0.001f)
        assertTrue(similarity.notes.any { it.contains("No sonic metadata") })

        val transition = TransitionEngine(sonic).evaluate(track("prev"), bare, 50)
        assertEquals(SonicEngine.NEUTRAL, transition.score, 0.001f)
        assertEquals(0f, transition.confidence, 0.001f)

        val discovery = DiscoveryEngine(sonic)
        val kind = discovery.classify(bare, profile, ElSessionProfile())
        assertEquals(ElDiscoveryKind.ADVENTUROUS_DIRECTION, kind)
        // A metadata-poor candidate is still eligible at balanced settings (fallback when gated pool is empty).
        val o = orchestrator(seed = 2, profile = profile, level = 50)
        val scored = o.scorePool(listOf(bare), roleOverride = ElTrackRole.DISCOVERY)
        assertEquals(1, scored.size)
        val candidate = scored.single()
        assertTrue("Missing metadata must not produce a very poor score (${candidate.components.total})", candidate.components.total >= 0.35f)
        assertTrue("Confidence reflects missing metadata", candidate.components.confidence < 0.4f)
        assertTrue("Reasons remain explainable", candidate.reasons.isNotEmpty())
        assertTrue(candidate.components.notes.isNotEmpty())

        // Partial metadata: confidence-aware and not worse than a fully specified mismatched track.
        val partial = ElTrack(id = "partial", title = "Partial", artist = "P", playable = true, sonic = ElSonicProfile(energy = 0.5f))
        val full = track("full", artist = "F", genres = listOf("metal"), energy = 0.95f, bpm = 170f, camelot = "2A")
        val pScore = o.scorePool(listOf(partial, full), roleOverride = ElTrackRole.DISCOVERY).first { it.track.id == "partial" }
        assertTrue(pScore.components.total > 0.35f)
        assertTrue(pScore.components.confidence > 0f)
    }

    // ── DJ voice policies ──────────────────────────────────────────────────

    @Test
    fun djVoiceIsOccasionalAdaptiveAndHasSeparateVolume() {
        val voice = DjVoiceEngine()
        val settings = ElVoiceSettings(enabled = true, volume = 0.9f)
        val session = ElSessionProfile(tracksPlayed = 5)
        val promptPositions = mutableListOf<Int>()
        for (i in 0 until 60) {
            voice.onTrackStarted()
            val prompt = voice.maybePrompt(
                settings = settings,
                session = session,
                role = if (i % 5 == 0) ElTrackRole.DISCOVERY else ElTrackRole.REDISCOVERY,
                discoveryKind = if (i % 3 == 0) ElDiscoveryKind.ADJACENT_GENRE else ElDiscoveryKind.REDISCOVERY,
            )
            if (prompt != null) promptPositions += i
        }
        assertTrue("DJ should speak occasionally (${promptPositions.size} in 60)", promptPositions.size in 12..20)
        val gaps = promptPositions.zipWithNext { a, b -> b - a }
        assertTrue("DJ speaks roughly every 3–5 songs: $gaps", gaps.all { it in 3..5 })

        // Voice disabled or volume at zero: silent, without affecting anything else.
        val silent = DjVoiceEngine()
        repeat(20) { silent.onTrackStarted() }
        assertNull(silent.maybePrompt(ElVoiceSettings(enabled = false, volume = 0.9f), session, ElTrackRole.DISCOVERY, null))
        assertNull(silent.maybePrompt(ElVoiceSettings(enabled = true, volume = 0f), session, ElTrackRole.DISCOVERY, null))
        assertNotNull(silent.maybePrompt(ElVoiceSettings(enabled = true, volume = 0.2f), session, ElTrackRole.DISCOVERY, null))
    }
}
