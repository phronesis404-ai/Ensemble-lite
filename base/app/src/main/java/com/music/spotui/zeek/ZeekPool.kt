/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import app.myspoti.automix.DjTrackCandidate
import kotlin.math.exp
import kotlin.random.Random

internal const val MAX_PER_ARTIST = 1
internal const val MIN_TEMPO_MATCHES = 6

/** Normalized artist identity keys for anti-repeat checks; falls back to lead artist name when IDs are missing. */
internal fun artistKeysOf(candidate: DjTrackCandidate): Set<String> {
    if (candidate.artistIds.isNotEmpty()) return candidate.artistIds
    val lead = ZeekTempo.leadArtist(candidate.artist).lowercase().trim()
    return if (lead.isNotBlank()) setOf("name:$lead") else emptySet()
}

/** Normalized recording signature so single/album/remaster/deluxe duplicates collapse into one candidate. */
internal fun trackSignature(title: String, artist: String): String {
    val t = ZeekTempo.cleanTitle(title).lowercase().trim()
    val a = ZeekTempo.leadArtist(artist).lowercase().trim()
    return if (t.isBlank()) "" else "$a|$t"
}

/**
 * What the planner may choose from at one step of a set. Two refinements, each relaxed rather than
 * allowed to empty the pool:
 *  1. an artist already used [MAX_PER_ARTIST] times is left out (falling back to normalized lead
 *     artist name when Spotify artist IDs are missing);
 *  2. with tempo matching on and a known tempo for [previous], step outward from [range] to
 *     [TempoRange.WIDE] before dropping the gate so a tiny BPM island never traps the DJ.
 */
internal fun djPool(
    candidates: List<DjTrackCandidate>,
    previous: DjTrackCandidate,
    artistUse: Map<String, Int>,
): List<DjTrackCandidate> = djPool(
    candidates = candidates,
    previous = previous,
    artistUse = artistUse,
    tempoEnabled = ZeekTempoPrefs.enabled,
    range = ZeekTempoPrefs.tempoRange,
    halfDouble = ZeekTempoPrefs.halfDouble,
)

/** Pure, testable variant of [djPool] with explicit tempo settings. */
internal fun djPool(
    candidates: List<DjTrackCandidate>,
    previous: DjTrackCandidate,
    artistUse: Map<String, Int>,
    tempoEnabled: Boolean,
    range: TempoRange,
    halfDouble: Boolean,
): List<DjTrackCandidate> {
    val varied = candidates.filter { c -> artistKeysOf(c).none { (artistUse[it] ?: 0) >= MAX_PER_ARTIST } }
        .takeIf { it.isNotEmpty() } ?: candidates
    val from = previous.tempo
    if (!tempoEnabled || from == null) return varied
    val steps = if (range == TempoRange.WIDE) listOf(TempoRange.WIDE) else listOf(range, TempoRange.WIDE)
    for (step in steps) {
        val inRange = varied.filter { c -> c.tempo?.let { step.accepts(from, it, halfDouble) } == true }
        if (inRange.size >= MIN_TEMPO_MATCHES) {
            return varied.filter { c ->
                val tempo = c.tempo
                tempo == null || step.accepts(from, tempo, halfDouble)
            }
        }
    }
    return varied
}

/**
 * Gradual cooldown relaxation for consistent Mix It Up & set freshness:
 *  1. prefer tracks neither suggested recently nor shown in [previousMixIds];
 *  2. top up one by one from oldest-suggested first ([suggestedOrdered] is newest-first), still avoiding [previousMixIds];
 *  3. only backfill from [previousMixIds] when the pool would otherwise fall short of [targetSize].
 */
internal fun <T> chooseMixPool(
    basePool: List<T>,
    idOf: (T) -> String,
    suggestedOrdered: List<String>,
    previousMixIds: Set<String>,
    targetSize: Int,
): List<T> {
    val wanted = targetSize.coerceAtLeast(1)
    val recentSuggested = suggestedOrdered.toSet()
    val result = basePool.filter { val id = idOf(it); id !in recentSuggested && id !in previousMixIds }.toMutableList()
    if (result.size >= wanted) return result
    val seen = result.mapTo(HashSet(), idOf)
    val byId = basePool.associateBy(idOf)
    // Release the oldest suggestions first instead of dumping the entire cooldown back in at once.
    for (id in suggestedOrdered.asReversed()) {
        if (result.size >= wanted) break
        if (id in previousMixIds) continue
        val item = byId[id] ?: continue
        if (seen.add(id)) result += item
    }
    for (item in basePool) {
        if (result.size >= wanted) break
        val id = idOf(item)
        if (id !in previousMixIds && seen.add(id)) result += item
    }
    if (result.size >= wanted) return result
    for (item in basePool) {
        val id = idOf(item)
        if (seen.add(id)) result += item
    }
    return result
}

