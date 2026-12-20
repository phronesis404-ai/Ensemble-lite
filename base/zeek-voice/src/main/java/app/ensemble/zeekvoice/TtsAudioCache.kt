/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Disk-backed LRU audio cache with in-flight request deduplication.
 *
 * Strictly bounded for low-RAM (2 GB) devices: audio bytes live on disk in [cacheDir],
 * never retained in heap memory across requests.
 */
class TtsAudioCache(
    private val cacheDir: File,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
) {
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Result<TtsAudioFile>>>()

    /**
     * Returns a cached [TtsAudioFile] if present and valid, deduplicates concurrent identical
     * requests, or executes [producer] into an atomic temp file and promotes it on success.
     */
    suspend fun getOrSynthesize(
        provider: TtsProvider,
        cacheKey: String,
        extension: String,
        producer: suspend (File) -> Result<TtsAudioFile>,
    ): Result<TtsAudioFile> {
        val safeExt = extension.lowercase().replace(Regex("[^a-z0-9]"), "").ifBlank { "mp3" }
        val entryName = "$cacheKey.$safeExt"
        val finalFile = File(cacheDir, entryName)

        readCached(finalFile, provider, safeExt)?.let { return Result.success(it) }

        val newDeferred = CompletableDeferred<Result<TtsAudioFile>>()
        val existing = inFlight.putIfAbsent(entryName, newDeferred)
        if (existing != null) {
            return existing.await()
        }

        return try {
            readCached(finalFile, provider, safeExt)?.let {
                val hit = Result.success(it)
                newDeferred.complete(hit)
                return hit
            }
            val result = withContext(Dispatchers.IO) {
                cacheDir.mkdirs()
                val tmp = File(cacheDir, "$entryName.${System.nanoTime()}.tmp")
                try {
                    val produced = producer(tmp)
                    produced.fold(
                        onSuccess = { artifact ->
                            val size = tmp.length()
                            if (!tmp.exists() || size <= 0L) {
                                tmp.delete()
                                Result.failure(
                                    TtsProviderException(
                                        "${provider.displayName} returned empty audio.",
                                        provider = provider,
                                    ),
                                )
                            } else if (size > maxFileBytes) {
                                tmp.delete()
                                Result.failure(
                                    TtsProviderException(
                                        "${provider.displayName} audio exceeded ${maxFileBytes / 1024} KB limit.",
                                        provider = provider,
                                    ),
                                )
                            } else {
                                val producedExt = artifact.format.lowercase().replace(Regex("[^a-z0-9]"), "")
                                if (producedExt.isNotEmpty() && producedExt != safeExt) {
                                    tmp.delete()
                                    Result.failure(
                                        TtsProviderException(
                                            "${provider.displayName} returned .$producedExt audio when .$safeExt was expected.",
                                            provider = provider,
                                            errorCode = "format_mismatch",
                                        ),
                                    )
                                } else {
                                    if (finalFile.exists()) finalFile.delete()
                                    val moved = tmp.renameTo(finalFile)
                                    if (!moved) {
                                        tmp.copyTo(finalFile, overwrite = true)
                                        tmp.delete()
                                    }
                                    finalFile.setLastModified(System.currentTimeMillis())
                                    evictIfNeeded(keepFile = finalFile)
                                    Result.success(
                                        artifact.copy(
                                            file = finalFile,
                                            format = producedExt.ifBlank { safeExt },
                                            provider = provider,
                                            fromCache = false,
                                        ),
                                    )
                                }
                            }
                        },
                        onFailure = { err ->
                            tmp.delete()
                            Result.failure(err)
                        },
                    )
                } catch (t: Throwable) {
                    tmp.delete()
                    throw t
                }
            }
            newDeferred.complete(result)
            result
        } catch (t: Throwable) {
            newDeferred.complete(Result.failure(t))
            throw t
        } finally {
            inFlight.remove(entryName, newDeferred)
        }
    }

    private fun readCached(file: File, provider: TtsProvider, ext: String): TtsAudioFile? {
        if (!file.exists()) return null
        val len = file.length()
        if (len <= 0L || len > maxFileBytes) {
            file.delete()
            return null
        }
        file.setLastModified(System.currentTimeMillis())
        return TtsAudioFile(file = file, format = ext, provider = provider, fromCache = true)
    }

    /** Total bytes currently occupied by completed cache entries. */
    fun sizeBytes(): Long {
        if (!cacheDir.exists()) return 0L
        return cacheDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.sumOf { it.length() }
            ?: 0L
    }

    /** Deletes a single cached file (e.g. after a playback error) if it resides inside [cacheDir]. */
    fun evict(file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        val inside = runCatching { file.canonicalFile.parentFile == cacheDir.canonicalFile }.getOrDefault(false)
        return if (inside) file.delete() else false
    }

    /** Deletes all cached audio files and stale temp files. */
    fun clear() {
        if (!cacheDir.exists()) return
        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile) file.delete()
        }
    }

    /** Evicts least-recently-used files when entry count or total bytes exceed configured limits. */
    fun evictIfNeeded(keepFile: File? = null) {
        if (!cacheDir.exists()) return
        val files = cacheDir.listFiles()?.filter { it.isFile } ?: return
        // Clean stray temp files older than 5 minutes.
        val staleCutoff = System.currentTimeMillis() - STALE_TMP_MS
        files.filter { it.name.endsWith(".tmp") && it.lastModified() < staleCutoff }
            .forEach { it.delete() }

        val entries = files
            .filter { !it.name.endsWith(".tmp") }
            .sortedBy { it.lastModified() }
            .toMutableList()
        var total = entries.sumOf { it.length() }
        while (entries.isNotEmpty() && (entries.size > maxEntries || total > maxTotalBytes)) {
            val victim = entries.firstOrNull { it.absolutePath != keepFile?.absolutePath } ?: break
            entries.remove(victim)
            total -= victim.length()
            victim.delete()
        }
    }

    companion object {
        const val DEFAULT_MAX_TOTAL_BYTES = 16L * 1024L * 1024L // 16 MB
        const val DEFAULT_MAX_ENTRIES = 64
        const val DEFAULT_MAX_FILE_BYTES = 2L * 1024L * 1024L // 2 MB
        private const val STALE_TMP_MS = 5L * 60L * 1000L
    }
}
