package com.music.spotui.data.local

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An audio file on this device (MediaStore), played by [com.music.spotui.di.LocalPlayer]. */
data class LocalTrack(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val artUri: Uri,
    /** The file's folder on the phone, e.g. "Music/Album/" (MediaStore relative path). */
    val folder: String = "",
    /**
     * A Live Radio station (radio/ module) wrapped as a one-item "queue", not a file on this
     * phone: [id] is below both MediaStore's ids and the downloads' (see RadioPlayer.stableId)
     * and [uri] is the stream's address. This is how Radio shows in the mini player,
     * the full player, the notification and the lock screen exactly as a Local Files song does,
     * with no separate player or session of its own.
     */
    val isRadio: Boolean = false,
    /** MediaStore's track number (disc × 1000 + track), 0 unknown (streams and downloads have none). */
    val trackNo: Int = 0,
    /** A podcast episode or an audiobook (spoken word): AutoMix leaves it whole unless asked. */
    val speech: Boolean = false,
    /** The stream's MIME type when its address does not tell it (an HLS radio station), null otherwise. */
    val mimeType: String? = null,
    /** MediaStore file size in bytes (0 when unknown or not a device file). */
    val sizeBytes: Long = 0L,
    /** MediaStore bitrate in bits/sec when reported by Android (0 when unknown). */
    val bitrateBps: Int = 0,
    /** MediaStore modification timestamp in epoch seconds (used only for metadata cache keys). */
    val dateModifiedSec: Long = 0L,
    /** MediaStore display file name, e.g. "01 - Track.flac" (empty when unknown). */
    val displayName: String = "",
    /** Normalized 12-char ISRC read strictly read-only from file header tags, when available. */
    val isrc: String? = null,
)

/** The device's music files, read through MediaStore (no file access beyond audio). */
object LocalMusic {
    /** Audio read permission for this Android version. */
    val permission: String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission(context: Context) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    @Volatile private var cache: List<LocalTrack>? = null

    /** Drops the in-memory MediaStore cache so the next [tracks] call re-queries the device. */
    fun invalidateCache() {
        cache = null
    }

    /** The tracks shown in Local Files: all of them but those of the folders left out ([LocalFolders]). */
    suspend fun tracks(context: Context, refresh: Boolean = false): List<LocalTrack> {
        val all = allTracks(context, refresh)
        val out = LocalFolders.excluded(context, all.map { it.folder }.toSet())
        return if (out.isEmpty()) all else all.filter { it.folder !in out }
    }

    /** Every folder holding music, with its number of tracks, by name. */
    suspend fun folders(context: Context): List<Pair<String, Int>> =
        allTracks(context).groupingBy { it.folder }.eachCount().toList().sortedBy { it.first.lowercase() }

