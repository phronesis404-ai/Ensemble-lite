/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

import org.json.JSONArray
import org.json.JSONObject

/** Predefined personalized YouRadio stations. */
enum class StationType(
    val stationId: String,
    val displayName: String,
    val tagline: String,
    val accentHex: Long,
    val defaultConfig: StationConfig,
    val defaultWeights: ScoringWeights,
) {
    MY_UNIVERSE(
        stationId = "station:my_universe",
        displayName = "My Universe",
        tagline = "Balanced familiarity and discovery across your taste.",
        accentHex = 0xFF38BDF8,
        defaultConfig = StationConfig(familiarity = 0.50, discovery = 0.50, energy = 0.55),
        defaultWeights = ScoringWeights(),
    ),
    FAMILIAR_GROUND(
        stationId = "station:familiar_ground",
        displayName = "Familiar Ground",
        tagline = "Known favorites, repeat artists, and comfort genres.",
        accentHex = 0xFFF59E0B,
        defaultConfig = StationConfig(familiarity = 0.88, discovery = 0.15, energy = 0.50),
        defaultWeights = ScoringWeights(
            taste = 0.28,
            artistAffinity = 0.24,
            familiarity = 0.26,
            discovery = 0.04,
            energy = 0.08,
            context = 0.10,
        ),
    ),
    RABBIT_HOLE(
        stationId = "station:rabbit_hole",
        displayName = "Rabbit Hole",
        tagline = "Deeper cuts and related artists orbiting your taste.",
        accentHex = 0xFFA855F7,
        defaultConfig = StationConfig(familiarity = 0.28, discovery = 0.82, energy = 0.58),
        defaultWeights = ScoringWeights(
            taste = 0.26,
            artistAffinity = 0.14,
            familiarity = 0.08,
            discovery = 0.30,
            energy = 0.10,
            context = 0.12,
        ),
    ),
    NEW_HORIZONS(
        stationId = "station:new_horizons",
        displayName = "New Horizons",
        tagline = "Fresh artists, new releases, and uncharted genres.",
        accentHex = 0xFF10B981,
        defaultConfig = StationConfig(familiarity = 0.08, discovery = 0.96, energy = 0.62),
        defaultWeights = ScoringWeights(
            taste = 0.18,
            artistAffinity = 0.08,
            familiarity = 0.04,
            discovery = 0.44,
            energy = 0.12,
            context = 0.14,
        ),
    );

    companion object {
        fun fromId(id: String?): StationType = entries.firstOrNull { it.stationId == id } ?: MY_UNIVERSE
        fun fromName(name: String?): StationType = entries.firstOrNull { it.name == name } ?: MY_UNIVERSE
    }
}

/** User-adjustable controls persisted per station. All values are clamped to `[0.0, 1.0]`. */
data class StationConfig(
    val familiarity: Double = 0.50,
    val discovery: Double = 0.50,
    val energy: Double = 0.55,
) {
    fun clamped(): StationConfig = StationConfig(
        familiarity = familiarity.coerceIn(0.0, 1.0),
        discovery = discovery.coerceIn(0.0, 1.0),
        energy = energy.coerceIn(0.0, 1.0),
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("familiarity", familiarity)
        put("discovery", discovery)
        put("energy", energy)
    }

    companion object {
        fun fromJson(obj: JSONObject?): StationConfig {
            if (obj == null) return StationConfig()
            return StationConfig(
                familiarity = obj.optDouble("familiarity", 0.50),
                discovery = obj.optDouble("discovery", 0.50),
                energy = obj.optDouble("energy", 0.55),
            ).clamped()
        }
    }
}

/** Configurable conceptual weights matching the YouRadio specification (sum = 1.0 by default). */
data class ScoringWeights(
    val taste: Double = 0.30,
    val artistAffinity: Double = 0.20,
    val familiarity: Double = 0.15,
    val discovery: Double = 0.15,
    val energy: Double = 0.10,
    val context: Double = 0.10,
) {
    fun normalized(): ScoringWeights {
        val sum = (taste + artistAffinity + familiarity + discovery + energy + context).coerceAtLeast(1e-6)
        return ScoringWeights(
            taste = taste / sum,
            artistAffinity = artistAffinity / sum,
            familiarity = familiarity / sum,
            discovery = discovery / sum,
            energy = energy / sum,
            context = context / sum,
        )
    }
}

