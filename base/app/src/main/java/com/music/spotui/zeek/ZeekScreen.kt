/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.ActivityNotFoundException
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.automix.DjVibe
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.automix.AutoMix
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer

@Composable
fun ZeekScreen(navController: NavController) {
    val vm: ZeekViewModel = viewModel()
    val title by Graph.currentSongState.title
    val artist by Graph.currentSongState.singer
    val playing by Graph.currentSongState.playingState
    val current by vm.current
    val vibe by vm.vibe
    val loading by vm.loading
    val djActive by ZeekSetStore.active
    val engineQueue by SongPlayer.engineQueue
    val upcoming = remember(engineQueue.queued, engineQueue.nextUp) {
        (engineQueue.queued + engineQueue.nextUp).take(ZeekSetStore.MAX_SET_SIZE)
    }
    val context = LocalContext.current
    val djButtonColor by androidx.compose.animation.animateColorAsState(
        targetValue = if (djActive) ObsidianRaised else ObsidianAccent,
        animationSpec = androidx.compose.animation.core.tween(280), label = "djModeButton",
    )
    var showVibePicker by remember { mutableStateOf(false) }

    LaunchedEffect(SongPlayer.currentTrackId, title, artist) { vm.loadIfNeeded(context) }
    if (showVibePicker) AlertDialog(
        onDismissRequest = { showVibePicker = false },
        title = { Text("Choose your vibe") },
        text = {
            Column {
                Text("Zeek keeps this direction for the session. Mix It Up only finds fresh candidates within it.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(10.dp))
                DjVibe.zeekModes.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                            vm.chooseVibe(option, context)
                            showVibePicker = false
                        }.padding(horizontal = 4.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = option == vibe, onClick = {
                            vm.chooseVibe(option, context)
                            showVibePicker = false
                        })
                        Text(option.displayName, fontWeight = if (option == vibe) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showVibePicker = false }) { Text("Done") } },
    )

    Column(Modifier.fillMaxSize().background(ObsidianBackground).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { navController.popBackStack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.zeek_back), tint = ObsidianText)
            }
            androidx.compose.foundation.layout.Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ZeekLogo(Modifier.size(36.dp), contentDescription = "Zeek DJ logo")
                    Text("Zeek", color = ObsidianText, fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, modifier = Modifier.padding(start = 9.dp))
                }
            }
            Spacer(Modifier.size(48.dp))
        }

        LazyColumn(
            modifier = Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            // Leave enough scroll tail for the persistent now-playing/player chrome at screen bottom.
            contentPadding = PaddingValues(start = 20.dp, top = 12.dp, end = 20.dp, bottom = 148.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "now-playing") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("PLAYING SONG", color = ObsidianMuted, fontSize = 10.sp, letterSpacing = 1.8.sp, fontWeight = FontWeight.Bold)
                    NowPlayingCard(current, playing, ObsidianSurface, ObsidianText, ObsidianMuted, ObsidianAccent)
                }
            }
            // The feedback actions sit immediately beneath the active track. Zeek's mark is
            // paired with Mix It Up so that action reads as part of the DJ identity.
            item(key = "session-controls") {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SessionControl(
                        modifier = Modifier.weight(1f),
                        label = "Like",
                        enabled = djActive && current.id.isNotBlank(),
                        icon = { Icon(Icons.Rounded.ThumbUp, contentDescription = null) },
                        onClick = { vm.rateCurrent(liked = true, context = context) },
                    )
                    SessionControl(
                        modifier = Modifier.weight(1.25f),
                        label = "Mix It Up",
                        enabled = djActive && !loading && current.id.isNotBlank(),
                        icon = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                ZeekLogo(Modifier.size(27.dp), contentDescription = null)
                                Icon(Icons.Rounded.Shuffle, contentDescription = null)
                            }
                        },
                        onClick = { vm.mixItUp(context) },
                    )
                    SessionControl(
                        modifier = Modifier.weight(1f),
                        label = "Dislike",
                        enabled = djActive && current.id.isNotBlank(),
                        icon = { Icon(Icons.Rounded.ThumbDown, contentDescription = null) },
                        onClick = { vm.rateCurrent(liked = false, context = context) },
                    )
                }
            }
            item(key = "upcoming-heading") {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("UPCOMING SONGS", color = ObsidianText, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                    Spacer(Modifier.weight(1f))
                    Text("${upcoming.size} songs", color = ObsidianMuted, fontSize = 12.sp)
                }
            }
            if (upcoming.isEmpty()) {
                item(key = "upcoming-empty") {
                    Text("Upcoming songs will appear here.", color = ObsidianMuted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
                }
            } else {
                itemsIndexed(upcoming, key = { index, item -> "${item.uri}#$index" }) { index, item ->
                    UpcomingTrackRow(index + 1, item) { SongPlayer.skipTo(item) }
                }
            }
            item(key = "vibe") {
                TextButton(onClick = { showVibePicker = true }) {
                    Icon(Icons.Rounded.Equalizer, contentDescription = null, tint = ObsidianAccent)
                    Spacer(Modifier.width(8.dp))
                    Text("Vibe · ${vibe.displayName}", color = ObsidianAccent, fontWeight = FontWeight.Bold)
                }
            }
            item(key = "mode-state") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        loading -> {
                            Text("Zeek is finding tracks for this vibe…", color = ObsidianMuted, fontSize = 13.sp)
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = ObsidianAccent)
                        }
                        current.id.isBlank() -> Text(
                            "Start playing a track, choose a vibe, then let Zeek build the session.",
                            color = ObsidianMuted, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        vm.suggestions.isEmpty() -> Text(
                            stringResource(R.string.zeek_no_recommendations),
                            color = ObsidianMuted, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Button(
                        onClick = { if (djActive) vm.stopDjMode() else vm.startDjMode(context) },
                        enabled = !loading && (djActive || (current.id.isNotBlank() && vm.suggestions.isNotEmpty())),
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(28.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = djButtonColor,
                            contentColor = if (djActive) ObsidianText else Color(0xFF180B10),
                            disabledContainerColor = Color(0xFF29262B),
                            disabledContentColor = Color(0xFF77747B),
                        ),
                    ) {
                        Icon(if (djActive) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (djActive) "Turn Off DJ Mode" else "Start DJ Mode", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    Text(
                        if (djActive) "Zeek is selecting the next songs in your queue." else "Like and dislike gently steer this session.",
                        color = ObsidianMuted, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun UpcomingTrackRow(position: Int, item: SongPlayer.QueueItem, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianSurface)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(position.toString().padStart(2, '0'), color = ObsidianAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(10.dp))
        Artwork(item.song.coverUri, Modifier.size(46.dp).clip(RoundedCornerShape(7.dp)), fallback = true)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(item.song.title, color = ObsidianText, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.song.singer, color = ObsidianMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SessionControl(
    modifier: Modifier,
    label: String,
    enabled: Boolean,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides if (enabled) ObsidianAccent else ObsidianMuted,
        ) {
            icon()
        }
        Text(label, color = if (enabled) ObsidianText else ObsidianMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

private val ObsidianBackground = Color(0xFF08090C)
private val ObsidianSurface = Color(0xFF14161B)
private val ObsidianRaised = Color(0xFF1B1D23)
private val ObsidianBorder = Color(0xFF30323A)
private val ObsidianText = Color(0xFFF6F4F7)
private val ObsidianMuted = Color(0xFFB6B3BD)
private val ObsidianAccent = Color(0xFFFF7894)

@Composable
private fun ZeekLogo(modifier: Modifier = Modifier, contentDescription: String?) {
    Image(
        painter = painterResource(R.drawable.zeek_dj_logo),
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(RoundedCornerShape(7.dp)),
    )
}

@Composable
private fun VibeSelector(
    vibe: DjVibe,
    onChoose: (DjVibe) -> Unit,
    text: Color,
    muted: Color,
    accent: Color,
) {
    Surface(
        color = ObsidianSurface,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, ObsidianBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp)) {
            Text("Choose a vibe", color = text, fontWeight = FontWeight.Bold, fontSize = 23.sp)
            Text("Set the direction. Zeek handles the flow.", color = muted, fontSize = 13.sp, modifier = Modifier.padding(top = 3.dp, bottom = 14.dp))
            DjVibe.zeekModes.chunked(3).forEachIndexed { index, rowVibes ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    rowVibes.forEach { option ->
                        val selected = option == vibe
                        val hint = when (option) {
                            DjVibe.CHILL -> "Easy pace"
                            DjVibe.WORKOUT -> "High energy"
                            DjVibe.ASCEND -> "Calm → vibrant"
                            DjVibe.DESCEND -> "Vibrant → calm"
                            DjVibe.NIGHT_DRIVE -> "Steady cruise"
                            DjVibe.PARTY -> "Keep it lively"
                            else -> ""
                        }
                        Box(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (selected) accent else ObsidianRaised)
                                .border(1.dp, if (selected) accent else ObsidianBorder, RoundedCornerShape(18.dp))
                                .selectable(selected = selected, onClick = { onChoose(option) }, role = Role.RadioButton)
                                .padding(vertical = 15.dp, horizontal = 5.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(option.displayName, color = if (selected) Color(0xFF1B0B10) else text, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                if (hint.isNotBlank()) {
                                    Text(hint, color = if (selected) Color(0xFF49313A) else muted, fontSize = 9.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
                if (index < (DjVibe.zeekModes.size - 1) / 3) Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun NowPlayingCard(
    current: ZeekViewModel.PlayingTrack,
    playing: Boolean,
    card: Color,
    text: Color,
    muted: Color,
    accent: Color,
) {
    Surface(
        color = card,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, ObsidianBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(current.cover, Modifier.size(74.dp), fallback = true)
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(stringResource(R.string.zeek_now_playing), color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Text(current.title.ifBlank { "Nothing playing yet" }, color = text, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                Text(current.artist.ifBlank { "Start a track and let Zeek find the flow" }, color = muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (current.album.isNotBlank()) Text(current.album, color = muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (current.bpm != null) {
                        Text(
                            stringResource(if (current.bpmVerified) R.string.zeek_bpm_verified else R.string.zeek_bpm_estimated, current.bpm.toInt()),
                            color = muted, fontSize = 11.sp,
                        )
                    } else if (current.id.isNotBlank()) {
                        Text(stringResource(R.string.zeek_bpm_unavailable), color = muted, fontSize = 11.sp)
                    }
                    if (playing) Text("PLAYING", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun RecommendationCard(
    recommendation: ZeekViewModel.Suggestion,
    status: ZeekViewModel.QueueStatus,
    card: Color,
    text: Color,
    muted: Color,
    accent: Color,
    onLike: () -> Unit,
    onDislike: () -> Unit,
    onQueue: () -> Unit,
    onMix: () -> Unit,
) {
    val song = recommendation.song
    Surface(
        color = card,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, ObsidianBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Artwork(song.coverUri, Modifier.size(72.dp))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(song.title, color = text, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.singer, color = muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                    val bpm = recommendation.candidate.bpm
                    if (bpm != null) {
                        Text(stringResource(if (recommendation.candidate.bpmVerified) R.string.zeek_bpm_verified else R.string.zeek_bpm_estimated, bpm.toInt()), color = muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                Button(
                    onClick = onQueue,
                    enabled = status != ZeekViewModel.QueueStatus.QUEUING && status != ZeekViewModel.QueueStatus.QUEUED,
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.QueueMusic, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        when (status) {
                            ZeekViewModel.QueueStatus.QUEUING -> "Adding…"
                            ZeekViewModel.QueueStatus.QUEUED -> stringResource(R.string.zeek_queue_added)
                            ZeekViewModel.QueueStatus.FAILED -> "Retry"
                            ZeekViewModel.QueueStatus.IDLE -> stringResource(R.string.zeek_queue)
                        },
                        fontSize = 11.sp, maxLines = 1,
                    )
                }
            }
            Text(
                recommendation.reasons.firstOrNull() ?: stringResource(R.string.zeek_reason_energy),
                color = muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 10.dp),
            )
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onLike) {
                    Icon(Icons.Rounded.ThumbUp, contentDescription = stringResource(R.string.zeek_like), tint = accent)
                }
                IconButton(onClick = onDislike) {
                    Icon(Icons.Rounded.ThumbDown, contentDescription = stringResource(R.string.zeek_dislike), tint = muted)
                }
                TextButton(onClick = onMix) {
                    Icon(Icons.Rounded.Shuffle, contentDescription = null, tint = accent, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.zeek_mix_it_up), color = accent, fontSize = 11.sp)
                }
                Spacer(Modifier.weight(1f))
                if (status == ZeekViewModel.QueueStatus.FAILED) {
                    Text(stringResource(R.string.zeek_queue_failed), color = muted, fontSize = 11.sp, modifier = Modifier.padding(end = 4.dp))
                }
                if (status == ZeekViewModel.QueueStatus.QUEUED) {
                    Text(stringResource(R.string.zeek_queue_added), color = accent, fontSize = 11.sp, modifier = Modifier.padding(end = 4.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Artwork(url: String, modifier: Modifier, fallback: Boolean = false) {
    if (url.isBlank()) {
        Box(
            modifier.clip(RoundedCornerShape(12.dp)).background(
                Brush.linearGradient(listOf(Color(0xFF20222A), Color(0xFF30202B), Color(0xFF442535))),
            ), contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Equalizer, contentDescription = null, tint = ObsidianAccent, modifier = Modifier.size(if (fallback) 34.dp else 28.dp))
        }
    } else {
        GlideImage(
            model = url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(RoundedCornerShape(12.dp)),
        )
    }
}

@Composable
private fun ZeekVoiceDialog(vm: ZeekViewModel, selectedVoice: String, voiceRate: Float, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Zeek’s voice") },
        text = {
            Column {
                Text(stringResource(R.string.zeek_voice_data_desc), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(14.dp))
                vm.voiceNames.take(5).forEach { voice ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { vm.selectVoice(voice.name) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selectedVoice == voice.name, onClick = { vm.selectVoice(voice.name) })
                        Column {
                            Text(voice.localeLabel, fontWeight = FontWeight.SemiBold)
                            Text("Installed · offline · quality ${voice.quality}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Text("Speech pace", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 10.dp))
                Slider(value = voiceRate, onValueChange = vm::setVoiceRate, valueRange = 0.75f..1.25f)
                TextButton(onClick = {
                    try { context.startActivity(vm.speaker.installVoiceDataIntent()) }
                    catch (_: ActivityNotFoundException) { /* Device has no system voice-data installer. */ }
                }) { Text(stringResource(R.string.zeek_voice_data)) }
                TextButton(onClick = vm::testVoice) { Text(stringResource(R.string.zeek_voice_say)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}
