package com.music.spotui.data.offline
import app.myspoti.host.android.AppLog

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.preferences.downloadFolderUri
import com.music.spotui.data.preferences.isPublicDownloads
import com.music.spotui.data.preferences.setDownloadFolder
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A song kept for offline listening, in the app's private storage. */
data class OfflineTrack(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String,
    val durationMs: Long,
    val coverUrl: String,
    /** Audio file name in [OfflineStore]'s audio folder. */
    val file: String,
    /** Cover file name in the covers folder, empty when it could not be fetched. */
    val cover: String,
    /** Where the audio came from (the download-source extension's provider, or "podcast"). */
    val source: String,
    /** The extension found the file by the song's ISRC (older downloads: checked against a preview). */
    val verified: Boolean,
    val bytes: Long,
    val addedAt: Long,
    /**
     * Music or podcast episode. Entries written before this field existed are music, so an
     * older index stays valid (and its files are not swept as strays).
     */
    val kind: String = KIND_MUSIC,
    /**
     * The id of the download-source extension that supplied the file. Null when unknown: a
     * podcast episode, or a download made before this field existed.
     */
    val providerId: String? = null,
    /**
     * The download-source extension's own quality setting when the file was fetched
     * ("Quality: FLAC", manifest `role: quality`), for Stats for nerds; null without one.
     */
    val extensionQuality: String? = null,
    /**
     * The audio file lives in the phone's Download folder (Download/Ensemble), or a user-selected
     * SAF folder (see [treeUri]), not the private encrypted store. Older entries are private (false).
     */
    val public: Boolean = false,
    /**
     * Content URI of the file inside a user-chosen SAF folder, when downloaded with a custom
     * download location configured. Null for private or Download/Ensemble files.
     */
    val treeUri: String? = null,
    /** Canonical Spotify artist IDs preserved so offline playback keeps DJ/YouRadio anti-repeat intact. */
    val artistIds: List<String> = emptyList(),
) {
    val isEpisode: Boolean get() = kind == KIND_PODCAST

    fun toJson(): JSONObject = JSONObject()
        .put("id", trackId).put("title", title).put("artist", artist).put("album", album)
        .put("albumId", albumId).put("duration", durationMs).put("coverUrl", coverUrl)
        .put("file", file).put("cover", cover).put("source", source).put("verified", verified)
        .put("bytes", bytes).put("added", addedAt).put("kind", kind)
        .put("public", public)
        .apply { providerId?.let { put("providerId", it) } }
        .apply { extensionQuality?.let { put("extQuality", it) } }
        .apply { treeUri?.let { put("treeUri", it) } }
        .apply { if (artistIds.isNotEmpty()) put("artistIds", JSONArray(artistIds)) }

    companion object {
        const val KIND_MUSIC = "MUSIC"
        const val KIND_PODCAST = "PODCAST"

        fun fromJson(o: JSONObject) = OfflineTrack(
            trackId = o.getString("id"), title = o.optString("title"), artist = o.optString("artist"),
            album = o.optString("album"), albumId = o.optString("albumId"), durationMs = o.optLong("duration"),
            coverUrl = o.optString("coverUrl"), file = o.getString("file"), cover = o.optString("cover"),
            source = o.optString("source"), verified = o.optBoolean("verified"), bytes = o.optLong("bytes"),
            addedAt = o.optLong("added"),
            // Absent in an index written before podcasts: those entries are all music.
            kind = o.optString("kind").ifBlank { KIND_MUSIC },
            // Absent in an index written before it was kept: unknown.
            providerId = o.optString("providerId").ifBlank { null },
            extensionQuality = o.optString("extQuality").ifBlank { null },
            // Absent in an index written before visible files: those entries are all private.
            public = o.optBoolean("public"),
            treeUri = o.optString("treeUri").ifBlank { null },
            artistIds = o.optJSONArray("artistIds")?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) arr.optString(i).takeIf(String::isNotBlank)?.let(::add)
                }
            }.orEmpty(),
        )
    }
}

/** Where a download stands, for the badges and buttons. */
sealed interface OfflineStatus {
    data object Queued : OfflineStatus
    /** [progress] 0..1, or -1 while the source is looked up / checked. */
    data class Downloading(val progress: Float) : OfflineStatus
    data object Done : OfflineStatus
    /** Matched to a file in the user's Local Library (untouched, never copied or deleted). */
    data class LocalLibrary(val summary: String = "") : OfflineStatus
    /** No recording that matches the Spotify track was found. */
    data object Unavailable : OfflineStatus
    /** Network or storage error: can be tried again. */
    data object Failed : OfflineStatus
}

