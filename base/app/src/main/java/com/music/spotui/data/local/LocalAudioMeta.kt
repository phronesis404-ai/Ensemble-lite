/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.local

import android.content.Context
import android.media.AudioFormat
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import com.music.spotui.data.preferences.StreamingQuality
import com.music.spotui.data.writeTextSafely
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Technical audio properties of a user's existing local file, read strictly read-only.
 * Never modifies, copies, moves, or encrypts any file in the Local Library.
 */
data class LocalAudioInfo(
    val codec: String,
    val mimeType: String = "",
    val sampleRateHz: Int = 0,
    val bitDepth: Int? = null,
    val channels: Int = 0,
    val bitrateKbps: Int? = null,
    val bytes: Long = 0L,
    val isLossless: Boolean = false,
    val isrc: String? = null,
    val isrcChecked: Boolean = false,
) {
    /** Crisp user-facing summary such as "FLAC · 24-bit · 96 kHz" or "MP3 · 320 kbps". */
    fun summaryLabel(): String = buildList {
        if (codec.isNotBlank()) add(codec)
        if (bitDepth != null && bitDepth > 0 && isLossless) add("$bitDepth-bit")
        if (sampleRateHz > 0) add(formatSampleRate(sampleRateHz))
        if (isEmpty() || (!isLossless && bitrateKbps != null && bitrateKbps > 0)) {
            bitrateKbps?.takeIf { it > 0 }?.let { add("$it kbps") }
        } else if (bitDepth == null && sampleRateHz <= 0 && bitrateKbps != null && bitrateKbps > 0) {
            add("$bitrateKbps kbps")
        }
    }.joinToString(" · ")

    /** Higher number means better technical audio fidelity for duplicate-file tie-breaking. */
    fun qualityRank(): Int {
        if (isLossless) {
            val bits = bitDepth ?: 16
            val khz = (sampleRateHz / 1000).coerceAtLeast(44)
            return 100_000 + bits * 1_000 + khz
        }
        return (bitrateKbps ?: 128).coerceIn(0, 99_999)
    }

    /**
     * True when this local file equals or beats the user's configured Spotify streaming tier.
     * Any lossless file (FLAC/ALAC/WAV/AIFF/APE/WV) strictly exceeds Spotify's lossy tiers (24–256/320 kbps).
     */
    fun beatsStreaming(streamingQuality: StreamingQuality): Boolean {
        if (isLossless) return true
        val localKbps = bitrateKbps ?: return false
        val streamKbps = estimatedStreamingKbps(streamingQuality)
        return localKbps >= streamKbps
    }

    fun toJson(): JSONObject = JSONObject()
        .put("codec", codec)
        .put("mime", mimeType)
        .put("rate", sampleRateHz)
        .put("bits", bitDepth ?: -1)
        .put("ch", channels)
        .put("kbps", bitrateKbps ?: -1)
        .put("bytes", bytes)
        .put("lossless", isLossless)
        .apply { if (!isrc.isNullOrBlank()) put("isrc", isrc) }
        .put("isrcChecked", isrcChecked)

    companion object {
        fun fromJson(o: JSONObject): LocalAudioInfo = LocalAudioInfo(
            codec = o.optString("codec"),
            mimeType = o.optString("mime"),
            sampleRateHz = o.optInt("rate"),
            bitDepth = o.optInt("bits", -1).takeIf { it > 0 },
            channels = o.optInt("ch"),
            bitrateKbps = o.optInt("kbps", -1).takeIf { it > 0 },
            bytes = o.optLong("bytes"),
            isLossless = o.optBoolean("lossless"),
            isrc = LocalAudioMetaParser.normalizeIsrc(o.optString("isrc").takeIf { it.isNotBlank() }),
            isrcChecked = o.optBoolean("isrcChecked", false),
        )

        /** Conservative Web Player bitrate estimates (kbit/s) matching QualityPref.kt documentation. */
        fun estimatedStreamingKbps(q: StreamingQuality): Int = when (q) {
            StreamingQuality.LOW -> 24
            StreamingQuality.NORMAL -> 96
            StreamingQuality.HIGH -> 160
            StreamingQuality.VERY_HIGH -> 256
            StreamingQuality.AUTO -> 160
        }

        fun formatSampleRate(hz: Int): String =
            if (hz % 1000 == 0) "${hz / 1000} kHz"
            else "%.1f kHz".format(Locale.US, hz / 1000.0)
    }
}

