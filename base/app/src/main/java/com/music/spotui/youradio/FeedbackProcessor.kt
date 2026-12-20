/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

/**
 * Applies explicit listener feedback with strict separation between:
 * - [FeedbackScope.GLOBAL]: updates the overall [UserTasteProfile] across all stations.
 * - [FeedbackScope.STATION]: updates ONLY that station's [StationTasteOverlay] & feedback log.
 */
object FeedbackProcessor {
    data class FeedbackResult(
        val globalProfile: UserTasteProfile,
        val stationOverlay: StationTasteOverlay?,
        val entry: StationFeedbackEntry?,
    )

    fun process(
        profile: UserTasteProfile,
        overlays: Map<String, StationTasteOverlay>,
        stationId: String,
        trackId: String,
        artistIds: List<String>,
        albumId: String,
        genres: Set<String>,
        feedbackType: FeedbackType,
        scope: FeedbackScope,
        timestampMs: Long = System.currentTimeMillis(),
    ): FeedbackResult {
        if (feedbackType == FeedbackType.NEUTRAL) {
            return if (scope == FeedbackScope.GLOBAL) {
                val prior = when {
                    trackId in profile.likedTrackIds -> ListeningEventType.LIKE
                    trackId in profile.dislikedTrackIds -> ListeningEventType.DISLIKE
                    else -> null
                }
                val reverted = if (prior != null) {
                    TasteProfileManager.revertFeedback(profile, trackId, artistIds, albumId, genres, prior, timestampMs)
                } else {
                    profile.copy(lastUpdatedMs = timestampMs)
                }
                FeedbackResult(
                    globalProfile = reverted,
                    stationOverlay = overlays[stationId],
                    entry = StationFeedbackEntry(trackId, "global", FeedbackType.NEUTRAL, timestampMs),
                )
            } else {
                val base = overlays[stationId] ?: StationTasteOverlay(stationId = stationId)
                val prior = when {
                    trackId in base.likedTrackIds -> ListeningEventType.LIKE
                    trackId in base.dislikedTrackIds -> ListeningEventType.DISLIKE
                    else -> null
                }
                val updated = if (prior != null) {
                    TasteProfileManager.revertStationFeedback(base, trackId, artistIds, genres, prior, timestampMs)
                } else {
                    base.copy(lastUpdatedMs = timestampMs)
                }
                FeedbackResult(
                    globalProfile = profile,
                    stationOverlay = updated,
                    entry = StationFeedbackEntry(trackId, stationId, FeedbackType.NEUTRAL, timestampMs),
                )
            }
        }

        val eventType = if (feedbackType == FeedbackType.LIKE) ListeningEventType.LIKE else ListeningEventType.DISLIKE
        val event = ListeningEvent(
            trackId = trackId,
            artistIds = artistIds,
            albumId = albumId,
            genres = genres,
            eventType = eventType,
            completionPct = if (feedbackType == FeedbackType.LIKE) 1.0 else 0.0,
            stationId = if (scope == FeedbackScope.STATION) stationId else null,
            timestampMs = timestampMs,
        )

        return if (scope == FeedbackScope.GLOBAL) {
            FeedbackResult(
                globalProfile = TasteProfileManager.applyEvent(profile, event),
                stationOverlay = overlays[stationId],
                entry = StationFeedbackEntry(trackId, "global", feedbackType, timestampMs),
            )
        } else {
            val base = overlays[stationId] ?: StationTasteOverlay(stationId = stationId)
            val updatedOverlay = TasteProfileManager.applyStationEvent(base, event)
            // Strict isolation: global profile is returned untouched.
            FeedbackResult(
                globalProfile = profile,
                stationOverlay = updatedOverlay,
                entry = StationFeedbackEntry(trackId, stationId, feedbackType, timestampMs),
            )
        }
    }
}
