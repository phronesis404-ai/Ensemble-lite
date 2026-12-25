/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.el

import android.content.Context
import app.ensemble.el.ElBpmInfo
import app.ensemble.el.ElBpmSource
import app.ensemble.el.ElCandidateSource
import app.ensemble.el.ElDiscoveryKind
import app.ensemble.el.ElPersistedState
import app.ensemble.el.ElQueueEntry
import app.ensemble.el.ElQueueSource
import app.ensemble.el.ElQueueState
import app.ensemble.el.ElSessionProfile
import app.ensemble.el.ElSessionTrack
import app.ensemble.el.ElSonicProfile
import app.ensemble.el.ElTasteProfile
import app.ensemble.el.ElTrack
import app.ensemble.el.ElTrackRole
import app.ensemble.el.ElVoiceSettings
import app.ensemble.el.ElWeights
import com.music.spotui.data.writeTextSafely
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local-first persistence for EL state under `filesDir/el/state.json`.
 * Reuses C⁰'s atomic [writeTextSafely] so taste, session and queue survive crashes and restarts.
 * Keeps the same state separate from YouRadio's files: EL never shares C⁰'s recommendation store.
 */
class ElStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "el").apply { mkdirs() }
    private val stateFile = File(dir, "state.json")

    fun load(): ElPersistedState? = runCatching {
        if (!stateFile.isFile) return null
        fromJson(JSONObject(stateFile.readText()))
    }.getOrNull()

    fun save(state: ElPersistedState) = runCatching {
        writeTextSafely(stateFile, toJson(state).toString(), sync = false)
    }

    private fun toJson(state: ElPersistedState): JSONObject = JSONObject().apply {
        put("active", state.active)
        put("discoveryLevel", state.discoveryLevel)
        put("voiceSettings", JSONObject().apply {
            put("enabled", state.voiceSettings.enabled)
            put("volume", state.voiceSettings.volume.toDouble())
        })
        put("weights", JSONObject().apply {
            put("taste", state.weights.taste.toDouble())
            put("sonic", state.weights.sonic.toDouble())
            put("session", state.weights.session.toDouble())
            put("discovery", state.weights.discovery.toDouble())
            put("transition", state.weights.transition.toDouble())
            put("familiarity", state.weights.familiarity.toDouble())
            put("fatigue", state.weights.fatigue.toDouble())
        })
        put("tasteProfile", tasteToJson(state.tasteProfile))
        put("sessionProfile", sessionToJson(state.sessionProfile))
        put("queue", queueToJson(state.queue))
    }

    private fun fromJson(obj: JSONObject): ElPersistedState = ElPersistedState(
        active = obj.optBoolean("active", false),
        discoveryLevel = obj.optInt("discoveryLevel", 50).coerceIn(0, 100),
        voiceSettings = obj.optJSONObject("voiceSettings")?.let {
            ElVoiceSettings(
                enabled = it.optBoolean("enabled", true),
                volume = it.optDouble("volume", 0.85).toFloat().coerceIn(0f, 1f),
            )
        } ?: ElVoiceSettings(),
        weights = obj.optJSONObject("weights")?.let {
            ElWeights(
                taste = it.optDouble("taste", 0.25).toFloat(),
                sonic = it.optDouble("sonic", 0.20).toFloat(),
                session = it.optDouble("session", 0.15).toFloat(),
                discovery = it.optDouble("discovery", 0.15).toFloat(),
                transition = it.optDouble("transition", 0.10).toFloat(),
                familiarity = it.optDouble("familiarity", 0.10).toFloat(),
                fatigue = it.optDouble("fatigue", 0.05).toFloat(),
            )
        } ?: ElWeights(),
        tasteProfile = obj.optJSONObject("tasteProfile")?.let(::tasteFromJson) ?: ElTasteProfile(),
        sessionProfile = obj.optJSONObject("sessionProfile")?.let(::sessionFromJson) ?: ElSessionProfile(),
        queue = obj.optJSONObject("queue")?.let(::queueFromJson) ?: ElQueueState(),
    )

    private fun tasteToJson(p: ElTasteProfile): JSONObject = JSONObject().apply {
        put("favouriteTrackIds", strings(p.favouriteTrackIds))
        put("likedTrackIds", strings(p.likedTrackIds))
        put("dislikedTrackIds", strings(p.dislikedTrackIds))
        put("trackAffinity", floats(p.trackAffinity))
        put("artistAffinity", floats(p.artistAffinity))
        put("genreAffinity", floats(p.genreAffinity))
        put("subgenreAffinity", floats(p.subgenreAffinity))
        put("inferredTrackAffinity", floats(p.inferredTrackAffinity))
        put("moodAffinity", floats(p.moodAffinity))
        put("instrumentationAffinity", floats(p.instrumentationAffinity))
        put("vocalAffinity", floats(p.vocalAffinity))
        put("rhythmAffinity", floats(p.rhythmAffinity))
        put("productionAffinity", floats(p.productionAffinity))
        p.bpmMean?.let { put("bpmMean", it.toDouble()) }
        put("bpmSamples", p.bpmSamples)
        p.energyMean?.let { put("energyMean", it.toDouble()) }
        put("energySamples", p.energySamples)
        put("playCounts", ints(p.playCounts))
        put("skipCounts", ints(p.skipCounts))
        put("earlySkipCounts", ints(p.earlySkipCounts))
        put("completionCounts", ints(p.completionCounts))
        put("lastUpdatedMs", p.lastUpdatedMs)
    }

    private fun tasteFromJson(o: JSONObject): ElTasteProfile = ElTasteProfile(
        favouriteTrackIds = stringSet(o.optJSONArray("favouriteTrackIds")),
        likedTrackIds = stringSet(o.optJSONArray("likedTrackIds")),
        dislikedTrackIds = stringSet(o.optJSONArray("dislikedTrackIds")),
        trackAffinity = floatMap(o.optJSONObject("trackAffinity")),
        artistAffinity = floatMap(o.optJSONObject("artistAffinity")),
        genreAffinity = floatMap(o.optJSONObject("genreAffinity")),
        subgenreAffinity = floatMap(o.optJSONObject("subgenreAffinity")),
        inferredTrackAffinity = floatMap(o.optJSONObject("inferredTrackAffinity")),
        bpmMean = o.optDouble("bpmMean", Double.NaN).takeIf { it.isFinite() }?.toFloat(),
        bpmSamples = o.optInt("bpmSamples", 0),
        energyMean = o.optDouble("energyMean", Double.NaN).takeIf { it.isFinite() }?.toFloat(),
        energySamples = o.optInt("energySamples", 0),
        moodAffinity = floatMap(o.optJSONObject("moodAffinity")),
        instrumentationAffinity = floatMap(o.optJSONObject("instrumentationAffinity")),
        vocalAffinity = floatMap(o.optJSONObject("vocalAffinity")),
        rhythmAffinity = floatMap(o.optJSONObject("rhythmAffinity")),
        productionAffinity = floatMap(o.optJSONObject("productionAffinity")),
        playCounts = intMap(o.optJSONObject("playCounts")),
        skipCounts = intMap(o.optJSONObject("skipCounts")),
        earlySkipCounts = intMap(o.optJSONObject("earlySkipCounts")),
        completionCounts = intMap(o.optJSONObject("completionCounts")),
        lastUpdatedMs = o.optLong("lastUpdatedMs", 0L),
    )

    private fun sessionToJson(s: ElSessionProfile): JSONObject = JSONObject().apply {
        put("recentTracks", JSONArray().apply {
            s.recentTracks.takeLast(20).forEach { t ->
                put(JSONObject().apply {
                    put("trackId", t.trackId)
                    put("artistKeys", strings(t.artistKeys))
                    put("genres", floats(t.genres))
                    t.energy?.let { put("energy", it.toDouble()) }
                    put("sonic", sonicToJson(t.sonic))
                    t.role?.let { put("role", it.name) }
                    t.discoveryKind?.let { put("discoveryKind", it.name) }
                    put("fromEl", t.fromEl)
                    put("playedAtMs", t.playedAtMs)
                })
            }
        })
        put("recentTrackIds", strings(s.recentTrackIds))
        put("recentArtistKeys", strings(s.recentArtistKeys))
        put("recentSkips", strings(s.recentSkips))
        put("recentLikes", strings(s.recentLikes))
        put("recentDislikes", strings(s.recentDislikes))
        put("recentDiscoveries", strings(s.recentDiscoveries))
        put("directionGenres", floats(s.directionGenres))
        s.energy?.let { put("energy", it.toDouble()) }
        put("explorationTendency", s.explorationTendency.toDouble())
        put("tracksPlayed", s.tracksPlayed)
        put("tracksSinceFavouriteAnchor", s.tracksSinceFavouriteAnchor)
        put("recentRoles", JSONArray().apply { s.recentRoles.forEach { put(it.name) } })
        put("lastUpdatedMs", s.lastUpdatedMs)
    }

    private fun sessionFromJson(o: JSONObject): ElSessionProfile = ElSessionProfile(
        recentTracks = o.optJSONArray("recentTracks")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val t = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = t.optString("trackId", "").takeIf(String::isNotBlank) ?: return@mapNotNull null
                ElSessionTrack(
                    trackId = id,
                    artistKeys = stringSet(t.optJSONArray("artistKeys")).toList(),
                    genres = floatMap(t.optJSONObject("genres")),
                    energy = t.optDouble("energy", Double.NaN).takeIf { it.isFinite() }?.toFloat(),
                    sonic = t.optJSONObject("sonic")?.let(::sonicFromJson) ?: ElSonicProfile(),
                    role = t.optString("role", "").takeIf(String::isNotBlank)?.let { runCatching { ElTrackRole.valueOf(it) }.getOrNull() },
                    discoveryKind = t.optString("discoveryKind", "").takeIf(String::isNotBlank)?.let { runCatching { ElDiscoveryKind.valueOf(it) }.getOrNull() },
                    fromEl = t.optBoolean("fromEl", false),
                    playedAtMs = t.optLong("playedAtMs", 0L),
                )
            }
        }.orEmpty(),
        recentTrackIds = stringSet(o.optJSONArray("recentTrackIds")).toList(),
        recentArtistKeys = stringSet(o.optJSONArray("recentArtistKeys")).toList(),
        recentSkips = stringSet(o.optJSONArray("recentSkips")).toList(),
        recentLikes = stringSet(o.optJSONArray("recentLikes")).toList(),
        recentDislikes = stringSet(o.optJSONArray("recentDislikes")).toList(),
        recentDiscoveries = stringSet(o.optJSONArray("recentDiscoveries")).toList(),
        directionGenres = floatMap(o.optJSONObject("directionGenres")),
        energy = o.optDouble("energy", Double.NaN).takeIf { it.isFinite() }?.toFloat(),
        explorationTendency = o.optDouble("explorationTendency", 0.0).toFloat(),
        tracksPlayed = o.optInt("tracksPlayed", 0),
        tracksSinceFavouriteAnchor = o.optInt("tracksSinceFavouriteAnchor", 0),
        recentRoles = o.optJSONArray("recentRoles")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> runCatching { ElTrackRole.valueOf(arr.optString(i)) }.getOrNull() }
        }.orEmpty(),
        lastUpdatedMs = o.optLong("lastUpdatedMs", 0L),
    )

    private fun queueToJson(q: ElQueueState): JSONObject = JSONObject().apply {
        q.current?.let { put("current", trackToJson(it)) }
        put("elUpcoming", JSONArray().apply { q.elUpcoming.forEach { put(entryToJson(it)) } })
        put("manualUpcoming", JSONArray().apply { q.manualUpcoming.forEach { put(entryToJson(it)) } })
    }

    private fun queueFromJson(o: JSONObject): ElQueueState = ElQueueState(
        current = o.optJSONObject("current")?.let(::trackFromJson),
        elUpcoming = entriesFromJson(o.optJSONArray("elUpcoming")),
        manualUpcoming = entriesFromJson(o.optJSONArray("manualUpcoming")),
    )

    private fun entryToJson(e: ElQueueEntry): JSONObject = JSONObject().apply {
        put("track", trackToJson(e.track))
        put("source", e.source.name)
        e.role?.let { put("role", it.name) }
        e.discoveryKind?.let { put("discoveryKind", it.name) }
        put("score", e.score.toDouble())
        put("reason", e.reason)
        put("insertedAtMs", e.insertedAtMs)
    }

    private fun entriesFromJson(arr: JSONArray?): List<ElQueueEntry> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val track = o.optJSONObject("track")?.let(::trackFromJson) ?: return@mapNotNull null
            ElQueueEntry(
                track = track,
                source = runCatching { ElQueueSource.valueOf(o.optString("source", ElQueueSource.EL.name)) }.getOrDefault(ElQueueSource.EL),
                role = o.optString("role", "").takeIf(String::isNotBlank)?.let { runCatching { ElTrackRole.valueOf(it) }.getOrNull() },
                discoveryKind = o.optString("discoveryKind", "").takeIf(String::isNotBlank)?.let { runCatching { ElDiscoveryKind.valueOf(it) }.getOrNull() },
                score = o.optDouble("score", 0.0).toFloat(),
                reason = o.optString("reason", ""),
                insertedAtMs = o.optLong("insertedAtMs", 0L),
            )
        }
    }

    private fun trackToJson(t: ElTrack): JSONObject = JSONObject().apply {
        put("id", t.id)
        put("title", t.title)
        put("artist", t.artist)
        put("artistIds", strings(t.artistIds))
        put("album", t.album)
        put("coverUrl", t.coverUrl)
        put("durationMs", t.durationMs)
        put("source", t.source.name)
        put("playable", t.playable)
        put("isFavourite", t.isFavourite)
        put("known", t.known)
        put("playCount", t.playCount)
        put("lastPlayedAtMs", t.lastPlayedAtMs)
        put("isPreviouslyDiscovered", t.isPreviouslyDiscovered)
        put("isLocal", t.isLocal)
        put("playbackUrl", t.playbackUrl)
        put("songsRowId", t.songsRowId)
        put("sonic", sonicToJson(t.sonic))
    }

    private fun trackFromJson(o: JSONObject): ElTrack? {
        val id = o.optString("id", "").takeIf(String::isNotBlank) ?: return null
        return ElTrack(
            id = id,
            title = o.optString("title", ""),
            artist = o.optString("artist", ""),
            artistIds = stringSet(o.optJSONArray("artistIds")).toList(),
            album = o.optString("album", ""),
            coverUrl = o.optString("coverUrl", ""),
            durationMs = o.optLong("durationMs", 0L),
            sonic = o.optJSONObject("sonic")?.let(::sonicFromJson) ?: ElSonicProfile(),
            source = runCatching { ElCandidateSource.valueOf(o.optString("source", ElCandidateSource.CATALOG.name)) }.getOrDefault(ElCandidateSource.CATALOG),
            playable = o.optBoolean("playable", true),
            isFavourite = o.optBoolean("isFavourite", false),
            known = o.optBoolean("known", false),
            playCount = o.optInt("playCount", 0),
            lastPlayedAtMs = o.optLong("lastPlayedAtMs", 0L),
            isPreviouslyDiscovered = o.optBoolean("isPreviouslyDiscovered", false),
            isLocal = o.optBoolean("isLocal", false),
            playbackUrl = o.optString("playbackUrl", ""),
            songsRowId = o.optInt("songsRowId", 0),
        )
    }

    private fun sonicToJson(s: ElSonicProfile): JSONObject = JSONObject().apply {
        put("bpm", s.bpm.bpm?.toDouble() ?: JSONObject.NULL)
        put("bpmConfidence", s.bpm.confidence.toDouble())
        put("bpmSource", s.bpm.source.name)
        s.camelot?.let { put("camelot", it) }
        s.energy?.let { put("energy", it.toDouble()) }
        put("mood", floats(s.mood))
        put("genre", floats(s.genre))
        put("instrumentation", strings(s.instrumentation))
        put("vocal", floats(s.vocal))
        put("rhythm", floats(s.rhythm))
        put("production", floats(s.production))
    }

    private fun sonicFromJson(o: JSONObject): ElSonicProfile = ElSonicProfile(
        bpm = ElBpmInfo(
            bpm = o.optDouble("bpm", Double.NaN).takeIf { it.isFinite() && it > 0.0 }?.toFloat(),
            confidence = o.optDouble("bpmConfidence", 0.0).toFloat().coerceIn(0f, 1f),
            source = runCatching { ElBpmSource.valueOf(o.optString("bpmSource", ElBpmSource.UNAVAILABLE.name)) }.getOrDefault(ElBpmSource.UNAVAILABLE),
        ),
        camelot = o.optString("camelot", "").takeIf(String::isNotBlank),
        energy = o.optDouble("energy", Double.NaN).takeIf { it.isFinite() }?.toFloat()?.coerceIn(0f, 1f),
        mood = floatMap(o.optJSONObject("mood")),
        genre = floatMap(o.optJSONObject("genre")),
        instrumentation = stringSet(o.optJSONArray("instrumentation")),
        vocal = floatMap(o.optJSONObject("vocal")),
        rhythm = floatMap(o.optJSONObject("rhythm")),
        production = floatMap(o.optJSONObject("production")),
    )

    private fun strings(values: Iterable<String>): JSONArray = JSONArray().apply { values.forEach { put(it) } }

    private fun floats(map: Map<String, Float>): JSONObject = JSONObject().apply {
        map.forEach { (k, v) -> if (v.isFinite()) put(k, v.toDouble()) }
    }

    private fun ints(map: Map<String, Int>): JSONObject = JSONObject().apply {
        map.forEach { (k, v) -> put(k, v) }
    }

    private fun stringSet(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val v = arr.optString(i)
            if (v.isNotBlank()) out += v
        }
        return out
    }

    private fun floatMap(o: JSONObject?): Map<String, Float> {
        if (o == null) return emptyMap()
        val out = LinkedHashMap<String, Float>()
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = o.optDouble(k, Double.NaN)
            if (v.isFinite()) out[k] = v.toFloat()
        }
        return out
    }

    private fun intMap(o: JSONObject?): Map<String, Int> {
        if (o == null) return emptyMap()
        val out = LinkedHashMap<String, Int>()
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = o.optInt(k, 0)
        }
        return out
    }
}
