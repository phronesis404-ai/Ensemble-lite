/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.myspoti.automix.DjSetPlanner
import app.myspoti.automix.DjTrackCandidate
import app.myspoti.automix.DjTrackSource
import app.myspoti.automix.DjVibe
import app.myspoti.automix.ZeekFeedback
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.snapshotFlow

class ZeekViewModel : ViewModel() {
    data class PlayingTrack(
        val id: String = "",
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val cover: String = "",
        val artistIds: List<String> = emptyList(),
        val bpm: Double? = null,
        val bpmVerified: Boolean = false,
        val key: Int? = null,
    )

    data class Suggestion(
        val song: SongsModel,
        val candidate: DjTrackCandidate,
        val reasons: List<String>,
        val score: Double,
    )

    enum class QueueStatus { IDLE, QUEUING, QUEUED, FAILED }

    val current = mutableStateOf(PlayingTrack())
    val vibe = ZeekSetStore.vibe
    val suggestions = mutableStateListOf<Suggestion>()
    val loading = mutableStateOf(false)
    val queueStatuses = mutableStateMapOf<String, QueueStatus>()
    val feedback = mutableStateOf(ZeekFeedback())
    val voiceEnabled = mutableStateOf(false)
    val voiceReady = mutableStateOf(false)
    val selectedVoice = mutableStateOf("")
    val voiceRate = mutableStateOf(1.0f)
    val voiceNames = mutableStateListOf<ZeekSpeaker.LocalVoice>()

    private val feedbackStore = ZeekFeedbackStore(Graph.app)
    val speaker = ZeekSpeaker(Graph.app)
    private var discoveryJob: Job? = null
    private val queueLock = Any()
    private val queueInFlight = mutableSetOf<String>()
    private var mixRound = 0
    private var lastTrackId = ""
    private var latestCandidates: List<Triple<SongsModel, Double, Set<String>>> = emptyList()
    private var currentGenres: Set<String> = emptySet()
    private var lastTemplate = -1

    init {
        ZeekSetStore.init(Graph.app)
        feedback.value = ZeekSetStore.feedback.value
        voiceEnabled.value = speaker.enabled
        selectedVoice.value = speaker.selectedVoiceName
        voiceRate.value = speaker.rate
        viewModelScope.launch {
            // Speech-engine startup is asynchronous; this retries only while the Zeek screen exists.
            repeat(8) {
                if (speaker.localVoices().isNotEmpty()) {
                    voiceNames.clear(); voiceNames.addAll(speaker.localVoices())
                    selectedVoice.value = speaker.selectedVoiceName
                    voiceRate.value = speaker.rate
                    voiceReady.value = true
                    return@launch
                }
                delay(250)
            }
        }
    }

    /** Refresh the now-playing context from Revera's existing player facade. */
    fun syncCurrent(): PlayingTrack {
        val state = Graph.currentSongState
        val currentId = SongPlayer.currentTrackId.takeIf(::isSpotifyId).orEmpty()
        val engineSong = SongPlayer.engineQueue.value.current
        val listSong = state.queue.value.getOrNull(state.songIndex.value)
        val song = listOfNotNull(engineSong, listSong).firstOrNull { it.spotifyTrackId == currentId }
            ?: engineSong ?: listSong
        val local = LocalPlayer.current().takeIf { LocalPlayer.active.value }
        val analysis = local?.let { com.music.spotui.automix.AutoMix.analysis(it.uri) }
        val id = currentId.ifBlank { song?.spotifyTrackId.orEmpty() }
        return PlayingTrack(
            id = id,
            title = state.title.value.ifBlank { song?.title.orEmpty() }.ifBlank { local?.title.orEmpty() },
            artist = state.singer.value.ifBlank { song?.singer.orEmpty() }.ifBlank { local?.artist.orEmpty() },
            album = state.album.value.ifBlank { song?.album.orEmpty() }.ifBlank { local?.album.orEmpty() },
            cover = state.coverUri.value.ifBlank { song?.coverUri.orEmpty() },
            artistIds = song?.artistIds.orEmpty(),
            bpm = analysis?.bpm,
            bpmVerified = false,
            key = analysis?.key?.takeIf { it >= 0 },
        ).also { current.value = it }
    }

