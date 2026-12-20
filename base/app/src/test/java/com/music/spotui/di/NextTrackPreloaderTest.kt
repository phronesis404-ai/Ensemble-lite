/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import app.myspoti.extensions.AudioStream
import com.music.spotui.data.local.LocalMatchMethod
import com.music.spotui.data.offline.ExtStreamCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NextTrackPreloaderTest {

    private fun stream(url: String, providerId: String) = AudioStream(
        url = url,
        headers = emptyMap(),
        mimeType = "audio/flac",
        durationMs = 200_000L,
        providerId = providerId,
    )

    private fun target(
        id: String,
        title: String = "Track $id",
        isDevice: Boolean = false,
        isDownloaded: Boolean = false,
        isRadio: Boolean = false,
        isEpisode: Boolean = false,
        queueIndex: Int = 1,
    ) = PreloadTarget(
        key = when {
            isDevice -> "local:$id"
            isDownloaded -> "dl:$id"
            else -> "ext:$id"
        },
        spotifyTrackId = id,
        title = title,
        artist = "Artist",
        album = "Album",
        durationMs = 200_000L,
        coverUri = "",
        queueIndex = queueIndex,
        expectedMediaId = id,
        rawUri = if (isDevice) "content://media/$id" else "myspoti-ext://track/$id",
        isLocalDeviceFile = isDevice,
        isDownloaded = isDownloaded,
        isRadio = isRadio,
        isEpisode = isEpisode,
    )

    @Test fun triggersAt60sRemainingAndSleepsOutsideWindow() = runTest {
        var resolved = 0
        val engine = PreloadEngine(
            scope = this,
            hasExtensions = { true },
            resolveExtension = { _, _, _ ->
                resolved++
                stream("https://example.com/a.flac", providerId = "audio.hd.obsidian")
            },
            warmBuffer = { _, _, _, _ -> WarmResult(512_000L, isDash = false) },
        )

        val next = target("b")
        // 120s left -> outside window, sleeps up to POLL_MAX_MS, does NOT resolve yet
        val delay1 = engine.update(isPlaying = true, currentTrackKey = "a", positionMs = 80_000L, durationMs = 200_000L, next = next)
        runCurrent()
        assertEquals(0, resolved)
        assertEquals(PreloadPolicy.POLL_MAX_MS, delay1)

        // 65s left -> sleeps 5s
        val delay2 = engine.update(isPlaying = true, currentTrackKey = "a", positionMs = 135_000L, durationMs = 200_000L, next = next)
        runCurrent()
        assertEquals(0, resolved)
        assertEquals(5_000L, delay2)

        // 60s left -> begins preparation immediately
        engine.update(isPlaying = true, currentTrackKey = "a", positionMs = 140_000L, durationMs = 200_000L, next = next)
        advanceUntilIdle()
        assertEquals(1, resolved)
        val prep = engine.currentPrepared() as? PreparedSource.ExtensionStream
        assertNotNull(prep)
        assertEquals("audio.hd.obsidian", prep!!.providerId)
        assertEquals(512_000L, prep.bufferedBytes)
    }

    @Test fun prioritizesLocalLibraryAndSkipsInternetCompletely() = runTest {
        var extCalls = 0
        var warmCalls = 0
        var upgraded: Pair<String, LocalPreloadHit>? = null
        val localHit = LocalPreloadHit(null, "content://media/99", LocalMatchMethod.ISRC, 100)

        val engine = PreloadEngine(
            scope = this,
            lookupIsrc = { "USUM71703861" },
            matchLocal = { _, isrc -> if (isrc == "USUM71703861") localHit else null },
            resolveExtension = { _, _, _ -> extCalls++; null },
            warmBuffer = { _, _, _, _ -> warmCalls++; WarmResult(1L, false) },
            applyLocalUpgrade = { t, h -> upgraded = t.spotifyTrackId to h },
            hasExtensions = { true },
        )

        engine.update(true, "a", positionMs = 150_000L, durationMs = 200_000L, next = target("b"))
        advanceUntilIdle()

        assertEquals(0, extCalls)
        assertEquals(0, warmCalls)
        assertNotNull(upgraded)
        assertEquals("b", upgraded!!.first)
        assertEquals(LocalMatchMethod.ISRC, upgraded!!.second.method)
        val prep = engine.currentPrepared() as? PreparedSource.LocalFile
        assertNotNull(prep)
        assertEquals("content://media/99", prep!!.uri)
        assertNotNull(engine.consumePreparedLocal("b"))
        assertNull(engine.consumePreparedLocal("b"))
    }

    @Test fun fallsBackToInternetWithGraceAndRespectsRamAndMeteredBudgets() = runTest {
        var seenGrace = 0L
        var seenBudget = 0L
        var metered = false
        var lowRam = false

        val engine = PreloadEngine(
            scope = this,
            matchLocal = { _, _ -> null },
            hasExtensions = { true },
            isMetered = { metered },
            isLowRam = { lowRam },
            resolveExtension = { _, _, graceMs ->
                seenGrace = graceMs
                stream("https://example.com/s.flac", providerId = "audio.alt")
            },
            warmBuffer = { _, _, budget, _ ->
                seenBudget = budget
                WarmResult(budget, isDash = false)
            },
        )

        // Wi-Fi + normal RAM -> 4 MB cap
        engine.update(true, "a", positionMs = 145_000L, durationMs = 200_000L, next = target("b"))
        advanceUntilIdle()
        assertEquals(PreloadPolicy.PRELOAD_SOURCE_GRACE_MS, seenGrace)
        assertEquals(ExtStreamCache.PRELOAD_WIFI_BYTES, seenBudget)

        // Metered / low-RAM -> 1.5 MB cap
        metered = true
        lowRam = true
        engine.update(true, "a", positionMs = 145_000L, durationMs = 200_000L, next = target("c"))
        advanceUntilIdle()
        assertEquals(ExtStreamCache.PRELOAD_CONSTRAINED_BYTES, seenBudget)
    }

    @Test fun cancelsObsoletePreparationAndRejectsStaleResultsOnQueueChange() = runTest {
        val gateB = CompletableDeferred<AudioStream?>()
        val applied = mutableListOf<String>()
        val engine = PreloadEngine(
            scope = this,
            hasExtensions = { true },
            resolveExtension = { t, _, _ ->
                if (t.spotifyTrackId == "b") gateB.await()
                else stream("https://example.com/${t.spotifyTrackId}.flac", providerId = "audio.hd.obsidian")
            },
            warmBuffer = { _, _, _, _ -> WarmResult(200_000L, false) },
            applyLocalUpgrade = { t, _ -> applied += t.spotifyTrackId },
        )

        // Start preparing B (hangs on gateB)
        engine.update(true, "a", positionMs = 150_000L, durationMs = 200_000L, next = target("b"))
        runCurrent()

        // User skips / DJ regenerates queue -> next is now C
        engine.update(true, "a", positionMs = 155_000L, durationMs = 200_000L, next = target("c"))
        advanceUntilIdle()

        // Stale B completes late — must NOT overwrite C
        gateB.complete(stream("https://example.com/stale-b.flac", providerId = "stale"))
        advanceUntilIdle()

        val prep = engine.currentPrepared() as? PreparedSource.ExtensionStream
        assertNotNull(prep)
        assertEquals("c", prep!!.trackId)
        assertEquals("audio.hd.obsidian", prep.providerId)
        assertTrue(applied.isEmpty())
    }

    @Test fun retriesTransientFailureOnceAt30sCheckpoint() = runTest {
        var online = false
        var resolveAttempts = 0
        val engine = PreloadEngine(
            scope = this,
            isOnline = { online },
            hasExtensions = { true },
            resolveExtension = { _, _, _ ->
                resolveAttempts++
                stream("https://example.com/recovered.flac", providerId = "audio.hd.obsidian")
            },
            warmBuffer = { _, _, _, _ -> WarmResult(500_000L, false) },
        )

        val next = target("b")
        // Offline at 55s left -> transient failure
        engine.update(true, "a", positionMs = 145_000L, durationMs = 200_000L, next = next)
        advanceUntilIdle()
        assertTrue(engine.currentPrepared() is PreparedSource.Failed)
        assertEquals(0, resolveAttempts)

        // Still at 45s left -> does NOT thrash retries before 30s checkpoint
        online = true
        engine.update(true, "a", positionMs = 155_000L, durationMs = 200_000L, next = next)
        advanceUntilIdle()
        assertEquals(0, resolveAttempts)

        // Reaches 30s checkpoint -> retries ONCE and recovers seamlessly
        engine.update(true, "a", positionMs = 170_000L, durationMs = 200_000L, next = next)
        advanceUntilIdle()
        assertEquals(1, resolveAttempts)
        assertTrue(engine.currentPrepared() is PreparedSource.ExtensionStream)

        // Subsequent tick at 20s left does NOT re-resolve
        engine.update(true, "a", positionMs = 180_000L, durationMs = 200_000L, next = next)
        advanceUntilIdle()
        assertEquals(1, resolveAttempts)
    }

    @Test fun pauseStopsPollingWhilePreservingReadyPreparedSource() = runTest {
        var calls = 0
        val engine = PreloadEngine(
            scope = this,
            hasExtensions = { true },
            resolveExtension = { _, _, _ ->
                calls++
                stream("https://example.com/p.flac", providerId = "audio.hd.obsidian")
            },
            warmBuffer = { _, _, _, _ -> WarmResult(300_000L, false) },
        )
        val next = target("b")
        engine.update(true, "a", positionMs = 150_000L, durationMs = 200_000L, next = next)
        advanceUntilIdle()
        assertEquals(1, calls)

        // Pause -> returns null wakeup delay, preserves prepared state
        assertNull(engine.update(false, "a", positionMs = 152_000L, durationMs = 200_000L, next = next))
        assertEquals("b", engine.currentPrepared()?.trackId)

        // Resume -> reuses prepared state with zero duplicate network asks
        engine.update(true, "a", positionMs = 152_000L, durationMs = 200_000L, next = next)
        advanceUntilIdle()
        assertEquals(1, calls)
    }

    @Test fun marksSourceUnavailableAndImmediatelyFallsBackToInternet() = runTest {
        var extCalls = 0
        val localHit = LocalPreloadHit(null, "content://media/gone", LocalMatchMethod.METADATA, 90)
        val engine = PreloadEngine(
            scope = this,
            matchLocal = { _, _ -> localHit },
            hasExtensions = { true },
            resolveExtension = { _, _, _ ->
                extCalls++
                stream("https://example.com/fallback.flac", providerId = "audio.hd.obsidian")
            },
            warmBuffer = { _, _, _, _ -> WarmResult(400_000L, false) },
        )
        val next = target("b")
        engine.update(true, "a", positionMs = 150_000L, durationMs = 200_000L, next = next)
        advanceUntilIdle()
        assertTrue(engine.currentPrepared() is PreparedSource.LocalFile)
        assertEquals(0, extCalls)

        // Local file disappears from disk -> skip local match & fall back straight to internet
        engine.markSourceUnavailable(next.key, "file deleted", next, isPlaying = true, positionMs = 155_000L, durationMs = 200_000L)
        advanceUntilIdle()
        assertEquals(1, extCalls)
        assertTrue(engine.currentPrepared() is PreparedSource.ExtensionStream)
    }

    @Test fun shortTrackDebouncesThenPreparesEarlyAndRecordsSpotifyFallback() = runTest {
        var now = 0L
        var resolved = 0
        val engine = PreloadEngine(
            scope = this,
            clock = { now },
            hasExtensions = { true },
            canUseSpotifyFallback = { true },
            debounceShortTracksMs = 1_500L,
            resolveExtension = { _, _, _ ->
                resolved++
                delay(50)
                null
            },
        )
        // 40s track starts -> waits 1.5s debounce before querying providers
        engine.update(true, "short", positionMs = 0L, durationMs = 40_000L, next = target("n"))
        runCurrent()
        assertEquals(0, resolved)
        advanceTimeBy(1_500L)
        advanceUntilIdle()
        assertEquals(1, resolved)
        assertTrue(engine.currentPrepared() is PreparedSource.SpotifyFallback)
        assertFalse(engine.currentPrepared() is PreparedSource.LocalFile)
    }

    @Test fun skipsPreparationForAlreadyLocalDownloadedRadioEpisodeAndDataSaver() = runTest {
        var calls = 0
        var dataSaver = false
        val engine = PreloadEngine(
            scope = this,
            hasExtensions = { true },
            isDataSaver = { dataSaver },
            resolveExtension = { _, _, _ -> calls++; null },
        )

        engine.update(true, "a", 150_000L, 200_000L, target("l1", isDevice = true))
        advanceUntilIdle()
        assertTrue(engine.currentPrepared() is PreparedSource.LocalFile)

        engine.update(true, "a", 150_000L, 200_000L, target("d1", isDownloaded = true))
        advanceUntilIdle()
        assertTrue(engine.currentPrepared() is PreparedSource.Downloaded)

        assertNull(engine.update(true, "a", 150_000L, 200_000L, target("r1", isRadio = true)))
        assertNull(engine.currentPrepared())

        assertNull(engine.update(true, "a", 150_000L, 200_000L, target("e1", isEpisode = true)))
        assertNull(engine.currentPrepared())

        dataSaver = true
        engine.update(true, "a", 150_000L, 200_000L, target("s1"))
        advanceUntilIdle()
        assertTrue(engine.currentPrepared() is PreparedSource.Failed)
        assertEquals(0, calls)
    }
}
