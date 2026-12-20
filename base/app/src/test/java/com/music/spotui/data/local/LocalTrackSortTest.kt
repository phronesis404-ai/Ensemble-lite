/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.local

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LocalTrackSortTest {
    private fun track(
        id: Long,
        title: String,
        artist: String = "",
        album: String = "",
        trackNo: Int = 0,
    ) = LocalTrack(
        id = id,
        uri = Uri.parse("content://media/external/audio/media/$id"),
        title = title,
        artist = artist,
        album = album,
        durationMs = 180_000L,
        artUri = Uri.EMPTY,
        trackNo = trackNo,
    )

    @Test
    fun alphabetical_sortsByTitleIgnoringCaseAndAccents() {
        val list = listOf(
            track(1, "zeta", "Artist B"),
            track(2, "Éclair", "Artist A"),
            track(3, "Alpha", "Artist C"),
        )
        assertEquals(listOf(3L, 2L, 1L), LocalTrackSort.ALPHABETICAL.sort(list).map { it.id })
    }

    @Test
    fun album_sortsByAlbumThenTrackNumberThenTitleWithUnknownLast() {
        val list = listOf(
            track(1, "No Album", "Artist Z", album = ""),
            track(2, "Track Two", "Artist A", album = "Beta", trackNo = 2),
            track(3, "Unknown Tag", "Artist B", album = "<unknown>"),
            track(4, "Track One", "Artist A", album = "Beta", trackNo = 1),
            track(5, "Opener", "Artist C", album = "Alpha", trackNo = 0),
        )
        assertEquals(listOf(5L, 4L, 2L, 1L, 3L), LocalTrackSort.ALBUM.sort(list).map { it.id })
    }

    @Test
    fun artist_sortsByArtistThenAlbumThenTrackNumberWithBlankLast() {
        val list = listOf(
            track(1, "Mystery", artist = "", album = "X"),
            track(2, "B2", artist = "Zora", album = "A", trackNo = 2),
            track(3, "B1", artist = "Zora", album = "A", trackNo = 1),
            track(4, "Song", artist = "Aba", album = "Second", trackNo = 1),
            track(5, "Intro", artist = "Aba", album = "First", trackNo = 1),
        )
        assertEquals(listOf(5L, 4L, 3L, 2L, 1L), LocalTrackSort.ARTIST.sort(list).map { it.id })
    }

    @Test
    fun fromStored_defaultsToAlphabetical() {
        assertEquals(LocalTrackSort.ALPHABETICAL, LocalTrackSort.fromStored(null))
        assertEquals(LocalTrackSort.ALPHABETICAL, LocalTrackSort.fromStored("BOGUS"))
        assertEquals(LocalTrackSort.ALBUM, LocalTrackSort.fromStored("ALBUM"))
        assertEquals(LocalTrackSort.ARTIST, LocalTrackSort.fromStored("ARTIST"))
    }
}