    fun loadIfNeeded(context: Context? = null) {
        val playing = syncCurrent()
        if (playing.id == lastTrackId && suggestions.isNotEmpty()) return
        lastTrackId = playing.id
        mixRound = 0
        // Reopening the interface refreshes its cards only; the app-wide queue replenisher owns
        // the live set, so navigation never replaces or interrupts the queue already in progress.
        refresh(mixItUp = false)
    }

    fun chooseVibe(next: DjVibe, context: Context) {
        if (vibe.value == next) return
        val keepDjRunning = ZeekSetStore.active.value
        ZeekSetStore.setVibe(next)
        rerank()
        if (keepDjRunning && suggestions.isNotEmpty()) ZeekSetActions.replaceQueue(context)
    }

    fun startDjMode(context: Context) {
        val playing = syncCurrent()
        feedback.value = ZeekFeedback()
        ZeekSetStore.beginSession(playing.id, ZeekSetStore.tracks.toList())
        feedback.value = ZeekSetStore.feedback.value
        rerank()
        if (suggestions.isEmpty() || ZeekSetStore.contextTrackId != playing.id) {
            // If DJ mode is selected before discovery finishes, fetch a set and then replace the
            // queue; don't leave the user's existing queue untouched just because cards aren't ready.
            refresh(mixItUp = false, requeueInContext = context)
        } else {
            ZeekSetActions.replaceQueue(context)
        }
    }

    fun stopDjMode() {
        ZeekSetStore.setActive(false)
    }

    /** Mix changes the candidate pool only; the selected vibe is deliberately untouched. */
    fun mixItUp(context: Context) {
        val keepDjRunning = ZeekSetStore.active.value
        refresh(mixItUp = true, requeueInContext = context.takeIf { keepDjRunning })
    }

    fun refresh(mixItUp: Boolean, requeueInContext: Context? = null) {
        val playing = syncCurrent()
        if (!isSpotifyId(playing.id)) {
            discoveryJob?.cancel()
            suggestions.clear()
            ZeekSetStore.replace(emptyList())
            loading.value = false
            return
        }
        if (mixItUp) mixRound++
        val round = mixRound
        suggestions.clear()
        latestCandidates = emptyList()
        ZeekSetStore.replace(emptyList(), forTrackId = playing.id)
        discoveryJob?.cancel()
        discoveryJob = viewModelScope.launch {
            loading.value = true
            try {
                val exclude = buildSet {
                    add(playing.id)
                    addAll(feedbackStore.suggestedTrackIds())
                    addAll(recentTrackIds())
                    addAll(queuedTrackIds())
                }
                val found = withContext(Dispatchers.IO) {
                    ZeekDiscovery.discover(playing.id, playing.artistIds, round)
                }
                currentGenres = found.firstOrNull()?.seedGenres.orEmpty()
                val unique = found.asSequence()
                    .filter { it.song.playable && isSpotifyId(it.song.spotifyTrackId) && it.song.spotifyTrackId !in exclude }
                    .distinctBy { it.song.spotifyTrackId }
                    .take(MAX_CANDIDATES)
                    .map { Triple(it.song, it.artistAffinity, it.genres) }
                    .toList()
                latestCandidates = unique
                val ranked = rank(unique, playing).take(ZeekSetStore.MAX_SET_SIZE)
                suggestions.clear(); suggestions.addAll(ranked)
                ZeekSetStore.replace(ranked.map { it.song }, forTrackId = playing.id)
                feedbackStore.recordSuggested(ranked.map { it.song })
                if (voiceEnabled.value && ranked.isNotEmpty()) speaker.speak(introFor(ranked.first()))
                if (requeueInContext != null && ranked.isNotEmpty()) ZeekSetActions.replaceQueue(requeueInContext)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                suggestions.clear()
                ZeekSetStore.replace(emptyList(), forTrackId = playing.id)
            } finally {
                loading.value = false
            }
        }
    }