/**
 * Downloaded songs. Files live in the app's private storage (filesDir/offline), encrypted, so
 * only Myspoti plays them — unless "visible files" is on (see [isPublicAudio]): new songs are
 * then saved in plain in the phone's Download folder (Download/Orpheon), where the file manager and
 * other players see them. Each entry records where its own file is ([OfflineTrack.public]).
 */
object OfflineStore {
    private lateinit var root: File
    @Volatile private var appContext: Context? = null
    private val lock = Any()

    /** "Visible files" asked for in Settings (the effective state also needs All files access). */
    @Volatile private var publicPref = false

    /** Re-reads the "visible files" setting (Settings, and [init]). */
    fun refreshPublicMode(context: Context) {
        appContext = context.applicationContext
        publicPref = isPublicDownloads(context)
    }

    /** True when the user picked a custom SAF folder and Android still holds write permission for it. */
    fun hasCustomFolder(context: Context): Boolean {
        val raw = downloadFolderUri(context) ?: return false
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return false
        return runCatching {
            context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        }.getOrDefault(false)
    }

    /** Returns the custom SAF folder URI string when configured and still writable, else null. */
    fun activeCustomFolderUri(context: Context): String? =
        downloadFolderUri(context)?.takeIf { hasCustomFolder(context) }

    /** Human-readable name for a SAF document tree URI (e.g. "Music/FLAC" or "SD card/Music"). */
    fun folderDisplayName(uri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
        if (docId.contains(':')) {
            val volume = docId.substringBefore(':')
            val path = docId.substringAfter(':').trim('/')
            return when {
                volume.equals("primary", ignoreCase = true) && path.isNotEmpty() -> path
                volume.equals("primary", ignoreCase = true) -> "Internal storage"
                path.isNotEmpty() -> "SD card/$path"
                else -> "SD card"
            }
        }
        return docId.ifBlank { uri.lastPathSegment.orEmpty().ifBlank { "Selected folder" } }
    }

    /** Persists read/write access for a folder picked via OpenDocumentTree and saves its display name. */
    fun saveCustomFolder(context: Context, uri: Uri): String? {
        val cr = context.contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        return runCatching {
            cr.takePersistableUriPermission(uri, flags)
            val previous = downloadFolderUri(context)?.takeIf { it != uri.toString() }
            if (previous != null) {
                runCatching { cr.releasePersistableUriPermission(Uri.parse(previous), flags) }
            }
            val label = folderDisplayName(uri)
            setDownloadFolder(context, uri.toString(), label)
            label
        }.getOrNull()
    }