    private suspend fun allTracks(context: Context, refresh: Boolean = false): List<LocalTrack> = withContext(Dispatchers.IO) {
        if (!hasPermission(context)) return@withContext emptyList()
        cache?.takeIf { !refresh }?.let { return@withContext it }
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.ALBUM_ID)
            add(MediaStore.Audio.Media.RELATIVE_PATH)
            add(MediaStore.Audio.Media.TRACK)
            add(MediaStore.Audio.Media.IS_PODCAST)
            add(MediaStore.Audio.Media.IS_AUDIOBOOK)
            add(MediaStore.Audio.Media.MIME_TYPE)
            add(MediaStore.Audio.Media.SIZE)
            add(MediaStore.Audio.Media.DATE_MODIFIED)
            add(MediaStore.Audio.Media.DISPLAY_NAME)
            if (Build.VERSION.SDK_INT >= 30) add(MediaStore.Audio.Media.BITRATE)
        }.toTypedArray()
        val out = ArrayList<LocalTrack>()
        // Android's index decides what is "music": a phone full of recorded or downloaded audio can
        // come back empty while another player lists those very files (reported: 29 tracks with a
        // third-party player, none here). Anything long enough to be a song is therefore listed too,
        // minus the system folders whose sounds are not music.
        val notSystem = listOf("Ringtones", "Notifications", "Alarms", "Android")
            .joinToString(" AND ") { "${MediaStore.Audio.Media.RELATIVE_PATH} NOT LIKE '$it/%'" }
        val selection = "(${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 30000)" +
            " OR (${MediaStore.Audio.Media.DURATION} >= 20000" +
            " AND ${MediaStore.Audio.Media.RELATIVE_PATH} IS NOT NULL AND $notSystem)"
        context.contentResolver.query(
            collection, projection,
            selection,
            null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
        )?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val iAlbumId = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val iPath = c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
            val iTrack = c.getColumnIndex(MediaStore.Audio.Media.TRACK)
            val iPodcast = c.getColumnIndex(MediaStore.Audio.Media.IS_PODCAST)
            val iBook = c.getColumnIndex(MediaStore.Audio.Media.IS_AUDIOBOOK)
            val iMime = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
            val iSize = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val iMod = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
            val iName = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
            val iBitrate = if (Build.VERSION.SDK_INT >= 30) c.getColumnIndex(MediaStore.Audio.Media.BITRATE) else -1
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val artist = c.getString(iArtist)?.takeIf { it != MediaStore.UNKNOWN_STRING }.orEmpty()
                out += LocalTrack(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id),
                    title = c.getString(iTitle).orEmpty(),
                    artist = artist,
                    album = c.getString(iAlbum).orEmpty(),
                    durationMs = c.getLong(iDur),
                    artUri = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), c.getLong(iAlbumId)),
                    folder = if (iPath >= 0) c.getString(iPath).orEmpty() else "",
                    trackNo = if (iTrack >= 0 && !c.isNull(iTrack)) c.getInt(iTrack).coerceAtLeast(0) else 0,
                    speech = (iPodcast >= 0 && c.getInt(iPodcast) != 0) || (iBook >= 0 && c.getInt(iBook) != 0),
                    mimeType = if (iMime >= 0 && !c.isNull(iMime)) c.getString(iMime) else null,
                    sizeBytes = if (iSize >= 0 && !c.isNull(iSize)) c.getLong(iSize).coerceAtLeast(0L) else 0L,
                    bitrateBps = if (iBitrate >= 0 && !c.isNull(iBitrate)) c.getInt(iBitrate).coerceAtLeast(0) else 0,
                    dateModifiedSec = if (iMod >= 0 && !c.isNull(iMod)) c.getLong(iMod).coerceAtLeast(0L) else 0L,
                    displayName = if (iName >= 0 && !c.isNull(iName)) c.getString(iName).orEmpty() else "",
                )
            }
        }
        cache = out
        out
    }
}


/**
 * Folders left out of Local Files (WhatsApp voice notes and audio, recordings…), chosen in
 * Local Files. Messaging and recording folders start left out; the user decides afterwards.
 */
object LocalFolders {
    private const val PREFS = "local_folders"
    private const val KEY_OUT = "excluded"
    private const val KEY_SEEN = "seen"
    private const val KEY_RULES = "rules"
    /**
     * Messaging, recorder and system-sound folders, matched on a whole folder name: matched
     * anywhere in the path, "call", "voice" or "signal" also hid music folders ("Calling You",
     * "Voices", "Signal Fire" — tester report after beta.9).
     */
    private val defaultOut = Regex("""(?i)whatsapp.*|telegram.*|signal|messenger|recordings?|enregistrements|voice ?(notes|recorder|memos|recordings?)?|notifications|ringtones|alarms|call ?(recordings?|recorder)?|callrecord(ing|ings)?""")
    /** The earlier rule, kept only to take back what it hid on its own. */
    private val oldDefaultOut = Regex("""(?i)whatsapp|telegram|signal|messenger|recordings?|enregistrements|voice|notifications|ringtones|alarms|call""")