data class RadioStation(
    val id: String,
    val name: String,
    val description: String,
    val type: StationType,
    val config: StationConfig,
    val createdAtMs: Long,
)

enum class ListeningEventType {
    PLAY,
    COMPLETE,
    SKIP_EARLY,
    SKIP_LATE,
    REPEAT,
    PLAYLIST_ADD,
    LIKE,
    DISLIKE,
}

data class ListeningEvent(
    val trackId: String,
    val artistIds: List<String> = emptyList(),
    val albumId: String = "",
    val genres: Set<String> = emptySet(),
    val eventType: ListeningEventType,
    val playbackPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val completionPct: Double = 0.0,
    val stationId: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("trackId", trackId)
        put("artistIds", JSONArray(artistIds))
        put("albumId", albumId)
        put("genres", JSONArray(genres.toList()))
        put("eventType", eventType.name)
        put("posMs", playbackPositionMs)
        put("durMs", durationMs)
        put("pct", completionPct)
        if (stationId != null) put("stationId", stationId)
        put("ts", timestampMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): ListeningEvent? {
            val id = obj.optString("trackId", "").takeIf(String::isNotBlank) ?: return null
            val type = runCatching { ListeningEventType.valueOf(obj.optString("eventType", "PLAY")) }.getOrNull()
                ?: return null
            val artists = obj.optJSONArray("artistIds")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
            }.orEmpty()
            val genres = obj.optJSONArray("genres")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.toSet()
            }.orEmpty()
            return ListeningEvent(
                trackId = id,
                artistIds = artists,
                albumId = obj.optString("albumId", ""),
                genres = genres,
                eventType = type,
                playbackPositionMs = obj.optLong("posMs", 0L),
                durationMs = obj.optLong("durMs", 0L),
                completionPct = obj.optDouble("pct", 0.0).coerceIn(0.0, 1.0),
                stationId = obj.optString("stationId", "").ifBlank { null },
                timestampMs = obj.optLong("ts", 0L),
            )
        }
    }
}

enum class FeedbackType { LIKE, DISLIKE, NEUTRAL }
enum class FeedbackScope { GLOBAL, STATION }

data class StationFeedbackEntry(
    val trackId: String,
    val stationId: String,
    val type: FeedbackType,
    val timestampMs: Long,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("trackId", trackId)
        put("stationId", stationId)
        put("type", type.name)
        put("ts", timestampMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): StationFeedbackEntry? {
            val trackId = obj.optString("trackId", "").takeIf(String::isNotBlank) ?: return null
            val stationId = obj.optString("stationId", "").takeIf(String::isNotBlank) ?: return null
            val type = runCatching { FeedbackType.valueOf(obj.optString("type", "NEUTRAL")) }.getOrNull() ?: return null
            return StationFeedbackEntry(trackId, stationId, type, obj.optLong("ts", 0L))
        }
    }
}

/** Station-local taste overlay kept strictly isolated from other stations and global profile. */
data class StationTasteOverlay(
    val stationId: String,
    val artistAffinity: Map<String, Double> = emptyMap(),
    val genreAffinity: Map<String, Double> = emptyMap(),
    val trackAffinity: Map<String, Double> = emptyMap(),
    val likedTrackIds: Set<String> = emptySet(),
    val dislikedTrackIds: Set<String> = emptySet(),
    val lastUpdatedMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("stationId", stationId)
        put("artist", doubleMapToJson(artistAffinity))
        put("genre", doubleMapToJson(genreAffinity))
        put("track", doubleMapToJson(trackAffinity))
        put("liked", JSONArray(likedTrackIds.toList()))
        put("disliked", JSONArray(dislikedTrackIds.toList()))
        put("updated", lastUpdatedMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): StationTasteOverlay = StationTasteOverlay(
            stationId = obj.optString("stationId", ""),
            artistAffinity = jsonToDoubleMap(obj.optJSONObject("artist")),
            genreAffinity = jsonToDoubleMap(obj.optJSONObject("genre")),
            trackAffinity = jsonToDoubleMap(obj.optJSONObject("track")),
            likedTrackIds = jsonToStringSet(obj.optJSONArray("liked")),
            dislikedTrackIds = jsonToStringSet(obj.optJSONArray("disliked")),
            lastUpdatedMs = obj.optLong("updated", 0L),
        )
    }
}