/** Pure-JVM helpers for recognizing codecs, lossless formats, and FLAC STREAMINFO headers. */
object LocalAudioMetaParser {
    private val LOSSLESS_CODECS = setOf("FLAC", "ALAC", "WAV", "AIFF", "APE", "WV", "DSD")

    fun isLosslessCodec(codec: String): Boolean = codec.uppercase(Locale.ROOT) in LOSSLESS_CODECS

    fun codecFromMimeOrName(mimeType: String?, displayName: String?): String {
        val mime = mimeType.orEmpty().lowercase(Locale.ROOT)
        val ext = displayName.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            "flac" in mime || ext == "flac" -> "FLAC"
            "alac" in mime || ext == "alac" -> "ALAC"
            "wav" in mime || "x-wav" in mime || "pcm" in mime || ext == "wav" -> "WAV"
            "aiff" in mime || ext == "aiff" || ext == "aif" -> "AIFF"
            "ape" in mime || ext == "ape" -> "APE"
            "wavpack" in mime || ext == "wv" -> "WV"
            "dsd" in mime || ext == "dsf" || ext == "dff" -> "DSD"
            "opus" in mime || ext == "opus" -> "Opus"
            "vorbis" in mime || "ogg" in mime || ext == "ogg" -> "OGG"
            "mpeg" in mime || "mp3" in mime || ext == "mp3" -> "MP3"
            "mp4" in mime || "aac" in mime || ext == "m4a" || ext == "aac" -> "AAC"
            "wma" in mime || ext == "wma" -> "WMA"
            ext.isNotBlank() && ext.length <= 5 -> ext.uppercase(Locale.ROOT)
            else -> ""
        }
    }

    /** Fast-hint from MediaStore alone before probing the file header. */
    fun hintFromMediaStore(
        mimeType: String?,
        displayName: String?,
        sizeBytes: Long,
        durationMs: Long,
        bitrateBps: Int,
    ): LocalAudioInfo? {
        val codec = codecFromMimeOrName(mimeType, displayName)
        if (codec.isBlank()) return null
        val kbps = when {
            bitrateBps > 0 -> (bitrateBps / 1000).coerceAtLeast(1)
            sizeBytes > 0L && durationMs > 0L -> ((sizeBytes * 8L) / durationMs).toInt().coerceAtLeast(1)
            else -> null
        }
        return LocalAudioInfo(
            codec = codec,
            mimeType = mimeType.orEmpty(),
            sampleRateHz = 0,
            bitDepth = null,
            channels = 0,
            bitrateKbps = kbps,
            bytes = sizeBytes,
            isLossless = isLosslessCodec(codec),
        )
    }

    /**
     * Parses the 42-byte `fLaC` + STREAMINFO header directly (same bit layout as OfflineDownloader)
     * without decoding or copying the audio file.
     */
    fun parseFlacHeader(head: ByteArray, sizeBytes: Long = 0L, durationMs: Long = 0L): LocalAudioInfo? {
        if (head.size < 42) return null
        if (head[0] != 0x66.toByte() || head[1] != 0x4C.toByte() || head[2] != 0x61.toByte() || head[3] != 0x43.toByte()) {
            return null
        }
        if ((head[4].toInt() and 0x7F) != 0 || head[5] != 0.toByte() || head[6] != 0.toByte() || head[7] != 34.toByte()) {
            return null
        }
        var bits = 0L
        for (i in 18..25) bits = (bits shl 8) or (head[i].toLong() and 0xFF)
        val sampleRate = (bits ushr 44).toInt()
        val channels = ((bits ushr 41) and 7).toInt() + 1
        val bitDepth = ((bits ushr 36) and 31).toInt() + 1
        val totalSamples = bits and 0xFFFFFFFFFL
        if (sampleRate !in 1..768_000 || bitDepth !in 4..32 || totalSamples <= 0L) return null
        val durMs = if (durationMs > 0L) durationMs else (totalSamples * 1000L) / sampleRate
        val kbps = if (sizeBytes > 0L && durMs > 0L) ((sizeBytes * 8L) / durMs).toInt().coerceAtLeast(1) else null
        return LocalAudioInfo(
            codec = "FLAC",
            mimeType = "audio/flac",
            sampleRateHz = sampleRate,
            bitDepth = bitDepth,
            channels = channels,
            bitrateKbps = kbps,
            bytes = sizeBytes,
            isLossless = true,
        )
    }

    /** Max bytes scanned from the beginning of a local audio file header when reading ISRC tags. */
    const val ISRC_HEADER_CAP_BYTES = 64 * 1024
    private val ISRC_PATTERN = Regex("^[A-Z]{2}[A-Z0-9]{3}[0-9]{7}$")

    /** Normalizes `"US-UM7-17-03861"` / `"usum71703861"` → `"USUM71703861"`; null if not a valid ISRC. */
    fun normalizeIsrc(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.uppercase(Locale.ROOT).filter { it.isLetterOrDigit() }
        return cleaned.takeIf { ISRC_PATTERN.matches(it) }
    }

    /**
     * Extracts a normalized ISRC strictly from bounded audio file header bytes (zero full-file read):
     * FLAC Vorbis comment `ISRC=`, MP3 ID3v2.3/v2.4 `TSRC` frame, or MP4/M4A `isrc` metadata atom.
     */
    fun extractIsrcFromHeader(bytes: ByteArray, mimeType: String? = null, displayName: String? = null): String? {
        if (bytes.size < 16) return null
        val codec = codecFromMimeOrName(mimeType, displayName)
        return when {
            bytes[0] == 0x66.toByte() && bytes[1] == 0x4C.toByte() && bytes[2] == 0x61.toByte() && bytes[3] == 0x43.toByte() ->
                extractFlacIsrc(bytes)
            bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte() ->
                extractId3v2Isrc(bytes)
            codec == "AAC" || codec == "ALAC" || hasMp4Ftyp(bytes) ->
                extractMp4Isrc(bytes)
            else -> null
        }
    }

    private fun extractFlacIsrc(bytes: ByteArray): String? {
        var pos = 4
        while (pos + 4 <= bytes.size) {
            val header = bytes[pos].toInt() and 0xFF
            val isLast = (header and 0x80) != 0
            val blockType = header and 0x7F
            val length = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            pos += 4
            if (length < 0 || pos + length > bytes.size) break
            if (blockType == 4) { // VORBIS_COMMENT
                parseVorbisCommentIsrc(bytes, pos, pos + length)?.let { return it }
            }
            pos += length
            if (isLast) break
        }
        return null
    }

    private fun parseVorbisCommentIsrc(bytes: ByteArray, start: Int, end: Int): String? {
        fun u32le(offset: Int): Int {
            if (offset + 4 > end) return -1
            return (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)
        }
        var pos = start
        val vendorLen = u32le(pos)
        if (vendorLen < 0 || pos + 4 + vendorLen > end) return null
        pos += 4 + vendorLen
        val count = u32le(pos)
        if (count < 0 || count > 4096) return null
        pos += 4
        repeat(count) {
            val len = u32le(pos)
            if (len < 0 || pos + 4 + len > end) return null
            pos += 4
            if (len in 5..64) {
                val entry = String(bytes, pos, len, Charsets.UTF_8)
                val eq = entry.indexOf('=')
                if (eq > 0 && entry.substring(0, eq).equals("ISRC", ignoreCase = true)) {
                    normalizeIsrc(entry.substring(eq + 1))?.let { return it }
                }
            }
            pos += len
        }
        return null
    }

    private fun extractId3v2Isrc(bytes: ByteArray): String? {
        if (bytes.size < 10) return null
        val major = bytes[3].toInt() and 0xFF
        if (major !in 3..4) return null
        val flags = bytes[5].toInt() and 0xFF
        val tagSize = synchsafe(bytes, 6)
        if (tagSize <= 0) return null
        val end = minOf(bytes.size, 10 + tagSize)
        var pos = 10
        // Skip extended header if present
        if ((flags and 0x40) != 0 && pos + 4 <= end) {
            val extSize = if (major == 4) synchsafe(bytes, pos) else u32be(bytes, pos)
            if (extSize <= 0) return null
            pos += extSize
        }
        while (pos + 10 <= end) {
            if (bytes[pos] == 0.toByte()) break
            val frameId = String(bytes, pos, 4, Charsets.ISO_8859_1)
            val frameSize = if (major == 4) synchsafe(bytes, pos + 4) else u32be(bytes, pos + 4)
            pos += 10
            if (frameSize <= 0 || pos + frameSize > end) break
            if (frameId == "TSRC" && frameSize >= 2) {
                val text = decodeId3Text(bytes, pos, frameSize)
                normalizeIsrc(text)?.let { return it }
            }
            pos += frameSize
        }
        return null
    }

    private fun decodeId3Text(bytes: ByteArray, offset: Int, length: Int): String {
        val encoding = bytes[offset].toInt() and 0xFF
        val payloadLen = length - 1
        val start = offset + 1
        if (payloadLen <= 0) return ""
        val raw = when (encoding) {
            1 -> String(bytes, start, payloadLen, Charsets.UTF_16)
            2 -> String(bytes, start, payloadLen, Charsets.UTF_16BE)
            3 -> String(bytes, start, payloadLen, Charsets.UTF_8)
            else -> String(bytes, start, payloadLen, Charsets.ISO_8859_1)
        }
        return raw.substringBefore('\u0000').trim()
    }

    private fun hasMp4Ftyp(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()

    private fun extractMp4Isrc(bytes: ByteArray): String? {
        // Look for "isrc" marker (case-insensitive) followed closely by a "data" atom payload.
        val ascii = String(bytes, 0, bytes.size, Charsets.ISO_8859_1)
        var idx = ascii.indexOf("isrc", ignoreCase = true)
        while (idx >= 0) {
            val windowEnd = minOf(bytes.size, idx + 80)
            val dataAt = ascii.indexOf("data", idx + 4)
            if (dataAt in (idx + 4) until windowEnd - 16) {
                val atomLen = u32be(bytes, dataAt - 4)
                val payloadStart = dataAt + 12
                val payloadEnd = minOf(bytes.size, dataAt - 4 + atomLen)
                if (atomLen in 20..80 && payloadEnd > payloadStart) {
                    val value = String(bytes, payloadStart, payloadEnd - payloadStart, Charsets.UTF_8)
                    normalizeIsrc(value)?.let { return it }
                }
            }
            idx = ascii.indexOf("isrc", idx + 4, ignoreCase = true)
        }
        return null
    }

    private fun synchsafe(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return -1
        return ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)
    }

    private fun u32be(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return -1
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    fun bitDepthFromPcmEncoding(encoding: Int): Int? = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 8
        AudioFormat.ENCODING_PCM_16BIT -> 16
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 32
        else -> null
    }
}

