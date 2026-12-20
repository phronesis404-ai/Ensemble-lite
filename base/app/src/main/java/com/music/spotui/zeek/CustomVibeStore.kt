/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.Context
import app.myspoti.automix.DjVibeSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * On-device store for user-defined Zeek vibes (custom BPM/energy curves, discovery bias, genres).
 */
object CustomVibeStore {
    private const val PREFS = "zeek_custom_vibes"
    private const val KEY_LIST = "vibes_json"
    private const val KEY_ACTIVE_ID = "active_custom_id"

    private var prefs: android.content.SharedPreferences? = null

    private val _vibes = MutableStateFlow<List<DjVibeSpec>>(emptyList())
    val vibes: StateFlow<List<DjVibeSpec>> = _vibes.asStateFlow()

    private val _activeCustomId = MutableStateFlow<String?>(null)
    val activeCustomId: StateFlow<String?> = _activeCustomId.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _vibes.value = parseList(prefs?.getString(KEY_LIST, "[]").orEmpty())
        val savedId = prefs?.getString(KEY_ACTIVE_ID, null)?.takeIf(String::isNotBlank)
        _activeCustomId.value = savedId?.takeIf { id -> _vibes.value.any { it.id == id } }
    }

    fun activeCustomVibe(): DjVibeSpec? {
        val id = _activeCustomId.value ?: return null
        return _vibes.value.firstOrNull { it.id == id }
    }

    @Synchronized
    fun selectCustom(id: String?) {
        _activeCustomId.value = id?.takeIf { target -> _vibes.value.any { it.id == target } }
        prefs?.edit()?.putString(KEY_ACTIVE_ID, _activeCustomId.value.orEmpty())?.apply()
    }

    @Synchronized
    fun save(
        name: String,
        startBpm: Double,
        targetBpm: Double,
        startEnergy: Double,
        targetEnergy: Double,
        discoveryBias: Double = 0.0,
        focusGenresCsv: String = "",
        existingId: String? = null,
    ): DjVibeSpec {
        val id = existingId?.takeIf(String::isNotBlank) ?: "custom-${UUID.randomUUID().toString().take(8)}"
        val genres = focusGenresCsv.split(',').map { it.trim().lowercase() }.filter(String::isNotBlank).toSet()
        val spec = DjVibeSpec(
            id = id,
            displayName = name.trim().ifBlank { "Custom Vibe" }.take(28),
            startEnergy = startEnergy.coerceIn(0.0, 1.0),
            targetEnergy = targetEnergy.coerceIn(0.0, 1.0),
            startBpm = startBpm.coerceIn(65.0, 185.0),
            targetBpm = targetBpm.coerceIn(65.0, 185.0),
            discoveryBias = discoveryBias.coerceIn(-0.5, 0.5),
            focusGenres = genres,
        )
        val updated = _vibes.value.filterNot { it.id == id } + spec
        _vibes.value = updated
        persist(updated)
        return spec
    }

    @Synchronized
    fun delete(id: String) {
        val updated = _vibes.value.filterNot { it.id == id }
        _vibes.value = updated
        if (_activeCustomId.value == id) selectCustom(null)
        persist(updated)
    }

    fun exportJson(): JSONArray = toJsonArray(_vibes.value)

    @Synchronized
    fun importJson(array: JSONArray, merge: Boolean = true) {
        val incoming = parseList(array.toString())
        val updated = if (merge) {
            val byId = LinkedHashMap<String, DjVibeSpec>()
            _vibes.value.forEach { byId[it.id] = it }
            incoming.forEach { byId[it.id] = it }
            byId.values.toList()
        } else {
            incoming
        }
        _vibes.value = updated
        persist(updated)
    }

    private fun persist(list: List<DjVibeSpec>) {
        prefs?.edit()?.putString(KEY_LIST, toJsonArray(list).toString())?.apply()
    }

    internal fun toJsonArray(list: List<DjVibeSpec>): JSONArray = JSONArray().apply {
        list.forEach { v ->
            put(
                JSONObject().apply {
                    put("id", v.id)
                    put("displayName", v.displayName)
                    put("startEnergy", v.startEnergy)
                    put("targetEnergy", v.targetEnergy)
                    put("startBpm", v.startBpm)
                    put("targetBpm", v.targetBpm)
                    put("discoveryBias", v.discoveryBias)
                    put("focusGenres", JSONArray(v.focusGenres.toList()))
                },
            )
        }
    }

    internal fun parseList(raw: String): List<DjVibeSpec> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").takeIf(String::isNotBlank) ?: continue
                val genres = mutableSetOf<String>()
                obj.optJSONArray("focusGenres")?.let { ga ->
                    for (j in 0 until ga.length()) ga.optString(j).takeIf(String::isNotBlank)?.let(genres::add)
                }
                add(
                    DjVibeSpec(
                        id = id,
                        displayName = obj.optString("displayName", "Custom Vibe").take(28),
                        startEnergy = obj.optDouble("startEnergy", 0.5).coerceIn(0.0, 1.0),
                        targetEnergy = obj.optDouble("targetEnergy", 0.5).coerceIn(0.0, 1.0),
                        startBpm = obj.optDouble("startBpm", 110.0).coerceIn(65.0, 185.0),
                        targetBpm = obj.optDouble("targetBpm", 110.0).coerceIn(65.0, 185.0),
                        discoveryBias = obj.optDouble("discoveryBias", 0.0).coerceIn(-0.5, 0.5),
                        focusGenres = genres,
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())
}