    /** Clears the custom download folder preference and releases any persisted tree permission. */
    fun clearCustomFolder(context: Context) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        downloadFolderUri(context)?.let { raw ->
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(raw), flags) }
        }
        setDownloadFolder(context, null, null)
    }

    /**
     * Copies a finalized (already tagged/embedded) local [sourceFile] into the user-chosen SAF
     * folder [treeUriStr] as [fileName] ([mime]), replacing any existing entry of the same name.
     */
    fun writeToCustomFolder(
        context: Context,
        treeUriStr: String,
        fileName: String,
        mime: String,
        sourceFile: File,
    ): Uri? {
        val cr = context.contentResolver
        val treeUri = runCatching { Uri.parse(treeUriStr) }.getOrNull() ?: return null
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        // Replace an existing file with the exact same name so re-downloads do not create "(1)" copies.
        runCatching {
            cr.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == fileName) {
                        val existingUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(0))
                        runCatching { DocumentsContract.deleteDocument(cr, existingUri) }
                    }
                }
            }
        }
        val created = runCatching {
            DocumentsContract.createDocument(cr, parentDocUri, mime, fileName)
        }.getOrNull() ?: return null
        return try {
            val outStream = cr.openOutputStream(created, "wt")
                ?: throw java.io.IOException("Could not open output stream for selected folder")
            outStream.use { out ->
                sourceFile.inputStream().use { input -> input.copyTo(out) }
                out.flush()
            }
            created
        } catch (_: Throwable) {
            runCatching { DocumentsContract.deleteDocument(cr, created) }
            null
        }
    }

    private fun customFileExists(docUriStr: String): Boolean {
        val cr = appContext?.contentResolver ?: return true
        return runCatching {
            cr.openAssetFileDescriptor(Uri.parse(docUriStr), "r")?.use { true } ?: false
        }.getOrElse { error -> error !is java.io.FileNotFoundException }
    }

    private fun deleteCustomFile(docUriStr: String) {
        val cr = appContext?.contentResolver ?: return
        runCatching { DocumentsContract.deleteDocument(cr, Uri.parse(docUriStr)) }
    }

    /** Android's "All files access" for this app (API 30+): what lets it write to Download/. */
    private fun allFilesAccess(): Boolean =
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
            Environment.isExternalStorageManager()

    /** New songs go to the Download folder in plain files (else private, encrypted). */
    val isPublicAudio: Boolean get() = publicPref && allFilesAccess()

    private val publicSongDir: File
        @Suppress("DEPRECATION")
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Ensemble")

    private val legacyReveraDownloadDir: File
        @Suppress("DEPRECATION")
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Revera")

    private val legacyOrpheonDownloadDir: File
        @Suppress("DEPRECATION")
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Orpheon")

    private val legacyPublicSongDir: File
        @Suppress("DEPRECATION")
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Orpheon")

    val songAudioDir: File get() = if (isPublicAudio) publicSongDir else audioDir

    fun audioFile(t: OfflineTrack): File {
        if (!t.public) return File(audioDir, t.file)
        return File(publicSongDir, t.file).takeIf { it.isFile }
            ?: File(legacyReveraDownloadDir, t.file).takeIf { it.isFile }
            ?: File(legacyOrpheonDownloadDir, t.file).takeIf { it.isFile }
            ?: File(legacyPublicSongDir, t.file)
    }

    /** Downloaded songs by Spotify track id; every screen reads this. */
    val tracks: SnapshotStateMap<String, OfflineTrack> = mutableStateMapOf()
    /** Songs in the download queue, or whose last attempt did not succeed. */
    val status: SnapshotStateMap<String, OfflineStatus> = mutableStateMapOf()
    /** The download sources a [OfflineStatus.Failed] song waits for (not answering, inactive, still starting), by track id. */
    val notAnswering: SnapshotStateMap<String, String> = mutableStateMapOf()

    fun init(context: Context) {
        if (::root.isInitialized) return
        refreshPublicMode(context)
        // Only the private store's files: a file in the Download folder or a custom SAF folder must never be encrypted.
        val plain = load(File(context.filesDir, "offline")).filter { it.parentFile == audioDir && it.isFile }
        // Songs downloaded before encryption existed: encrypted once, in the background. One file at a
        // time under [folderLock], and not after the folder was moved (another account's in its place,
        // where a file of the same name would be read as this one's): what is left goes at the next launch.
        // Skipped while visible files are on: new songs go to Download/ in plain, and the old private
        // files are encrypted again at the next launch with the setting off.
        val start = moves
        if (!isPublicAudio && plain.isNotEmpty()) Thread {
            for (f in plain) {
                val done = synchronized(folderLock) {
                    if (moves != start) return@synchronized false
                    runCatching { OfflineCrypto.encryptInPlace(context.applicationContext, f) }
                        .onFailure { android.util.Log.w("Offline", "could not encrypt ${f.name}: ${it.message}") }
                    true
                }
                if (!done) break
            }
        }.apply { name = "offline-encrypt"; priority = Thread.MIN_PRIORITY }.start()
    }

    /** Held while a downloaded file is encrypted in place, and while the downloads folder is moved. */
    private val folderLock = Any()
    /** How many times the downloads folder was moved (see [moving]). */
    @Volatile private var moves = 0

    /** Runs [block], which moves the downloads folder (OfflineAccounts), never during a file's encryption. */
    internal fun <T> moving(block: () -> T): T = synchronized(folderLock) { moves++; block() }

    /** Reads the downloads folder again (main thread): another account's downloads were put in its place. */
    fun reopen(context: Context) {
        refreshPublicMode(context)
        status.clear()
        load(File(context.filesDir, "offline"))
    }

    /** Reads the downloads in [dir] into [tracks]; returns the audio files of the songs found. */
    internal fun load(dir: File): List<File> {
        root = dir
        tracks.clear()
        audioDir.mkdirs(); coverDir.mkdirs()
        // The index lists only finished files; anything else in the folders is a leftover.
        // An index that cannot be read fully is never trusted to delete anything: the last
        // good copy is used instead, and if that fails too the files are all kept. Only the
        // index itself, read in full, sweeps leftovers: the last good copy is older and lacks
        // the songs added since, so with it (or with no index) the files it does not list are
        // moved to the recovered folder, which nothing deletes, rather than swept by a later load.
        val read = readIndex(indexFile) ?: run {
            if (indexFile.exists()) {
                indexFile.copyTo(File(root, "index.corrupt-${System.currentTimeMillis()}.json"), overwrite = true)
                runCatching { android.util.Log.w("Offline", "download index unreadable; using the backup, no file deleted") }
            }
            readIndex(backupFile)
        }
        val list = read?.tracks.orEmpty()
        // A public file cannot be checked without All files access: the entry is kept rather
        // than dropped from the index (it comes back when access is granted again).
        // SAF custom-folder files are verified via ContentResolver (and kept on transient errors).
        val kept = list.filter { t ->
            when {
                t.treeUri != null -> customFileExists(t.treeUri)
                t.public && !isPublicAudio -> true
                else -> audioFile(t).isFile
            }
        }
        kept.forEach { tracks[it.trackId] = it }
        val names = kept.filter { !it.public && it.treeUri == null }.map { it.file }.toSet()
        val publicNames = kept.filter { it.public && it.treeUri == null }.map { it.file }.toSet()
        val covers = kept.map { it.cover }.toSet()
        if (read != null && read.complete && read.file == indexFile) {
            if (kept.size != list.size) writeIndex()
            audioDir.listFiles()?.forEach { if (it.name !in names) it.delete() }
            if (isPublicAudio) publicSongDir.listFiles()?.forEach { if (it.name !in publicNames) it.delete() }
            coverDir.listFiles()?.forEach { if (it.name !in covers) it.delete() }
            val lyrics = kept.map { lyricsName(it.trackId) }.toSet()
            lyricsDir.listFiles()?.forEach { if (it.name !in lyrics) it.delete() }
        } else {
            val aside = keepAside(audioDir, names, File(recoveredDir, "audio")) +
                (if (isPublicAudio) keepAside(publicSongDir, publicNames, File(recoveredDir, "public-audio")) else 0) +
                keepAside(coverDir, covers, File(recoveredDir, "covers"))
            if (aside > 0) runCatching { AppLog.d("offline: download index not read in full; $aside files the index does not list kept in ${recoveredDir.name}/") }
            if (read != null && read.complete) writeIndex()
        }
        // Only local files (private or Download/Ensemble) map to File paths; SAF custom-folder
        // entries live at content:// URIs and are never encrypted or probed via Environment.
        return kept.filter { it.treeUri == null }.map { audioFile(it) }
    }

    /**
     * Moves the files of [from] not in [listed] to [to], under another name when one is in the way;
     * returns how many. A file that cannot be moved stays where it is.
     */
    private fun keepAside(from: File, listed: Set<String>, to: File): Int =
        from.listFiles()?.filter { it.name !in listed }?.count { f ->
            to.mkdirs()
            val target = File(to, f.name).takeUnless { it.exists() } ?: File(to, "${System.currentTimeMillis()}-${f.name}")
            f.renameTo(target)
        } ?: 0

    val audioDir: File get() = File(root, "audio")
    val coverDir: File get() = File(root, "covers")
    /** The lyrics kept with the downloaded songs (see LyricsApi.keepForOffline), one file each. */
    private val lyricsDir: File get() = File(root, "lyrics")
    private fun lyricsName(trackId: String) = "$trackId.json"

    /** Where [trackId]'s lyrics are kept with its download; null for no id, one unfit for a file name, or before [init]. */
    fun lyricsFile(trackId: String): File? =
        if (!::root.isInitialized || !trackId.matches(SAFE_ID)) null else File(lyricsDir, lyricsName(trackId))

    private val SAFE_ID = Regex("[A-Za-z0-9]{1,64}")
    private val indexFile: File get() = File(root, "index.json")
    /** The index before the last write, the fallback when [indexFile] is damaged. */
    private val backupFile: File get() = File(root, "index.json.bak")
    /** Files an index read only in part (or its older copy) did not list: kept, never swept. */
    internal val recoveredDir: File get() = File(root, "recovered")
    internal val pendingFile: File get() = File(root, "pending.json")
    /** The podcast queue: kept apart so a restart resumes episodes without touching music. */
    internal val podcastPendingFile: File get() = File(root, "podcasts-pending.json")
    val tmpDir: File get() = File(root, "tmp").apply { mkdirs() }

    fun isDownloaded(trackId: String) = trackId.isNotBlank() && tracks.containsKey(trackId)

    /** What the UI shows for a track: downloaded, in the queue, failed… or nothing. */
    fun statusOf(trackId: String): OfflineStatus? =
        if (isDownloaded(trackId)) OfflineStatus.Done else status[trackId]

    /**
     * What the UI shows for a streaming [song], also recognizing matching files in the user's
     * Local Library as available offline (reactive on [com.music.spotui.data.local.LocalLibraryBridge.version]).
     */
    fun statusOf(song: SongsModel): OfflineStatus? {
        if (isDownloaded(song.spotifyTrackId)) return OfflineStatus.Done
        val active = status[song.spotifyTrackId]
        if (active == OfflineStatus.Queued || active is OfflineStatus.Downloading) return active
        // Read version so Compose recomposes when background Local Library scanning finishes.
        val ver = com.music.spotui.data.local.LocalLibraryBridge.version
        if (ver >= 0) {
            val summary = com.music.spotui.data.local.LocalLibraryBridge.badgeSummary(song)
            if (summary != null) return OfflineStatus.LocalLibrary(summary)
        }
        return active
    }

    fun add(t: OfflineTrack) {
        synchronized(lock) {
            tracks[t.trackId] = t
            status.remove(t.trackId)
            writeIndex()
        }
    }

    fun remove(trackId: String) {
        synchronized(lock) {
            val t = tracks.remove(trackId) ?: return
            if (t.treeUri != null) deleteCustomFile(t.treeUri) else audioFile(t).delete()
            if (t.cover.isNotBlank()) File(coverDir, t.cover).delete()
            lyricsFile(trackId)?.delete()
            writeIndex()
            deleted(listOf(t))
        }
    }

    /**
     * Drops offline index entries whose underlying public or custom-folder audio file was deleted
     * externally (e.g. via the Offline screen's "Modify Files" bulk delete).
     */
    fun pruneDeletedLocalFiles(deletedTracks: List<LocalTrack>) {
        if (deletedTracks.isEmpty() || tracks.isEmpty()) return
        val deletedUris = deletedTracks.mapTo(HashSet()) { it.uri.toString() }
        val deletedNames = buildSet {
            deletedTracks.forEach { t ->
                if (t.displayName.isNotBlank()) add(t.displayName)
                t.uri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank)?.let(::add)
            }
        }
        synchronized(lock) {
            val gone = ArrayList<OfflineTrack>()
            for ((id, t) in tracks.entries.toList()) {
                val matchesTree = t.treeUri != null && t.treeUri in deletedUris
                val matchesPublic = t.public && t.file.isNotBlank() && t.file in deletedNames && !audioFile(t).exists()
                if (matchesTree || matchesPublic) {
                    tracks.remove(id)
                    status.remove(id)
                    if (t.cover.isNotBlank()) runCatching { File(coverDir, t.cover).delete() }
                    runCatching { lyricsFile(id)?.delete() }
                    gone += t
                }
            }
            if (gone.isNotEmpty()) {
                runCatching { writeIndex() }
                deleted(gone)
            }
        }
    }

    fun removeAll() {
        synchronized(lock) {
            val all = tracks.values.toList()
            tracks.clear()
            status.clear()
            audioDir.listFiles()?.forEach { it.delete() }
            // Delete custom-folder documents and indexed public files even with the setting off.
            all.forEach { t ->
                when {
                    t.treeUri != null -> deleteCustomFile(t.treeUri)
                    t.public -> audioFile(t).delete()
                }
            }
            if (isPublicAudio) publicSongDir.listFiles()?.forEach { it.delete() }
            coverDir.listFiles()?.forEach { it.delete() }
            lyricsDir.listFiles()?.forEach { it.delete() }
            writeIndex()
            deleted(all)
        }
    }

    /**
     * Downloads [gone] were deleted: the local player's queue stops pointing at their files (see
     * LocalPlayer.downloadsDeleted), on the main thread. Their file, and the song each one is.
     */
    private fun deleted(gone: List<OfflineTrack>) {
        if (gone.isEmpty()) return
        val songs = gone.associate { (it.treeUri ?: Uri.fromFile(audioFile(it)).toString()) to toSong(it) }
        android.os.Handler(android.os.Looper.getMainLooper()).post { com.music.spotui.di.LocalPlayer.downloadsDeleted(songs) }
    }

    fun totalBytes(): Long = tracks.values.sumOf { it.bytes }

    /** A working internet connection (else downloaded songs play from the phone). */
    fun isOnline(context: Context): Boolean {
        // The data saver on mobile data: the app behaves as offline.
        if (com.music.spotui.data.DataSaver.active) return false
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
        // Not "validated" is not offline: some VPNs, private DNS and Wi-Fi networks never pass
        // Android's check, and treating them as offline played only the downloaded songs of a
        // list, skipping all the others (issue #10).
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Downloaded songs, newest first. */
    fun list(): List<OfflineTrack> = tracks.values.sortedByDescending { it.addedAt }

    fun coverFile(t: OfflineTrack): File? = t.cover.takeIf { it.isNotBlank() }?.let { File(coverDir, it) }?.takeIf { it.isFile }

    /** For the local player (player, mini player, notification…). */
    fun toLocalTrack(t: OfflineTrack) = LocalTrack(
        id = localIdOf(t.trackId),
        uri = t.treeUri?.let(Uri::parse) ?: Uri.fromFile(audioFile(t)),
        title = t.title,
        artist = t.artist,
        album = t.album,
        durationMs = t.durationMs,
        artUri = coverFile(t)?.let { Uri.fromFile(it) } ?: Uri.parse(app.myspoti.host.android.Covers.large(t.coverUrl)),
        speech = t.isEpisode,
    )

    fun toSong(t: OfflineTrack) = SongsModel(
        id = "track:${t.trackId}".hashCode() and 0x7fffffff,
        title = t.title, album = t.album, singer = t.artist,
        coverUri = coverFile(t)?.let { Uri.fromFile(it).toString() } ?: t.coverUrl,
        // An episode is keyed "episode:<id>" and must keep that url (playback, download state);
        // it has no Spotify track id, and giving it one would send it down the track paths.
        url = if (t.isEpisode) t.trackId else "spotify:track:${t.trackId}",
        spotifyTrackId = if (t.isEpisode) "" else t.trackId,
        durationMs = t.durationMs.toInt(), albumId = t.albumId,
        artistIds = t.artistIds,
    )

    /** Negative, so it never collides with a MediaStore id (Local Files). */
    fun localIdOf(trackId: String): Long = -1L - (trackId.hashCode().toLong() and 0x7fffffffL)

    /** The downloaded track a local id plays, or null for files outside the downloads. */
    fun byLocalId(id: Long): OfflineTrack? =
        tracks.values.firstOrNull { localIdOf(it.trackId) == id }

    /** An index read from [file]; [complete] is false when some entries could not be read. */
    internal class IndexRead(val file: File, val tracks: List<OfflineTrack>, val complete: Boolean)

    /** [file] read, an empty index when it does not exist, null when it cannot be parsed. */
    internal fun readIndex(file: File): IndexRead? {
        if (!file.exists()) return if (file == indexFile && !backupFile.exists()) IndexRead(file, emptyList(), true) else null
        return runCatching {
            val a = JSONArray(file.readText())
            val all = (0 until a.length()).map { runCatching { OfflineTrack.fromJson(a.getJSONObject(it)) }.getOrNull() }
            IndexRead(file, all.filterNotNull(), all.none { it == null })
        }.getOrNull()
    }

    private fun writeIndex() {
        val a = JSONArray()
        tracks.values.forEach { a.put(it.toJson()) }
        if (indexFile.exists() && readIndex(indexFile)?.complete == true) indexFile.copyTo(backupFile, overwrite = true)
        // A failed write keeps the last good index (and its backup) rather than a half-moved one.
        runCatching { com.music.spotui.data.writeTextSafely(indexFile, a.toString()) }
            .onFailure { AppLog.d("offline: index not saved: ${it.message}") }
    }
}
