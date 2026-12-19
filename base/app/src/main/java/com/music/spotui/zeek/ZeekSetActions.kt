/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import app.myspoti.automix.DjVibe
import app.myspoti.automix.ZeekFeedback
import app.myspoti.engine.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** App-wide DJ session state, independent of the Zeek page's navigation lifetime. */
object ZeekSetStore {
    val tracks = mutableStateListOf<SongsModel>()
    val active = mutableStateOf(false)
    val vibe = mutableStateOf(DjVibe.CHILL)
    val feedback = mutableStateOf(ZeekFeedback())
    var contextTrackId: String = ""
        private set

    private var prefs: android.content.SharedPreferences? = null
    private val seenTrackIds = linkedSetOf<String>()
    private val genreByTrack = linkedMapOf<String, Set<String>>()
    private var discoveryRound = 0
    private var sessionGeneration = 0L

    /** Load persisted session-on/vibe state before the app starts observing the queue. */
    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        active.value = prefs?.getBoolean(KEY_ACTIVE, false) ?: false
        vibe.value = prefs?.getString(KEY_VIBE, null)?.let { runCatching { DjVibe.valueOf(it) }.getOrNull() } ?: DjVibe.CHILL
    }

    @Synchronized
    fun setActive(enabled: Boolean) {
        if (!enabled) sessionGeneration++
        active.value = enabled
        prefs?.edit()?.putBoolean(KEY_ACTIVE, enabled)?.apply()
    }

    @Synchronized
    fun generation(): Long = sessionGeneration

    @Synchronized
    fun setVibe(selected: DjVibe) {
        vibe.value = selected
        prefs?.edit()?.putString(KEY_VIBE, selected.name)?.apply()
    }

    @Synchronized
    fun beginSession(currentTrackId: String, initialTracks: List<SongsModel>) {
        feedback.value = ZeekFeedback()
        discoveryRound = 0
        seenTrackIds.clear()
        genreByTrack.clear()
        rememberTrack(currentTrackId)
        initialTracks.forEach { rememberTrack(it.spotifyTrackId) }
    }

    @Synchronized
    fun rememberTrack(id: String, genres: Set<String> = emptySet()) {
        if (id.isBlank()) return
        seenTrackIds.remove(id)
        seenTrackIds.add(id)
        while (seenTrackIds.size > MAX_SEEN_TRACKS) seenTrackIds.remove(seenTrackIds.first())
        if (genres.isNotEmpty()) genreByTrack[id] = genres.map { it.lowercase().trim() }.filter(String::isNotBlank).toSet()
    }

    @Synchronized
    fun sessionTrackIds(): Set<String> = seenTrackIds.toSet()

    @Synchronized
    fun genresFor(id: String): Set<String> = genreByTrack[id].orEmpty()

    @Synchronized
    fun nextDiscoveryRound(): Int = ++discoveryRound

    @Synchronized
    fun currentDiscoveryRound(): Int = discoveryRound

    @Synchronized
    fun resetDiscoveryRound() { discoveryRound = 0 }

    /** Replacing the candidate list must never turn DJ Mode off. */
    @Synchronized
    fun replace(songs: List<SongsModel>, forTrackId: String = "") {
        tracks.clear()
        tracks.addAll(songs.take(MAX_SET_SIZE))
        contextTrackId = forTrackId
    }

    const val MAX_SET_SIZE = 8
    private const val MAX_SEEN_TRACKS = 256
    private const val PREFS = "zeek_dj_session"
    private const val KEY_ACTIVE = "active"
    private const val KEY_VIBE = "vibe"
}

/** Queue the selected set in one confirmed operation; subsequent replenishment only appends tracks. */
object ZeekSetActions {
    private const val CONFIRM_TIMEOUT_MS = 15_000L
    private val spotifyId = Regex("[A-Za-z0-9]{22}")
    private val queueInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    fun replaceQueue(context: Context) {
        val appContext = context.applicationContext
        val wasActive = ZeekSetStore.active.value
        val sessionGeneration = ZeekSetStore.generation()
        val currentId = SongPlayer.currentTrackId
        val set = ZeekSetStore.tracks.toList()
            .takeIf { ZeekSetStore.contextTrackId == currentId }
            .orEmpty()
            .filter { it.playable && it.spotifyTrackId.matches(spotifyId) && it.spotifyTrackId != currentId }
            .distinctBy { it.spotifyTrackId }
            .take(ZeekSetStore.MAX_SET_SIZE)
        if (set.isEmpty()) {
            Toast.makeText(appContext, R.string.zeek_set_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        if (!queueInFlight.compareAndSet(false, true)) return

        val expectedIds = set.mapTo(linkedSetOf()) { it.spotifyTrackId }
        SongPlayer.queueSongs(set, next = true, done = { inserted ->
            app.myspoti.host.android.MyspotiRuntime.scope.launch {
                try {
                    val confirmed = inserted == expectedIds.size && withTimeoutOrNull(CONFIRM_TIMEOUT_MS) {
                        snapshotFlow { SongPlayer.engineQueue.value }.first { queue ->
                            val visibleIds = (queue.queued + queue.nextUp).mapTo(HashSet()) { it.song.spotifyTrackId }
                            expectedIds.all(visibleIds::contains)
                        }
                    } != null
                    if (confirmed) {
                        expectedIds.forEach(ZeekSetStore::rememberTrack)
                        // A Turn Off tapped while the queue request was in flight wins.
                        if (ZeekSetStore.generation() == sessionGeneration) ZeekSetStore.setActive(true)
                    } else if (!wasActive && ZeekSetStore.generation() == sessionGeneration) {
                        ZeekSetStore.setActive(false)
                    }
                    val message = appContext.getString(
                        if (confirmed) R.string.zeek_set_added else R.string.zeek_set_failed,
                        if (confirmed) expectedIds.size else inserted,
                    )
                    Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
                } finally {
                    queueInFlight.set(false)
                }
            }
        }, replaceExisting = true)
    }
}
