/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.local

import android.net.Uri
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.StreamingQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LocalLibraryMatcherTest {
    private fun local(
        id: Long,
        title: String,
        artist: String,
        album: String = "",
        durationMs: Long = 200_000L,
        mime: String = "audio/flac",
        displayName: String = "track.flac",
        sizeBytes: Long = 30_000_000L,
        bitrateBps: Int = 0,
    ) = LocalTrack(
        id = id,
        uri = Uri.parse("content://media/external/audio/media/$id"),
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        artUri = Uri.EMPTY,
        mimeType = mime,
        sizeBytes = sizeBytes,
        bitrateBps = bitrateBps,
        displayName = displayName,
    )

    private fun song(
        id: String,
        title: String,
        artist: String,
        album: String = "",
        durationMs: Int = 200_000,
    ) = SongsModel(
        id = id.hashCode(),
        title = title,
        album = album,
        singer = artist,
        coverUri = "",
        url = "spotify:track:$id",
        spotifyTrackId = id,
        durationMs = durationMs,
    )

    @Test fun matchesFlacDespiteAccentsRemasterAndFeaturingNoise() {
        val flac = local(1, "Café Blue (2020 Remaster)", "Daft Punk feat. Pharrell", "Random Access Memories", 240_400L)
        val index = LocalLibraryIndex.build(listOf(flac))
        val hit = LocalLibraryIndex.match(song("s1", "Cafe Blue", "Daft Punk", "Random Access Memories", 240_000), index)
        assertNotNull(hit)
        assertEquals(1L, hit!!.track.id)
        assertTrue(hit.albumMatched)
        assertEquals(400L, hit.durationDeltaMs)
    }

    @Test fun refusesEditionMismatchesLiveRemixAndAcoustic() {
        val live = local(1, "Midnight City (Live)", "M83", "Hurry Up", 243_000L)
        val remix = local(2, "Midnight City - Eric Prydz Remix", "M83", "Remixes", 243_000L)
        val acoustic = local(3, "Midnight City (Acoustic)", "M83", "Sessions", 243_000L)
        val index = LocalLibraryIndex.build(listOf(live, remix, acoustic))

        assertNull(LocalLibraryIndex.match(song("studio", "Midnight City", "M83", "Hurry Up", 243_000), index))
        assertEquals(1L, LocalLibraryIndex.match(song("live", "Midnight City (Live)", "M83", "Hurry Up", 243_000), index)?.track?.id)
        assertEquals(2L, LocalLibraryIndex.match(song("rmx", "Midnight City (Remix)", "M83", "Remixes", 243_000), index)?.track?.id)
        assertEquals(2L, LocalLibraryIndex.match(song("rmx2", "Midnight City (Eric Prydz Remix)", "M83", "Remixes", 243_000), index)?.track?.id)
        assertEquals(3L, LocalLibraryIndex.match(song("ac", "Midnight City - Acoustic", "M83", "Sessions", 243_000), index)?.track?.id)
        assertEquals(3L, LocalLibraryIndex.match(song("ac2", "Midnight City – Acoustic", "M83", "Sessions", 243_000), index)?.track?.id)
        assertEquals(1L, LocalLibraryIndex.match(song("liverem", "Midnight City (Remastered 2009) (Live)", "M83", "Hurry Up", 243_000), index)?.track?.id)
    }

    @Test fun rejectsDurationOutsideToleranceAndDifferentArtist() {
        val flac = local(1, "Dreams", "Fleetwood Mac", "Rumours", 257_000L)
        val alice = local(2, "Rooster", "Alice in Chains", "Dirt", 375_000L)
        val index = LocalLibraryIndex.build(listOf(flac, alice))

        assertNull(LocalLibraryIndex.match(song("s-dur", "Dreams", "Fleetwood Mac", "Rumours", 265_000), index))
        assertNull(LocalLibraryIndex.match(song("s-art", "Dreams", "The Cranberries", "No Need", 257_000), index))
        assertNull(LocalLibraryIndex.match(song("s-short-art", "Rooster", "Al", "Dirt", 375_000), index))
        assertNotNull(LocalLibraryIndex.match(song("s-ok", "Dreams", "Fleetwood Mac", "Rumours", 259_500), index))
    }

    @Test fun prefersHigherQualityFlacOverMp3ForDuplicateLocalFiles() {
        val mp3 = local(1, "Time", "Pink Floyd", "Dark Side", 413_000L, mime = "audio/mpeg", displayName = "time.mp3", sizeBytes = 10_000_000L, bitrateBps = 192_000)
        val flac = local(2, "Time", "Pink Floyd", "Dark Side", 413_000L, mime = "audio/flac", displayName = "time.flac", sizeBytes = 42_000_000L)
        val index = LocalLibraryIndex.build(listOf(mp3, flac))

        val hit = LocalLibraryIndex.match(song("t1", "Time", "Pink Floyd", "Dark Side", 413_000), index)
        assertEquals(2L, hit?.track?.id)
    }

    @Test fun recognizesFullAndPartialLocalCollections() {
        val index = LocalLibraryIndex.build(
            listOf(
                local(1, "Track One", "Artist A", "Album X", 180_000L),
                local(2, "Track Two", "Artist A", "Album X", 200_000L),
            ),
        )
        val album = listOf(
            song("a", "Track One", "Artist A", "Album X", 180_000),
            song("b", "Track Two", "Artist A", "Album X", 200_000),
        )
        val full = LocalLibraryIndex.matchCollection(album, index)
        assertTrue(full.allMatched)
        assertEquals(2, full.matchedCount)

        val partial = LocalLibraryIndex.matchCollection(album + song("c", "Track Three", "Artist A", "Album X", 210_000), index)
        assertFalse(partial.allMatched)
        assertTrue(partial.anyMatched)
        assertEquals(2, partial.matchedCount)
        assertEquals(3, partial.totalTrackCount)
    }

    @Test fun parsesFlacStreamInfoHeaderAndFormatsLabels() {
        // Build a valid 42-byte fLaC + STREAMINFO block: 96000 Hz, 2 ch, 24-bit, 960000 samples (10 s)
        val head = ByteArray(42)
        head[0] = 'f'.code.toByte(); head[1] = 'L'.code.toByte(); head[2] = 'a'.code.toByte(); head[3] = 'C'.code.toByte()
        head[4] = 0x80.toByte(); head[5] = 0; head[6] = 0; head[7] = 34
        val sampleRate = 96_000L
        val channelsField = 1L // 2 channels - 1
        val bpsField = 23L     // 24 bits - 1
        val totalSamples = 960_000L
        val packed = (sampleRate shl 44) or (channelsField shl 41) or (bpsField shl 36) or totalSamples
        for (i in 0..7) {
            head[18 + i] = ((packed ushr ((7 - i) * 8)) and 0xFF).toByte()
        }
        val info = LocalAudioMetaParser.parseFlacHeader(head, sizeBytes = 4_000_000L)
        assertNotNull(info)
        assertEquals("FLAC", info!!.codec)
        assertEquals(96_000, info.sampleRateHz)
        assertEquals(24, info.bitDepth)
        assertEquals(2, info.channels)
        assertTrue(info.isLossless)
        assertEquals("FLAC · 24-bit · 96 kHz", info.summaryLabel())

        // Invalid magic rejected
        assertNull(LocalAudioMetaParser.parseFlacHeader(ByteArray(42)))
    }

    @Test fun comparesLocalQualityAgainstStreamingTiersHonestly() {
        val flac = LocalAudioInfo(codec = "FLAC", sampleRateHz = 44_100, bitDepth = 16, isLossless = true)
        assertTrue(flac.beatsStreaming(StreamingQuality.LOW))
        assertTrue(flac.beatsStreaming(StreamingQuality.HIGH))
        assertTrue(flac.beatsStreaming(StreamingQuality.VERY_HIGH))

        val mp3Low = LocalAudioInfo(codec = "MP3", bitrateKbps = 128, isLossless = false)
        assertTrue(mp3Low.beatsStreaming(StreamingQuality.NORMAL))
        assertFalse(mp3Low.beatsStreaming(StreamingQuality.HIGH))

        val mp3High = LocalAudioInfo(codec = "MP3", bitrateKbps = 320, isLossless = false)
        assertTrue(mp3High.beatsStreaming(StreamingQuality.HIGH))
        assertTrue(mp3High.beatsStreaming(StreamingQuality.VERY_HIGH))
        assertEquals("MP3 · 320 kbps", mp3High.summaryLabel())
    }

    @Test fun matchesByIsrcEvenWithDifferentMetadataAndPicksHighestQuality() {
        val mp3 = local(10, "Localized Title", "Other Script Artist", "Album A", 210_000L, mime = "audio/mpeg", displayName = "t.mp3", bitrateBps = 192_000)
            .copy(isrc = "US-UM7-17-03861")
        val flac = local(11, "Another Localized Name", "Different Alias", "Album A", 210_500L, mime = "audio/flac", displayName = "t.flac")
            .copy(isrc = "usum71703861")
        val index = LocalLibraryIndex.build(listOf(mp3, flac))

        val hit = LocalLibraryIndex.match(
            song("s-isrc", "Original English Title", "Canonical Artist", "Album A", 210_000),
            index,
            isrc = "USUM71703861",
        )
        assertNotNull(hit)
        assertEquals(11L, hit!!.track.id)
        assertEquals(LocalMatchMethod.ISRC, hit.method)
        assertEquals(100, hit.score)
    }

    @Test fun rejectsConflictingIsrcAndTruncatedIsrcRip() {
        val wrongIsrc = local(20, "Dreams", "Fleetwood Mac", "Rumours", 257_000L).copy(isrc = "GBAAA0000001")
        val truncated = local(21, "Time", "Pink Floyd", "Dark Side", 120_000L).copy(isrc = "GBAYE7300007")
        val index = LocalLibraryIndex.build(listOf(wrongIsrc, truncated))

        assertNull(LocalLibraryIndex.match(song("d", "Dreams", "Fleetwood Mac", "Rumours", 257_000), index, isrc = "USRH10400002"))
        assertNull(LocalLibraryIndex.match(song("t", "Time", "Pink Floyd", "Dark Side", 413_000), index, isrc = "GBAYE7300007"))
    }

    @Test fun rejectsTitleOnlyMatchesAndMissingDurationWithoutAlbum() {
        val noArtist = local(30, "Home", "", "", 200_000L)
        val withArtistNoDur = local(31, "Intro", "The xx", "", 0L)
        val withArtistAndAlbum = local(32, "Intro", "The xx", "xx", 0L)
        val index = LocalLibraryIndex.build(listOf(noArtist, withArtistNoDur, withArtistAndAlbum))

        assertNull(LocalLibraryIndex.match(song("a", "Home", "Edward Sharpe", "", 200_000), index))
        assertNull(LocalLibraryIndex.match(song("b", "Home", "", "", 200_000), index))
        assertNull(LocalLibraryIndex.match(song("c", "Intro", "The xx", "", 127_000), index))
        val albumVerified = LocalLibraryIndex.match(song("d", "Intro", "The xx", "xx", 127_000), index)
        assertNotNull(albumVerified)
        assertEquals(32L, albumVerified!!.track.id)
        assertEquals(LocalMatchMethod.METADATA, albumVerified.method)
    }

    @Test fun extractsIsrcFromFlacVorbisCommentId3AndMp4Headers() {
        // FLAC with STREAMINFO (skipped) + Vorbis comment block containing ISRC=USUM71703861
        val comment = "ISRC=US-UM7-17-03861".toByteArray(Charsets.UTF_8)
        val vendor = "Lavf".toByteArray(Charsets.UTF_8)
        val vorbisLen = 4 + vendor.size + 4 + 4 + comment.size
        val flac = ByteArray(4 + 4 + 34 + 4 + vorbisLen)
        flac[0] = 'f'.code.toByte(); flac[1] = 'L'.code.toByte(); flac[2] = 'a'.code.toByte(); flac[3] = 'C'.code.toByte()
        flac[4] = 0; flac[7] = 34 // STREAMINFO (not last)
        val vOff = 42
        flac[vOff] = 0x84.toByte() // last=1, type=4 (VORBIS_COMMENT)
        flac[vOff + 1] = ((vorbisLen ushr 16) and 0xFF).toByte()
        flac[vOff + 2] = ((vorbisLen ushr 8) and 0xFF).toByte()
        flac[vOff + 3] = (vorbisLen and 0xFF).toByte()
        var p = vOff + 4
        flac[p] = vendor.size.toByte(); p += 4
        System.arraycopy(vendor, 0, flac, p, vendor.size); p += vendor.size
        flac[p] = 1; p += 4 // 1 comment
        flac[p] = comment.size.toByte(); p += 4
        System.arraycopy(comment, 0, flac, p, comment.size)
        assertEquals("USUM71703861", LocalAudioMetaParser.extractIsrcFromHeader(flac, "audio/flac", "a.flac"))

        // MP3 ID3v2.4 with TSRC frame
        val tsrcPayload = byteArrayOf(3) + "GBAYE0601498".toByteArray(Charsets.UTF_8)
        val tagSize = 10 + tsrcPayload.size
        val mp3 = ByteArray(10 + tagSize)
        mp3[0] = 'I'.code.toByte(); mp3[1] = 'D'.code.toByte(); mp3[2] = '3'.code.toByte()
        mp3[3] = 4; mp3[4] = 0; mp3[5] = 0
        mp3[9] = tagSize.toByte()
        System.arraycopy("TSRC".toByteArray(Charsets.ISO_8859_1), 0, mp3, 10, 4)
        mp3[17] = tsrcPayload.size.toByte()
        System.arraycopy(tsrcPayload, 0, mp3, 20, tsrcPayload.size)
        assertEquals("GBAYE0601498", LocalAudioMetaParser.extractIsrcFromHeader(mp3, "audio/mpeg", "b.mp3"))

        // MP4/M4A with ftyp + isrc + data atom
        val isrcVal = "USRC17607839".toByteArray(Charsets.UTF_8)
        val dataAtomLen = 16 + isrcVal.size
        val mp4 = ByteArray(12 + 4 + 4 + dataAtomLen)
        mp4[4] = 'f'.code.toByte(); mp4[5] = 't'.code.toByte(); mp4[6] = 'y'.code.toByte(); mp4[7] = 'p'.code.toByte()
        System.arraycopy("isrc".toByteArray(Charsets.ISO_8859_1), 0, mp4, 12, 4)
        mp4[19] = dataAtomLen.toByte()
        System.arraycopy("data".toByteArray(Charsets.ISO_8859_1), 0, mp4, 20, 4)
        System.arraycopy(isrcVal, 0, mp4, 32, isrcVal.size)
        assertEquals("USRC17607839", LocalAudioMetaParser.extractIsrcFromHeader(mp4, "audio/mp4", "c.m4a"))

        // Invalid / garbage header returns null
        assertNull(LocalAudioMetaParser.extractIsrcFromHeader(ByteArray(32), "audio/flac", "x.flac"))
    }
}
