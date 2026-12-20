/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.offline
import app.myspoti.host.android.AppLog

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import com.music.spotui.automix.AnalysisIdentity
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionAudio

/**
 * The songs an audio-source extension streams, kept in the media cache as they are read, and the
 * next one read whole ahead ([cacheAhead]): a song then plays on through a network that drops
 * (airplane mode, a tunnel) and a skip back plays from the phone. Keyed by the song (the
 * extension's address changes at each ask); downloads and files of the device are read as before.
 */
@OptIn(UnstableApi::class)
object ExtStreamCache {
    private fun key(uri: Uri) = key(uri.lastPathSegment.orEmpty())

    private fun cached(context: Context): CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(SongPlayer.mediaCache(context.applicationContext))
        .setUpstreamDataSourceFactory(OfflineCrypto.Factory(context))
        .setCacheKeyFactory { spec -> key(spec.uri) }
        // A cache that fails (full storage) never stops the song: it is read from the network.
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** The player's sources: an extension's song through the cache, anything else as before. */
    class Factory(private val context: Context) : DataSource.Factory {
        private val plain = OfflineCrypto.Factory(context)
        private val viaCache by lazy { cached(context) }
        override fun createDataSource(): DataSource = Routing(plain.createDataSource()) { viaCache.createDataSource() }
    }

    /** Opens [cachedSource] for an extension's song, [plain] for the rest. */
    private class Routing(private val plain: DataSource, private val cachedSource: () -> DataSource) : DataSource {
        private var cache: DataSource? = null
        private var active: DataSource = plain
        private val listeners = mutableListOf<TransferListener>()

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
            plain.addTransferListener(transferListener)
            cache?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            active = if (dataSpec.uri.scheme == ExtensionAudio.SCHEME)
                (cache ?: cachedSource().also { c -> listeners.forEach(c::addTransferListener); cache = c })
            else plain
            return active.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active.read(buffer, offset, length)
        override fun getUri(): Uri? = active.uri
        override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders
        override fun close() = active.close()
    }

    /** Encoded file identity, deliberately not the track-level analysis identity. */
    internal fun identity(s: app.myspoti.extensions.AudioStream): String = AnalysisIdentity.encoding(s)

    /** Every song's file identity as last cached, at most this many (then started over: each song's cache is dropped once). */
    private const val IDENTITIES_MAX = 1000
    private const val IDENTITIES = "ext_stream_identities"

    /**
     * An extension answered [stream] for the song [trackId]: when it is another file than the one the
     * cache holds for the song (or the cache's is not known), the song's cached bytes go before it is
     * read. Kept, the start of one file (its header) was read with the rest of another: a FLAC whose
     * frames no longer matched its header, read as one 11 MB frame, and the song stopped (heard as a
     * cut, the player then asking the extension again). Returns whether it was dropped.
     */
    fun answered(context: Context, trackId: String, stream: app.myspoti.extensions.AudioStream): Boolean {
        if (trackId.isBlank()) return false
        val prefs = context.getSharedPreferences(IDENTITIES, Context.MODE_PRIVATE)
        val now = identity(stream)
        val before = prefs.getString(trackId, null)
        if (!mustDrop(before, now)) return false
        val edit = prefs.edit()
        if (prefs.all.size >= IDENTITIES_MAX) edit.clear()
        edit.putString(trackId, now).apply()
        runCatching { SongPlayer.mediaCache(context.applicationContext).removeResource(key(trackId)) }
        if (before != null) AppLog.d("stream: $trackId is another file than the one cached, the cache of the song dropped")
        return true
    }

    /** The cached bytes of a song go unless they are known to be the same file as [now]. */
    internal fun mustDrop(before: String?, now: String): Boolean = before != now

    private fun key(trackId: String) = "ext:$trackId"

    /**
     * Progressive bounded preload cap: avoids downloading entire tracks into memory/cache while
     * guaranteeing instant gapless startup and resilience across transient network drops.
     */
    const val PRELOAD_WIFI_BYTES = 4L * 1024 * 1024
    const val PRELOAD_CONSTRAINED_BYTES = 1_536L * 1024

    /**
     * Reads the start of the song at [uri] into the cache up to [maxBytes] (capped to half the
     * media cache limit). Blocking; [keepGoing] false stops it. Off a metered network or using
     * [PRELOAD_CONSTRAINED_BYTES] for constrained devices. Returns bytes requested/buffered cap.
     */
    fun cacheAhead(
        context: Context,
        uri: Uri,
        maxBytes: Long = PRELOAD_WIFI_BYTES,
        keepGoing: () -> Boolean,
    ): Long {
        if (uri.scheme != ExtensionAudio.SCHEME) return 0L
        val halfLimit = (com.music.spotui.data.AppStorage.mediaCacheLimit() / 2).coerceAtLeast(512L * 1024)
        val cap = maxBytes.coerceIn(256L * 1024, halfLimit)
        val spec = DataSpec.Builder().setUri(uri).setLength(cap).build()
        var buffered = 0L
        val writer = CacheWriter(cached(context).createDataSource(), spec, null) { _, bytesCached, _ ->
            buffered = bytesCached
        }
        val watch = Thread {
            while (keepGoing()) runCatching { Thread.sleep(250) }.onFailure { return@Thread }
            writer.cancel()
        }.apply { isDaemon = true; name = "ext-cache-watch"; start() }
        try {
            writer.cache()
        } catch (_: java.io.EOFException) {
            // Remote file ended before reaching the bounded preload cap; keep the bytes already cached.
        } finally {
            watch.interrupt()
        }
        return buffered
    }
}
