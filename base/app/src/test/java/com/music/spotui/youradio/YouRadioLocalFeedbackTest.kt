/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalLibraryBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YouRadioLocalFeedbackTest {

    private fun song(
        title: String,
        artist: String,
        url: String,
        spotifyTrackId: String = "",
        durationMs: Int = 200_000,
    ) = SongsModel(
        id = 1,
        title = title,
        album = "Album",
        singer = artist,
        coverUri = "",
        url = url,
        spotifyTrackId = spotifyTrackId,
        durationMs = durationMs,
    )

    @Test
    fun `prefers canonical Spotify track id over local key`() {
        val id = "1eyzqe2QqGZUmfcPZtrIyt"
        val s = song("Midnight City", "M83", "local:content://media/external/audio/media/42", spotifyTrackId = id)
        assertEquals(id, YouRadioController.feedbackTrackId("", s))
        assertEquals(id, YouRadioController.feedbackTrackId(id, null))
    }

    @Test
    fun `uses registered bridge id for matched offline track uri`() {
        val uri = "content://media/external/audio/media/999001"
        val id = "4cOdK2wGLETKBW3PvgPWqT"
        LocalLibraryBridge.registerResolvedTrackId(uri, id)
        try {
            val s = song("Never Gonna Give You Up", "Rick Astley", "local:$uri")
            assertEquals(id, YouRadioController.feedbackTrackId("", s))
        } finally {
            LocalLibraryBridge.forgetUri(uri)
        }
    }

    @Test
    fun `generates deterministic local feedback key for unresolved offline tracks`() {
        val s1 = song("  My Demo  ", "Indie   Artist", "local:content://media/1", durationMs = 180_400)
        val s2 = song("my demo", "indie artist", "local:content://media/1", durationMs = 181_100)
        val k1 = YouRadioController.feedbackTrackId("", s1)
        val k2 = YouRadioController.feedbackTrackId("", s2)
        assertTrue(k1.startsWith("local:"))
        assertEquals(k1, k2)
    }

    @Test
    fun `returns blank for live radio and empty state`() {
        val s = song("BBC Radio 1", "Live", "local:https://stream.example/live.mp3")
        assertEquals("", YouRadioController.feedbackTrackId("", s, isRadio = true))
        assertEquals("", YouRadioController.feedbackTrackId("", null))
    }

    @Test
    fun `feedback processor accepts local feedback keys for both global and station scopes`() {
        val localKey = "local:my demo|indie artist|90"
        val liked = FeedbackProcessor.process(
            profile = UserTasteProfile(),
            overlays = emptyMap(),
            stationId = "station-1",
            trackId = localKey,
            artistIds = emptyList(),
            albumId = "",
            genres = emptySet(),
            feedbackType = FeedbackType.LIKE,
            scope = FeedbackScope.GLOBAL,
        )
        assertTrue(localKey in liked.globalProfile.likedTrackIds)

        val dislikedStation = FeedbackProcessor.process(
            profile = liked.globalProfile,
            overlays = emptyMap(),
            stationId = "station-1",
            trackId = localKey,
            artistIds = emptyList(),
            albumId = "",
            genres = emptySet(),
            feedbackType = FeedbackType.DISLIKE,
            scope = FeedbackScope.STATION,
        )
        assertTrue(localKey in (dislikedStation.stationOverlay?.dislikedTrackIds ?: emptySet()))
    }
}
