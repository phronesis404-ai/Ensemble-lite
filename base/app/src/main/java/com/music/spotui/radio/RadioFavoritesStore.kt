package com.music.spotui.radio

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A saved station, with when it was saved (the order the favorites show in). */
data class RadioFavorite(val station: RadioStation, val addedAt: Long)

/**
 * Stations saved as favorites, kept on this phone only (radio-browser.info has no account to
 * sync them to). Same JSON-file-on-disk pattern as [com.music.spotui.data.local.LocalPlaylists].
 */
object RadioFavoritesStore {
    private const val VERSION = 1
    private var file: File? = null
    private val lock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val mainHandler by lazy { runCatching { Handler(Looper.getMainLooper()) }.getOrNull() }
    private var started = false

    /** stationUuid → the station, as it was when favorited (the directory's own copy may change). */
    val favorites: SnapshotStateMap<String, RadioFavorite> = mutableStateMapOf()

    fun init(context: Context) {
        if (started) return
        started = true
        val f = File(context.applicationContext.filesDir, "radio_favorites.json")
        ioScope.launch { load(f) }
    }

    /** The favorites become [f]'s, and every change is saved to it from then on; [init] does it off the main thread. */
    internal fun load(f: File) {
        val parsed = synchronized(lock) {
            file = f
            if (f.exists()) runCatching { parseFavorites(f.readText()) }.getOrNull().orEmpty() else emptyMap()
        }
        applySnapshotOnMain(parsed)
    }

