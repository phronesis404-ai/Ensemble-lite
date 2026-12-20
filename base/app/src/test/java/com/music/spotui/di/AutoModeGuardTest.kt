/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoModeGuardTest {
    @Test
    fun recognizesPlaylistAlbumAndLikedContexts() {
        assertTrue(AutoModeGuard.isPlaylistOrAlbumContext("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"))
        assertTrue(AutoModeGuard.isPlaylistOrAlbumContext("spotify:album:4aawyAB9vmqN3uQ7FjRGTy"))
        assertTrue(AutoModeGuard.isPlaylistOrAlbumContext("spotify:collection:tracks"))
        assertTrue(AutoModeGuard.isPlaylistOrAlbumContext("spotify:user:alice:collection"))
    }

    @Test
    fun ignoresNonCollectionAndBlankContexts() {
        assertFalse(AutoModeGuard.isPlaylistOrAlbumContext(null))
        assertFalse(AutoModeGuard.isPlaylistOrAlbumContext(""))
        assertFalse(AutoModeGuard.isPlaylistOrAlbumContext("spotify:track:123"))
        assertFalse(AutoModeGuard.isPlaylistOrAlbumContext("spotify:artist:456"))
        assertFalse(AutoModeGuard.isPlaylistOrAlbumContext("spotify:show:789"))
    }

    @Test
    fun shouldStopForPlaySongRespectsAloneFlag() {
        assertTrue(AutoModeGuard.shouldStopForPlaySong("spotify:playlist:abc", alone = false))
        assertTrue(AutoModeGuard.shouldStopForPlaySong("spotify:album:abc", alone = false))
        assertFalse(AutoModeGuard.shouldStopForPlaySong("spotify:playlist:abc", alone = true))
        assertFalse(AutoModeGuard.shouldStopForPlaySong("spotify:artist:abc", alone = false))
        assertFalse(AutoModeGuard.shouldStopForPlaySong(null, alone = false))
    }

    @Test
    fun stopIfActiveOnlyStopsActiveModes() {
        val stopped = mutableListOf<String>()
        AutoModeGuard.stopIfActive(false, false, { stopped += "dj" }, { stopped += "radio" })
        assertEquals(emptyList<String>(), stopped)

        AutoModeGuard.stopIfActive(true, false, { stopped += "dj" }, { stopped += "radio" })
        assertEquals(listOf("dj"), stopped)

        stopped.clear()
        AutoModeGuard.stopIfActive(false, true, { stopped += "dj" }, { stopped += "radio" })
        assertEquals(listOf("radio"), stopped)

        stopped.clear()
        AutoModeGuard.stopIfActive(true, true, { stopped += "dj" }, { stopped += "radio" })
        assertEquals(listOf("dj", "radio"), stopped)
    }
}
