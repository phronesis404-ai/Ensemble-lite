/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Tempo & catalogue audio-feature lookups for Spotify tracks, which the app cannot analyse locally.
 *
 * Lookup chain:
 *  - **Deezer** (BPM, no key)
 *  - **ReccoBeats** (`api.reccobeats.com/v1`, free & keyless, batch up to 40 Spotify IDs):
 *    provides BPM, musical key/mode, energy, danceability, valence, acousticness, instrumentalness,
 *    speechiness, and loudness.
 *  - **GetSongBPM** (`api.getsong.co`, optional user API key; attribution link to GetSongBPM.com):
 *    provides BPM, key (`open_key` / `key_of`), danceability, acousticness, and time signature.
 *  - **SonoVault** (optional user API key): BPM fallback.
 *
 * Unknown tempos and features stay unknown — never guessed or fabricated. Every value carries the
 * name of the service it came from so Zeek stays transparent.
 */
object ZeekTempo {
    data class Tempo(val bpm: Double, val source: String)

    /**
     * Catalogue-reported audio DNA for a Spotify track. Stored separately from local audio
     * analysis (`TrackAnalysis`) so catalogue estimates are never confused with waveform measurements.
     */
    data class AudioFeatures(
        val bpm: Double? = null,
        val source: String,
        /** 0..23 matching TrackAnalysis.key (0..11 major, 12..23 minor), or null if unknown. */
        val key: Int? = null,
        val energy: Double? = null,
        val danceability: Double? = null,
        val valence: Double? = null,
        val acousticness: Double? = null,
        val instrumentalness: Double? = null,
        val speechiness: Double? = null,
        val loudness: Double? = null,
        val timeSig: String? = null,
    )

    private sealed interface Outcome {
        data class Found(val tempo: Tempo, val features: AudioFeatures? = null) : Outcome
        /** The services answered and have no tempo for this track: worth remembering for a while. */
        data object Missing : Outcome
        /** Offline, rate limited or timed out: say nothing, try again next time. */
        data object Failed : Outcome
    }

    private data class Entry(val bpm: Double, val source: String, val at: Long)
    private data class FeatureEntry(val features: AudioFeatures, val at: Long)

    private const val DEEZER = "https://api.deezer.com"
    private const val RECCOBEATS = "https://api.reccobeats.com/v1"
    private const val GETSONGBPM = "https://api.getsong.co"
    private const val SONOVAULT = "https://api.sonovault.now"

    const val SOURCE_DEEZER = "Deezer"
    const val SOURCE_RECCOBEATS = "ReccoBeats"
    const val SOURCE_GETSONGBPM = "GetSongBPM"
    const val SOURCE_SONOVAULT = "SonoVault"

    private const val POSITIVE_TTL_MS = 30L * 24 * 60 * 60_000
    private const val NEGATIVE_TTL_MS = 12L * 60 * 60_000
    private const val RECCOBEATS_MISS_TTL_MS = 6L * 60 * 60_000
    private const val MAX_ENTRIES = 600
    private const val MAX_FEATURE_ENTRIES = 400
    private const val MAX_MISS_ENTRIES = 600
    private const val BACKOFF_MS = 60_000L
    private const val PARALLEL = 8
    private const val MAX_FALLBACK_LOOKUPS = 24
    private const val RECCOBEATS_BATCH_SIZE = 40

