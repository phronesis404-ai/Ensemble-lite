package com.music.spotui.data.local

import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.MixedPlaylistQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Outcome of a user-confirmed bulk local-file deletion after refreshing MediaStore and pruning references. */
data class LocalDeleteResult(
    val deletedCount: Int,
    val failedCount: Int,
    val cancelled: Boolean,
    val remainingTracks: List<LocalTrack>,
)

/** Next step required by the UI host while driving a [LocalFileDeleter.Session]. */
sealed interface LocalDeleteStep {
    data class NeedsIntent(val intentSender: IntentSender) : LocalDeleteStep
    data object ReadyToFinalize : LocalDeleteStep
}

/**
 * Deletes device audio files across Android's scoped-storage boundaries (API 29 through current):
 * - **API 30+ (Android 11+):** batches MediaStore URIs into a single [MediaStore.createDeleteRequest]
 *   system dialog via [IntentSender], deleting any non-MediaStore URIs (SAF/file) directly.
 * - **API 29 (Android 10):** deletes one by one via `ContentResolver.delete` / `DocumentsContract`,
 *   pausing to emit each [RecoverableSecurityException] `IntentSender` and retrying on approval.
 */
object LocalFileDeleter {

    fun isMediaStoreUri(uri: Uri): Boolean =
        uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY

    /** Stateful, sequential driver for a single user-confirmed deletion batch. */
    class Session(
        context: Context,
        val attempted: List<LocalTrack>,
    ) {
        private val appContext = context.applicationContext
        private val remaining = ArrayDeque<LocalTrack>()
        private var awaitingApi30Media = false
        private var awaitingApi29Track: LocalTrack? = null
        private var started = false
        var cancelled: Boolean = false
            private set

        suspend fun start(): LocalDeleteStep = withContext(Dispatchers.IO) {
            if (started || attempted.isEmpty()) return@withContext LocalDeleteStep.ReadyToFinalize
            started = true
            val mediaTracks = attempted.filter { isMediaStoreUri(it.uri) }
            val otherTracks = attempted.filterNot { isMediaStoreUri(it.uri) }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mediaTracks.isNotEmpty()) {
                val uris = mediaTracks.map { it.uri }
                val pending = runCatching {
                    MediaStore.createDeleteRequest(appContext.contentResolver, uris)
                }.getOrNull()
                if (pending != null) {
                    awaitingApi30Media = true
                    remaining.addAll(otherTracks)
                    return@withContext LocalDeleteStep.NeedsIntent(pending.intentSender)
                }
                // Fall back to direct per-item delete if MediaStore rejected the batch request
                // (e.g. a URI was already removed between selection and confirm).
            }

            remaining.addAll(attempted)
            advanceQueue()
        }

        suspend fun onIntentResult(approved: Boolean): LocalDeleteStep = withContext(Dispatchers.IO) {
            if (awaitingApi30Media) {
                awaitingApi30Media = false
                if (!approved) {
                    cancelled = true
                    remaining.clear()
                    return@withContext LocalDeleteStep.ReadyToFinalize
                }
                // Delete any non-MediaStore URIs (e.g. SAF document URIs) after system approval.
                return@withContext advanceQueue()
            }

            val pendingTrack = awaitingApi29Track
            awaitingApi29Track = null
            if (pendingTrack != null) {
                if (!approved) {
                    cancelled = true
                    remaining.clear()
                    return@withContext LocalDeleteStep.ReadyToFinalize
                }
                // Retry once after the user approved the RecoverableSecurityException prompt.
                runCatching { deleteSingle(pendingTrack.uri) }
            }
            advanceQueue()
        }