    /** Validates and re-serializes backup JSON, updates in-memory state first, then writes atomically in FIFO order. */
    fun importJson(context: Context, text: String) {
        val parsed = runCatching { parseFavoritesStrict(text) }
            .getOrElse { throw IllegalArgumentException("Invalid radio favorites backup.", it) }
        val sanitized = serializeFavorites(parsed.values)
        val f = synchronized(lock) { file ?: File(context.applicationContext.filesDir, "radio_favorites.json").also { file = it } }
        val main = runCatching { Looper.getMainLooper() }.getOrNull()
        val handler = if (main != null) mainHandler else null
        if (main == null || runCatching { Looper.myLooper() }.getOrNull() == main || handler == null) {
            synchronized(lock) {
                favorites.clear()
                favorites.putAll(parsed)
            }
            if (main == null) {
                synchronized(lock) { writeAtomically(f, sanitized) }
            } else {
                ioScope.launch { synchronized(lock) { writeAtomically(f, sanitized) } }
            }
        } else {
            val latch = java.util.concurrent.CountDownLatch(1)
            val posted = handler.post {
                try {
                    synchronized(lock) {
                        favorites.clear()
                        favorites.putAll(parsed)
                    }
                    // Queue write inside the Main block so no tap can sneak in between update and enqueue.
                    ioScope.launch { synchronized(lock) { writeAtomically(f, sanitized) } }
                } finally {
                    latch.countDown()
                }
            }
            if (posted) {
                latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
    }

    fun isFavorite(stationUuid: String): Boolean = favorites.containsKey(stationUuid)

    fun toggle(station: RadioStation) {
        if (favorites.containsKey(station.stationUuid)) remove(station.stationUuid) else add(station)
    }

    /** A station this app cannot play (see [RadioBrowserApi.playable]) is not kept. */
    fun add(station: RadioStation, now: Long = System.currentTimeMillis()) {
        if (!RadioBrowserApi.playable(station.streamUrl)) return
        update { favorites[station.stationUuid] = RadioFavorite(station, now) }
    }

    fun remove(stationUuid: String) = update { favorites.remove(stationUuid) }

    /** Newest-added first (a SnapshotStateMap keeps no insertion order, so by when each was saved). */
    fun list(): List<RadioStation> = favorites.values.sortedByDescending { it.addedAt }.map { it.station }

    private fun applySnapshotOnMain(parsed: Map<String, RadioFavorite>, await: Boolean = false) {
        val main = runCatching { Looper.getMainLooper() }.getOrNull()
        if (main == null || runCatching { Looper.myLooper() }.getOrNull() == main) {
            favorites.clear()
            favorites.putAll(parsed)
            return
        }
        val handler = mainHandler
        if (handler == null) {
            favorites.clear()
            favorites.putAll(parsed)
            return
        }
        if (await) {
            val latch = java.util.concurrent.CountDownLatch(1)
            val posted = handler.post {
                try {
                    favorites.clear()
                    favorites.putAll(parsed)
                } finally {
                    latch.countDown()
                }
            }
            if (posted) {
                latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
            }
        } else {
            handler.post {
                favorites.clear()
                favorites.putAll(parsed)
            }
        }
    }

    private fun writeAtomically(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        runCatching {
            tmp.writeText(text)
            java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun update(change: () -> Unit) {
        val snapshotJson: String
        val targetFile: File?
        synchronized(lock) {
            change()
            targetFile = file
            snapshotJson = write()
        }
        val f = targetFile ?: return
        val hasAndroidLooper = runCatching { Looper.getMainLooper() }.getOrNull() != null
        if (!hasAndroidLooper) {
            synchronized(lock) { writeAtomically(f, snapshotJson) }
        } else {
            ioScope.launch {
                synchronized(lock) { writeAtomically(f, snapshotJson) }
            }
        }
    }

    private fun favoriteJson(fav: RadioFavorite) = fav.station.let { s ->
        JSONObject()
            .put("uuid", s.stationUuid).put("name", s.name).put("url", s.streamUrl).put("homepage", s.homepage)
            .put("favicon", s.favicon).put("tags", JSONArray(s.tags)).put("country", s.country)
            .put("countrycode", s.countryCode).put("language", s.language).put("codec", s.codec)
            .put("bitrate", s.bitrateKbps).put("votes", s.votes).put("clicks", s.clickCount).put("ok", s.lastCheckOk).put("hls", s.hls)
            .put("added", fav.addedAt)
    }

    private fun favoriteOf(o: JSONObject): RadioFavorite {
        val tags = o.optJSONArray("tags")
        val station = RadioStation(
            stationUuid = o.getString("uuid"), name = o.optString("name"), streamUrl = o.optString("url"),
            homepage = o.optString("homepage"), favicon = o.optString("favicon"),
            tags = (0 until (tags?.length() ?: 0)).map { tags!!.getString(it) },
            country = o.optString("country"), countryCode = o.optString("countrycode"),
            language = o.optString("language"), codec = o.optString("codec"),
            bitrateKbps = o.optInt("bitrate"), votes = o.optInt("votes"), clickCount = o.optInt("clicks"),
            lastCheckOk = o.optBoolean("ok", true),
            hls = o.optBoolean("hls") || RadioBrowserApi.looksHls(o.optString("url")),
        )
        return RadioFavorite(station, o.optLong("added"))
    }

    internal fun write(): String = serializeFavorites(favorites.values)

    private fun serializeFavorites(items: Collection<RadioFavorite>): String {
        val arr = JSONArray()
        items.forEach { arr.put(favoriteJson(it)) }
        return JSONObject().put("version", VERSION).put("favorites", arr).toString()
    }

    private fun parseFavoritesStrict(text: String): Map<String, RadioFavorite> {
        val o = JSONObject(text)
        require(o.optInt("version") == VERSION) { "Unsupported radio favorites version." }
        val arr = o.optJSONArray("favorites") ?: JSONArray()
        val out = LinkedHashMap<String, RadioFavorite>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            runCatching { favoriteOf(obj) }.getOrNull()
                ?.takeIf { RadioBrowserApi.playable(it.station.streamUrl) }
                ?.let { out[it.station.stationUuid] = it }
        }
        return out
    }

    private fun parseFavorites(text: String): Map<String, RadioFavorite> =
        runCatching { parseFavoritesStrict(text) }.getOrDefault(emptyMap())

    /** Adds the favorites of [text]; one that is unreadable or no longer playable is left out. */
    internal fun read(text: String) {
        favorites.putAll(parseFavorites(text))
    }
}
