/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.Context
import app.myspoti.automix.ZeekFeedback
import com.music.spotui.data.entity.SongsModel

/**
 * Small, on-device Zeek preference store. No listening history or feedback is uploaded by this class.
 * IDs are bounded so a long-running account cannot grow preferences without limit.
 */
class ZeekFeedbackStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun snapshot(): ZeekFeedback = ZeekFeedback(
        likedTracks = read(KEY_LIKED_TRACKS),
        dislikedTracks = read(KEY_DISLIKED_TRACKS),
        likedArtists = read(KEY_LIKED_ARTISTS),
        dislikedArtists = read(KEY_DISLIKED_ARTISTS),
        likedGenres = read(KEY_LIKED_GENRES),
        dislikedGenres = read(KEY_DISLIKED_GENRES),
    )

    /** Reversing a vote removes the opposite signal; voting never changes playback or queue state. */
    @Synchronized
    fun rate(song: SongsModel, liked: Boolean, genres: Set<String> = emptySet()) {
        val trackId = song.spotifyTrackId.takeIf(String::isNotBlank) ?: song.url.substringAfterLast(':').takeIf(String::isNotBlank) ?: return
        val artists = song.artistIds.toSet()
        val normalizedGenres = genres.map { it.trim().lowercase() }.filter(String::isNotBlank).toSet()
        val positiveTracks = read(KEY_LIKED_TRACKS).toMutableSet()
        val negativeTracks = read(KEY_DISLIKED_TRACKS).toMutableSet()
        val positiveArtists = read(KEY_LIKED_ARTISTS).toMutableSet()
        val negativeArtists = read(KEY_DISLIKED_ARTISTS).toMutableSet()
        val positiveGenres = read(KEY_LIKED_GENRES).toMutableSet()
        val negativeGenres = read(KEY_DISLIKED_GENRES).toMutableSet()
        val (chosenTracks, otherTracks) = if (liked) positiveTracks to negativeTracks else negativeTracks to positiveTracks
        val (chosenArtists, otherArtists) = if (liked) positiveArtists to negativeArtists else negativeArtists to positiveArtists
        val (chosenGenres, otherGenres) = if (liked) positiveGenres to negativeGenres else negativeGenres to positiveGenres
        chosenTracks.add(trackId); otherTracks.remove(trackId)
        chosenArtists.addAll(artists); otherArtists.removeAll(artists)
        chosenGenres.addAll(normalizedGenres); otherGenres.removeAll(normalizedGenres)
        prefs.edit()
            .putStringSet(KEY_LIKED_TRACKS, bounded(positiveTracks))
            .putStringSet(KEY_DISLIKED_TRACKS, bounded(negativeTracks))
            .putStringSet(KEY_LIKED_ARTISTS, bounded(positiveArtists))
            .putStringSet(KEY_DISLIKED_ARTISTS, bounded(negativeArtists))
            .putStringSet(KEY_LIKED_GENRES, bounded(positiveGenres))
            .putStringSet(KEY_DISLIKED_GENRES, bounded(negativeGenres))
            .apply()
    }

    /** History of what Zeek surfaced, used by Mix It Up to avoid the same suggestions. */
    @Synchronized
    fun recordSuggested(songs: List<SongsModel>) {
        val previous = read(KEY_SUGGESTED_TRACKS).toMutableList()
        val newIds = songs.mapNotNull { it.spotifyTrackId.takeIf(String::isNotBlank) }
        val merged = (newIds + previous).distinct().take(MAX_SUGGESTED)
        val priorArtists = read(KEY_SUGGESTED_ARTISTS).toMutableList()
        val newArtists = songs.flatMap { it.artistIds }.filter(String::isNotBlank)
        val artists = (newArtists + priorArtists).distinct().take(MAX_SUGGESTED_ARTISTS)
        prefs.edit()
            .putStringSet(KEY_SUGGESTED_TRACKS, merged.toSet())
            .putStringSet(KEY_SUGGESTED_ARTISTS, artists.toSet())
            .apply()
    }

    @Synchronized
    fun suggestedTrackIds(): Set<String> = read(KEY_SUGGESTED_TRACKS)

    @Synchronized
    fun suggestedArtistIds(): Set<String> = read(KEY_SUGGESTED_ARTISTS)

    @Synchronized
    fun clear() { prefs.edit().clear().apply() }

    private fun read(key: String): Set<String> = prefs.getStringSet(key, emptySet()).orEmpty().toSet()
    private fun bounded(values: Set<String>): Set<String> = values.toList().takeLast(MAX_SIGNALS).toSet()

    private companion object {
        const val PREFS = "zeek_local_preferences"
        const val MAX_SIGNALS = 500
        const val MAX_SUGGESTED = 120
        const val MAX_SUGGESTED_ARTISTS = 100
        const val KEY_LIKED_TRACKS = "liked_tracks"
        const val KEY_DISLIKED_TRACKS = "disliked_tracks"
        const val KEY_LIKED_ARTISTS = "liked_artists"
        const val KEY_DISLIKED_ARTISTS = "disliked_artists"
        const val KEY_LIKED_GENRES = "liked_genres"
        const val KEY_DISLIKED_GENRES = "disliked_genres"
        const val KEY_SUGGESTED_TRACKS = "suggested_tracks"
        const val KEY_SUGGESTED_ARTISTS = "suggested_artists"
    }
}
