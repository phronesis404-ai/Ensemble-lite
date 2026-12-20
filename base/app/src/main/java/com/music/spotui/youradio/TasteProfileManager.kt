/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Pure, testable taste-profile updater with exponential time decay.
 * Recent listening carries stronger weight without wiping out long-term preferences.
 */
object TasteProfileManager {
    private const val HALF_LIFE_MS = 30.0 * 24.0 * 60.0 * 60.0 * 1000.0
    private const val MIN_DECAY_FLOOR = 0.20
    private const val MAX_AFFINITY = 3.0
    private const val MIN_AFFINITY = -3.0

    private const val MAX_ARTISTS = 400
    private const val MAX_GENRES = 200
    private const val MAX_TRACKS = 600
    private const val MAX_ALBUMS = 250

    /** Applies one global listening event to [profile], decaying older signals gently first. */
    fun applyEvent(profile: UserTasteProfile, event: ListeningEvent): UserTasteProfile {
        val decay = decayFactor(profile.lastUpdatedMs, event.timestampMs)
        val artists = decayMap(profile.artistAffinity, decay).toMutableMap()
        val genres = decayMap(profile.genreAffinity, decay).toMutableMap()
        val tracks = decayMap(profile.trackAffinity, decay).toMutableMap()
        val albums = decayMap(profile.albumAffinity, decay).toMutableMap()
        val plays = profile.trackPlayCounts.toMutableMap()
        val skips = profile.trackSkipCounts.toMutableMap()
        val liked = profile.likedTrackIds.toMutableSet()
        val disliked = profile.dislikedTrackIds.toMutableSet()

        val deltas = deltasFor(event)
        addDelta(tracks, event.trackId, deltas.track)
        event.artistIds.forEach { addDelta(artists, it, deltas.artist) }
        event.genres.forEach { addDelta(genres, it.lowercase().trim(), deltas.genre) }
        if (event.albumId.isNotBlank()) addDelta(albums, event.albumId, deltas.album)

        when (event.eventType) {
            ListeningEventType.PLAY,
            ListeningEventType.COMPLETE,
            ListeningEventType.REPEAT,
            -> plays[event.trackId] = (plays[event.trackId] ?: 0) + 1
            ListeningEventType.SKIP_EARLY -> skips[event.trackId] = (skips[event.trackId] ?: 0) + 1
            ListeningEventType.LIKE -> {
                liked.add(event.trackId)
                disliked.remove(event.trackId)
            }
            ListeningEventType.DISLIKE -> {
                disliked.add(event.trackId)
                liked.remove(event.trackId)
            }
            ListeningEventType.SKIP_LATE,
            ListeningEventType.PLAYLIST_ADD,
            -> Unit
        }

        // Adjust global familiarity / discovery tendencies subtly from skips vs completions.
        var famPref = profile.familiarityPreference
        var discPref = profile.discoveryPreference
        val wasKnown = (profile.trackPlayCounts[event.trackId] ?: 0) > 0
        when (event.eventType) {
            ListeningEventType.COMPLETE, ListeningEventType.REPEAT, ListeningEventType.LIKE -> {
                if (wasKnown) famPref = (famPref + 0.015).coerceIn(0.05, 0.95)
                else discPref = (discPref + 0.015).coerceIn(0.05, 0.95)
            }
            ListeningEventType.SKIP_EARLY -> {
                if (!wasKnown) discPref = (discPref - 0.01).coerceIn(0.05, 0.95)
            }
            else -> Unit
        }

        return UserTasteProfile(
            userId = profile.userId,
            artistAffinity = pruneMap(artists, MAX_ARTISTS),
            genreAffinity = pruneMap(genres, MAX_GENRES),
            trackAffinity = pruneMap(tracks, MAX_TRACKS),
            albumAffinity = pruneMap(albums, MAX_ALBUMS),
            trackPlayCounts = pruneCountMap(plays, MAX_TRACKS),
            trackSkipCounts = pruneCountMap(skips, MAX_TRACKS),
            likedTrackIds = liked,
            dislikedTrackIds = disliked,
            familiarityPreference = famPref,
            discoveryPreference = discPref,
            lastUpdatedMs = maxOf(profile.lastUpdatedMs, event.timestampMs),
        )
    }