    /** Session-only feedback about what's playing; it gently weights matching artists and genres. */
    fun rateCurrent(liked: Boolean, context: Context) {
        val playing = current.value
        if (playing.id.isBlank()) return
        val keepDjRunning = ZeekSetStore.active.value
        val prior = feedback.value
        val likedTracks = prior.likedTracks.toMutableSet()
        val dislikedTracks = prior.dislikedTracks.toMutableSet()
        val likedArtists = prior.likedArtists.toMutableSet()
        val dislikedArtists = prior.dislikedArtists.toMutableSet()
        val likedGenres = prior.likedGenres.toMutableSet()
        val dislikedGenres = prior.dislikedGenres.toMutableSet()
        val chosenTracks = if (liked) likedTracks else dislikedTracks
        val otherTracks = if (liked) dislikedTracks else likedTracks
        val chosenArtists = if (liked) likedArtists else dislikedArtists
        val otherArtists = if (liked) dislikedArtists else likedArtists
        val chosenGenres = if (liked) likedGenres else dislikedGenres
        val otherGenres = if (liked) dislikedGenres else likedGenres
        chosenTracks += playing.id
        otherTracks -= playing.id
        chosenArtists += playing.artistIds
        otherArtists -= playing.artistIds.toSet()
        chosenGenres += currentGenres
        otherGenres -= currentGenres
        feedback.value = ZeekFeedback(likedTracks, dislikedTracks, likedArtists, dislikedArtists, likedGenres, dislikedGenres)
        ZeekSetStore.feedback.value = feedback.value
        rerank()
        if (keepDjRunning && suggestions.isNotEmpty()) ZeekSetActions.replaceQueue(context)
    }

    /** Queue status changes to QUEUED only after Revera's queue state confirms the track id. */
    fun queue(suggestion: Suggestion) {
        val id = suggestion.song.spotifyTrackId.takeIf(::isSpotifyId) ?: return
        synchronized(queueLock) {
            if (!queueInFlight.add(id)) return
        }
        viewModelScope.launch {
            queueStatuses[id] = QueueStatus.QUEUING
            try {
                if (id in queuedTrackIds()) {
                    queueStatuses[id] = QueueStatus.QUEUED
                    return@launch
                }
                SongPlayer.addToQueue(id)
                val confirmed = withTimeoutOrNull(QUEUE_CONFIRM_MS) {
                    snapshotFlow { SongPlayer.engineQueue.value }.first { queue ->
                        (queue.queued + queue.nextUp).any { it.song.spotifyTrackId == id }
                    }
                } != null
                queueStatuses[id] = if (confirmed) QueueStatus.QUEUED else QueueStatus.FAILED
            } catch (_: Throwable) {
                queueStatuses[id] = QueueStatus.FAILED
            } finally {
                synchronized(queueLock) { queueInFlight.remove(id) }
            }
        }
    }

    fun setVoice(enabled: Boolean) {
        speaker.setEnabled(enabled)
        voiceEnabled.value = enabled
        if (enabled) {
            voiceNames.clear(); voiceNames.addAll(speaker.localVoices())
            voiceReady.value = voiceNames.isNotEmpty()
        }
    }

    fun selectVoice(name: String) {
        if (speaker.selectVoice(name)) selectedVoice.value = speaker.selectedVoiceName
    }

    fun setVoiceRate(rate: Float) {
        speaker.setRate(rate)
        voiceRate.value = speaker.rate
    }

    fun testVoice() {
        val line = suggestions.firstOrNull()?.let(::introFor)
            ?: current.value.title.takeIf { it.isNotBlank() }?.let { "I'm Zeek. We're listening to $it. Let's see where the music takes us." }
            ?: "I'm Zeek. Put on a track and I'll find a direction for the set."
        speaker.speak(line)
    }

