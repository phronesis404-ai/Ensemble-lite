/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.local

import com.music.spotui.data.entity.SongsModel
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** How a local library file was verified to represent the same recording as a queued track. */
enum class LocalMatchMethod {
    ISRC,
    METADATA,
}

/**
 * Pure-JVM metadata matcher connecting streaming catalog tracks with files in the user's
 * existing Local Library (e.g. FLAC/ALAC/WAV/MP3) without copying, moving, or altering files.
 */
data class LocalLibraryMatch(
    val track: LocalTrack,
    val score: Int,
    val durationDeltaMs: Long,
    val albumMatched: Boolean,
    val audioHint: LocalAudioInfo? = null,
    val method: LocalMatchMethod = LocalMatchMethod.METADATA,
)

/** Summary of how much of a streaming album or playlist is already stored locally. */
data class CollectionLocalMatch(
    val matchesByTrackId: Map<String, LocalLibraryMatch>,
    val totalTrackCount: Int,
) {
    val matchedCount: Int get() = matchesByTrackId.size
    val allMatched: Boolean get() = totalTrackCount > 0 && matchedCount >= totalTrackCount
    val anyMatched: Boolean get() = matchedCount > 0
}

/** Pre-bucketed ISRC + title index so matching large playlists/albums stays O(1)/O(N). */
class LocalLibraryIndex internal constructor(
    val allTracks: List<LocalTrack>,
    private val byCoreTitle: Map<String, List<IndexedTrack>>,
    private val byIsrc: Map<String, List<IndexedTrack>> = emptyMap(),
) {
    internal data class IndexedTrack(
        val track: LocalTrack,
        val coreTitle: String,
        val editions: Set<String>,
        val artists: Set<String>,
        val artistNorm: String,
        val albumNorm: String,
        val isrc: String?,
        val qualityRank: Int,
        val audioHint: LocalAudioInfo?,
    )

    val isEmpty: Boolean get() = allTracks.isEmpty()

    companion object {
        /** Max duration difference considered the same recording (Spotify reports whole seconds). */
        const val MAX_DURATION_DELTA_MS = 3_000L
        /** Sanity tolerance for ISRC-verified files (guards against truncated/corrupt rips sharing an ISRC tag). */
        const val MAX_ISRC_DURATION_DELTA_MS = 10_000L
        private const val MIN_MATCH_SCORE = 68

        private val COMBINING_MARKS = Regex("\\p{Mn}+")
        private val FEAT_SUFFIX = Regex("""(?i)\s*[\(\[]\s*(?:feat|ft|featuring)\b[^\)\]]*[\)\]]""")
        private val FEAT_INLINE = Regex("""(?i)\s+(?:feat|ft|featuring)\.?\s+.*$""")
        private val REMASTER_TAG = Regex("""(?i)\s*(?:[\(\[]\s*(?:\d{4}\s+)?remaster(?:ed)?(?:\s+\d{4})?\s*[\)\]]|[-–—]\s*(?:\d{4}\s+)?remaster(?:ed)?(?:\s+\d{4})?)""")
        private val EDITION_MARKERS = listOf(
            "live", "acoustic", "remix", "instrumental", "demo",
            "karaoke", "acapella", "a cappella", "slowed", "sped up", "nightcore", "radio edit", "extended",
        )
        private val EDITION_PATTERN_STR = EDITION_MARKERS.joinToString("|") { Regex.escape(it) }
        private val EDITION_PAREN = Regex("""(?i)\s*[\(\[][^\)\]]*\b(?:$EDITION_PATTERN_STR)\b[^\)\]]*[\)\]]""")
        private val EDITION_DASH = Regex("""(?i)\s+[-–—]\s+[^-–—]*\b(?:$EDITION_PATTERN_STR)\b.*$""")
        private val ARTIST_SPLIT = Regex("""(?i)\s*(?:,|&|;|/|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b|\bx\b)\s*""")

        /** Builds an in-memory ISRC + title-bucketed index ignoring radio streams and spoken word. */
        fun build(
            tracks: List<LocalTrack>,
            audioInfoLookup: (LocalTrack) -> LocalAudioInfo? = { null },
        ): LocalLibraryIndex {
            val buckets = HashMap<String, MutableList<IndexedTrack>>()
            val isrcBuckets = HashMap<String, MutableList<IndexedTrack>>()
            val filtered = tracks.filter { !it.isRadio && !it.speech }
            for (t in filtered) {
                val info = audioInfoLookup(t) ?: LocalAudioMetaParser.hintFromMediaStore(
                    t.mimeType, t.displayName, t.sizeBytes, t.durationMs, t.bitrateBps,
                )
                val normalizedIsrc = LocalAudioMetaParser.normalizeIsrc(info?.isrc ?: t.isrc)
                val core = coreTitle(t.title)
                if (core.isEmpty() && normalizedIsrc == null) continue
                val entry = IndexedTrack(
                    track = t,
                    coreTitle = core,
                    editions = extractEditions(t.title),
                    artists = splitArtists(t.artist),
                    artistNorm = alphaNum(t.artist),
                    albumNorm = alphaNum(cleanRemaster(t.album)),
                    isrc = normalizedIsrc,
                    qualityRank = info?.qualityRank() ?: 0,
                    audioHint = info,
                )
                if (normalizedIsrc != null) {
                    isrcBuckets.getOrPut(normalizedIsrc) { ArrayList(2) }.add(entry)
                }
                if (core.isNotEmpty()) {
                    buckets.getOrPut(core) { ArrayList(2) }.add(entry)
                }
            }
            return LocalLibraryIndex(filtered, buckets, isrcBuckets)
        }

        /**
         * Verifies whether a local file represents the same recording as [song]:
         * 1. Exact normalized ISRC match (with sanity duration guard), choosing highest fidelity.
         * 2. Strict metadata match requiring core title + identical edition + non-empty matching artist
         *    + duration tolerance (or matching album when duration is missing on either side).
         * Title-only matches are never accepted.
         */
        fun match(song: SongsModel, index: LocalLibraryIndex, isrc: String? = null): LocalLibraryMatch? {
            if (index.isEmpty) return null
            if (song.url.startsWith("episode:") || song.url.startsWith("chapter:")) return null

            val songIsrc = LocalAudioMetaParser.normalizeIsrc(isrc)
            if (songIsrc != null) {
                val isrcHits = index.byIsrc[songIsrc]
                if (!isrcHits.isNullOrEmpty()) {
                    val songAlbumNorm = alphaNum(cleanRemaster(song.album))
                    var best: LocalLibraryMatch? = null
                    var bestQuality = -1
                    for (cand in isrcHits) {
                        val durDelta = if (song.durationMs > 0 && cand.track.durationMs > 0L) {
                            abs(cand.track.durationMs - song.durationMs)
                        } else {
                            0L
                        }
                        if (song.durationMs > 0 && cand.track.durationMs > 0L && durDelta > MAX_ISRC_DURATION_DELTA_MS) {
                            continue
                        }
                        val albumMatched = songAlbumNorm.isNotEmpty() && cand.albumNorm.isNotEmpty() &&
                            (songAlbumNorm == cand.albumNorm || songAlbumNorm in cand.albumNorm || cand.albumNorm in songAlbumNorm)
                        val better = best == null ||
                            cand.qualityRank > bestQuality ||
                            (cand.qualityRank == bestQuality && durDelta < best.durationDeltaMs)
                        if (better) {
                            best = LocalLibraryMatch(
                                track = cand.track,
                                score = 100,
                                durationDeltaMs = durDelta,
                                albumMatched = albumMatched,
                                audioHint = cand.audioHint,
                                method = LocalMatchMethod.ISRC,
                            )
                            bestQuality = cand.qualityRank
                        }
                    }
                    if (best != null) return best
                }
            }

            if (song.title.isBlank()) return null
            val core = coreTitle(song.title)
            if (core.isEmpty()) return null
            val candidates = index.byCoreTitle[core] ?: return null

            val songEditions = extractEditions(song.title)
            val songArtists = splitArtists(song.singer)
            val songArtistNorm = alphaNum(song.singer)
            val songAlbumNorm = alphaNum(cleanRemaster(song.album))
            // Never allow title-only matching when artist is missing on the queued track.
            if (songArtistNorm.isEmpty()) return null

            var best: LocalLibraryMatch? = null
            var bestQuality = -1

            for (cand in candidates) {
                // Reject conflicting recording ISRCs when both sides declare one.
                if (songIsrc != null && cand.isrc != null && cand.isrc != songIsrc) continue

                // Keep edition variants strictly distinct so "Song" never matches "Song (Live)" or "Song (Remix)".
                if (songEditions != cand.editions) continue

                // Require a non-empty matching artist on both sides.
                val artistScore = scoreArtists(songArtists, songArtistNorm, cand.artists, cand.artistNorm)
                if (artistScore < 0) continue

                val bothDurationsKnown = song.durationMs > 0 && cand.track.durationMs > 0L
                val durDelta = if (bothDurationsKnown) {
                    abs(cand.track.durationMs - song.durationMs)
                } else {
                    0L
                }
                if (bothDurationsKnown && durDelta > MAX_DURATION_DELTA_MS) {
                    continue
                }

                val albumMatched = songAlbumNorm.isNotEmpty() && cand.albumNorm.isNotEmpty() &&
                    (songAlbumNorm == cand.albumNorm || songAlbumNorm in cand.albumNorm || cand.albumNorm in songAlbumNorm)

                // If duration is missing on either side, require album verification to avoid title+artist collisions.
                if (!bothDurationsKnown && !albumMatched) continue

                val durScore = when {
                    !bothDurationsKnown -> 10
                    durDelta <= 1_000L -> 20
                    durDelta <= 2_000L -> 12
                    else -> 5
                }
                val totalScore = 40 + artistScore + (if (albumMatched) 20 else 0) + durScore
                if (totalScore < MIN_MATCH_SCORE) continue

                val better = best == null ||
                    totalScore > best.score ||
                    (totalScore == best.score && cand.qualityRank > bestQuality) ||
                    (totalScore == best.score && cand.qualityRank == bestQuality && durDelta < best.durationDeltaMs)
                if (better) {
                    best = LocalLibraryMatch(
                        track = cand.track,
                        score = totalScore,
                        durationDeltaMs = durDelta,
                        albumMatched = albumMatched,
                        audioHint = cand.audioHint,
                        method = LocalMatchMethod.METADATA,
                    )
                    bestQuality = cand.qualityRank
                }
            }
            return best
        }

        fun matchCollection(
            tracks: List<SongsModel>,
            index: LocalLibraryIndex,
            isrcLookup: (SongsModel) -> String? = { null },
        ): CollectionLocalMatch {
            val musicTracks = tracks.filter {
                it.spotifyTrackId.isNotBlank() &&
                    !it.url.startsWith("episode:") &&
                    !it.url.startsWith("chapter:")
            }.distinctBy { it.spotifyTrackId }
            if (index.isEmpty || musicTracks.isEmpty()) {
                return CollectionLocalMatch(emptyMap(), musicTracks.size)
            }
            val map = LinkedHashMap<String, LocalLibraryMatch>()
            for (s in musicTracks) {
                match(s, index, isrc = isrcLookup(s))?.let { map[s.spotifyTrackId] = it }
            }
            return CollectionLocalMatch(map, musicTracks.size)
        }

        private fun scoreArtists(
            songArtists: Set<String>,
            songNorm: String,
            candArtists: Set<String>,
            candNorm: String,
        ): Int {
            // Reject missing artist on either side so title-only matches are impossible.
            if (songNorm.isEmpty() || candNorm.isEmpty()) return -1
            if (songNorm == candNorm) return 30
            val overlap = songArtists.any { sa ->
                candArtists.any { ca -> sa == ca || (sa.length >= 4 && ca.length >= 4 && (sa in ca || ca in sa)) }
            }
            if (overlap) return 24
            if (minOf(songNorm.length, candNorm.length) >= 4 && (songNorm in candNorm || candNorm in songNorm)) return 20
            // Distinct non-empty artists -> reject false match (e.g. cover song with same title/length).
            return -1
        }

        internal fun foldAccents(raw: String): String =
            Normalizer.normalize(raw, Normalizer.Form.NFD)
                .replace(COMBINING_MARKS, "")
                .lowercase(Locale.ROOT)

        internal fun cleanRemaster(raw: String): String =
            raw.trim().replace(REMASTER_TAG, "").trim()

        internal fun coreTitle(raw: String): String {
            var s = foldAccents(raw).trim()
            s = s.replace(FEAT_SUFFIX, "").replace(FEAT_INLINE, "")
            s = s.replace(EDITION_PAREN, "").replace(EDITION_DASH, "")
            s = s.replace(REMASTER_TAG, "")
            return alphaNum(s)
        }

        internal fun extractEditions(raw: String): Set<String> {
            val lower = foldAccents(raw)
            val found = LinkedHashSet<String>()
            for (marker in EDITION_MARKERS) {
                val pattern = Regex("""(^|[^a-z0-9])${Regex.escape(marker)}([^a-z0-9]|$)""")
                if (pattern.containsMatchIn(lower)) {
                    found += if (marker == "a cappella") "acapella" else marker
                }
            }
            return found
        }

        private fun splitArtists(raw: String): Set<String> =
            foldAccents(raw)
                .split(ARTIST_SPLIT)
                .map(::alphaNum)
                .filter { it.isNotEmpty() }
                .toSet()

        private fun alphaNum(raw: String): String =
            foldAccents(raw).filter { it.isLetterOrDigit() }
    }
}