    private val SPOTIFY_ID_REGEX = Regex("[A-Za-z0-9]{22}")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http by lazy {
        OkHttpClient.Builder()
            .callTimeout(6_000, TimeUnit.MILLISECONDS)
            .connectTimeout(4_000, TimeUnit.MILLISECONDS)
            .readTimeout(5_000, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()
    }

    private data class BatchResult(
        val features: Map<String, AudioFeatures>,
        val ok: Boolean,
    )

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > MAX_ENTRIES
    }
    private val featuresCache = object : LinkedHashMap<String, FeatureEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FeatureEntry>?) = size > MAX_FEATURE_ENTRIES
    }
    private val reccoBeatsMissedAt = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > MAX_MISS_ENTRIES
    }

    /** Tempos found this run, by Spotify track id, so a queue row can show its BPM. */
    val known = mutableStateMapOf<String, Tempo>()

    /** Rich catalogue features (ReccoBeats / GetSongBPM) found this run, by Spotify track id. */
    val featuresKnown = mutableStateMapOf<String, AudioFeatures>()

    @Volatile private var loaded = false
    @Volatile private var reccoBeatsBackoffUntil = 0L
    @Volatile private var getSongBpmBackoffUntil = 0L
    @Volatile private var sonoVaultBackoffUntil = 0L

    /** Loads the disk cache off the main thread before ranking or mood switching. */
    suspend fun ensureLoadedAsync() {
        if (loaded) return
        val (warmFeatures, warmTempos) = withContext(Dispatchers.IO) {
            ensureLoaded()
            val now = System.currentTimeMillis()
            synchronized(lock) {
                val feats = LinkedHashMap<String, AudioFeatures>()
                val tempos = LinkedHashMap<String, Tempo>()
                featuresCache.entries.toList().takeLast(180).forEach { (id, entry) ->
                    if (now - entry.at <= POSITIVE_TTL_MS) {
                        feats[id] = entry.features
                        entry.features.bpm?.takeIf { it > 0.0 }?.let { bpm ->
                            tempos[id] = Tempo(bpm, entry.features.source)
                        }
                    }
                }
                feats to tempos
            }
        }
        if (warmFeatures.isNotEmpty() || warmTempos.isNotEmpty()) {
            withContext(Dispatchers.Main.immediate) {
                warmFeatures.forEach { (id, f) -> if (!featuresKnown.containsKey(id)) featuresKnown[id] = f }
                warmTempos.forEach { (id, t) -> if (!known.containsKey(id)) known[id] = t }
            }
        }
    }

    /** Cached rich catalogue features for [trackId], if available and fresh (never hits network). */
    fun cachedFeatures(trackId: String): AudioFeatures? {
        if (trackId.isBlank()) return null
        ensureLoaded()
        featuresKnown[trackId]?.let { return it }
        return synchronized(lock) {
            val entry = featuresCache[trackId] ?: return null
            if (System.currentTimeMillis() - entry.at > POSITIVE_TTL_MS) {
                featuresCache.remove(trackId)
                null
            } else entry.features
        }
    }

    /** Non-suspending cache lookup by Spotify track id or artist/title for consistent UI/share BPMs. */
    fun cachedTempo(trackId: String, title: String = "", artist: String = ""): Tempo? {
        if (trackId.isNotBlank()) {
            known[trackId]?.let { return it }
            cachedFeatures(trackId)?.let { f ->
                val bpm = f.bpm
                if (bpm != null && bpm > 0.0) return Tempo(bpm, f.source)
            }
        }
        if (title.isNotBlank()) {
            ensureLoaded()
            cached(keyOf(artist, title))?.takeIf { it.bpm > 0.0 }?.let { return Tempo(it.bpm, it.source) }
        }
        return null
    }

    /** The tempo of one track, or null when unknown, offline or the feature is off. */
    suspend fun lookup(
        title: String,
        artist: String,
        trackId: String? = null,
        allowReccoBeats: Boolean = true,
        persistImmediately: Boolean = true,
    ): Tempo? {
        if (!ZeekTempoPrefs.enabled || title.isBlank()) return null
        ensureLoadedAsync()
        val key = keyOf(artist, title)
        val validTrackId = trackId?.takeIf { it.matches(SPOTIFY_ID_REGEX) }

        // Check whether we already have a cached BPM (and fetch ReccoBeats features only if not already missed).
        val existing = cached(key)
        if (existing != null) {
            if (existing.bpm > 0.0) {
                val tempo = Tempo(existing.bpm, existing.source)
                if (validTrackId != null) {
                    recordKnown(mapOf(validTrackId to tempo))
                    if (allowReccoBeats && ZeekTempoPrefs.reccoBeatsEnabled &&
                        cachedFeatures(validTrackId) == null && !isReccoBeatsMissed(validTrackId)
                    ) {
                        val batch = withContext(Dispatchers.IO) { fetchReccoBeatsBatchResult(listOf(validTrackId)) }
                        val feats = batch.features[validTrackId]
                        if (feats != null) {
                            rememberFeatures(validTrackId, feats)
                            recordFeatures(mapOf(validTrackId to feats))
                            if (persistImmediately) persistFeatures()
                        } else if (batch.ok) {
                            markReccoBeatsMissed(validTrackId)
                        }
                    }
                }
                return tempo
            } else {
                // Only bypass a negative cache entry if ReccoBeats hasn't checked this Spotify ID yet.
                val canTryRecco = allowReccoBeats && validTrackId != null &&
                    ZeekTempoPrefs.reccoBeatsEnabled && cachedFeatures(validTrackId) == null &&
                    !isReccoBeatsMissed(validTrackId)
                if (!canTryRecco) return null
                val batch = withContext(Dispatchers.IO) { fetchReccoBeatsBatchResult(listOf(validTrackId)) }
                val feats = batch.features[validTrackId]
                if (feats != null) {
                    rememberFeatures(validTrackId, feats)
                    recordFeatures(mapOf(validTrackId to feats))
                    val rbBpm = feats.bpm
                    if (rbBpm != null && rbBpm > 0.0) {
                        val tempo = Tempo(rbBpm, SOURCE_RECCOBEATS)
                        remember(key, rbBpm, SOURCE_RECCOBEATS)
                        recordKnown(mapOf(validTrackId to tempo))
                        if (persistImmediately) { persist(); persistFeatures() }
                        return tempo
                    }
                    if (persistImmediately) persistFeatures()
                }
                if (batch.ok) markReccoBeatsMissed(validTrackId)
                return null
            }
        }

        val outcome = withContext(Dispatchers.IO) {
            try {
                fetch(title, artist, validTrackId, allowReccoBeats = allowReccoBeats)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                Outcome.Failed
            }
        }
        return when (outcome) {
            is Outcome.Found -> {
                remember(key, outcome.tempo.bpm, outcome.tempo.source)
                if (persistImmediately) persist()
                if (validTrackId != null) {
                    recordKnown(mapOf(validTrackId to outcome.tempo))
                    outcome.features?.let { feats ->
                        rememberFeatures(validTrackId, feats)
                        recordFeatures(mapOf(validTrackId to feats))
                        if (persistImmediately) persistFeatures()
                    }
                }
                outcome.tempo
            }
            Outcome.Missing -> {
                remember(key, 0.0, "")
                if (persistImmediately) persist()
                null
            }
            Outcome.Failed -> null
        }
    }

    /**
     * Tempos and optional rich audio features for a batch, by Spotify track id, within [budgetMs].
     * Fires one keyless ReccoBeats batch request for up to 40 uncached Spotify IDs so BPM + key +
     * energy + valence + danceability arrive in a single round-trip, then fills misses via
     * Deezer → GetSongBPM → SonoVault without double-querying ReccoBeats.
     */
    /** Fetches and caches ReccoBeats audio features (including energy) for up to 40 Spotify IDs. */
    suspend fun prefetchFeatures(trackIds: List<String>, budgetMs: Long = 3_500L): Map<String, AudioFeatures> {
        if (!ZeekTempoPrefs.enabled || !ZeekTempoPrefs.reccoBeatsEnabled || trackIds.isEmpty()) return emptyMap()
        ensureLoadedAsync()
        val need = trackIds
            .filter { it.matches(SPOTIFY_ID_REGEX) && cachedFeatures(it) == null && !isReccoBeatsMissed(it) }
            .distinct()
            .take(RECCOBEATS_BATCH_SIZE)
        if (need.isEmpty()) return emptyMap()
        val found = HashMap<String, AudioFeatures>()
        withTimeoutOrNull(budgetMs) {
            val result = withContext(Dispatchers.IO) { fetchReccoBeatsBatchResult(need) }
            if (result.ok) {
                need.forEach { id ->
                    val feats = result.features[id]
                    if (feats == null || feats.bpm == null || feats.bpm <= 0.0) {
                        markReccoBeatsMissed(id)
                    }
                }
            }
            if (result.features.isNotEmpty()) {
                result.features.forEach { (id, feats) ->
                    rememberFeatures(id, feats)
                    found[id] = feats
                }
                withContext(Dispatchers.IO) { persistFeatures() }
                recordFeatures(found)
            }
        }
        return found
    }

    suspend fun lookupAll(songs: List<SongsModel>, budgetMs: Long = 8_000L): Map<String, Tempo> {
        if (!ZeekTempoPrefs.enabled || songs.isEmpty()) return emptyMap()
        ensureLoadedAsync()
        val found = ConcurrentHashMap<String, Tempo>()
        val foundFeatures = ConcurrentHashMap<String, AudioFeatures>()
        val batchSongs = songs.take(RECCOBEATS_BATCH_SIZE)
        val attemptedReccoIds = java.util.Collections.synchronizedSet(HashSet<String>())
        val dirtyEntries = java.util.concurrent.atomic.AtomicBoolean(false)
        val dirtyFeatures = java.util.concurrent.atomic.AtomicBoolean(false)

        withTimeoutOrNull(budgetMs) {
            // Step 1: One single keyless batch call to ReccoBeats for up to 40 uncached Spotify IDs.
            if (ZeekTempoPrefs.reccoBeatsEnabled) {
                val needFeatures = batchSongs
                    .map { it.spotifyTrackId }
                    .filter { it.matches(SPOTIFY_ID_REGEX) && cachedFeatures(it) == null && !isReccoBeatsMissed(it) }
                    .distinct()
                    .take(RECCOBEATS_BATCH_SIZE)
                if (needFeatures.isNotEmpty()) {
                    val result = withContext(Dispatchers.IO) { fetchReccoBeatsBatchResult(needFeatures) }
                    if (result.ok) {
                        attemptedReccoIds.addAll(needFeatures)
                        needFeatures.forEach { id ->
                            val feats = result.features[id]
                            if (feats == null || feats.bpm == null || feats.bpm <= 0.0) {
                                markReccoBeatsMissed(id)
                            }
                        }
                    }
                    if (result.features.isNotEmpty()) {
                        result.features.forEach { (id, feats) ->
                            rememberFeatures(id, feats)
                            foundFeatures[id] = feats
                            dirtyFeatures.set(true)
                            val song = batchSongs.firstOrNull { it.spotifyTrackId == id }
                            val bpm = feats.bpm
                            if (song != null && bpm != null && bpm > 0.0) {
                                val tempo = Tempo(bpm, SOURCE_RECCOBEATS)
                                found[id] = tempo
                                remember(keyOf(leadArtist(song.singer), song.title), bpm, SOURCE_RECCOBEATS)
                                dirtyEntries.set(true)
                            }
                        }
                    }
                }
            }

            // Step 2: Check already-cached features/tempos first so cached tracks cost zero network calls.
            val needFallback = ArrayList<SongsModel>()
            for (song in batchSongs) {
                val id = song.spotifyTrackId.takeIf { it.matches(SPOTIFY_ID_REGEX) }
                if (id != null && !found.containsKey(id)) {
                    cachedFeatures(id)?.let { feats ->
                        foundFeatures.putIfAbsent(id, feats)
                        feats.bpm?.takeIf { it > 0.0 }?.let { bpm ->
                            found[id] = Tempo(bpm, feats.source)
                        }
                    }
                }
                if (id != null && found.containsKey(id)) continue
                cached(keyOf(leadArtist(song.singer), song.title))?.takeIf { it.bpm > 0.0 }?.let { e ->
                    if (id != null) found[id] = Tempo(e.bpm, e.source)
                    continue
                }
                needFallback += song
            }

            // Step 3: Fill remaining misses via Deezer → GetSongBPM → SonoVault (never double-query ReccoBeats).
            val gate = Semaphore(PARALLEL)
            coroutineScope {
                needFallback.take(MAX_FALLBACK_LOOKUPS).map { song ->
                    async {
                        val id = song.spotifyTrackId.takeIf { it.matches(SPOTIFY_ID_REGEX) }
                        val skipRecco = id != null && id in attemptedReccoIds
                        val tempo = gate.withPermit {
                            lookup(
                                title = song.title,
                                artist = leadArtist(song.singer),
                                trackId = id,
                                allowReccoBeats = !skipRecco,
                                persistImmediately = false,
                            )
                        }
                        if (tempo != null && id != null) {
                            found[id] = tempo
                            dirtyEntries.set(true)
                        }
                    }
                }.awaitAll()
            }
        }
        withContext(Dispatchers.IO) {
            if (dirtyEntries.get()) persist()
            if (dirtyFeatures.get()) persistFeatures()
        }
        if (found.isNotEmpty()) recordKnown(found)
        if (foundFeatures.isNotEmpty()) recordFeatures(foundFeatures)
        return found
    }

    /** SnapshotStateMap must only be mutated on Main to avoid concurrent composition races. */
    private suspend fun recordKnown(entries: Map<String, Tempo>) {
        if (entries.isEmpty()) return
        withContext(Dispatchers.Main.immediate) {
            if (known.size > 300) {
                val excess = known.size - 200
                known.keys.take(excess).forEach(known::remove)
            }
            known.putAll(entries)
        }
    }

    private suspend fun recordFeatures(entries: Map<String, AudioFeatures>) {
        if (entries.isEmpty()) return
        withContext(Dispatchers.Main.immediate) {
            if (featuresKnown.size > 260) {
                val excess = featuresKnown.size - 180
                featuresKnown.keys.take(excess).forEach(featuresKnown::remove)
            }
            featuresKnown.putAll(entries)
        }
    }

    /**
     * Drops cached "no BPM found" entries so tracks that previously missed are retried immediately
     * after the user enables ReccoBeats or supplies/updates a GetSongBPM or SonoVault API key.
     */
    internal fun clearNegativeCache() {
        val removed = synchronized(lock) {
            reccoBeatsMissedAt.clear()
            val iterator = cache.entries.iterator()
            var changed = false
            while (iterator.hasNext()) {
                if (iterator.next().value.bpm <= 0.0) {
                    iterator.remove()
                    changed = true
                }
            }
            changed
        }
        if (removed) persist()
    }

    private fun isReccoBeatsMissed(trackId: String): Boolean = synchronized(lock) {
        val at = reccoBeatsMissedAt[trackId] ?: return false
        if (System.currentTimeMillis() - at > RECCOBEATS_MISS_TTL_MS) {
            reccoBeatsMissedAt.remove(trackId)
            false
        } else true
    }

    private fun markReccoBeatsMissed(trackId: String) = synchronized(lock) {
        reccoBeatsMissedAt[trackId] = System.currentTimeMillis()
    }

    fun leadArtist(singer: String): String = singer.split(", ", " & ", " feat. ", " ft. ", " featuring ", "; ").first().trim()

    // ---- network ----------------------------------------------------------------------------

    private fun fetch(
        title: String,
        artist: String,
        spotifyTrackId: String?,
        allowReccoBeats: Boolean = true,
    ): Outcome {
        val clean = cleanTitle(title)
        var answered = false
        var transientFailure = false
        var deezerId: Long? = null
        val queries = listOf(
            "artist:\"${artist.replace('"', ' ')}\" track:\"${clean.replace('"', ' ')}\"",
            "$artist $clean",
        )
        var deezerAnswered = false
        for (query in queries) {
            val body = get("$DEEZER/search/track?q=${enc(query)}&limit=5") ?: continue
            if (isDeezerError(body)) {
                transientFailure = true
                continue
            }
            deezerAnswered = true
            answered = true
            deezerId = parseDeezerSearch(body).firstOrNull { matches(it, clean, artist) }?.id
            if (deezerId != null) break
        }
        if (!deezerAnswered && queries.isNotEmpty()) transientFailure = true

        var bpm = 0.0
        if (deezerId != null) {
            val body = get("$DEEZER/track/$deezerId")
            if (body != null && !isDeezerError(body)) {
                bpm = parseDeezerBpm(body) ?: 0.0
            } else {
                transientFailure = true
            }
        }
        if (bpm > 0.0) return Outcome.Found(Tempo(bpm, SOURCE_DEEZER))

        // Fallback 1: ReccoBeats (free, keyless, full audio features by Spotify ID).
        if (allowReccoBeats && ZeekTempoPrefs.reccoBeatsEnabled && spotifyTrackId != null && !isReccoBeatsMissed(spotifyTrackId)) {
            val rb = fetchReccoBeatsBatchResult(listOf(spotifyTrackId))
            if (rb.ok) {
                answered = true
                val feats = rb.features[spotifyTrackId]
                if (feats != null) {
                    val rbBpm = feats.bpm
                    if (rbBpm != null && rbBpm > 0.0) {
                        return Outcome.Found(Tempo(rbBpm, SOURCE_RECCOBEATS), feats)
                    }
                    rememberFeatures(spotifyTrackId, feats)
                }
                markReccoBeatsMissed(spotifyTrackId)
            } else {
                transientFailure = true
            }
        }

        // Fallback 2: GetSongBPM (optional user-supplied API key; requires GetSongBPM.com credit).
        if (ZeekTempoPrefs.getSongBpmKey.trim().isNotEmpty()) {
            val gs = fetchGetSongBpm(clean, artist)
            if (gs != null) {
                answered = true
                val gsBpm = gs.bpm
                if (gsBpm != null && gsBpm > 0.0) {
                    return Outcome.Found(Tempo(gsBpm, SOURCE_GETSONGBPM), gs)
                }
            } else if (System.currentTimeMillis() < getSongBpmBackoffUntil) {
                transientFailure = true
            }
        }

        // Fallback 3: SonoVault (optional user-supplied API key).
        if (ZeekTempoPrefs.sonoVaultKey.trim().isNotEmpty()) {
            val sv = sonoVaultBpm(clean, artist)
            if (sv != null) return Outcome.Found(Tempo(sv, SOURCE_SONOVAULT))
            if (System.currentTimeMillis() < sonoVaultBackoffUntil) transientFailure = true
        }

        // Never negative-cache a miss if an applicable provider failed transiently (429/5xx/timeout).
        return if (answered && !transientFailure) Outcome.Missing else Outcome.Failed
    }

    private fun fetchReccoBeatsBatchResult(spotifyTrackIds: List<String>): BatchResult {
        if (spotifyTrackIds.isEmpty() || System.currentTimeMillis() < reccoBeatsBackoffUntil) {
            return BatchResult(emptyMap(), ok = false)
        }
        val ids = spotifyTrackIds.distinct().take(RECCOBEATS_BATCH_SIZE)
        val url = "$RECCOBEATS/audio-features?ids=${ids.joinToString(",")}"
        return try {
            http.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { response ->
                if (response.code == 429) {
                    val retryAfterMs = response.header("Retry-After")?.trim()?.toLongOrNull()
                        ?.coerceIn(5L, 120L)?.times(1000L) ?: BACKOFF_MS
                    reccoBeatsBackoffUntil = System.currentTimeMillis() + retryAfterMs
                    return BatchResult(emptyMap(), ok = false)
                }
                if (!response.isSuccessful) return BatchResult(emptyMap(), ok = false)
                BatchResult(parseReccoBeatsBatch(response.body.string()), ok = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            BatchResult(emptyMap(), ok = false)
        }
    }

    private fun fetchGetSongBpm(title: String, artist: String): AudioFeatures? {
        val key = ZeekTempoPrefs.getSongBpmKey.trim()
        if (key.isEmpty() || System.currentTimeMillis() < getSongBpmBackoffUntil) return null
        val lookupQueries = buildList {
            if (artist.isNotBlank()) add("type=both&lookup=${enc("song:$title artist:$artist")}")
            add("type=song&lookup=${enc(title)}")
        }
        for (query in lookupQueries) {
            val url = "$GETSONGBPM/search/?api_key=${enc(key)}&$query"
            val body = try {
                http.newCall(Request.Builder().url(url).header("X-API-KEY", key).build()).execute().use { response ->
                    if (response.code == 429 || response.code == 401 || response.code == 403) {
                        getSongBpmBackoffUntil = System.currentTimeMillis() + BACKOFF_MS
                        return null
                    }
                    if (!response.isSuccessful) null else response.body.string()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            } ?: continue
            val matched = parseGetSongBpmSearch(body, title, artist) ?: continue
            if (matched.bpm != null) return matched
            val songId = parseGetSongBpmMatchId(body, title, artist) ?: continue
            val detailUrl = "$GETSONGBPM/song/?api_key=${enc(key)}&id=${enc(songId)}"
            val detailBody = try {
                http.newCall(Request.Builder().url(detailUrl).header("X-API-KEY", key).build()).execute().use { response ->
                    if (!response.isSuccessful) null else response.body.string()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            } ?: continue
            parseGetSongBpmSong(detailBody)?.let { return it }
        }
        return null
    }

    private fun sonoVaultBpm(title: String, artist: String): Double? {
        val key = ZeekTempoPrefs.sonoVaultKey.trim()
        if (key.isEmpty() || System.currentTimeMillis() < sonoVaultBackoffUntil) return null
        val url = "$SONOVAULT/v1/tracks/search?title=${enc(title)}" + if (artist.isNotBlank()) "&artist=${enc(artist)}" else ""
        return try {
            http.newCall(Request.Builder().url(url).header("x-api-key", key).build()).execute().use { response ->
                if (response.code == 429) {
                    sonoVaultBackoffUntil = System.currentTimeMillis() + BACKOFF_MS
                    return null
                }
                if (!response.isSuccessful) return null
                parseSonoVaultBpm(response.body.string())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
    }

    private fun get(url: String): String? = try {
        http.newCall(Request.Builder().url(url).build()).execute().use { if (it.isSuccessful) it.body.string() else null }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    // ---- parsing and matching (pure, unit-tested) --------------------------------------------

    internal data class DeezerHit(val id: Long, val title: String, val artist: String)

    /** Deezer reports errors as a 200 with an "error" object. */
    internal fun isDeezerError(body: String): Boolean =
        runCatching { json.parseToJsonElement(body).jsonObject.containsKey("error") }.getOrDefault(true)

    internal fun parseDeezerSearch(body: String): List<DeezerHit> = runCatching {
        (json.parseToJsonElement(body).jsonObject["data"] as? JsonArray).orEmpty().mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val id = (o["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val title = (o["title"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val artist = ((o["artist"] as? JsonObject)?.get("name") as? JsonPrimitive)?.content.orEmpty()
            DeezerHit(id, title, artist)
        }
    }.getOrDefault(emptyList())

    /** Deezer's `bpm` is 0 for tracks it has not analysed; that is "unknown", not a tempo. */
    internal fun parseDeezerBpm(body: String): Double? = runCatching {
        val bpm = (json.parseToJsonElement(body).jsonObject["bpm"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        normalizeBpm(bpm)
    }.getOrNull()

    /**
     * Parses ReccoBeats `GET /v1/audio-features?ids=...` payload:
     * `{"content": [{"href": "https://open.spotify.com/track/<id>", "tempo": ..., "key": 0..11, "mode": 0|1, ...}]}`.
     */
    internal fun parseReccoBeatsBatch(body: String): Map<String, AudioFeatures> = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val items = (root["content"] as? JsonArray) ?: return@runCatching emptyMap()
        val out = LinkedHashMap<String, AudioFeatures>()
        for (element in items) {
            val o = element as? JsonObject ?: continue
            val href = (o["href"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val trackId = href.substringAfterLast('/').substringBefore('?').trim()
            if (!trackId.matches(SPOTIFY_ID_REGEX)) continue
            val bpm = normalizeBpm(o.doubleField("tempo"))
            val rawKey = o.intField("key")
            val rawMode = o.intField("mode")
            val trackKey = if (rawKey != null && rawKey in 0..11 && (rawMode == 0 || rawMode == 1)) {
                rawKey + if (rawMode == 0) 12 else 0
            } else null
            out[trackId] = AudioFeatures(
                bpm = bpm,
                source = SOURCE_RECCOBEATS,
                key = trackKey,
                energy = unitField(o.doubleField("energy")),
                danceability = unitField(o.doubleField("danceability")),
                valence = unitField(o.doubleField("valence")),
                acousticness = unitField(o.doubleField("acousticness")),
                instrumentalness = unitField(o.doubleField("instrumentalness")),
                speechiness = unitField(o.doubleField("speechiness")),
                loudness = o.doubleField("loudness")?.takeIf { it.isFinite() && it in -60.0..10.0 },
            )
        }
        out
    }.getOrDefault(emptyMap())

    /**
     * Parses GetSongBPM `/search/` response (`{"search": [...]}`). Handles live quirks:
     * `tempo` as string or number, `artist` as object or array, `danceability`/`acousticness` on 0..100.
     */
    internal fun parseGetSongBpmSearch(body: String, title: String, artist: String): AudioFeatures? = runCatching {
        val hit = findGetSongBpmHit(body, title, artist) ?: return@runCatching null
        featuresFromGetSongBpmObject(hit)
    }.getOrNull()

    internal fun parseGetSongBpmMatchId(body: String, title: String, artist: String): String? = runCatching {
        val hit = findGetSongBpmHit(body, title, artist) ?: return@runCatching null
        (hit["id"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
    }.getOrNull()

    /** Parses GetSongBPM `/song/?id=...` response (`{"song": {...}}`). */
    internal fun parseGetSongBpmSong(body: String): AudioFeatures? = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val song = (root["song"] as? JsonObject) ?: return@runCatching null
        featuresFromGetSongBpmObject(song)
    }.getOrNull()

    private fun findGetSongBpmHit(body: String, title: String, artist: String): JsonObject? {
        val root = json.parseToJsonElement(body).jsonObject
        val items = (root["search"] as? JsonArray) ?: return null
        val clean = cleanTitle(title)
        for (element in items) {
            val o = element as? JsonObject ?: continue
            val hitTitle = (o["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val artistName = when (val rawArtist = o["artist"]) {
                is JsonObject -> (rawArtist["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                is JsonArray -> ((rawArtist.firstOrNull() as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull.orEmpty()
                else -> ""
            }
            if (matches(DeezerHit(0L, hitTitle, artistName), clean, artist)) return o
        }
        return null
    }

    private fun featuresFromGetSongBpmObject(o: JsonObject): AudioFeatures? {
        val bpm = normalizeBpm(o.doubleField("tempo"))
        val key = parseKeyName((o["key_of"] as? JsonPrimitive)?.contentOrNull)
            ?: parseOpenKey((o["open_key"] as? JsonPrimitive)?.contentOrNull)
        val dance = o.doubleField("danceability")?.let { if (it > 1.0) it / 100.0 else it }?.let(::unitField)
        val acoustic = o.doubleField("acousticness")?.let { if (it > 1.0) it / 100.0 else it }?.let(::unitField)
        val timeSig = (o["time_sig"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
        if (bpm == null && key == null && dance == null && acoustic == null) return null
        return AudioFeatures(
            bpm = bpm,
            source = SOURCE_GETSONGBPM,
            key = key,
            danceability = dance,
            acousticness = acoustic,
            timeSig = timeSig,
        )
    }

    /** Parses Open Key notation (`1d`..`12d` major, `1m`..`12m` minor) into `TrackAnalysis.key` (0..23). */
    internal fun parseOpenKey(openKey: String?): Int? {
        val clean = openKey?.trim()?.lowercase() ?: return null
        val match = Regex("""^(\d{1,2})([dm])$""").matchEntire(clean) ?: return null
        val num = match.groupValues[1].toIntOrNull() ?: return null
        if (num !in 1..12) return null
        val majorPitches = intArrayOf(0, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10, 5)
        val minorPitches = intArrayOf(9, 4, 11, 6, 1, 8, 3, 10, 5, 0, 7, 2)
        return if (match.groupValues[2] == "d") majorPitches[num - 1] else minorPitches[num - 1] + 12
    }

    /** Parses standard key labels (`C`, `C#m`, `Db`, `F#`, `Bbm`, etc.) into `TrackAnalysis.key` (0..23). */
    internal fun parseKeyName(label: String?): Int? {
        val raw = label?.trim() ?: return null
        val match = Regex("""^([A-Ga-g])([#b♯♭]?)(m|min|minor|maj|major)?$""").matchEntire(raw) ?: return null
        val base = when (match.groupValues[1].uppercase()) {
            "C" -> 0; "D" -> 2; "E" -> 4; "F" -> 5; "G" -> 7; "A" -> 9; "B" -> 11
            else -> return null
        }
        val accidental = when (match.groupValues[2]) {
            "#", "♯" -> 1; "b", "♭" -> -1; else -> 0
        }
        val pitch = Math.floorMod(base + accidental, 12)
        val minor = match.groupValues[3].lowercase() in setOf("m", "min", "minor")
        return if (minor) pitch + 12 else pitch
    }

    /** The extension's reading of SonoVault: `results[0]`, `data[0]`, `track` or the root. */
    internal fun parseSonoVaultBpm(body: String): Double? = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val first = ((root["results"] as? JsonArray) ?: (root["data"] as? JsonArray))?.firstOrNull() as? JsonObject
            ?: (root["track"] as? JsonObject) ?: root
        val bpm = first.doubleField("bpm") ?: 0.0
        bpm.takeIf { it.isFinite() && it >= MIN_BPM && it <= MAX_BPM }?.let { Math.round(it).toDouble() }
    }.getOrNull()

    private fun JsonObject.doubleField(name: String): Double? {
        val p = this[name] as? JsonPrimitive ?: return null
        return p.doubleOrNull ?: p.contentOrNull?.trim()?.toDoubleOrNull()
    }

    private fun JsonObject.intField(name: String): Int? {
        val p = this[name] as? JsonPrimitive ?: return null
        return p.intOrNull ?: p.contentOrNull?.trim()?.toIntOrNull()
    }

    private fun normalizeBpm(raw: Double?): Double? =
        raw?.takeIf { it.isFinite() && it >= MIN_BPM && it <= MAX_BPM }?.let { Math.round(it * 10.0) / 10.0 }

    private fun unitField(raw: Double?): Double? =
        raw?.takeIf { it.isFinite() && it in 0.0..1.0 }

    /**
     * Harmless edition/credit tags are stripped for lookup & matching, while tempo-changing
     * versions (remix, live, acoustic, instrumental, karaoke, slowed, sped up) remain distinct.
     */
    internal fun cleanTitle(title: String): String = title
        .replace(Regex("""\s*[(\[]\s*(feat|ft|with)\b.*?[)\]]""", RegexOption.IGNORE_CASE), "")
        .replace(
            Regex(
                """\s*[(\[]\s*(explicit|clean|radio\s+edit|single\s+version|album\s+version|original\s+mix|bonus\s+track|mono|stereo|\d{4}\s+remaster(?:ed)?(?:\s+version)?|remaster(?:ed)?(?:\s+version|\s+\d{4})?|from\s+["'“”]?[^)\]]+["'“”]?)\s*[)\]]""",
                RegexOption.IGNORE_CASE,
            ),
            "",
        )
        .replace(
            Regex(
                """\s+-\s+(\d{4}\s+)?(remaster(ed)?(\s+version)?|single\s+version|album\s+version|radio\s+edit|original\s+mix|explicit|clean|bonus\s+track|mono|stereo|from\s+.*)\b.*$""",
                RegexOption.IGNORE_CASE,
            ),
            "",
        )
        .trim()

    internal fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .replace('’', '\'')
        .replace('‘', '\'')
        .replace('“', '"')
        .replace('”', '"')
        .lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

    private val VARIANT_TOKENS = listOf(
        "remix",
        "live",
        "acoustic",
        "instrumental",
        "karaoke",
        "sped up",
        "slowed",
        "acapella",
        "a cappella",
        "demo",
    )

    internal fun matches(hit: DeezerHit, title: String, artist: String): Boolean {
        val rawWanted = normalize(title)
        val rawGot = normalize(hit.title)
        val wantedTitle = normalize(cleanTitle(title))
        val gotTitle = normalize(cleanTitle(hit.title))
        val titleOk = wantedTitle.isNotEmpty() && wantedTitle == gotTitle
        // Different performance versions often have different tempos: check against the raw title too
        // so stripping a tag can never accidentally pair a remix/live/slowed cut with the studio cut.
        val variantMismatch = VARIANT_TOKENS.any { token ->
            rawWanted.contains(token) != rawGot.contains(token)
        }
        val wantedArtist = normalize(artist)
        val gotArtist = normalize(hit.artist)
        val artistOk = wantedArtist.isEmpty() || gotArtist.isEmpty() || wantedArtist == gotArtist ||
            gotArtist.contains(wantedArtist) || wantedArtist.contains(gotArtist)
        return titleOk && !variantMismatch && artistOk
    }

    private fun keyOf(artist: String, title: String) = "${normalize(artist)}|${normalize(cleanTitle(title))}"

    private const val MIN_BPM = 40.0
    private const val MAX_BPM = 240.0

    // ---- cache ----------------------------------------------------------------------------

    private fun cached(key: String): Entry? = synchronized(lock) {
        val entry = cache[key] ?: return null
        val ttl = if (entry.bpm > 0.0) POSITIVE_TTL_MS else NEGATIVE_TTL_MS
        if (System.currentTimeMillis() - entry.at > ttl) { cache.remove(key); null } else entry
    }

    private fun remember(key: String, bpm: Double, source: String) = synchronized(lock) {
        cache[key] = Entry(bpm, source, System.currentTimeMillis())
    }

    private fun rememberFeatures(trackId: String, features: AudioFeatures) = synchronized(lock) {
        featuresCache[trackId] = FeatureEntry(features, System.currentTimeMillis())
    }

    private fun prefs() = Graph.app.getSharedPreferences("zeek_tempo_cache", android.content.Context.MODE_PRIVATE)

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            runCatching {
                val raw = prefs().getString("entries", null)
                if (raw != null) {
                    (json.parseToJsonElement(raw) as? JsonObject)?.forEach { (key, value) ->
                        val parts = (value as? JsonPrimitive)?.content?.split(';') ?: return@forEach
                        val bpm = parts.getOrNull(0)?.toDoubleOrNull() ?: return@forEach
                        val at = parts.getOrNull(2)?.toLongOrNull() ?: return@forEach
                        cache[key] = Entry(bpm, parts.getOrNull(1).orEmpty(), at)
                    }
                }
                val featRaw = prefs().getString("feature_entries", null)
                if (featRaw != null) {
                    (json.parseToJsonElement(featRaw) as? JsonObject)?.forEach { (trackId, value) ->
                        val o = value as? JsonObject ?: return@forEach
                        val at = o.doubleField("at")?.toLong() ?: return@forEach
                        val src = (o["s"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        if (src.isBlank()) return@forEach
                        featuresCache[trackId] = FeatureEntry(
                            AudioFeatures(
                                bpm = normalizeBpm(o.doubleField("b")),
                                source = src,
                                key = o.intField("k")?.takeIf { it in 0..23 },
                                energy = unitField(o.doubleField("e")),
                                danceability = unitField(o.doubleField("d")),
                                valence = unitField(o.doubleField("v")),
                                acousticness = unitField(o.doubleField("a")),
                                instrumentalness = unitField(o.doubleField("i")),
                                speechiness = unitField(o.doubleField("sp")),
                                loudness = o.doubleField("l")?.takeIf { it.isFinite() && it in -60.0..10.0 },
                                timeSig = (o["ts"] as? JsonPrimitive)?.contentOrNull,
                            ),
                            at,
                        )
                    }
                }
            }
            loaded = true
        }
    }

    private fun persist() {
        val snapshot = synchronized(lock) { cache.entries.map { it.key to it.value } }
        val text = JsonObject(snapshot.associate { (key, e) -> key to JsonPrimitive("${e.bpm};${e.source};${e.at}") }).toString()
        runCatching { prefs().edit().putString("entries", text).apply() }
    }

    private fun persistFeatures() {
        val snapshot = synchronized(lock) { featuresCache.entries.map { it.key to it.value } }
        val map = LinkedHashMap<String, JsonObject>(snapshot.size)
        for ((id, entry) in snapshot) {
            val f = entry.features
            val fields = LinkedHashMap<String, JsonPrimitive>()
            fields["at"] = JsonPrimitive(entry.at)
            fields["s"] = JsonPrimitive(f.source)
            f.bpm?.let { fields["b"] = JsonPrimitive(it) }
            f.key?.let { fields["k"] = JsonPrimitive(it) }
            f.energy?.let { fields["e"] = JsonPrimitive(it) }
            f.danceability?.let { fields["d"] = JsonPrimitive(it) }
            f.valence?.let { fields["v"] = JsonPrimitive(it) }
            f.acousticness?.let { fields["a"] = JsonPrimitive(it) }
            f.instrumentalness?.let { fields["i"] = JsonPrimitive(it) }
            f.speechiness?.let { fields["sp"] = JsonPrimitive(it) }
            f.loudness?.let { fields["l"] = JsonPrimitive(it) }
            f.timeSig?.let { fields["ts"] = JsonPrimitive(it) }
            map[id] = JsonObject(fields)
        }
        runCatching { prefs().edit().putString("feature_entries", JsonObject(map).toString()).apply() }
    }
}

/** How far a candidate's tempo may sit from the one playing, as in the extension's BPM range. */
enum class TempoRange(val tolerance: Double, val label: String) {
    TIGHT(0.04, "Tight (±4%)"),
    NORMAL(0.08, "Normal (±8%)"),
    WIDE(0.12, "Wide (±12%)");

    /** True when [candidate] is within the range of [current]; half and double time count as a match. */
    fun accepts(current: Double, candidate: Double, halfDouble: Boolean): Boolean {
        if (!current.isFinite() || !candidate.isFinite() || current <= 0.0 || candidate <= 0.0) return false
        var distance = abs(candidate - current)
        if (halfDouble) distance = minOf(distance, abs(candidate * 2 - current), abs(candidate / 2 - current))
        return distance / current <= tolerance
    }
}

/** DJ tempo & audio-feature settings, kept beside the other Zeek state. */
object ZeekTempoPrefs {
    private const val FILE = "zeek_tempo_prefs"
    private fun sp() = Graph.app.getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE)

    private val enabledState = mutableStateOf(sp().getBoolean("enabled", true))
    private val rangeState = mutableIntStateOf(sp().getInt("range", TempoRange.NORMAL.ordinal))
    private val halfDoubleState = mutableStateOf(sp().getBoolean("half_double", true))
    private val reccoBeatsEnabledState = mutableStateOf(sp().getBoolean("reccobeats_enabled", true))
    private val getSongBpmKeyState = mutableStateOf(sp().getString("getsongbpm_key", "").orEmpty())
    private val sonoVaultKeyState = mutableStateOf(sp().getString("sonovault_key", "").orEmpty())

    val enabled: Boolean get() = enabledState.value
    val range: Int get() = rangeState.intValue
    val halfDouble: Boolean get() = halfDoubleState.value
    val reccoBeatsEnabled: Boolean get() = reccoBeatsEnabledState.value
    val getSongBpmKey: String get() = getSongBpmKeyState.value
    val sonoVaultKey: String get() = sonoVaultKeyState.value

    val tempoRange: TempoRange get() = TempoRange.entries.getOrElse(range) { TempoRange.NORMAL }

    fun setEnabled(value: Boolean) { enabledState.value = value; sp().edit().putBoolean("enabled", value).apply() }
    fun setRange(value: TempoRange) { rangeState.intValue = value.ordinal; sp().edit().putInt("range", value.ordinal).apply() }
    fun setHalfDouble(value: Boolean) { halfDoubleState.value = value; sp().edit().putBoolean("half_double", value).apply() }
    fun setReccoBeatsEnabled(value: Boolean) {
        val changed = value != reccoBeatsEnabledState.value
        reccoBeatsEnabledState.value = value
        sp().edit().putBoolean("reccobeats_enabled", value).apply()
        if (changed && value) ZeekTempo.clearNegativeCache()
    }
    fun setGetSongBpmKey(value: String) {
        val cleaned = value.trim()
        val changed = cleaned != getSongBpmKeyState.value
        getSongBpmKeyState.value = cleaned
        sp().edit().putString("getsongbpm_key", cleaned).apply()
        if (changed && cleaned.isNotEmpty()) ZeekTempo.clearNegativeCache()
    }
    fun setSonoVaultKey(value: String) {
        val cleaned = value.trim()
        val changed = cleaned != sonoVaultKeyState.value
        sonoVaultKeyState.value = cleaned
        sp().edit().putString("sonovault_key", cleaned).apply()
        if (changed && cleaned.isNotEmpty()) ZeekTempo.clearNegativeCache()
    }
}