    /** Applies a station-scoped event ONLY to [overlay] so other stations stay isolated. */
    fun applyStationEvent(overlay: StationTasteOverlay, event: ListeningEvent): StationTasteOverlay {
        val decay = decayFactor(overlay.lastUpdatedMs, event.timestampMs)
        val artists = decayMap(overlay.artistAffinity, decay).toMutableMap()
        val genres = decayMap(overlay.genreAffinity, decay).toMutableMap()
        val tracks = decayMap(overlay.trackAffinity, decay).toMutableMap()
        val liked = overlay.likedTrackIds.toMutableSet()
        val disliked = overlay.dislikedTrackIds.toMutableSet()

        val deltas = deltasFor(event)
        addDelta(tracks, event.trackId, deltas.track * 1.15)
        event.artistIds.forEach { addDelta(artists, it, deltas.artist * 1.15) }
        event.genres.forEach { addDelta(genres, it.lowercase().trim(), deltas.genre * 1.15) }

        when (event.eventType) {
            ListeningEventType.LIKE -> {
                liked.add(event.trackId)
                disliked.remove(event.trackId)
            }
            ListeningEventType.DISLIKE -> {
                disliked.add(event.trackId)
                liked.remove(event.trackId)
            }
            else -> Unit
        }

        return overlay.copy(
            artistAffinity = pruneMap(artists, MAX_ARTISTS / 2),
            genreAffinity = pruneMap(genres, MAX_GENRES / 2),
            trackAffinity = pruneMap(tracks, MAX_TRACKS / 2),
            likedTrackIds = liked,
            dislikedTrackIds = disliked,
            lastUpdatedMs = maxOf(overlay.lastUpdatedMs, event.timestampMs),
        )
    }

    /**
     * Reverts a previous explicit [priorType] (`LIKE` or `DISLIKE`) affinity adjustment without
     * decaying or ratcheting scores when the listener clears feedback back to `NEUTRAL`.
     */
    fun revertFeedback(
        profile: UserTasteProfile,
        trackId: String,
        artistIds: List<String>,
        albumId: String,
        genres: Set<String>,
        priorType: ListeningEventType,
        timestampMs: Long,
    ): UserTasteProfile {
        val deltas = deltasFor(
            ListeningEvent(
                trackId = trackId,
                artistIds = artistIds,
                albumId = albumId,
                genres = genres,
                eventType = priorType,
                timestampMs = timestampMs,
            ),
        )
        val tracks = profile.trackAffinity.toMutableMap()
        val artists = profile.artistAffinity.toMutableMap()
        val genreMap = profile.genreAffinity.toMutableMap()
        val albums = profile.albumAffinity.toMutableMap()
        addDelta(tracks, trackId, -deltas.track)
        artistIds.forEach { addDelta(artists, it, -deltas.artist) }
        genres.forEach { addDelta(genreMap, it.lowercase().trim(), -deltas.genre) }
        if (albumId.isNotBlank()) addDelta(albums, albumId, -deltas.album)
        return profile.copy(
            artistAffinity = pruneMap(artists, MAX_ARTISTS),
            genreAffinity = pruneMap(genreMap, MAX_GENRES),
            trackAffinity = pruneMap(tracks, MAX_TRACKS),
            albumAffinity = pruneMap(albums, MAX_ALBUMS),
            likedTrackIds = profile.likedTrackIds - trackId,
            dislikedTrackIds = profile.dislikedTrackIds - trackId,
            lastUpdatedMs = maxOf(profile.lastUpdatedMs, timestampMs),
        )
    }