    private fun autoOut(folder: String) = folder.split('/').any { defaultOut.matches(it.trim()) }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The folders left out; new messaging / recording folders are added the first time they are seen. */
    fun excluded(context: Context, known: Set<String>): Set<String> {
        val p = prefs(context)
        val out = p.getStringSet(KEY_OUT, emptySet()).orEmpty().toMutableSet()
        // Once: the folders the old rule hid on its own and the new one would not are shown again.
        if (p.getInt(KEY_RULES, 1) < 2) {
            out.removeAll { oldDefaultOut.containsMatchIn(it) && !autoOut(it) }
            p.edit().putStringSet(KEY_OUT, out).putInt(KEY_RULES, 2).apply()
        }
        val seen = p.getStringSet(KEY_SEEN, emptySet()).orEmpty()
        val fresh = known - seen
        if (fresh.isNotEmpty()) {
            out += fresh.filter { autoOut(it) }
            p.edit().putStringSet(KEY_OUT, out).putStringSet(KEY_SEEN, seen + fresh).apply()
        }
        return out
    }

    fun isExcluded(context: Context, folder: String) = folder in prefs(context).getStringSet(KEY_OUT, emptySet()).orEmpty()

    fun set(context: Context, folder: String, shown: Boolean) {
        val p = prefs(context)
        val out = p.getStringSet(KEY_OUT, emptySet()).orEmpty().toMutableSet()
        if (shown) out -= folder else out += folder
        p.edit().putStringSet(KEY_OUT, out).apply()
    }
}

/** Sort order for the Offline library screen (Classic and Immersive). */
enum class LocalTrackSort {
    /** Album A→Z (unknown/blank albums last), then disc/track number, then title. */
    ALBUM,
    /** Title A→Z, then artist, then album. */
    ALPHABETICAL,
    /** Artist A→Z (unknown/blank artists last), then album, then disc/track number, then title. */
    ARTIST;

    fun sort(tracks: List<LocalTrack>): List<LocalTrack> {
        val text = textOrder.get()!!
        fun cmpText(a: String, b: String): Int = text.compare(a, b)
        fun cleanTag(value: String): String =
            if (value.isBlank() || value.equals(MediaStore.UNKNOWN_STRING, ignoreCase = true)) "" else value
        fun cmpTagBlankLast(a: String, b: String): Int {
            val ca = cleanTag(a)
            val cb = cleanTag(b)
            return when {
                ca.isEmpty() != cb.isEmpty() -> if (ca.isEmpty()) 1 else -1
                ca.isEmpty() -> 0
                else -> cmpText(ca, cb)
            }
        }
        fun cmpTrackNo(a: LocalTrack, b: LocalTrack): Int {
            val ta = a.trackNo.takeIf { it > 0 } ?: Int.MAX_VALUE
            val tb = b.trackNo.takeIf { it > 0 } ?: Int.MAX_VALUE
            return ta.compareTo(tb)
        }
        return when (this) {
            ALBUM -> tracks.sortedWith { a, b ->
                cmpTagBlankLast(a.album, b.album).takeIf { it != 0 }
                    ?: cmpTrackNo(a, b).takeIf { it != 0 }
                    ?: cmpText(a.title, b.title).takeIf { it != 0 }
                    ?: cmpTagBlankLast(a.artist, b.artist)
            }
            ALPHABETICAL -> tracks.sortedWith { a, b ->
                cmpText(a.title, b.title).takeIf { it != 0 }
                    ?: cmpTagBlankLast(a.artist, b.artist).takeIf { it != 0 }
                    ?: cmpTagBlankLast(a.album, b.album)
            }
            ARTIST -> tracks.sortedWith { a, b ->
                cmpTagBlankLast(a.artist, b.artist).takeIf { it != 0 }
                    ?: cmpTagBlankLast(a.album, b.album).takeIf { it != 0 }
                    ?: cmpTrackNo(a, b).takeIf { it != 0 }
                    ?: cmpText(a.title, b.title)
            }
        }
    }

    companion object {
        private val textOrder = ThreadLocal.withInitial {
            java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }
        }

        fun fromStored(name: String?): LocalTrackSort =
            entries.firstOrNull { it.name == name } ?: ALPHABETICAL
    }
}

/** Persisted sort order for Offline tracks. */
object LocalSortPref {
    private const val PREFS = "local_sort"
    private const val KEY_SORT = "sort"

    fun load(context: Context): LocalTrackSort =
        LocalTrackSort.fromStored(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SORT, null))

    fun save(context: Context, sort: LocalTrackSort) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SORT, sort.name).apply()
    }
}

