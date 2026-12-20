/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.Context
import androidx.compose.runtime.snapshotFlow
import app.myspoti.automix.DjTrackCandidate
import app.myspoti.automix.DjTrackSource
import app.myspoti.automix.DjSetPlanner
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** App-lifetime queue watcher: it continues while the Zeek page is off screen. */
object ZeekDjReplenisher {
    private data class ReplenishTick(
        val queue: SongPlayer.EngineQueue,
        val active: Boolean,
        val localActive: Boolean,
        val busy: Boolean,
    )

    private val refillLock = Mutex()
    @Volatile private var started = false
    @Volatile private var lastAnnouncedTrackId = ""
    @Volatile private var lastAnnouncedUri = ""
    @Volatile private var lastAnnouncedBpm: Int? = null
    @Volatile private var lastAnnouncedEnergy: Double? = null
    @Volatile private var lastUnresolvedUri = ""
    @Volatile private var lastRefillFailTrack = ""
    @Volatile private var lastRefillFailAtMs = 0L
    @Volatile private var lastRebuildFailTrack = ""
    @Volatile private var lastRebuildFailAtMs = 0L

    fun start(context: Context) {
        ZeekSetStore.init(context)
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            app.myspoti.host.android.MyspotiRuntime.scope.launch {
                snapshotFlow {
                    ReplenishTick(
                        queue = SongPlayer.engineQueue.value,
                        active = ZeekSetStore.active.value,
                        localActive = LocalPlayer.active.value,
                        busy = ZeekSetActions.building.value || ZeekSetActions.queuing.value,
                    )
                }.collect { (queue, active, localActive, busy) ->
                        if (!active) {
                            lastAnnouncedTrackId = ""
                            lastAnnouncedUri = ""
                            lastAnnouncedBpm = null
                            lastAnnouncedEnergy = null
                            lastUnresolvedUri = ""
                            lastRefillFailTrack = ""
                            lastRefillFailAtMs = 0L
                            lastRebuildFailTrack = ""
                            lastRebuildFailAtMs = 0L
                            return@collect
                        }
                        val local = if (localActive) LocalPlayer.current() else null
                        if (local?.isRadio == true) return@collect
                        val currentSong = queue.current
                        val currentId = ZeekSetActions.resolveCurrentSpotifyId(
                            localActive = localActive && local != null,
                            localSpotifyId = local?.let(LocalPlayer::spotifyIdOf),
                            engineTrackId = currentSong?.spotifyTrackId,
                        )
                        val rawUri = local?.uri?.toString() ?: currentSong?.url.orEmpty()
                        val trackKey = currentId.ifBlank { rawUri }
                        if (currentId.isNotBlank()) {
                            lastUnresolvedUri = ""
                            ZeekSetStore.recordPlayedTrackForArc(currentId)
                        }
                        val sameResolvedPhysicalTrack = rawUri.isNotBlank() && rawUri == lastAnnouncedUri
                        if (trackKey.isNotBlank() && trackKey != lastAnnouncedTrackId && currentSong != null) {
                            val nextBpm = if (currentId.isNotBlank()) {
                                ZeekTempo.cachedTempo(currentId, currentSong.title, currentSong.singer)?.bpm?.toInt()
                            } else null
                            val nextEnergy = if (currentId.isNotBlank()) {
                                ZeekTempo.cachedFeatures(currentId)?.energy
                            } else null
                            val prevBpm = lastAnnouncedBpm
                            val prevEnergy = lastAnnouncedEnergy
                            lastAnnouncedTrackId = trackKey
                            lastAnnouncedUri = rawUri
                            lastAnnouncedBpm = nextBpm
                            lastAnnouncedEnergy = nextEnergy
                            // Don't double-announce when an Offline file silently upgrades from local URI -> Spotify ID.
                            if (!sameResolvedPhysicalTrack) {
                                val bpmDelta = if (nextBpm != null && prevBpm != null) nextBpm - prevBpm else 0
                                val energyDelta = if (nextEnergy != null && prevEnergy != null) nextEnergy - prevEnergy else 0.0
                                val isGenuineShift = kotlin.math.abs(bpmDelta) >= 18 || kotlin.math.abs(energyDelta) >= 0.30
                                val vibeLabel = CustomVibeStore.activeCustomVibe()?.displayName ?: ZeekSetStore.vibe.value.displayName
                                val trigger = if (isGenuineShift) {
                                    app.ensemble.zeekvoice.CommentaryTrigger.STYLE_SHIFT
                                } else {
                                    app.ensemble.zeekvoice.CommentaryTrigger.TRACK_START
                                }
                                val shiftLabel = if (isGenuineShift) {
                                    if (bpmDelta >= 18 || energyDelta >= 0.30) "higher energy" else "a calmer pace"
                                } else ""
                                app.ensemble.zeekvoice.ZeekSpeechController.peek()?.speakEvent(
                                    app.ensemble.zeekvoice.CommentaryContext(
                                        trigger = trigger,
                                        trackTitle = currentSong.title,
                                        artistName = currentSong.singer,
                                        vibeName = vibeLabel,
                                        bpm = nextBpm,
                                        previousBpm = prevBpm,
                                        styleLabel = shiftLabel,
                                        isPaused = !SongPlayer.isPlaying(),
                                    ),
                                )
                            }
                        }
                        // User picked a song outside the current DJ queue: automatically fetch and queue a fresh 8-track set.
                        if (currentId.isNotBlank() && ZeekSetStore.shouldAutoRebuildForTrack(currentId)) {
                            val rebuildCoolingDown = currentId == lastRebuildFailTrack &&
                                System.currentTimeMillis() - lastRebuildFailAtMs < REFILL_FAIL_COOLDOWN_MS
                            if (!rebuildCoolingDown && !busy) {
                                ZeekSetActions.rebuildForTrack(
                                    context = context.applicationContext,
                                    expectedTrackId = currentId,
                                ) { ok ->
                                    if (ok) {
                                        lastRebuildFailTrack = ""
                                        lastRebuildFailAtMs = 0L
                                        lastRefillFailTrack = ""
                                        lastRefillFailAtMs = 0L
                                    } else {
                                        lastRebuildFailTrack = currentId
                                        lastRebuildFailAtMs = System.currentTimeMillis()
                                    }
                                }
                            }
                            return@collect
                        }
                        val upcoming = ZeekSetActions.upcomingDjCount(
                            standalone = ZeekSetStore.standaloneContext.value,
                            queuedCount = queue.queued.size,
                            nextUpCount = queue.nextUp.size,
                        )
                        val needsSeedResolution = currentId.isBlank() && local != null && !local.speech && local.uri.toString() != lastUnresolvedUri
                        val coolingDown = currentId.isNotBlank() &&
                            currentId == lastRefillFailTrack &&
                            System.currentTimeMillis() - lastRefillFailAtMs < REFILL_FAIL_COOLDOWN_MS
                        if (!coolingDown && upcoming < ZeekSetStore.MAX_SET_SIZE && (needsSeedResolution || (currentId.isNotBlank() && ZeekSetStore.shouldRefillForTrack(currentId)))) {
                            refillLock.withLock { refill(context.applicationContext) }
                        }
                    }
            }
        }
    }

    private suspend fun refill(context: Context) {
        if (!ZeekSetStore.active.value) return
        val localActive = LocalPlayer.active.value
        val local = if (localActive) LocalPlayer.current() else null
        if (local?.isRadio == true) return
        val initial = SongPlayer.engineQueue.value
        val upcoming = ZeekSetActions.upcomingDjCount(
            standalone = ZeekSetStore.standaloneContext.value,
            queuedCount = initial.queued.size,
            nextUpCount = initial.nextUp.size,
        )
        if (upcoming >= ZeekSetStore.MAX_SET_SIZE) return
        val current = initial.current ?: return
        var currentId = ZeekSetActions.resolveCurrentSpotifyId(
            localActive = localActive && local != null,
            localSpotifyId = local?.let(LocalPlayer::spotifyIdOf),
            engineTrackId = current.spotifyTrackId,
        )
        var currentArtistIds = current.artistIds.ifEmpty { ZeekSetStore.artistIdsFor(currentId) }
        if (currentId.isBlank() && local != null && !local.speech) {
            val resolved = com.music.spotui.data.local.TrackIdentityResolver.resolve(context, local)
            if (resolved != null) {
                currentId = resolved.spotifyTrackId
                if (currentArtistIds.isEmpty()) currentArtistIds = resolved.artistIds
                withContext(Dispatchers.Main) {
                    if (LocalPlayer.current()?.id == local.id) LocalPlayer.refreshPublishedState()
                }
            } else {
                lastUnresolvedUri = local.uri.toString()
            }
        }
        if (!currentId.matches(SPOTIFY_ID)) return
        if (!ZeekSetStore.shouldRefillForTrack(currentId)) return
        val queuedSongs = (initial.queued + initial.nextUp).map { it.song }
        val queuedIds = queuedSongs.mapTo(hashSetOf()) { it.spotifyTrackId }
        val queuedSigs = queuedSongs.mapNotNull { trackSignature(it.title, it.singer).takeIf(String::isNotBlank) }.toSet()
        val (recentIds, recentSigs) = ZeekSetStore.recentHistoryMatches(ListenHistory.all(), limit = 120)
        val excluded = queuedIds + ZeekSetStore.sessionTrackIds() + ZeekSetStore.earlySkippedTrackIds() +
            recentIds + ZeekSetStore.feedback.value.dislikedTracks + currentId
        val excludedSigs = queuedSigs + ZeekSetStore.earlySkippedSignatures() + recentSigs +
            setOfNotNull(trackSignature(current.title, current.singer).takeIf(String::isNotBlank))

        // Anchor the appended track against the tail of the queue (not the track playing 7 songs ago).
        val anchorSong = queuedSongs.lastOrNull() ?: current
        val anchorId = anchorSong.spotifyTrackId.takeIf { it.matches(SPOTIFY_ID) } ?: currentId
        val anchorArtistIds = anchorSong.artistIds.ifEmpty { ZeekSetStore.artistIdsFor(anchorId) }.ifEmpty { currentArtistIds }
        val anchorArtistsFallback = anchorArtistIds.toSet().ifEmpty {
            val lead = ZeekTempo.leadArtist(anchorSong.singer).lowercase().trim()
            if (lead.isNotBlank()) setOf("name:$lead") else emptySet()
        }

        // Re-discover from the same Zeek source and score with the active planner/vibe. Appending
        // is deliberately one track at a time and never clears or reorders the queue.
        val picked = try {
            withContext(Dispatchers.IO) {
                val useExternalTempo = ZeekTempoPrefs.enabled
                val allowHalfDouble = ZeekTempoPrefs.halfDouble
                val feedbackStore = ZeekFeedbackStore(context)
                val activeCustom = CustomVibeStore.activeCustomVibe()
                val focusGenres = activeCustom?.focusGenres.orEmpty()
                val discoveryBias = ZeekSetStore.discoveryBias.value
                val suggestedOrdered = feedbackStore.suggestedTrackIdsOrdered()
                val anchorTempo = if (useExternalTempo) {
                    ZeekTempo.lookup(anchorSong.title, ZeekTempo.leadArtist(anchorSong.singer), trackId = anchorId)
                } else null
                val queuedArtistUse = HashMap<String, Int>()
                (listOf(current) + queuedSongs).forEach { song ->
                    val ids = song.artistIds.ifEmpty { ZeekSetStore.artistIdsFor(song.spotifyTrackId) }
                    val keys = if (ids.isNotEmpty()) ids else listOfNotNull(
                        ZeekTempo.leadArtist(song.singer).lowercase().trim().takeIf(String::isNotBlank)?.let { "name:$it" },
                    )
                    keys.forEach { queuedArtistUse[it] = (queuedArtistUse[it] ?: 0) + 1 }
                }
                val olderArtists = feedbackStore.suggestedArtistIds()
                val likedOrdered = feedbackStore.likedTracksOrdered().filter { it != anchorId && it.matches(SPOTIFY_ID) }
                val baseRound = ZeekSetStore.nextDiscoveryRound()
                val rng = kotlin.random.Random(baseRound.toLong() * 31L + System.currentTimeMillis())
                repeat(MAX_DISCOVERY_ROUNDS) { offset ->
                    val round = baseRound + offset
                    val extraSeeds = buildList {
                        if (likedOrdered.isNotEmpty()) add(likedOrdered[Math.floorMod(round, likedOrdered.size)])
                        if (currentId != anchorId && currentId.matches(SPOTIFY_ID)) add(currentId)
                    }
                    val found = ZeekDiscovery.discover(
                        trackId = anchorId,
                        artistIds = anchorArtistIds,
                        mixRound = round,
                        extraSeedTrackIds = extraSeeds,
                        excludeIds = excluded,
                        excludeSignatures = excludedSigs,
                        discoveryBias = discoveryBias,
                        focusGenres = focusGenres,
                    )
                    val baseCandidates = found.asSequence()
                        .filter { it.song.playable && it.song.spotifyTrackId.matches(SPOTIFY_ID) && it.song.spotifyTrackId !in excluded }
                        .distinctBy { it.song.spotifyTrackId }
                        .toList()
                    val freshPool = chooseMixPool(
                        basePool = baseCandidates,
                        idOf = { it.song.spotifyTrackId },
                        suggestedOrdered = suggestedOrdered,
                        previousMixIds = emptySet(),
                        targetSize = ZeekSetStore.MAX_SET_SIZE,
                    )
                    val candidates = freshPool.map { candidate ->
                        val feats = candidate.features.takeIf { useExternalTempo }
                        val resolvedArtists = candidate.song.artistIds.toSet()
                        Triple(
                            candidate,
                            candidate.song,
                            DjTrackCandidate(
                                id = candidate.song.spotifyTrackId,
                                title = candidate.song.title,
                                artist = candidate.song.singer,
                                source = DjTrackSource.SPOTIFY_STREAM,
                                artistIds = resolvedArtists,
                                genres = candidate.genres,
                                artistAffinity = candidate.artistAffinity,
                                externalBpm = candidate.tempo?.bpm?.takeIf { useExternalTempo },
                                externalBpmSource = candidate.tempo?.source?.takeIf { useExternalTempo },
                                album = candidate.song.album,
                                externalEnergy = feats?.energy,
                                externalKey = feats?.key,
                                externalDanceability = feats?.danceability,
                                externalValence = feats?.valence,
                                externalAcousticness = feats?.acousticness,
                                externalFeaturesSource = feats?.source,
                            ),
                        )
                    }
                    if (candidates.isNotEmpty()) {
                        val anchorFeats = ZeekTempo.cachedFeatures(anchorId).takeIf { useExternalTempo }
                        val anchorCandidate = DjTrackCandidate(
                            id = anchorId,
                            title = anchorSong.title,
                            artist = anchorSong.singer,
                            source = DjTrackSource.SPOTIFY_STREAM,
                            artistIds = anchorArtistsFallback,
                            genres = ZeekSetStore.genresFor(anchorId).ifEmpty { found.firstOrNull()?.seedGenres.orEmpty() },
                            externalBpm = anchorTempo?.bpm?.takeIf { useExternalTempo },
                            externalBpmSource = anchorTempo?.source?.takeIf { useExternalTempo },
                            album = anchorSong.album,
                            externalEnergy = anchorFeats?.energy,
                            externalKey = anchorFeats?.key,
                            externalDanceability = anchorFeats?.danceability,
                            externalValence = anchorFeats?.valence,
                            externalAcousticness = anchorFeats?.acousticness,
                            externalFeaturesSource = anchorFeats?.source,
                        )
                        val spread = (0.08 + discoveryBias.coerceAtLeast(0.0) * 0.10).coerceIn(0.06, 0.16)
                        val rankedRec = rankAndPickNextDjCandidate(
                            current = anchorCandidate,
                            candidates = candidates.map { it.third },
                            artistUse = queuedArtistUse,
                            vibe = ZeekSetStore.vibe.value,
                            alreadyPlayed = emptySet(),
                            // Artists already queued or playing get a strong anti-repeat penalty; older history gets a tiny nudge.
                            recentArtistIds = queuedArtistUse.keys + anchorArtistsFallback,
                            olderArtistIds = olderArtists,
                            feedback = ZeekSetStore.feedback.value,
                            mixItUp = offset > 0,
                            modeProgress = ZeekSetStore.arcProgressForAppend(upcoming),
                            allowHalfDouble = allowHalfDouble,
                            customVibe = activeCustom,
                            discoveryBias = discoveryBias,
                            spread = spread,
                            random = rng,
                        )
                        val next = rankedRec?.track?.id
                        val tags = if (rankedRec != null && next != null) next to compactReasonTags(rankedRec.reasons) else null
                        val chosenTriple = candidates.firstOrNull { it.third.id == next }
                        if (chosenTriple != null) {
                            feedbackStore.recordSuggested(listOf(chosenTriple.second))
                            ZeekSetStore.rememberTrack(
                                id = chosenTriple.second.spotifyTrackId,
                                genres = chosenTriple.first.genres,
                                artistIds = chosenTriple.second.artistIds,
                            )
                            return@withContext chosenTriple.second to tags
                        }
                    }
                }
                null
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Throwable) { null } ?: run {
            if (currentId.isNotBlank()) {
                lastRefillFailTrack = currentId
                lastRefillFailAtMs = System.currentTimeMillis()
            }
            return
        }

        val suggestions = picked.first
        picked.second?.let { (trackId, tags) ->
            withContext(Dispatchers.Main.immediate) {
                ZeekSetStore.setReasonTags(trackId, tags)
            }
        }

        if (!ZeekSetStore.active.value) return
        val before = (SongPlayer.engineQueue.value.queued + SongPlayer.engineQueue.value.nextUp)
            .mapTo(hashSetOf()) { it.song.spotifyTrackId }
        if (suggestions.spotifyTrackId in before) return
        SongPlayer.queueSongs(listOf(suggestions), next = false, replaceExisting = false) { inserted ->
            if (inserted <= 0) {
                if (currentId.isNotBlank()) {
                    lastRefillFailTrack = currentId
                    lastRefillFailAtMs = System.currentTimeMillis()
                }
                return@queueSongs
            }
            ZeekSetStore.registerQueueTracks(listOf(suggestions.spotifyTrackId))
            app.myspoti.host.android.MyspotiRuntime.scope.launch {
                val confirmed = withTimeoutOrNull(12_000L) {
                    snapshotFlow { SongPlayer.engineQueue.value }.first { queue ->
                        (queue.queued + queue.nextUp).any { it.song.spotifyTrackId == suggestions.spotifyTrackId }
                    }
                }
                if (confirmed == null && currentId.isNotBlank()) {
                    lastRefillFailTrack = currentId
                    lastRefillFailAtMs = System.currentTimeMillis()
                } else {
                    lastRefillFailTrack = ""
                    lastRefillFailAtMs = 0L
                }
            }
        }
    }

    private val SPOTIFY_ID = Regex("[A-Za-z0-9]{22}")
    private const val MAX_DISCOVERY_ROUNDS = 3
    private const val REFILL_FAIL_COOLDOWN_MS = 15_000L
}