data class UserTasteProfile(
    val userId: String = "local",
    val artistAffinity: Map<String, Double> = emptyMap(),
    val genreAffinity: Map<String, Double> = emptyMap(),
    val trackAffinity: Map<String, Double> = emptyMap(),
    val albumAffinity: Map<String, Double> = emptyMap(),
    val trackPlayCounts: Map<String, Int> = emptyMap(),
    val trackSkipCounts: Map<String, Int> = emptyMap(),
    val likedTrackIds: Set<String> = emptySet(),
    val dislikedTrackIds: Set<String> = emptySet(),
    val familiarityPreference: Double = 0.50,
    val discoveryPreference: Double = 0.50,
    val lastUpdatedMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("userId", userId)
        put("artist", doubleMapToJson(artistAffinity))
        put("genre", doubleMapToJson(genreAffinity))
        put("track", doubleMapToJson(trackAffinity))
        put("album", doubleMapToJson(albumAffinity))
        put("plays", intMapToJson(trackPlayCounts))
        put("skips", intMapToJson(trackSkipCounts))
        put("liked", JSONArray(likedTrackIds.toList()))
        put("disliked", JSONArray(dislikedTrackIds.toList()))
        put("famPref", familiarityPreference)
        put("discPref", discoveryPreference)
        put("updated", lastUpdatedMs)
    }

    companion object {
        fun fromJson(obj: JSONObject?): UserTasteProfile {
            if (obj == null) return UserTasteProfile()
            return UserTasteProfile(
                userId = obj.optString("userId", "local"),
                artistAffinity = jsonToDoubleMap(obj.optJSONObject("artist")),
                genreAffinity = jsonToDoubleMap(obj.optJSONObject("genre")),
                trackAffinity = jsonToDoubleMap(obj.optJSONObject("track")),
                albumAffinity = jsonToDoubleMap(obj.optJSONObject("album")),
                trackPlayCounts = jsonToIntMap(obj.optJSONObject("plays")),
                trackSkipCounts = jsonToIntMap(obj.optJSONObject("skips")),
                likedTrackIds = jsonToStringSet(obj.optJSONArray("liked")),
                dislikedTrackIds = jsonToStringSet(obj.optJSONArray("disliked")),
                familiarityPreference = obj.optDouble("famPref", 0.50).coerceIn(0.0, 1.0),
                discoveryPreference = obj.optDouble("discPref", 0.50).coerceIn(0.0, 1.0),
                lastUpdatedMs = obj.optLong("updated", 0L),
            )
        }
    }
}

enum class CandidateSource(val label: String) {
    RECENTLY_ENJOYED("Recently enjoyed"),
    FREQUENT_ARTIST("Frequent artist"),
    RELATED_ARTIST("Related artist"),
    RELATED_TRACK("Related track"),
    LIKED_LIBRARY("Liked library"),
    GENRE_EXPLORE("Genre explore"),
    NEW_RELEASE("New release"),
    PROVIDER_RADIO("Provider radio"),
}

data class RadioCandidate(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val albumId: String = "",
    val coverUri: String = "",
    val durationMs: Int = 0,
    val artistIds: List<String> = emptyList(),
    val genres: Set<String> = emptySet(),
    val source: CandidateSource = CandidateSource.PROVIDER_RADIO,
    val playable: Boolean = true,
    /** Normalized energy `0.0..1.0` when supplied by a provider; null means unknown (never guessed). */
    val providerEnergy: Double? = null,
)

data class ScoredRadioTrack(
    val candidate: RadioCandidate,
    val score: Double,
    val reason: String,
    val componentScores: Map<String, Double>,
)

enum class QueueStatus { PENDING, QUEUED, PLAYED, FAILED }