        private fun advanceQueue(): LocalDeleteStep {
            while (remaining.isNotEmpty()) {
                val track = remaining.removeFirst()
                try {
                    deleteSingle(track.uri)
                } catch (recoverable: RecoverableSecurityException) {
                    if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                        awaitingApi29Track = track
                        return LocalDeleteStep.NeedsIntent(recoverable.userAction.actionIntent.intentSender)
                    }
                    // On API 30+ createDeleteRequest is the canonical prompt; skip if still blocked.
                } catch (_: SecurityException) {
                    // Track remains counted as failed once finalize re-queries MediaStore.
                } catch (_: Throwable) {
                    // Ignore and continue so a single bad URI doesn't abort the rest of the batch.
                }
            }
            return LocalDeleteStep.ReadyToFinalize
        }

        private fun deleteSingle(uri: Uri): Boolean {
            return when {
                DocumentsContract.isDocumentUri(appContext, uri) ->
                    DocumentsContract.deleteDocument(appContext.contentResolver, uri)
                uri.scheme == "file" ->
                    uri.path?.let { File(it).delete() } == true
                else ->
                    appContext.contentResolver.delete(uri, null, null) > 0
            }
        }
    }

    /**
     * Re-queries [LocalMusic], determines which attempted tracks were actually removed, and prunes
     * stale references from [LocalPlaylists], [LocalLibraryBridge], [OfflineStore],
     * [MixedPlaylistQueue], and [LocalPlayer].
     */
    suspend fun finalize(context: Context, session: Session): LocalDeleteResult {
        val appContext = context.applicationContext
        val (fresh, gone) = withContext(Dispatchers.IO) {
            LocalMusic.invalidateCache()
            val refreshed = LocalMusic.tracks(appContext, refresh = true)
            val presentIds = refreshed.mapTo(HashSet(refreshed.size)) { it.id }
            val presentUris = refreshed.mapTo(HashSet(refreshed.size)) { it.uri.toString() }
            val removed = session.attempted.filter { it.id !in presentIds && it.uri.toString() !in presentUris }
            if (removed.isNotEmpty()) {
                val removedUris = removed.mapTo(HashSet(removed.size)) { it.uri.toString() }
                LocalPlaylists.removeUris(removedUris)
                removedUris.forEach { LocalLibraryBridge.forgetUri(it) }
                OfflineStore.pruneDeletedLocalFiles(removed)
            }
            LocalLibraryBridge.updateFromTracks(refreshed)
            refreshed to removed
        }

        if (gone.isNotEmpty()) {
            val removedIds = gone.mapTo(HashSet(gone.size)) { it.id }
            val removedUris = gone.mapTo(HashSet(gone.size)) { it.uri.toString() }
            val removedKeys = gone.mapTo(HashSet(gone.size)) { LocalFileMatch.key(it) }
            withContext(Dispatchers.Main.immediate) {
                val mixedHandledCurrent = MixedPlaylistQueue.removeDeviceKeys(removedKeys)
                LocalPlayer.removeDeletedTracks(
                    ids = removedIds,
                    uris = removedUris,
                    handleCurrentPlayback = !mixedHandledCurrent,
                )
            }
        }

        val deletedCount = gone.size
        val remainingAttempted = (session.attempted.size - deletedCount).coerceAtLeast(0)
        val failedCount = if (session.cancelled) 0 else remainingAttempted
        return LocalDeleteResult(
            deletedCount = deletedCount,
            failedCount = failedCount,
            cancelled = session.cancelled,
            remainingTracks = fresh,
        )
    }

    /** Formats a concise user-facing toast message summarizing [result]. */
    fun summaryMessage(result: LocalDeleteResult): String = when {
        result.cancelled && result.deletedCount == 0 -> "Delete cancelled"
        result.cancelled -> "Deleted ${result.deletedCount} ${pluralFile(result.deletedCount)} · cancelled remaining"
        result.failedCount == 0 && result.deletedCount > 0 -> "Deleted ${result.deletedCount} ${pluralFile(result.deletedCount)}"
        result.deletedCount > 0 -> "Deleted ${result.deletedCount}, couldn’t delete ${result.failedCount}"
        else -> "Couldn’t delete selected ${pluralFile(result.failedCount)}"
    }

    private fun pluralFile(count: Int): String = if (count == 1) "file" else "files"
}
