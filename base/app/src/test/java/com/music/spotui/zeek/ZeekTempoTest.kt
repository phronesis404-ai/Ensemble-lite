/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZeekTempoTest {
    @Test fun deezerZeroBpmIsUnknownNotATempo() {
        assertNull(ZeekTempo.parseDeezerBpm("""{"id":1,"bpm":0}"""))
        assertEquals(125.9, ZeekTempo.parseDeezerBpm("""{"id":1,"bpm":125.9}""")!!, 0.0)
    }

    @Test fun implausibleTemposAreRejected() {
        assertNull(ZeekTempo.parseDeezerBpm("""{"bpm":9}"""))
        assertNull(ZeekTempo.parseDeezerBpm("""{"bpm":900}"""))
    }

    @Test fun deezerErrorsArriveAsOkResponses() {
        assertTrue(ZeekTempo.isDeezerError("""{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}"""))
        assertFalse(ZeekTempo.isDeezerError("""{"data":[]}"""))
    }

    @Test fun sonoVaultShapesMatchTheExtension() {
        assertEquals(118.0, ZeekTempo.parseSonoVaultBpm("""{"results":[{"bpm":117.6}]}""")!!, 0.0)
        assertEquals(90.0, ZeekTempo.parseSonoVaultBpm("""{"data":[{"bpm":90}]}""")!!, 0.0)
        assertEquals(100.0, ZeekTempo.parseSonoVaultBpm("""{"track":{"bpm":100}}""")!!, 0.0)
        assertEquals(128.0, ZeekTempo.parseSonoVaultBpm("""{"bpm":128}""")!!, 0.0)
        assertNull(ZeekTempo.parseSonoVaultBpm("""{"results":[]}"""))
    }

    @Test fun featuringAndRemasterSuffixesDoNotChangeTheSong() {
        assertEquals("Blinding Lights", ZeekTempo.cleanTitle("Blinding Lights (feat. Someone)"))
        assertEquals("Heroes", ZeekTempo.cleanTitle("Heroes - 2017 Remastered Version"))
        assertEquals("Starboy", ZeekTempo.cleanTitle("Starboy (Explicit)"))
        assertEquals("Levitating", ZeekTempo.cleanTitle("Levitating [Radio Edit]"))
        assertEquals("Stay", ZeekTempo.cleanTitle("Stay - Original Mix"))
        assertEquals("Midnight", ZeekTempo.cleanTitle("Midnight (Bonus Track)"))
        assertEquals("Shallow", ZeekTempo.cleanTitle("Shallow (From A Star Is Born)"))
        assertEquals("Song (Acoustic)", ZeekTempo.cleanTitle("Song (Acoustic)"))
    }

    @Test fun harmlessEditionTagsAndSmartQuotesMatchButTempoVariantsDoNot() {
        assertTrue(ZeekTempo.matches(ZeekTempo.DeezerHit(1, "Don’t Start Now (Radio Edit)", "Dua Lipa"), "Don't Start Now", "Dua Lipa"))
        assertTrue(ZeekTempo.matches(ZeekTempo.DeezerHit(2, "Track - Album Version", "Artist"), "Track (Explicit)", "Artist"))
        assertFalse(ZeekTempo.matches(ZeekTempo.DeezerHit(3, "Track (Acoustic)", "Artist"), "Track", "Artist"))
        assertFalse(ZeekTempo.matches(ZeekTempo.DeezerHit(4, "Track (Slowed)", "Artist"), "Track", "Artist"))
        assertFalse(ZeekTempo.matches(ZeekTempo.DeezerHit(5, "Track (Sped Up)", "Artist"), "Track", "Artist"))
        assertFalse(ZeekTempo.matches(ZeekTempo.DeezerHit(6, "Track (Instrumental)", "Artist"), "Track", "Artist"))
        assertFalse(ZeekTempo.matches(ZeekTempo.DeezerHit(7, "Track - Live", "Artist"), "Track", "Artist"))
        assertTrue(ZeekTempo.matches(ZeekTempo.DeezerHit(8, "Track (Acoustic)", "Artist"), "Track (Acoustic)", "Artist"))
        assertEquals("Artist A", ZeekTempo.leadArtist("Artist A featuring Artist B"))
        assertEquals("Artist A", ZeekTempo.leadArtist("Artist A; Artist B"))
    }

    @Test fun aRemixIsNotTheOriginalTrack() {
        val remix = ZeekTempo.DeezerHit(1, "Song (Club Remix)", "Artist")
        val original = ZeekTempo.DeezerHit(2, "Song", "Artist")
        assertFalse(ZeekTempo.matches(remix, "Song", "Artist"))
        assertTrue(ZeekTempo.matches(original, "Song", "Artist"))
    }

    @Test fun accentsAndCaseDoNotBreakMatching() {
        val hit = ZeekTempo.DeezerHit(1, "Déjà Vu", "Beyoncé")
        assertTrue(ZeekTempo.matches(hit, "deja vu", "Beyonce"))
    }

    @Test fun tempoRangeFoldsHalfAndDoubleTimeOnlyWhenAsked() {
        assertTrue(TempoRange.NORMAL.accepts(120.0, 124.0, halfDouble = false))
        assertFalse(TempoRange.TIGHT.accepts(120.0, 126.0, halfDouble = false))
        assertTrue(TempoRange.NORMAL.accepts(140.0, 70.0, halfDouble = true))
        assertFalse(TempoRange.NORMAL.accepts(140.0, 70.0, halfDouble = false))
    }

    @Test fun liveVersionDoesNotMatchStudioTrackAndLeadArtistSplitsFeatures() {
        val live = ZeekTempo.DeezerHit(1, "Song (Live)", "Artist")
        assertFalse(ZeekTempo.matches(live, "Song", "Artist"))
        assertEquals("Daft Punk", ZeekTempo.leadArtist("Daft Punk feat. Pharrell Williams"))
        assertEquals("Beyoncé", ZeekTempo.leadArtist("Beyoncé, Jay-Z"))
    }

    @Test fun reccoBeatsBatchParsesSpotifyIdsKeyModeAndFeatures() {
        val id = "4uLU6hMCjMI75M1A2tKUQC"
        val body = """
            {"content":[
              {
                "href":"https://open.spotify.com/track/$id",
                "tempo":113.4,
                "key":10,
                "mode":0,
                "energy":0.91,
                "danceability":0.72,
                "valence":0.96,
                "acousticness":0.10,
                "instrumentalness":0.0,
                "speechiness":0.04,
                "loudness":-11.8
              },
              {"href":"https://open.spotify.com/track/not-valid","tempo":120}
            ]}
        """.trimIndent()
        val parsed = ZeekTempo.parseReccoBeatsBatch(body)
        assertEquals(1, parsed.size)
        val feats = parsed.getValue(id)
        assertEquals(113.4, feats.bpm!!, 0.0)
        assertEquals(ZeekTempo.SOURCE_RECCOBEATS, feats.source)
        assertEquals(22, feats.key) // Bb (10) minor (mode=0 -> +12)
        assertEquals(0.91, feats.energy!!, 0.001)
        assertEquals(0.72, feats.danceability!!, 0.001)
        assertEquals(0.96, feats.valence!!, 0.001)
        assertEquals(0.10, feats.acousticness!!, 0.001)
        assertEquals(-11.8, feats.loudness!!, 0.001)
    }

    @Test fun getSongBpmHandlesStringTempoArtistObjectAndArrayAndKeyFormats() {
        val objBody = """
            {"search":[{
              "id":"abc123",
              "title":"Midnight City",
              "tempo":"105",
              "key_of":"F#m",
              "open_key":"4m",
              "danceability":"64",
              "acousticness":12,
              "time_sig":"4/4",
              "artist":{"name":"M83"}
            }]}
        """.trimIndent()
        val feats = ZeekTempo.parseGetSongBpmSearch(objBody, "Midnight City", "M83")!!
        assertEquals(105.0, feats.bpm!!, 0.0)
        assertEquals(ZeekTempo.SOURCE_GETSONGBPM, feats.source)
        assertEquals(18, feats.key) // F# (6) minor (+12)
        assertEquals(0.64, feats.danceability!!, 0.001)
        assertEquals(0.12, feats.acousticness!!, 0.001)
        assertEquals("4/4", feats.timeSig)

        val arrBody = """
            {"search":[{
              "id":"xyz",
              "title":"Heroes",
              "tempo":112,
              "open_key":"1d",
              "artist":[{"name":"David Bowie"}]
            }]}
        """.trimIndent()
        val feats2 = ZeekTempo.parseGetSongBpmSearch(arrBody, "Heroes", "David Bowie")!!
        assertEquals(112.0, feats2.bpm!!, 0.0)
        assertEquals(0, feats2.key) // 1d = C major
        assertEquals("xyz", ZeekTempo.parseGetSongBpmMatchId(arrBody, "Heroes", "David Bowie"))

        val songBody = """{"song":{"tempo":"128","key_of":"Bb","danceability":75}}"""
        val detail = ZeekTempo.parseGetSongBpmSong(songBody)!!
        assertEquals(128.0, detail.bpm!!, 0.0)
        assertEquals(10, detail.key)
        assertEquals(0.75, detail.danceability!!, 0.001)
    }

    @Test fun keyParsersAndNonFiniteTempoRangeGuardWork() {
        assertEquals(0, ZeekTempo.parseOpenKey("1d"))
        assertEquals(21, ZeekTempo.parseOpenKey("1m"))
        assertEquals(16, ZeekTempo.parseKeyName("Em"))
        assertEquals(3, ZeekTempo.parseKeyName("Eb"))
        assertNull(ZeekTempo.parseOpenKey("13d"))
        assertNull(ZeekTempo.parseKeyName("H#m"))
        assertFalse(TempoRange.NORMAL.accepts(Double.NaN, 120.0, halfDouble = true))
        assertFalse(TempoRange.NORMAL.accepts(120.0, Double.POSITIVE_INFINITY, halfDouble = true))
    }

    @Test fun automixFirstRunPromptShowsOnlyOnceWhenAutomixIsOff() {
        assertTrue(ZeekAutomixPrompt.shouldShow(alreadyShown = false, automixEnabled = false))
        assertFalse(ZeekAutomixPrompt.shouldShow(alreadyShown = true, automixEnabled = false))
        assertFalse(ZeekAutomixPrompt.shouldShow(alreadyShown = false, automixEnabled = true))
        assertFalse(ZeekAutomixPrompt.shouldShow(alreadyShown = true, automixEnabled = true))
    }
}
