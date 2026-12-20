/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data

import android.content.Context
import android.net.Uri
import app.ensemble.zeekvoice.ZeekSpeechController
import com.music.spotui.zeek.CustomVibeStore
import com.music.spotui.zeek.ZeekFeedbackStore
import com.music.spotui.zeek.ZeekTempoPrefs
import com.music.spotui.zeek.ZeekTimeAware
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Exports and imports portable Ensemble user preferences as a single versioned JSON file.
 * Strictly excludes account tokens, cookies, API keys, passwords, and downloaded media.
 */
object EnsembleBackup {
    private const val SCHEMA_VERSION = 1
    private const val MAX_BACKUP_BYTES = 2 * 1024 * 1024
    private val ALLOWED_UI_PREFS = setOf("clear_media_on_new_session", "amoled_theme", "look_mode")

    data class ImportSummary(val sectionsRestored: Int)

    fun buildJson(context: Context): JSONObject {
        val app = context.applicationContext
        val root = JSONObject()
        root.put("schemaVersion", SCHEMA_VERSION)
        root.put("exportedAtMs", System.currentTimeMillis())

        // 1. Custom Zeek vibes
        root.put("customVibes", CustomVibeStore.exportJson())

        // 2. Zeek taste history (IDs only)
        val fb = ZeekFeedbackStore(app).snapshot()
        root.put(
            "zeekTaste",
            JSONObject().apply {
                put("likedTracks", JSONArray(fb.likedTracks.toList()))
                put("dislikedTracks", JSONArray(fb.dislikedTracks.toList()))
                put("likedArtists", JSONArray(fb.likedArtists.toList()))
                put("dislikedArtists", JSONArray(fb.dislikedArtists.toList()))
                put("likedGenres", JSONArray(fb.likedGenres.toList()))
                put("dislikedGenres", JSONArray(fb.dislikedGenres.toList()))
            },
        )

        // 3. Zeek voice studio settings (no recordings)
        ZeekSpeechController.get(app).let { root.put("voiceStudio", it.repository.exportJson()) }

        // 4. Zeek tempo & time-aware prefs (excludes user SonoVault API key for safety)
        root.put(
            "zeekPrefs",
            JSONObject().apply {
                put("tempoEnabled", ZeekTempoPrefs.enabled)
                put("tempoRange", ZeekTempoPrefs.range)
                put("halfDouble", ZeekTempoPrefs.halfDouble)
                put("homeHintEnabled", ZeekTimeAware.enabled.value)
            },
        )

        // 5. Radio favorites JSON file if present
        val radioFile = File(app.filesDir, "radio_favorites.json")
        if (radioFile.isFile) {
            runCatching { root.put("radioFavorites", JSONObject(radioFile.readText())) }
        }

        // 6. Selected non-sensitive app preferences
        val prefs = app.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE)
        val uiPrefs = JSONObject()
        ALLOWED_UI_PREFS.forEach { key ->
            prefs.all[key]?.let { uiPrefs.put(key, it) }
        }
        if (uiPrefs.length() > 0) root.put("appUiPrefs", uiPrefs)
        return root
    }

    suspend fun exportToUri(context: Context, uri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJson(context).toString(2)
            // Truncate when overwriting an existing longer document on Android 10+.
            val stream = context.contentResolver.openOutputStream(uri, "wt")
                ?: throw IllegalStateException("Could not open destination file")
            stream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        }
    }

    suspend fun importFromUri(context: Context, uri: Uri): Result<ImportSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Could not open backup file")
            val text = stream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_BACKUP_BYTES) {
                        throw IllegalArgumentException("Backup file is too large (max ${MAX_BACKUP_BYTES / (1024 * 1024)} MB).")
                    }
                    out.write(buf, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }
            val json = JSONObject(text)
            val version = json.optInt("schemaVersion", 0)
            if (version !in 1..SCHEMA_VERSION) {
                throw IllegalArgumentException("Unsupported backup schema version ($version).")
            }
            applyJson(context, json)
        }
    }

    internal fun applyJson(context: Context, root: JSONObject): ImportSummary {
        val app = context.applicationContext
        var count = 0

        root.optJSONArray("customVibes")?.let { arr ->
            CustomVibeStore.importJson(arr, merge = true)
            count++
        }

        root.optJSONObject("zeekTaste")?.let { taste ->
            ZeekFeedbackStore(app).importBulk(
                likedTracks = taste.optStringList("likedTracks"),
                dislikedTracks = taste.optStringList("dislikedTracks"),
                likedArtists = taste.optStringList("likedArtists"),
                dislikedArtists = taste.optStringList("dislikedArtists"),
                likedGenres = taste.optStringList("likedGenres"),
                dislikedGenres = taste.optStringList("dislikedGenres"),
            )
            count++
        }

        root.optJSONObject("voiceStudio")?.let { voice ->
            ZeekSpeechController.get(app).repository.importJson(voice)
            count++
        }

        root.optJSONObject("zeekPrefs")?.let { zp ->
            if (zp.has("tempoEnabled")) ZeekTempoPrefs.setEnabled(zp.optBoolean("tempoEnabled", ZeekTempoPrefs.enabled))
            if (zp.has("tempoRange")) {
                val idx = zp.optInt("tempoRange", ZeekTempoPrefs.range)
                com.music.spotui.zeek.TempoRange.entries.getOrNull(idx)?.let(ZeekTempoPrefs::setRange)
            }
            if (zp.has("halfDouble")) ZeekTempoPrefs.setHalfDouble(zp.optBoolean("halfDouble", ZeekTempoPrefs.halfDouble))
            if (zp.has("homeHintEnabled")) ZeekTimeAware.setEnabled(zp.optBoolean("homeHintEnabled", true))
            count++
        }

        root.optJSONObject("radioFavorites")?.let { rf ->
            val ok = runCatching {
                com.music.spotui.radio.RadioFavoritesStore.importJson(app, rf.toString())
            }.isSuccess
            if (ok) count++
        }

        root.optJSONObject("appUiPrefs")?.let { ui ->
            val editor = app.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE).edit()
            ui.keys().forEach { key ->
                if (key !in ALLOWED_UI_PREFS) return@forEach
                when (val value = ui.opt(key)) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is String -> editor.putString(key, value)
                }
            }
            editor.apply()
            count++
        }

        return ImportSummary(count)
    }

    private fun JSONObject.optStringList(key: String): List<String> {
        val arr = optJSONArray(key) ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) arr.optString(i).takeIf(String::isNotBlank)?.let(::add)
        }
    }
}
