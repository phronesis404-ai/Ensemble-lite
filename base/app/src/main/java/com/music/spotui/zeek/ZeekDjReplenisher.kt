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
    private val refillLock = Mutex()
    @Volatile private var started = false

    fun start(context: Context) {
        ZeekSetStore.init(context)
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            app.myspoti.host.android.MyspotiRuntime.scope.launch {
                snapshotFlow { Triple(SongPlayer.engineQueue.value, ZeekSetStore.active.value, LocalPlayer.active.value) }
                    .collect { (queue, active, localActive) ->
                        if (active && !localActive) {
                            val upcoming = queue.queued.size + queue.nextUp.size
                            if (upcoming < ZeekSetStore.MAX_SET_SIZE) refillLock.withLock { refill(context.applicationContext) }
                        }
                    }
            }
        }
    }

    private suspend fun refill(context: Context) {
        if (!ZeekSetStore.active.value || LocalPlayer.active.value) return
        val initial = SongPlayer.engineQueue.value
        val upcoming = initial.queued.size + initial.nextUp.size
        if (upcoming >= ZeekSetStore.MAX_SET_SIZE) return
        val current = initial.current ?: return
        val currentId = current.spotifyTrackId
        if (!currentId.matches(SPOTIFY_ID)) return
        val queuedIds = (initial.queued + initial.nextUp).mapTo(hashSetOf()) { it.song.spotifyTrackId }
        val recentIds = ListenHistory.all().takeLast(120).mapNotNull { listen ->
            val key = listen.key
            when {
                key.startsWith("spotify:track:") -> key.removePrefix("spotify:track:").substringBefore('|')
                key.matches(SPOTIFY_ID) -> key
                else -> null
            }
        }.toSet()
        val excluded = queuedIds + ZeekSetStore.sessionTrackIds() + recentIds + currentId

        // Re-discover from the same Zeek source and score with the active planner/vibe. Appending
        // is deliberately one track at a time and never clears or reorders the queue.
        val suggestions = try {
            withContext(Dispatchers.IO) {
                repeat(MAX_DISCOVERY_ROUNDS) { offset ->
                    val round = ZeekSetStore.nextDiscoveryRound() + offset
                    val found = ZeekDiscovery.discover(currentId, current.artistIds, round)
                    val candidates = found.asSequence()
                        .filter { it.song.playable && it.song.spotifyTrackId.matches(SPOTIFY_ID) && it.song.spotifyTrackId !in excluded }
                        .distinctBy { it.song.spotifyTrackId }
                        .map { candidate ->
                            candidate.song to DjTrackCandidate(
                                id = candidate.song.spotifyTrackId,
                                title = candidate.song.title,
                                artist = candidate.song.singer,
                                source = DjTrackSource.SPOTIFY_STREAM,
                                artistIds = candidate.song.artistIds.toSet(),
                                genres = candidate.genres,
                                artistAffinity = candidate.artistAffinity,
                            )
                        }.toList()
                    if (candidates.isNotEmpty()) {
                        val currentCandidate = DjTrackCandidate(
                            id = currentId,
                            title = current.title,
                            artist = current.singer,
                            source = DjTrackSource.SPOTIFY_STREAM,
                            artistIds = current.artistIds.toSet(),
                            genres = ZeekSetStore.genresFor(currentId),
                        )
                        val next = DjSetPlanner.rankNext(
                            current = currentCandidate,
                            candidates = candidates.map { it.second },
                            vibe = ZeekSetStore.vibe.value,
                            alreadyPlayed = emptySet(),
                            recentArtistIds = emptySet(),
                            feedback = ZeekSetStore.feedback.value,
                            mixItUp = false,
                            modeProgress = ((ZeekSetStore.MAX_SET_SIZE - upcoming).toDouble() / ZeekSetStore.MAX_SET_SIZE).coerceIn(0.1, 1.0),
                        ).firstOrNull()?.track?.id
                        val selected = candidates.firstOrNull { it.second.id == next }?.first
                        if (selected != null) return@withContext selected
                    }
                }
                null
            }
        } catch (_: Throwable) { null } ?: return

        if (!ZeekSetStore.active.value) return
        val before = (SongPlayer.engineQueue.value.queued + SongPlayer.engineQueue.value.nextUp)
            .mapTo(hashSetOf()) { it.song.spotifyTrackId }
        if (suggestions.spotifyTrackId in before) return
        ZeekSetStore.rememberTrack(suggestions.spotifyTrackId)
        SongPlayer.queueSongs(listOf(suggestions), next = false, replaceExisting = false) { inserted ->
            if (inserted <= 0) return@queueSongs
            app.myspoti.host.android.MyspotiRuntime.scope.launch {
                withTimeoutOrNull(12_000L) {
                    snapshotFlow { SongPlayer.engineQueue.value }.first { queue ->
                        (queue.queued + queue.nextUp).any { it.song.spotifyTrackId == suggestions.spotifyTrackId }
                    }
                }
            }
        }
    }

    private val SPOTIFY_ID = Regex("[A-Za-z0-9]{22}")
    private const val MAX_DISCOVERY_ROUNDS = 3
}
