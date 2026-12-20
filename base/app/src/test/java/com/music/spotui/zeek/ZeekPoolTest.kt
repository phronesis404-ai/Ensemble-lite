/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import app.myspoti.automix.DjTrackCandidate
import app.myspoti.automix.DjTrackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZeekPoolTest {
    @Test fun capsRepeatedArtistsWhenAlternativesExist() {
        val prev = stream("prev", artists = setOf("a0"), externalBpm = 120.0)
        val capped = stream("capped", artists = setOf("a1"), externalBpm = 121.0)
        val fresh = stream("fresh", artists = setOf("a2"), externalBpm = 122.0)

        val pool = djPool(
            candidates = listOf(capped, fresh),
            previous = prev,
            artistUse = mapOf("a1" to MAX_PER_ARTIST),
            tempoEnabled = true,
            range = TempoRange.NORMAL,
            halfDouble = true,
        )

        assertEquals(listOf("fresh"), pool.map { it.id })
    }

    @Test fun relaxesArtistCapInsteadOfEmptyingThePool() {
        val prev = stream("prev", artists = setOf("a0"))
        val only = stream("only", artists = setOf("a1"))

        val pool = djPool(
            candidates = listOf(only),
            previous = prev,
            artistUse = mapOf("a1" to MAX_PER_ARTIST),
            tempoEnabled = false,
            range = TempoRange.NORMAL,
            halfDouble = true,
        )

        assertEquals(listOf("only"), pool.map { it.id })
    }

    @Test fun keepsUnknownTempoTracksWhileFilteringOutOfRangeTempos() {
        val prev = stream("prev", externalBpm = 120.0)
        val matches = (1..MIN_TEMPO_MATCHES).map { i -> stream("in$i", externalBpm = 118.0 + (i % 5)) }
        val far = stream("far", externalBpm = 88.0)
        val unknown = stream("unknown", externalBpm = null)

        val pool = djPool(
            candidates = matches + listOf(far, unknown),
            previous = prev,
            artistUse = emptyMap(),
            tempoEnabled = true,
            range = TempoRange.NORMAL,
            halfDouble = false,
        )

        assertEquals(matches.map { it.id } + "unknown", pool.map { it.id })
    }

    @Test fun respectsHalfDoubleToggleAndStepsOutwardBeforeRelaxing() {
        val prev = stream("prev", externalBpm = 140.0)
        val exact = (1..3).map { i -> stream("exact$i", externalBpm = 138.0 + i) }
        val half = (1..3).map { i -> stream("half$i", externalBpm = 69.0 + i) }
        val far = stream("far", externalBpm = 95.0)

        val withHalf = djPool(
            candidates = exact + half + listOf(far),
            previous = prev,
            artistUse = emptyMap(),
            tempoEnabled = true,
            range = TempoRange.NORMAL,
            halfDouble = true,
        )
        assertEquals((exact + half).map { it.id }, withHalf.map { it.id })

        // Without half/double time only 3 tracks match (< MIN_TEMPO_MATCHES), so the pool relaxes.
        val withoutHalf = djPool(
            candidates = exact + half + listOf(far),
            previous = prev,
            artistUse = emptyMap(),
            tempoEnabled = true,
            range = TempoRange.NORMAL,
            halfDouble = false,
        )
        assertEquals((exact + half + listOf(far)).map { it.id }, withoutHalf.map { it.id })
    }

    @Test fun fallsBackToNormalizedArtistNameWhenIdsMissing() {
        val prev = stream("prev", artists = emptySet()).copy(artist = "Daft Punk")
        val sameArtist = stream("same", artists = emptySet()).copy(artist = "Daft Punk feat. Pharrell")
        val other = stream("other", artists = emptySet()).copy(artist = "Justice")

        val pool = djPool(
            candidates = listOf(sameArtist, other),
            previous = prev,
            artistUse = mapOf("name:daft punk" to MAX_PER_ARTIST),
            tempoEnabled = false,
            range = TempoRange.NORMAL,
            halfDouble = true,
        )
        assertEquals(listOf("other"), pool.map { it.id })
    }

    @Test fun disablesTempoFilteringWhenTempoMatchingIsOff() {
        val prev = stream("prev", externalBpm = 120.0)
        val in1 = stream("in1", externalBpm = 121.0)
        val in2 = stream("in2", externalBpm = 122.0)
        val far = stream("far", externalBpm = 72.0)

        val pool = djPool(
            candidates = listOf(in1, in2, far),
            previous = prev,
            artistUse = emptyMap(),
            tempoEnabled = false,
            range = TempoRange.TIGHT,
            halfDouble = false,
        )

        assertTrue(pool.map { it.id }.contains("far"))
        assertEquals(3, pool.size)
    }

    private fun stream(id: String, artists: Set<String> = setOf(id), externalBpm: Double? = null) = DjTrackCandidate(
        id = id,
        title = id,
        artist = "Artist",
        source = DjTrackSource.SPOTIFY_STREAM,
        artistIds = artists,
        externalBpm = externalBpm,
        externalBpmSource = externalBpm?.let { "Deezer" },
    )
}
