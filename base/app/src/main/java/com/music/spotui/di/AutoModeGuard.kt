/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

/** Decides when starting playback should deactivate Zeek DJ Mode and YouRadio. */
internal object AutoModeGuard {
    /** Whether [contextUri] names a playlist, album, or Liked Songs collection. */
    fun isPlaylistOrAlbumContext(contextUri: String?): Boolean {
        if (contextUri.isNullOrBlank()) return false
        return contextUri.startsWith("spotify:playlist:") ||
            contextUri.startsWith("spotify:album:") ||
            contextUri.contains(":collection")
    }

    /** True when [SongPlayer.playSong] should turn off auto-queue modes (explicit playlist/album play). */
    fun shouldStopForPlaySong(contextUri: String?, alone: Boolean): Boolean =
        !alone && isPlaylistOrAlbumContext(contextUri)

    /** Stops Zeek DJ and/or YouRadio via injected callbacks when either is active. */
    fun stopIfActive(
        djActive: Boolean,
        radioActive: Boolean,
        stopDj: () -> Unit,
        stopRadio: () -> Unit,
    ) {
        if (djActive) stopDj()
        if (radioActive) stopRadio()
    }
}