/** Backward-compatible overload accepting an unordered [softExclude] set. */
internal fun <T> chooseMixPool(
    basePool: List<T>,
    idOf: (T) -> String,
    softExclude: Set<String>,
    previousMixIds: Set<String>,
    targetSize: Int,
): List<T> = chooseMixPool(
    basePool = basePool,
    idOf = idOf,
    // Reverse so an insertion-ordered set (e.g. setOf("a", "b")) releases in original order.
    suggestedOrdered = softExclude.toList().asReversed(),
    previousMixIds = previousMixIds,
    targetSize = targetSize,
)

/**
 * Controlled temperature-scaled softmax sampling over the top-scoring band (at most [maxBand]
 * tracks within [spread] of the best score). Falls back deterministically to the top item when
 * [spread] <= 0 or [random] is null.
 */
internal fun <T> pickWeightedCandidate(
    ranked: List<T>,
    scoreOf: (T) -> Double,
    spread: Double,
    random: Random?,
    maxBand: Int = 5,
): T? {
    val first = ranked.firstOrNull() ?: return null
    if (random == null || spread <= 0.0 || ranked.size == 1) return first
    val topScore = scoreOf(first)
    val band = ranked.take(maxBand).filter { topScore - scoreOf(it) <= spread }
    if (band.size <= 1) return first
    val temperature = (spread * 0.55).coerceAtLeast(0.02)
    val weights = band.map { exp((scoreOf(it) - topScore) / temperature) }
    val total = weights.sum()
    if (!total.isFinite() || total <= 0.0) return first
    var roll = random.nextDouble() * total
    for (i in band.indices) {
        roll -= weights[i]
        if (roll <= 0.0) return band[i]
    }
    return band.last()
}

/** Round-robin interleave across multiple discovery sources so no single list hogs ReccoBeats' 40-track batch. */
internal fun <T> interleaveBySource(vararg lists: List<T>): List<T> {
    val maxLen = lists.maxOfOrNull { it.size } ?: return emptyList()
    return buildList {
        for (i in 0 until maxLen) {
            for (list in lists) {
                if (i < list.size) add(list[i])
            }
        }
    }
}

/**
 * Pure helper: on Mix It Up taps ([mixRound] > 0), rotate the opening pick among the top 3
 * highest-scoring matches so consecutive mixes feel fresh even when the radio pool is small.
 */
internal fun pickMixRankIndex(size: Int, position: Int, mixRound: Int): Int {
    if (mixRound <= 0 || size <= 1 || position > 0) return 0
    return Math.floorMod(mixRound, minOf(3, size))
}

/** Shared pool-filter, rank, and weighted pick step used by ZeekViewModel, ZeekSetActions, and ZeekDjReplenisher. */
internal fun rankAndPickNextDjCandidate(
    current: DjTrackCandidate,
    candidates: List<DjTrackCandidate>,
    artistUse: Map<String, Int>,
    vibe: app.myspoti.automix.DjVibe,
    alreadyPlayed: Set<String>,
    recentEnergy: List<Double> = emptyList(),
    recentArtistIds: Set<String>,
    olderArtistIds: Set<String>,
    feedback: app.myspoti.automix.ZeekFeedback,
    mixItUp: Boolean,
    modeProgress: Double,
    allowHalfDouble: Boolean,
    customVibe: app.myspoti.automix.DjVibeSpec?,
    discoveryBias: Double,
    spread: Double,
    random: Random?,
): app.myspoti.automix.DjRecommendation? {
    val ranked = app.myspoti.automix.DjSetPlanner.rankNext(
        current = current,
        candidates = djPool(candidates, current, artistUse),
        vibe = vibe,
        alreadyPlayed = alreadyPlayed,
        recentEnergy = recentEnergy,
        recentArtistIds = recentArtistIds,
        olderArtistIds = olderArtistIds,
        feedback = feedback,
        mixItUp = mixItUp,
        modeProgress = modeProgress,
        allowHalfDouble = allowHalfDouble,
        customVibe = customVibe,
        discoveryBias = discoveryBias,
    )
    return pickWeightedCandidate(ranked, scoreOf = { it.score }, spread = spread, random = random)
}