data class RadioQueueItem(
    val sessionId: String,
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val albumId: String = "",
    val coverUri: String = "",
    val durationMs: Int = 0,
    val artistIds: List<String> = emptyList(),
    val queuePosition: Int,
    val score: Double,
    val reason: String,
    val status: QueueStatus = QueueStatus.PENDING,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("sessionId", sessionId)
        put("trackId", trackId)
        put("title", title)
        put("artist", artist)
        put("album", album)
        put("albumId", albumId)
        put("coverUri", coverUri)
        put("durationMs", durationMs)
        put("artistIds", JSONArray(artistIds))
        put("pos", queuePosition)
        put("score", score)
        put("reason", reason)
        put("status", status.name)
    }

    companion object {
        fun fromJson(obj: JSONObject): RadioQueueItem? {
            val id = obj.optString("trackId", "").takeIf(String::isNotBlank) ?: return null
            val artists = obj.optJSONArray("artistIds")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
            }.orEmpty()
            return RadioQueueItem(
                sessionId = obj.optString("sessionId", ""),
                trackId = id,
                title = obj.optString("title", ""),
                artist = obj.optString("artist", ""),
                album = obj.optString("album", ""),
                albumId = obj.optString("albumId", ""),
                coverUri = obj.optString("coverUri", ""),
                durationMs = obj.optInt("durationMs", 0),
                artistIds = artists,
                queuePosition = obj.optInt("pos", 0),
                score = obj.optDouble("score", 0.0),
                reason = obj.optString("reason", ""),
                status = runCatching { QueueStatus.valueOf(obj.optString("status", "PENDING")) }
                    .getOrDefault(QueueStatus.PENDING),
            )
        }
    }
}

data class RadioSession(
    val sessionId: String,
    val activeStationId: String,
    val activeStationType: StationType,
    val currentTrackId: String = "",
    val recentlyPlayedIds: List<String> = emptyList(),
    val queue: List<RadioQueueItem> = emptyList(),
    val config: StationConfig = activeStationType.defaultConfig,
    val startedAtMs: Long = System.currentTimeMillis(),
    val lastUpdatedMs: Long = System.currentTimeMillis(),
    val active: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("sessionId", sessionId)
        put("stationId", activeStationId)
        put("stationType", activeStationType.name)
        put("currentTrackId", currentTrackId)
        put("recent", JSONArray(recentlyPlayedIds))
        put("queue", JSONArray().apply { queue.forEach { put(it.toJson()) } })
        put("config", config.toJson())
        put("startedAt", startedAtMs)
        put("updatedAt", lastUpdatedMs)
        put("active", active)
    }

    companion object {
        fun fromJson(obj: JSONObject?): RadioSession? {
            if (obj == null) return null
            val sid = obj.optString("sessionId", "").takeIf(String::isNotBlank) ?: return null
            val type = StationType.fromName(obj.optString("stationType", StationType.MY_UNIVERSE.name))
            val recent = obj.optJSONArray("recent")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
            }.orEmpty()
            val queue = obj.optJSONArray("queue")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(RadioQueueItem::fromJson) }
            }.orEmpty()
            return RadioSession(
                sessionId = sid,
                activeStationId = obj.optString("stationId", type.stationId),
                activeStationType = type,
                currentTrackId = obj.optString("currentTrackId", ""),
                recentlyPlayedIds = recent,
                queue = queue,
                config = StationConfig.fromJson(obj.optJSONObject("config")),
                startedAtMs = obj.optLong("startedAt", 0L),
                lastUpdatedMs = obj.optLong("updatedAt", 0L),
                active = obj.optBoolean("active", false),
            )
        }
    }
}

private fun doubleMapToJson(map: Map<String, Double>): JSONObject = JSONObject().apply {
    map.forEach { (k, v) -> if (v.isFinite()) put(k, v) }
}

private fun jsonToDoubleMap(obj: JSONObject?): Map<String, Double> {
    if (obj == null) return emptyMap()
    val out = LinkedHashMap<String, Double>()
    val keys = obj.keys()
    while (keys.hasNext()) {
        val k = keys.next()
        val v = obj.optDouble(k, Double.NaN)
        if (v.isFinite()) out[k] = v
    }
    return out
}

private fun intMapToJson(map: Map<String, Int>): JSONObject = JSONObject().apply {
    map.forEach { (k, v) -> put(k, v) }
}

private fun jsonToIntMap(obj: JSONObject?): Map<String, Int> {
    if (obj == null) return emptyMap()
    val out = LinkedHashMap<String, Int>()
    val keys = obj.keys()
    while (keys.hasNext()) {
        val k = keys.next()
        out[k] = obj.optInt(k, 0)
    }
    return out
}

private fun jsonToStringSet(arr: JSONArray?): Set<String> {
    if (arr == null) return emptySet()
    val out = LinkedHashSet<String>()
    for (i in 0 until arr.length()) {
        arr.optString(i).takeIf(String::isNotBlank)?.let(out::add)
    }
    return out
}
