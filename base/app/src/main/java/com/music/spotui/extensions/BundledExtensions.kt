/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.extensions

import android.app.Application
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.Snapshot
import app.myspoti.host.android.AppLog
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Seeds the custom extensions bundled in `assets/extensions/<id>/` so they ship ready to use as
 * audio & download sources without manual zip installation.
 *
 * Respects user control: once a bundled `versionCode` has been recorded in `bundled_seeded.json`,
 * disabling or uninstalling that extension is never overridden on future launches. A manually
 * installed copy with a different `source` or equal/higher `versionCode` is also left untouched.
 */
internal object BundledExtensions {
    const val BUNDLED_SOURCE = "bundled"
    private const val ASSETS_ROOT = "extensions"
    private const val SEEDED_FILE = "bundled_seeded.json"

    /**
     * Only Quartz stays bundled as a lightweight fallback. Obsidian (`audio.hd.obsidian`) is now
     * hosted in `phronesis404-ai/ensemble-extensions` as a third-party extension and offered during
     * setup so it can be updated or removed independently of Ensemble.
     */
    val BUNDLED_IDS: List<String> = listOf(
        "io.github.prakha194.melzo.stream",
    )

    private val SeededJson = Json { ignoreUnknownKeys = true }
    private val SeededSerializer = MapSerializer(String.serializer(), Int.serializer())

    fun seedIfNeeded(application: Application) {
        val dir = Extensions.dir
        val seededFile = File(dir, SEEDED_FILE)
        val seeded = readSeeded(seededFile).toMutableMap()
        var seededDirty = false

        for (id in BUNDLED_IDS) {
            runCatching {
                val files = readAssetFolder(application, "$ASSETS_ROOT/$id")
                if (files.isEmpty()) return@runCatching
                val zip = ExtensionPackage.packFiles(files)
                val pkg = ExtensionPackage.read(zip)
                val targetVersion = pkg.manifest.versionCode
                if ((seeded[id] ?: 0) >= targetVersion) return@runCatching

                val existing = Extensions.registry.value.find(id)
                if (existing != null && (existing.source != BUNDLED_SOURCE || existing.versionCode >= targetVersion)) {
                    seeded[id] = targetVersion
                    seededDirty = true
                    return@runCatching
                }

                val folder = File(dir, id).apply { mkdirs() }
                val currentZip = File(folder, "package.zip")
                if (existing != null && currentZip.isFile && existing.sha256 != pkg.sha256) {
                    currentZip.copyTo(File(folder, "previous.zip"), overwrite = true)
                }
                Extensions.writeBytesAtomically(currentZip, zip)
                Extensions.packages[id] = pkg

                val entry = InstalledExtension(
                    id = id,
                    name = pkg.manifest.name,
                    version = pkg.manifest.version,
                    versionCode = targetVersion,
                    author = pkg.manifest.author,
                    sha256 = pkg.sha256,
                    granted = Grants.keys(pkg.manifest),
                    enabled = existing?.enabled ?: true,
                    disabledReason = null,
                    installedAt = existing?.installedAt ?: System.currentTimeMillis(),
                    source = BUNDLED_SOURCE,
                    origin = null,
                    accepted = Snapshot.of(pkg.manifest, null, pkg.script, null),
                    previous = if (existing != null && existing.sha256 != pkg.sha256) {
                        KeptVersion(existing.version, existing.versionCode, existing.sha256, existing.origin)
                    } else {
                        existing?.previous
                    },
                    declinedVersionCode = existing?.declinedVersionCode ?: 0,
                    lastCheck = existing?.lastCheck ?: 0,
                )

                Extensions.update { r ->
                    val withNotice = r.copy(noticeAccepted = r.noticeAccepted + id)
                    val updated = withNotice.put(entry)
                    if (existing == null) updated.firstOnInstall(id, pkg.manifest) else updated
                }
                Extensions.log(
                    id,
                    if (existing == null) "bundled ${pkg.manifest.version} installed as default source"
                    else "bundled update ${existing.version} -> ${pkg.manifest.version}",
                )
                seeded[id] = targetVersion
                seededDirty = true
            }.onFailure { err ->
                AppLog.d("ext bundled $id: failed to seed: ${err.message ?: err}")
            }
        }

        if (seededDirty) {
            runCatching {
                dir.mkdirs()
                writeAtomically(seededFile, SeededJson.encodeToString(SeededSerializer, seeded))
            }.onFailure { err ->
                AppLog.d("ext bundled: could not persist $SEEDED_FILE: ${err.message ?: err}")
            }
        }
    }

    private fun readAssetFolder(application: Application, folderPath: String): Map<String, ByteArray> {
        val names = application.assets.list(folderPath)?.takeIf { it.isNotEmpty() } ?: return emptyMap()
        val out = LinkedHashMap<String, ByteArray>()
        for (name in names.sorted()) {
            val childPath = "$folderPath/$name"
            val bytes = runCatching { application.assets.open(childPath).use { it.readBytes() } }.getOrNull() ?: continue
            out[name] = bytes
        }
        return out
    }

    private fun readSeeded(file: File): Map<String, Int> = runCatching {
        if (!file.isFile) emptyMap()
        else SeededJson.decodeFromString(SeededSerializer, file.readText())
    }.getOrDefault(emptyMap())
}
