package com.music.spotui.el

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.TrendingDown
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.navigation.NavHostController
import app.ensemble.el.ElQueueSource
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.ui.look.rememberArtworkColors
import com.music.spotui.ui.navigation.Routes
import kotlin.math.roundToInt

/**
 * EL — Your DJ in Ensemble C₀.
 *
 * EL is the optional DJ / radio feature inside Ensemble C⁰. Its own recommendation engine
 * (the `:el` module) drives discovery, sessions and queue order. YouRadio and Zeek remain
 * separate C⁰ features on their own routes.
 *
 * Design: an album-art-derived gradient fades into black toward the queue, on a clean flat
 * dark interface. No persistent purple, no Liquid Glass.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun ElRadioScreen(
    navController: NavHostController,
    upNext: List<ElUpNextItem> = emptyList(),
    onMoodChanged: (ElMoodPreset, String) -> Unit = { _, _ -> },
    onDiscoveryChanged: (Float) -> Unit = {},
    onStartDj: (ElSessionState) -> Unit = {},
    onTogglePlayPause: () -> Unit = {},
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { ElController.init(context) }
    val elState by ElController.state.collectAsState()
    val song = Graph.currentSongState
    val title = song.title.value.ifBlank { elState.nowPlayingTitle.ifBlank { "Nothing playing" } }
    val artist = song.singer.value.ifBlank { elState.nowPlayingArtist.ifBlank { "Tap Start DJ to begin" } }
    val coverUrl = song.coverUri.value.ifBlank { elState.nowPlayingCover }

    var moodPreset by remember { mutableStateOf(ElMoodPreset.CHILL) }
    var customVibe by remember { mutableStateOf("") }
    val discoveryFraction = elState.discoveryLevel.coerceIn(0, 100) / 100f
    val session = ElSessionState(
        moodPreset = moodPreset,
        customVibe = customVibe,
        discoveryLevel = discoveryFraction,
    )
    val isDjStarted = elState.active
    var isLiked by remember { mutableStateOf(false) }
    LaunchedEffect(elState.liked, elState.nowPlayingId) { isLiked = elState.liked }

    val currentId = song.songId.value
    val liveUpNext = when {
        elState.queue.isNotEmpty() -> elState.queue.map { item ->
            ElUpNextItem(
                id = item.id,
                title = item.title,
                artist = item.artist,
                coverUrl = item.coverUrl,
                sourceLabel = if (item.source == ElQueueSource.EL) "EL" else "Manual",
                reason = item.reason,
                bpm = item.bpm,
            )
        }
        upNext.isNotEmpty() -> upNext
        else -> song.queue.value
            .filter { it.id != currentId }
            .map { ElUpNextItem(id = it.id.toString(), title = it.title, artist = it.singer, coverUrl = it.coverUri) }
    }

    // Colours come from the album art; without art the screen stays neutral (never purple).
    val artwork = rememberArtworkColors(coverUrl.takeIf { it.isNotBlank() })
    val artTop = if (artwork.isFromCover) artwork.colors.firstOrNull() ?: NeutralTop else NeutralTop
    val artMid = if (artwork.isFromCover) artwork.colors.getOrNull(1) ?: artTop else NeutralMid
    val topColor by animateColorAsState(artTop, tween(700), label = "el_bg_top")
    val midColor by animateColorAsState(artMid, tween(700), label = "el_bg_mid")

    val scrollState = rememberScrollState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // Album-art gradient at the top, fading into black toward the queue.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(560.dp)
                .background(
                    Brush.verticalGradient(
                        0f to topColor.copy(alpha = 0.78f),
                        0.45f to midColor.copy(alpha = 0.28f),
                        1f to Color.Black,
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            // Header: EL · YOUR DJ, status pill and DJ on/off.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "EL",
                    color = Ink,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.5).sp,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "YOUR DJ",
                    color = Mute,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.6.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.weight(1f))
                Surface(
                    color = if (isDjStarted) CurateBg else Color.White.copy(alpha = 0.08f),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (isDjStarted) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(Curate),
                            )
                        }
                        Text(
                            text = if (isDjStarted) "CURATING" else "IDLE",
                            color = if (isDjStarted) Curate else Mute,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = CircleShape,
                    color = if (isDjStarted) Color.White.copy(alpha = 0.08f) else Color.White,
                    modifier = Modifier
                        .size(34.dp)
                        .clickable {
                            if (isDjStarted) {
                                ElController.stopDj()
                            } else {
                                onStartDj(session)
                                ElController.startDj(context)
                            }
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isDjStarted) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isDjStarted) "Stop DJ" else "Start DJ",
                            tint = if (isDjStarted) Ink else Color.Black,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Main card: album art, now playing and transport.
            Surface(
                color = Card,
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.07f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1.35f)
                            .background(Color(0xFF1B1B1E)),
                    ) {
                        if (coverUrl.isNotBlank()) {
                            GlideImage(
                                model = coverUrl,
                                contentDescription = "$title album artwork",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(topColor.copy(alpha = 0.6f), Card),
                                        ),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.el_dj_logo),
                                    contentDescription = "DJ logo",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(110.dp)
                                        .clip(CircleShape),
                                )
                            }
                        }
                        // Art fades into the card toward the text.
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(130.dp)
                                .align(Alignment.BottomCenter)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, Card),
                                    ),
                                ),
                        )
                    }

                    Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        Text(
                            text = "NOW PLAYING",
                            color = Mute,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.4.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = title,
                            color = Ink,
                            fontSize = 25.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.4).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = artist,
                            color = Mute,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )

                        Spacer(Modifier.height(14.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = {
                                ElController.likeCurrent(context)
                                isLiked = true
                            }) {
                                Icon(
                                    imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    contentDescription = "Like",
                                    tint = Ink,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                            IconButton(onClick = { runCatching { LocalPlayer.previousItem() } }) {
                                Icon(
                                    imageVector = Icons.Rounded.SkipPrevious,
                                    contentDescription = "Previous",
                                    tint = Ink,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                            val isPlaying = song.playingState.value
                            Surface(
                                shape = CircleShape,
                                color = Color.White.copy(alpha = 0.10f),
                                border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.85f)),
                                modifier = Modifier
                                    .size(58.dp)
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
                                        tint = Ink,
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                            }
                            IconButton(onClick = { runCatching { LocalPlayer.next() } }) {
                                Icon(
                                    imageVector = Icons.Rounded.SkipNext,
                                    contentDescription = "Next",
                                    tint = Ink,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                            IconButton(onClick = {
                                ElController.dislikeCurrent(context)
                                isLiked = false
                            }) {
                                Icon(
                                    imageVector = Icons.Rounded.ThumbDown,
                                    contentDescription = "Dislike",
                                    tint = Ink,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }

                        elState.commentary?.takeIf { it.isNotBlank() }?.let { line ->
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "DJ · $line",
                                color = Color.White.copy(alpha = 0.62f),
                                fontSize = 12.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            // Discovery / familiarity.
            val pct = elState.discoveryLevel.coerceIn(0, 100)
            val levelLabel = when {
                pct < 30 -> "Familiar"
                pct < 65 -> "Balanced"
                else -> "Explorative"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Discovery",
                    color = Ink,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "$pct% · $levelLabel",
                    color = Mute,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Slider(
                value = discoveryFraction,
                onValueChange = {
                    ElController.setDiscoveryLevel((it * 100).roundToInt())
                    onDiscoveryChanged(it)
                },
                colors = elSliderColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Familiarity", color = Mute, fontSize = 11.sp)
                Text("Discovery", color = Mute, fontSize = 11.sp)
            }

            Spacer(Modifier.height(10.dp))

            // Mood presets, tucked under Discovery as small chips.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MoodChip(ElMoodPreset.CHILL, Icons.Rounded.NightsStay, moodPreset == ElMoodPreset.CHILL) {
                    moodPreset = ElMoodPreset.CHILL
                    onMoodChanged(ElMoodPreset.CHILL, customVibe)
                }
                MoodChip(ElMoodPreset.WORKOUT, Icons.Rounded.Bolt, moodPreset == ElMoodPreset.WORKOUT) {
                    moodPreset = ElMoodPreset.WORKOUT
                    onMoodChanged(ElMoodPreset.WORKOUT, customVibe)
                }
                MoodChip(ElMoodPreset.ASCEND, Icons.Rounded.TrendingUp, moodPreset == ElMoodPreset.ASCEND) {
                    moodPreset = ElMoodPreset.ASCEND
                    onMoodChanged(ElMoodPreset.ASCEND, customVibe)
                }
                MoodChip(ElMoodPreset.DESCEND, Icons.Rounded.TrendingDown, moodPreset == ElMoodPreset.DESCEND) {
                    moodPreset = ElMoodPreset.DESCEND
                    onMoodChanged(ElMoodPreset.DESCEND, customVibe)
                }
                MoodChip(ElMoodPreset.CUSTOM, Icons.Rounded.Tune, moodPreset == ElMoodPreset.CUSTOM) {
                    moodPreset = ElMoodPreset.CUSTOM
                    onMoodChanged(ElMoodPreset.CUSTOM, customVibe)
                }
            }
            if (moodPreset == ElMoodPreset.CUSTOM) {
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = customVibe,
                    onValueChange = {
                        customVibe = it
                        onMoodChanged(ElMoodPreset.CUSTOM, it)
                    },
                    placeholder = { Text("Describe the vibe for your DJ…", color = Mute) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = WhiteLine,
                        unfocusedBorderColor = Hairline,
                        focusedTextColor = Ink,
                        unfocusedTextColor = Ink,
                        cursorColor = Ink,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(18.dp))
            HorizontalDivider(thickness = 1.dp, color = Hairline)
            Spacer(Modifier.height(18.dp))

            // Sonic direction.
            Text(
                text = "SONIC DIRECTION",
                color = Mute,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.6.sp,
            )
            Spacer(Modifier.height(14.dp))
            InfoRow(
                label = "Tempo range",
                value = elState.tempoRange.ifBlank { "—" },
            )
            Spacer(Modifier.height(12.dp))
            InfoRow(
                label = "Next favourite anchor",
                value = if (elState.anchorInTracks == 1) "In 1 track" else "In ${elState.anchorInTracks} tracks",
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = "DJ voice", color = Mute, fontSize = 13.sp)
                Text(
                    text = if (elState.voiceEnabled) "On" else "Off",
                    color = Ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { ElController.setVoiceEnabled(!elState.voiceEnabled) },
                )
            }
            if (elState.voiceEnabled) {
                Slider(
                    value = elState.voiceVolume,
                    onValueChange = { ElController.setVoiceVolume(it) },
                    colors = elSliderColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(thickness = 1.dp, color = Hairline)
            Spacer(Modifier.height(18.dp))

            // Dynamic queue.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "UP NEXT",
                    color = Ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                )
                Text(
                    text = "Dynamic queue",
                    color = Mute,
                    fontSize = 11.sp,
                )
            }
            Spacer(Modifier.height(10.dp))

            if (liveUpNext.isEmpty()) {
                Text(
                    text = "Your DJ is queuing up the next tracks.",
                    color = Mute,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                liveUpNext.take(4).forEachIndexed { index, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { navController.navigate(Routes.Queue.route) }
                            .padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = (index + 1).toString().padStart(2, '0'),
                            color = Dim,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.width(30.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                color = Ink,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = item.artist,
                                    color = Mute,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.sourceLabel == "Manual") {
                                    Text(
                                        text = "  ·  Manual",
                                        color = Dim,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }
                        Icon(
                            imageVector = Icons.Rounded.DragHandle,
                            contentDescription = null,
                            tint = Dim,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            Surface(
                color = Color.Transparent,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clickable { ElController.saveQueueAsPlaylist(context) },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "Save as playlist",
                        color = Ink,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            Text(
                text = "ENSEMBLE C⁰ · EL",
                color = Dim,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.4.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, color = Mute, fontSize = 13.sp)
        Text(text = value, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MoodChip(
    preset: ElMoodPreset,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.05f),
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) Color.White.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.08f),
        ),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = preset.label,
                tint = if (selected) Ink else Mute,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = preset.label,
                color = if (selected) Ink else Mute,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun elSliderColors() = SliderDefaults.colors(
    thumbColor = Color.White,
    activeTrackColor = Color.White,
    inactiveTrackColor = Color.White.copy(alpha = 0.18f),
    activeTickColor = Color.Transparent,
    inactiveTickColor = Color.Transparent,
)

private val Ink = Color(0xFFF5F5F7)
private val Mute = Color(0xFF9A9AA2)
private val Dim = Color(0xFF6E6E76)
private val Card = Color(0xFF111113)
private val Hairline = Color.White.copy(alpha = 0.08f)
private val WhiteLine = Color.White.copy(alpha = 0.45f)
private val Curate = Color(0xFF4ADE80)
private val CurateBg = Color(0xFF0E2A22)
private val NeutralTop = Color(0xFF1C1C1E)
private val NeutralMid = Color(0xFF111113)