    /** Reverts a previous explicit station-scoped `LIKE` or `DISLIKE` adjustment. */
    fun revertStationFeedback(
        overlay: StationTasteOverlay,
        trackId: String,
        artistIds: List<String>,
        genres: Set<String>,
        priorType: ListeningEventType,
        timestampMs: Long,
    ): StationTasteOverlay {
        val deltas = deltasFor(
            ListeningEvent(
                trackId = trackId,
                artistIds = artistIds,
                genres = genres,
                eventType = priorType,
                timestampMs = timestampMs,
            ),
        )
        val tracks = overlay.trackAffinity.toMutableMap()
        val artists = overlay.artistAffinity.toMutableMap()
        val genreMap = overlay.genreAffinity.toMutableMap()
        addDelta(tracks, trackId, -deltas.track * 1.15)
        artistIds.forEach { addDelta(artists, it, -deltas.artist * 1.15) }
        genres.forEach { addDelta(genreMap, it.lowercase().trim(), -deltas.genre * 1.15) }
        return overlay.copy(
            artistAffinity = pruneMap(artists, MAX_ARTISTS / 2),
            genreAffinity = pruneMap(genreMap, MAX_GENRES / 2),
            trackAffinity = pruneMap(tracks, MAX_TRACKS / 2),
            likedTrackIds = overlay.likedTrackIds - trackId,
            dislikedTrackIds = overlay.dislikedTrackIds - trackId,
            lastUpdatedMs = maxOf(overlay.lastUpdatedMs, timestampMs),
        )
    }

    /** Decays an affinity score over elapsed time without erasing long-term taste. */
    fun decayFactor(previousMs: Long, nowMs: Long): Double {
        if (previousMs <= 0L || nowMs <= previousMs) return 1.0
        val elapsed = (nowMs - previousMs).toDouble()
        if (elapsed < 60_000.0) return 1.0
        val raw = exp(-ln(2.0) * elapsed / HALF_LIFE_MS)
        // Blend with a floor so old core tastes linger at lower intensity rather than vanishing.
        return MIN_DECAY_FLOOR + (1.0 - MIN_DECAY_FLOOR) * raw
    }

    private data class SignalDeltas(
        val track: Double,
        val artist: Double,
        val genre: Double,
        val album: Double,
    )

    private fun deltasFor(event: ListeningEvent): SignalDeltas = when (event.eventType) {
        ListeningEventType.PLAY -> {
            val pct = event.completionPct.coerceIn(0.0, 1.0)
            when {
                pct >= 0.80 -> SignalDeltas(0.35, 0.25, 0.18, 0.12)
                pct >= 0.35 -> SignalDeltas(0.12, 0.08, 0.06, 0.04)
                else -> SignalDeltas(0.02, 0.01, 0.0, 0.0)
            }
        }
        ListeningEventType.COMPLETE -> SignalDeltas(0.35, 0.25, 0.18, 0.12)
        ListeningEventType.REPEAT -> SignalDeltas(0.42, 0.30, 0.20, 0.15)
        ListeningEventType.PLAYLIST_ADD -> SignalDeltas(0.45, 0.28, 0.20, 0.14)
        ListeningEventType.LIKE -> SignalDeltas(0.80, 0.45, 0.35, 0.22)
        ListeningEventType.DISLIKE -> SignalDeltas(-1.00, -0.35, -0.20, -0.15)
        ListeningEventType.SKIP_EARLY -> SignalDeltas(-0.28, -0.08, -0.03, 0.0)
        ListeningEventType.SKIP_LATE -> SignalDeltas(-0.06, 0.0, 0.0, 0.0)
    }

    private fun decayMap(map: Map<String, Double>, factor: Double): Map<String, Double> =
        if (factor >= 0.999) map else map.mapValues { (_, v) -> v * factor }

    private fun addDelta(map: MutableMap<String, Double>, key: String, delta: Double) {
        if (key.isBlank() || delta == 0.0) return
        val next = ((map[key] ?: 0.0) + delta).coerceIn(MIN_AFFINITY, MAX_AFFINITY)
        if (abs(next) < 0.005) map.remove(key) else map[key] = next
    }

    private fun pruneMap(map: Map<String, Double>, limit: Int): Map<String, Double> {
        if (map.size <= limit) return map
        return map.entries
            .sortedByDescending { abs(it.value) }
            .take(limit)
            .associate { it.key to it.value }
    }

    private fun pruneCountMap(map: Map<String, Int>, limit: Int): Map<String, Int> {
        if (map.size <= limit) return map
        return map.entries
            .sortedByDescending { it.value }
            .take(limit)
            .associate { it.key to it.value }
    }
}
