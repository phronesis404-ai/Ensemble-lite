/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

import android.content.Context
import com.music.spotui.data.writeTextSafely
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local-first atomic storage for YouRadio state under `filesDir/youradio/`.
 * Reuses Ensemble's [writeTextSafely] so power loss or crashes never corrupt user taste or stations.
 */
class YouRadioStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "youradio").apply { mkdirs() }
    private val profileFile = File(dir, "profile.json")
    private val configsFile = File(dir, "station_configs.json")
    private val overlaysFile = File(dir, "station_overlays.json")
    private val feedbackFile = File(dir, "station_feedback.json")
    private val eventsFile = File(dir, "events.json")
    private val sessionFile = File(dir, "session.json")

    fun loadProfile(): UserTasteProfile = readJsonObject(profileFile)?.let(UserTasteProfile::fromJson)
        ?: UserTasteProfile()

    fun saveProfile(profile: UserTasteProfile) = runCatching {
        writeTextSafely(profileFile, profile.toJson().toString(), sync = false)
    }

    fun loadConfigs(): Map<StationType, StationConfig> {
        val obj = readJsonObject(configsFile) ?: return emptyMap()
        return StationType.entries.mapNotNull { type ->
            obj.optJSONObject(type.name)?.let { type to StationConfig.fromJson(it) }
        }.toMap()
    }

    fun saveConfigs(configs: Map<StationType, StationConfig>) = runCatching {
        val obj = JSONObject()
        configs.forEach { (type, cfg) -> obj.put(type.name, cfg.toJson()) }
        writeTextSafely(configsFile, obj.toString(), sync = false)
    }

    fun loadOverlays(): Map<String, StationTasteOverlay> {
        val obj = readJsonObject(overlaysFile) ?: return emptyMap()
        val out = LinkedHashMap<String, StationTasteOverlay>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            obj.optJSONObject(k)?.let { out[k] = StationTasteOverlay.fromJson(it) }
        }
        return out
    }

    fun saveOverlays(overlays: Map<String, StationTasteOverlay>) = runCatching {
        val obj = JSONObject()
        overlays.forEach { (id, overlay) -> obj.put(id, overlay.toJson()) }
        writeTextSafely(overlaysFile, obj.toString(), sync = false)
    }

    fun loadFeedback(): List<StationFeedbackEntry> {
        val arr = readJsonArray(feedbackFile) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(StationFeedbackEntry::fromJson) }
    }

    fun saveFeedback(entries: List<StationFeedbackEntry>) = runCatching {
        val arr = JSONArray()
        entries.takeLast(MAX_FEEDBACK_ENTRIES).forEach { arr.put(it.toJson()) }
        writeTextSafely(feedbackFile, arr.toString(), sync = false)
    }

    fun loadEvents(): List<ListeningEvent> {
        val arr = readJsonArray(eventsFile) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(ListeningEvent::fromJson) }
    }

    fun saveEvents(events: List<ListeningEvent>) = runCatching {
        val arr = JSONArray()
        events.takeLast(ListeningEventTracker.DEFAULT_MAX_EVENTS).forEach { arr.put(it.toJson()) }
        writeTextSafely(eventsFile, arr.toString(), sync = false)
    }

    fun loadSession(): RadioSession? = readJsonObject(sessionFile)?.let(RadioSession::fromJson)

    fun saveSession(session: RadioSession) = runCatching {
        writeTextSafely(sessionFile, session.toJson().toString(), sync = false)
    }

    private fun readJsonObject(file: File): JSONObject? = runCatching {
        if (!file.isFile) return null
        JSONObject(file.readText())
    }.getOrNull()

    private fun readJsonArray(file: File): JSONArray? = runCatching {
        if (!file.isFile) return null
        JSONArray(file.readText())
    }.getOrNull()

    companion object {
        private const val MAX_FEEDBACK_ENTRIES = 800
    }
}