    private fun rank(candidates: List<Triple<SongsModel, Double, Set<String>>>, playing: PlayingTrack): List<Suggestion> {
        val currentSource = if (LocalPlayer.active.value) DjTrackSource.LOCAL_AUDIO else DjTrackSource.SPOTIFY_STREAM
        var previous = DjTrackCandidate(
            id = playing.id, title = playing.title, artist = playing.artist, source = currentSource,
            bpm = playing.bpm, key = playing.key, bpmVerified = playing.bpmVerified,
            artistIds = playing.artistIds.toSet(), genres = currentGenres,
        )
        val remaining = candidates.map { (song, affinity, genres) ->
            song to DjTrackCandidate(
                id = song.spotifyTrackId, title = song.title, artist = song.singer,
                source = DjTrackSource.SPOTIFY_STREAM, artistIds = song.artistIds.toSet(),
                genres = genres, artistAffinity = affinity,
            )
        }.toMutableList()
        val selectedIds = linkedSetOf<String>()
        val rankedSet = mutableListOf<Suggestion>()
        val recentIds = recentTrackIds()

        // Pick one track at each point in the set so Ascend/Descend can change their target gradually.
        repeat(ZeekSetStore.MAX_SET_SIZE) { position ->
            if (remaining.isEmpty()) return@repeat
            val progress = (position + 1.0) / ZeekSetStore.MAX_SET_SIZE
            val ranked = DjSetPlanner.rankNext(
                current = previous,
                candidates = remaining.map { it.second },
                vibe = vibe.value,
                alreadyPlayed = recentIds + selectedIds,
                recentArtistIds = feedbackStore.suggestedArtistIds(),
                feedback = feedback.value,
                mixItUp = mixRound > 0,
                modeProgress = progress,
            )
            val next = ranked.firstOrNull() ?: return@repeat
            val pair = remaining.firstOrNull { it.second.id == next.track.id } ?: return@repeat
            rankedSet += Suggestion(pair.first, next.track, next.reasons, next.score)
            selectedIds += next.track.id
            previous = next.track
            remaining.removeAll { it.second.id == next.track.id }
        }
        return rankedSet
    }

    private fun rerank() {
        val playing = current.value
        if (latestCandidates.isEmpty() || !isSpotifyId(playing.id)) return
        val reranked = rank(latestCandidates, playing).take(ZeekSetStore.MAX_SET_SIZE)
        suggestions.clear(); suggestions.addAll(reranked)
        ZeekSetStore.replace(reranked.map { it.song }, forTrackId = playing.id)
    }

    private fun recentTrackIds(): Set<String> = ListenHistory.all().takeLast(120).mapNotNull { listen ->
        val key = listen.key
        val id = when {
            key.startsWith("spotify:track:") -> key.removePrefix("spotify:track:").substringBefore('|')
            isSpotifyId(key) -> key
            else -> ""
        }
        id.takeIf(::isSpotifyId)
    }.toSet()

    private fun queuedTrackIds(): Set<String> = SongPlayer.engineQueue.value.queued
        .plus(SongPlayer.engineQueue.value.nextUp).mapNotNull { it.song.spotifyTrackId.takeIf(::isSpotifyId) }.toSet()

    private fun introFor(suggestion: Suggestion): String {
        val title = suggestion.song.title
        val artist = suggestion.song.singer
        val reason = suggestion.reasons.firstOrNull { it.contains("tempo") || it.contains("artist") || it.contains("energy") }
            ?.replace("artist connection", "it opens a new artist lane")
            ?.replace("fits the groove energy", "keeps the groove in motion")
            ?.replace("moves toward the groove energy", "brings the energy up naturally")
            ?: "it feels like a good next turn"
        val lines = listOf(
            "I've got one for the next move: $title by $artist. $reason.",
            "Let's take this somewhere good. $title by $artist should sit nicely after that.",
            "Here's a fresh one: $title from $artist. $reason.",
            "I'm hearing a nice path into $title by $artist. Give it a spin.",
            "For the next chapter, try $title by $artist. $reason.",
        )
        val index = Math.floorMod((title + artist + mixRound).hashCode(), lines.size)
            .let { if (it == lastTemplate) (it + 1) % lines.size else it }
        lastTemplate = index
        return lines[index].take(200)
    }

    override fun onCleared() {
        speaker.close()
        super.onCleared()
    }

    private fun isSpotifyId(value: String): Boolean = value.matches(Regex("[A-Za-z0-9]{22}"))

    private companion object {
        const val MAX_CANDIDATES = 60
        const val QUEUE_CONFIRM_MS = 5_000L
    }
}
