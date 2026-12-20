/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.local

import android.net.Uri
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class TrackIdentityResolverTest {

    private fun local(
        title: String,
        artist: String,
        album: String = "Hurry Up, We're Dreaming",
        durationMs: Long = 243_000L,
        isRadio: Boolean = false,
        speech: Boolean = false,
    ) = LocalTrack(
        id = 1L,
        uri = Uri.parse("content://media/external/audio/media/1"),
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        artUri = Uri.EMPTY,
        isRadio = isRadio,
        speech = speech,
    )

    private fun candidate(
        spotifyId: String,
        title: String,
        artist: String,
        album: String = "Hurry Up, We're Dreaming",
        durationMs: Int = 243_000,
        artistIds: List<String> = listOf("63MQldKlfxkjYDoUE4Tppz"),
        albumId: String = "6R0ynY7RF20HK9G4b1nQ7z",
    ) = SongsModel(
        id = spotifyId.hashCode() and 0x7fffffff,
        title = title,
        album = album,
        singer = artist,
        coverUri = "https://i.scdn.co/image/cover",
        url = "spotify:track:$spotifyId",
        spotifyTrackId = spotifyId,
        durationMs = durationMs,
        artistIds = artistIds,
        albumId = albumId,
    )

    @Test
    fun `resolves verified offline track matching title artist and duration`() {
        val track = local("Midnight City", "M83", durationMs = 243_500L)
        val live = candidate("2222222222222222222222", "Midnight City (Live)", "M83", durationMs = 243_500)
        val studio = candidate("1eyzqe2QqGZUmfcPZtrIyt", "Midnight City", "M83", durationMs = 243_000)

        val resolved = TrackIdentityResolver.matchCandidate(track, listOf(live, studio))
        assertNotNull(resolved)
        assertEquals("1eyzqe2QqGZUmfcPZtrIyt", resolved?.spotifyTrackId)
        assertEquals(listOf("63MQldKlfxkjYDoUE4Tppz"), resolved?.artistIds)
        assertEquals("6R0ynY7RF20HK9G4b1nQ7z", resolved?.albumId)
    }

    @Test
    fun `rejects title-only match when artist differs or is missing`() {
        val trackNoArtist = local("Midnight City", "")
        val trackUnknownArtist = local("Midnight City", "<unknown>")
        val studio = candidate("1eyzqe2QqGZUmfcPZtrIyt", "Midnight City", "M83", durationMs = 243_000)
        assertNull(TrackIdentityResolver.matchCandidate(trackNoArtist, listOf(studio)))
        assertNull(TrackIdentityResolver.matchCandidate(trackUnknownArtist, listOf(studio)))

        val wrongArtist = local("Midnight City", "Another Artist", durationMs = 243_000L)
        assertNull(TrackIdentityResolver.matchCandidate(wrongArtist, listOf(studio)))
    }

    @Test
    fun `rejects duration mismatch beyond tolerance and ignores radio or speech`() {
        val studio = candidate("1eyzqe2QqGZUmfcPZtrIyt", "Midnight City", "M83", durationMs = 243_000)
        assertNull(TrackIdentityResolver.matchCandidate(local("Midnight City", "M83", durationMs = 260_000L), listOf(studio)))
        assertNull(TrackIdentityResolver.matchCandidate(local("Midnight City", "M83", isRadio = true), listOf(studio)))
        assertNull(TrackIdentityResolver.matchCandidate(local("Midnight City", "M83", speech = true), listOf(studio)))
    }

    @Test
    fun `rejects candidates without valid 22-char Spotify track id`() {
        val bad = candidate("not-a-spotify-id", "Midnight City", "M83", durationMs = 243_000)
        assertNull(TrackIdentityResolver.matchCandidate(local("Midnight City", "M83"), listOf(bad)))
    }
}
