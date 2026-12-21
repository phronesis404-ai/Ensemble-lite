package com.music.spotui.el

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.TrendingDown
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.di.AppShuffle
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.zeek.DjVibe
import com.music.spotui.zeek.ZeekSetStore
import com.music.spotui.zeek.ZeekViewModel
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * EL — Your DJ in Ensemble C₀.
 *
 * Unified intelligent radio experience combining YouRadio's personalised discovery
 * with Zeek's room-reading musical coherence, styled to match the EL DJ mockup.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun ElRadioScreen(
    navController: NavHostController,
    palette: ElPalette = ElPalette(
        backgroundTop = Color(0xFF0C2233),
        backgroundBottom = Color(0xFF081018),
        surface = Color(0xFF102436),
        accent = Color(0xFF8FD4F4),
        onSurface = Color(0xFFF2F6FA),
        muted = Color(0xFF93A7B8),
    ),
    upNext: List<ElUpNextItem> = emptyList(),
    onMoodChanged: (ElMoodPreset, String) -> Unit = { _, _ -> },
    onDiscoveryChanged: (Float) -> Unit = {},
    onStartDj: (ElSessionState) -> Unit = {},
    onTogglePlayPause: () -> Unit = {},
) {
    val context = LocalContext.current
    val zeekVm: ZeekViewModel = viewModel()
    val song = Graph.currentSongState
    val title = song.title.value.ifBlank { "Nothing playing" }
    val artist = song.singer.value.ifBlank { "Tap Start DJ to begin" }
    val coverUrl = song.coverUri.value

    var session by remember { mutableStateOf(ElSessionState()) }
    val isDjStarted = ZeekSetStore.active.value
    var isLiked by remember { mutableStateOf(false) }
    var isShuffle by remember { mutableStateOf(song.shuffle.value) }
    var progress by remember { mutableFloatStateOf(0.56f) }

    val currentId = song.songId.value
    val liveUpNext = if (upNext.isNotEmpty()) {
        upNext
    } else {
        song.queue.value
            .filter { it.id != currentId }
            .map { ElUpNextItem(id = it.id.toString(), title = it.title, artist = it.singer, coverUrl = it.coverUri) }
    }

    val topColor by animateColorAsState(
        targetValue = palette.backgroundTop,
        animationSpec = tween(durationMillis = 650),
        label = "el_bg_top",
    )
    val bottomColor by animateColorAsState(
        targetValue = palette.backgroundBottom,
        animationSpec = tween(durationMillis = 650),
        label = "el_bg_bottom",
    )
    val accentColor by animateColorAsState(
        targetValue = palette.accent,
        animationSpec = tween(durationMillis = 650),
        label = "el_accent",
    )

    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(topColor, bottomColor)))
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        // Header: NOW PLAYING + LIVE indicator
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "NOW PLAYING",
                color = palette.onSurface,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
            )
            Surface(
                color = Color(0xFF0E2A22).copy(alpha = 0.85f),
                shape = RoundedCornerShape(999.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF4ADE80)),
                    )
                    Text(
                        text = "LIVE",
                        color = Color(0xFF6EE7B7),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Your DJ Hero Card (with actual Ensemble DJ logo)
        Surface(
            color = palette.surface.copy(alpha = 0.58f),
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.16f)),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onStartDj(session) },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.22f),
                                Color.Transparent,
                            ),
                        ),
                    )
                    .padding(vertical = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(
                        painter = painterResource(id = R.drawable.el_dj_logo),
                        contentDescription = "DJ logo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(124.dp)
                            .clip(CircleShape),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Your DJ",
                        color = palette.onSurface,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (isDjStarted) "Continuous discovery · Active" else "Continuous discovery",
                        color = palette.muted,
                        fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(14.dp))
                    Surface(
                        color = if (isDjStarted) accentColor.copy(alpha = 0.22f) else accentColor,
                        shape = RoundedCornerShape(999.dp),
                        border = if (isDjStarted) BorderStroke(1.dp, accentColor) else null,
                        modifier = Modifier.clickable {
                            if (!isDjStarted) {
                                onStartDj(session)
                                zeekVm.startDjMode(context)
                            } else {
                                zeekVm.mixItUp(context)
                            }
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = if (isDjStarted) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isDjStarted) "DJ Active" else "Start DJ",
                                tint = if (isDjStarted) accentColor else Color(0xFF0A141E),
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if (isDjStarted) "Mix It Up" else "Start DJ",
                                color = if (isDjStarted) accentColor else Color(0xFF0A141E),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Now Playing Card
        Surface(
            color = palette.surface.copy(alpha = 0.55f),
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, palette.onSurface.copy(alpha = 0.08f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (coverUrl.isNotBlank()) {
                            GlideImage(
                                model = coverUrl,
                                contentDescription = "$title album artwork",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Image(
                                painter = painterResource(id = R.drawable.el_dj_logo),
                                contentDescription = "DJ logo placeholder",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            color = palette.onSurface,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = artist,
                            color = palette.muted,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { isLiked = !isLiked }) {
                        Icon(
                            imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "Like",
                            tint = if (isLiked) accentColor else palette.onSurface.copy(alpha = 0.85f),
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                Slider(
                    value = progress,
                    onValueChange = { progress = it },
                    colors = SliderDefaults.colors(
                        thumbColor = accentColor,
                        activeTrackColor = accentColor,
                        inactiveTrackColor = palette.onSurface.copy(alpha = 0.16f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val totalSec = 277
                    val elapsedSec = (progress * totalSec).toInt()
                    val remainingSec = abs(totalSec - elapsedSec)
                    Text(formatTime(elapsedSec), color = palette.muted, fontSize = 12.sp)
                    Text("-${formatTime(remainingSec)}", color = palette.muted, fontSize = 12.sp)
                }

                Spacer(Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = {
                        isShuffle = !isShuffle
                        runCatching { AppShuffle.toggle(isShuffle) }
                    }) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (isShuffle) accentColor else palette.onSurface.copy(alpha = 0.85f),
                        )
                    }
                    IconButton(onClick = { runCatching { LocalPlayer.previousItem() } }) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = "Previous",
                            tint = palette.onSurface,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    val isPlaying = song.playingState.value
                    Surface(
                        shape = CircleShape,
                        color = accentColor.copy(alpha = 0.92f),
                        modifier = Modifier
                            .size(56.dp)
                            .clickable {
                                runCatching {
                                    if (isPlaying) LocalPlayer.pause() else LocalPlayer.resume()
                                }
                                onTogglePlayPause()
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = Color(0xFF0A141E),
                                modifier = Modifier.size(30.dp),
                            )
                        }
                    }
                    IconButton(onClick = { runCatching { LocalPlayer.next() } }) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "Next",
                            tint = palette.onSurface,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    IconButton(onClick = { navController.navigate(Routes.Queue.route) }) {
                        Icon(
                            imageVector = Icons.Rounded.QueueMusic,
                            contentDescription = "Queue",
                            tint = palette.onSurface.copy(alpha = 0.85f),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        // Shape your radio
        Text(
            text = "Shape your radio",
            color = palette.onSurface,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "What kind of journey are we taking?",
            color = palette.muted,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MoodPresetCard(
                preset = ElMoodPreset.CHILL,
                icon = Icons.Rounded.NightsStay,
                selected = session.moodPreset == ElMoodPreset.CHILL,
                accentColor = accentColor,
                palette = palette,
                modifier = Modifier.weight(1f),
                onClick = {
                    session = session.copy(moodPreset = ElMoodPreset.CHILL)
                    ZeekSetStore.setVibe(DjVibe.CHILL)
                    onMoodChanged(ElMoodPreset.CHILL, session.customVibe)
                },
            )
            MoodPresetCard(
                preset = ElMoodPreset.WORKOUT,
                icon = Icons.Rounded.Bolt,
                selected = session.moodPreset == ElMoodPreset.WORKOUT,
                accentColor = accentColor,
                palette = palette,
                modifier = Modifier.weight(1f),
                onClick = {
                    session = session.copy(moodPreset = ElMoodPreset.WORKOUT)
                    ZeekSetStore.setVibe(DjVibe.WORKOUT)
                    onMoodChanged(ElMoodPreset.WORKOUT, session.customVibe)
                },
            )
            MoodPresetCard(
                preset = ElMoodPreset.ASCEND,
                icon = Icons.Rounded.TrendingUp,
                selected = session.moodPreset == ElMoodPreset.ASCEND,
                accentColor = accentColor,
                palette = palette,
                modifier = Modifier.weight(1f),
                onClick = {
                    session = session.copy(moodPreset = ElMoodPreset.ASCEND)
                    ZeekSetStore.setVibe(DjVibe.ASCEND)
                    onMoodChanged(ElMoodPreset.ASCEND, session.customVibe)
                },
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MoodPresetCard(
                preset = ElMoodPreset.DESCEND,
                icon = Icons.Rounded.TrendingDown,
                selected = session.moodPreset == ElMoodPreset.DESCEND,
                accentColor = accentColor,
                palette = palette,
                modifier = Modifier.weight(1f),
                onClick = {
                    session = session.copy(moodPreset = ElMoodPreset.DESCEND)
                    ZeekSetStore.setVibe(DjVibe.DESCEND)
                    onMoodChanged(ElMoodPreset.DESCEND, session.customVibe)
                },
            )
            MoodPresetCard(
                preset = ElMoodPreset.CUSTOM,
                icon = Icons.Rounded.Tune,
                selected = session.moodPreset == ElMoodPreset.CUSTOM,
                accentColor = accentColor,
                palette = palette,
                modifier = Modifier.weight(1f),
                onClick = {
                    session = session.copy(moodPreset = ElMoodPreset.CUSTOM)
                    onMoodChanged(ElMoodPreset.CUSTOM, session.customVibe)
                },
            )
            Spacer(modifier = Modifier.weight(1f))
        }

        if (session.moodPreset == ElMoodPreset.CUSTOM) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = session.customVibe,
                onValueChange = {
                    session = session.copy(customVibe = it)
                    onMoodChanged(ElMoodPreset.CUSTOM, it)
                },
                placeholder = { Text("Describe the vibe for your DJ…", color = palette.muted) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accentColor,
                    unfocusedBorderColor = palette.muted.copy(alpha = 0.35f),
                    focusedTextColor = palette.onSurface,
                    unfocusedTextColor = palette.onSurface,
                    cursorColor = accentColor,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(18.dp))

        // Discovery level
        val pct = (session.discoveryLevel * 100).roundToInt()
        val levelLabel = when {
            pct < 30 -> "Familiar"
            pct < 65 -> "Balanced"
            else -> "Adventurous"
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Discovery level",
                color = palette.onSurface,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "$pct% · $levelLabel",
                color = accentColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = "How far should your DJ venture beyond your taste?",
            color = palette.muted,
            fontSize = 13.sp,
        )
        Slider(
            value = session.discoveryLevel,
            onValueChange = {
                session = session.copy(discoveryLevel = it)
                ZeekSetStore.setDiscoveryBias(it.toDouble())
                onDiscoveryChanged(it)
            },
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = palette.onSurface.copy(alpha = 0.16f),
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Familiar", color = palette.muted, fontSize = 12.sp)
            Text("Adventurous", color = palette.muted, fontSize = 12.sp)
        }

        Spacer(Modifier.height(18.dp))

        // Up next
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Up next",
                color = palette.onSurface,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "VIEW ALL",
                color = accentColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
                modifier = Modifier.clickable { navController.navigate(Routes.Queue.route) },
            )
        }
        Spacer(Modifier.height(8.dp))

        if (liveUpNext.isEmpty()) {
            Text(
                text = "Your DJ is queuing up the next tracks.",
                color = palette.muted,
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        } else {
            liveUpNext.take(4).forEach { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlideImage(
                        model = item.coverUrl,
                        contentDescription = "${item.title} artwork",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.surface),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            color = palette.onSurface,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = item.artist,
                            color = palette.muted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { navController.navigate(Routes.Queue.route) }) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Track options",
                            tint = palette.muted,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun MoodPresetCard(
    preset: ElMoodPreset,
    icon: ImageVector,
    selected: Boolean,
    accentColor: Color,
    palette: ElPalette,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) accentColor.copy(alpha = 0.14f) else palette.surface.copy(alpha = 0.55f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) accentColor else palette.onSurface.copy(alpha = 0.10f),
        ),
        modifier = modifier
            .height(68.dp)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = preset.label,
                tint = if (selected) accentColor else palette.onSurface.copy(alpha = 0.85f),
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = preset.label,
                color = if (selected) palette.onSurface else palette.muted,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            )
        }
    }
}

private fun formatTime(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return "%d:%02d".format(m, s)
}