/**
 * Read-only metadata probe & atomic JSON disk cache for Local Library tracks.
 * Reads only the 42-byte header for FLAC files or calls MediaExtractor metadata read for other formats.
 */
object LocalAudioProbe {
    private const val CACHE_FILE = "local_audio_meta.json"
    private const val MAX_CACHE_ENTRIES = 4_000
    private val cache = ConcurrentHashMap<String, LocalAudioInfo>()
    private val persistLock = Any()
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val saveScheduled = AtomicBoolean(false)
    @Volatile private var loaded = false

    private fun cacheKey(track: LocalTrack): String =
        "${track.uri}|${track.sizeBytes}|${track.dateModifiedSec}"

    fun loadCache(context: Context) {
        if (loaded) return
        synchronized(persistLock) {
            if (loaded) return
            loaded = true
            val f = File(context.filesDir, CACHE_FILE)
            if (!f.isFile) return
            runCatching {
                val root = JSONObject(f.readText())
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    root.optJSONObject(k)?.let { cache[k] = LocalAudioInfo.fromJson(it) }
                }
            }
        }
    }

    fun cached(track: LocalTrack): LocalAudioInfo? = cache[cacheKey(track)]

    /** Strictly read-only inspection of [track]'s audio codec, sample rate, bit depth, bitrate, and header ISRC. */
    fun probe(context: Context, track: LocalTrack): LocalAudioInfo? {
        loadCache(context)
        val key = cacheKey(track)
        cache[key]?.takeIf { it.isrcChecked }?.let { return it }

        val existing = cache[key]
        val hint = LocalAudioMetaParser.hintFromMediaStore(
            track.mimeType, track.displayName, track.sizeBytes, track.durationMs, track.bitrateBps,
        )
        val base = existing
            ?: runCatching { readFlacHeader(context, track) }.getOrNull()
            ?: runCatching { readViaExtractor(context, track, hint) }.getOrNull()
            ?: hint
        val isrc = existing?.isrc ?: runCatching { readHeaderIsrc(context, track) }.getOrNull()
        val probed = (base ?: hint)?.copy(isrc = isrc, isrcChecked = true)
            ?: isrc?.let {
                LocalAudioInfo(
                    codec = LocalAudioMetaParser.codecFromMimeOrName(track.mimeType, track.displayName),
                    mimeType = track.mimeType.orEmpty(),
                    bytes = track.sizeBytes,
                    isrc = it,
                    isrcChecked = true,
                )
            }
        if (probed != null) {
            cache[key] = probed
            saveCache(context)
        }
        return probed
    }

    /** Reads at most [LocalAudioMetaParser.ISRC_HEADER_CAP_BYTES] from [track] strictly read-only for ISRC tags. */
    private fun readHeaderIsrc(context: Context, track: LocalTrack): String? {
        val buf = ByteArray(LocalAudioMetaParser.ISRC_HEADER_CAP_BYTES)
        val read = context.contentResolver.openInputStream(track.uri)?.use { input ->
            var total = 0
            while (total < buf.size) {
                val n = input.read(buf, total, buf.size - total)
                if (n <= 0) break
                total += n
            }
            total
        } ?: return null
        if (read < 16) return null
        val slice = if (read == buf.size) buf else buf.copyOf(read)
        return LocalAudioMetaParser.extractIsrcFromHeader(slice, track.mimeType, track.displayName)
    }

    private fun readFlacHeader(context: Context, track: LocalTrack): LocalAudioInfo? {
        val ext = track.displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = track.mimeType.orEmpty().lowercase(Locale.ROOT)
        if ("flac" !in mime && ext != "flac") return null
        val head = ByteArray(42)
        val read = context.contentResolver.openInputStream(track.uri)?.use { input ->
            var total = 0
            while (total < head.size) {
                val n = input.read(head, total, head.size - total)
                if (n <= 0) break
                total += n
            }
            total
        } ?: return null
        if (read < 42) return null
        return LocalAudioMetaParser.parseFlacHeader(head, track.sizeBytes, track.durationMs)
    }

    private fun readViaExtractor(context: Context, track: LocalTrack, hint: LocalAudioInfo?): LocalAudioInfo? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, track.uri, null)
            val audioIndex = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            val fmt = extractor.getTrackFormat(audioIndex)
            val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
            val codec = LocalAudioMetaParser.codecFromMimeOrName(mime, track.displayName)
                .ifBlank { hint?.codec.orEmpty() }
            val sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
            val channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
            val bitDepth = when {
                fmt.containsKey("bits-per-sample") -> fmt.getInteger("bits-per-sample").takeIf { it in 4..32 }
                Build.VERSION.SDK_INT >= 24 && fmt.containsKey(MediaFormat.KEY_PCM_ENCODING) ->
                    LocalAudioMetaParser.bitDepthFromPcmEncoding(fmt.getInteger(MediaFormat.KEY_PCM_ENCODING))
                else -> null
            }
            val bitrateKbps = when {
                fmt.containsKey(MediaFormat.KEY_BIT_RATE) -> (fmt.getInteger(MediaFormat.KEY_BIT_RATE) / 1000).takeIf { it > 0 }
                track.bitrateBps > 0 -> (track.bitrateBps / 1000).takeIf { it > 0 }
                track.sizeBytes > 0L && track.durationMs > 0L -> ((track.sizeBytes * 8L) / track.durationMs).toInt().takeIf { it > 0 }
                else -> null
            }
            LocalAudioInfo(
                codec = codec,
                mimeType = mime,
                sampleRateHz = sampleRate,
                bitDepth = bitDepth,
                channels = channels,
                bitrateKbps = bitrateKbps,
                bytes = track.sizeBytes,
                isLossless = LocalAudioMetaParser.isLosslessCodec(codec),
            )
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun saveCache(context: Context) {
        if (!saveScheduled.compareAndSet(false, true)) return
        val app = context.applicationContext
        saveScope.launch {
            delay(1_500L)
            saveScheduled.set(false)
            synchronized(persistLock) {
                runCatching {
                    val obj = JSONObject()
                    cache.entries.take(MAX_CACHE_ENTRIES).forEach { (k, v) -> obj.put(k, v.toJson()) }
                    writeTextSafely(File(app.filesDir, CACHE_FILE), obj.toString())
                }
            }
        }
    }
}
