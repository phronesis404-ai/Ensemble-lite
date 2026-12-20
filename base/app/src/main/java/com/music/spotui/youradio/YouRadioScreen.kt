/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.power.EnergySettings
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.di.Graph
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.shell.immersiveGlassSurface
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.look.ThinSlider
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Refined YouRadio screen supporting both Classic and Immersive looks.
 * Preserves each station's distinct color identity, keeps Ensemble's teal mini-player
 * and neutral bottom navigation untouched, and leaves Android system UI untinted.
 */
@Composable
fun YouRadioScreen(
    navController: NavController,
    immersive: Boolean = false,
) {
    val context = LocalContext.current
    val state by YouRadioController.state.collectAsState()
    var feedbackScope by remember { mutableStateOf(FeedbackScope.STATION) }
    var showInfoDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        YouRadioController.init(context)
        if (YouRadioController.state.value.queue.isEmpty()) {
            YouRadioController.previewStationQueue(context, YouRadioController.state.value.activeStationType)
        }
    }

    val activeStation = state.stations.firstOrNull { it.type == state.activeStationType }
        ?: state.stations.first()
    val accent by animateColorAsState(
        targetValue = Color(activeStation.type.accentHex),
        animationSpec = tween(durationMillis = 280),
        label = "stationAccent",
    )

    val bg = when {
        immersive -> Immersive.Page
        EnergySettings.oledBlack -> Color.Black
        else -> Color(0xFF080A0F)
    }
    val surface = if (immersive) Immersive.Raised else Color(0xFF11131A)
    val surfaceElevated = if (immersive) Color.White.copy(alpha = 0.08f) else Color(0xFF181B24)
    val border = if (immersive) Immersive.Separator else Color(0xFF232734)
    val textPrimary = if (immersive) Immersive.Text else Color(0xFFF4F6FB)
    val textSecondary = if (immersive) Immersive.TextSecondary else Color(0xFF949CAE)

    val npTitle by Graph.currentSongState.title
    val npArtist by Graph.currentSongState.singer
    val npCover by Graph.currentSongState.coverUri
    val currentSong = SongPlayer.engineQueue.value.current
    val localCurrent = com.music.spotui.di.LocalPlayer.current().takeIf { com.music.spotui.di.LocalPlayer.active.value }
    val currentId = remember(
        SongPlayer.currentTrackId,
        currentSong?.spotifyTrackId,
        currentSong?.url,
        localCurrent?.id,
        localCurrent?.isRadio,
        npTitle,
        npArtist,
    ) {
        YouRadioController.feedbackTrackId(
            currentTrackId = localCurrent?.let(com.music.spotui.di.LocalPlayer::spotifyIdOf).orEmpty().ifBlank { SongPlayer.currentTrackId },
            song = currentSong,
            fallbackTitle = npTitle.ifBlank { localCurrent?.title.orEmpty() },
            fallbackArtist = npArtist.ifBlank { localCurrent?.artist.orEmpty() },
            isRadio = localCurrent?.isRadio == true,
        )
    }
    val likedHere = if (feedbackScope == FeedbackScope.GLOBAL) {
        currentId in state.globalLikedIds
    } else {
        currentId in state.stationLikedIds
    }
    val dislikedHere = if (feedbackScope == FeedbackScope.GLOBAL) {
        currentId in state.globalDislikedIds
    } else {
        currentId in state.stationDislikedIds
    }

    var famSlider by remember(activeStation.type, activeStation.config.familiarity) {
        mutableFloatStateOf(activeStation.config.familiarity.toFloat())
    }
    var discSlider by remember(activeStation.type, activeStation.config.discovery) {
        mutableFloatStateOf(activeStation.config.discovery.toFloat())
    }
    var energySlider by remember(activeStation.type, activeStation.config.energy) {
        mutableFloatStateOf(activeStation.config.energy.toFloat())
    }

    val bottomPadding = if (immersive) Immersive.BottomChrome else bottomBarsSpace() + 18.dp
    val totalQueueMs = remember(state.queue) { state.queue.sumOf { it.durationMs.toLong().coerceAtLeast(0L) } }

    if (showInfoDialog) {
        AlertDialog(
            onDismissRequest = { showInfoDialog = false },
            containerColor = surface,
            titleContentColor = textPrimary,
            textContentColor = textSecondary,
            title = { Text("About YouRadio", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "YouRadio is a personal, continuously evolving radio built locally on your device. " +
                            "Each station keeps its own balance of familiarity, discovery, and energy.",
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                    Text(
                        "Feedback set to \"This station\" tunes only ${activeStation.name}. " +
                            "\"Global\" feedback updates your taste across all stations.",
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                    Surface(
                        color = surfaceElevated,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(0.5.dp, border),
                    ) {
                        Text(
                            "Learned locally: ${state.profileTracksTracked} tracks · ${state.profileArtistsTracked} artists",
                            color = textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showInfoDialog = false }) {
                    Text("Done", color = accent, fontWeight = FontWeight.Bold)
                }
            },
        )
    }

    val hazeModifier = if (immersive) Modifier.immersiveHazeSource() else Modifier

    Box(Modifier.fillMaxSize()) {
        // Content + ambient orbs recorded by Liquid Glass (floating top bar + bottom chrome) in Immersive mode.
        Box(
            Modifier
                .fillMaxSize()
                .then(hazeModifier)
                .background(bg),
        ) {
            // Ambient glow behind cards (station-tinted orbs in Immersive mode give Liquid Glass rich refraction).
            Canvas(Modifier.fillMaxSize()) {
                if (immersive) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(accent.copy(alpha = 0.28f), Color.Transparent),
                            center = Offset(size.width * 0.14f, size.height * 0.10f),
                            radius = size.width * 0.78f,
                        ),
                        radius = size.width * 0.78f,
                        center = Offset(size.width * 0.14f, size.height * 0.10f),
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color.White.copy(alpha = 0.08f), Color.Transparent),
                            center = Offset(size.width * 0.92f, size.height * 0.42f),
                            radius = size.width * 0.65f,
                        ),
                        radius = size.width * 0.65f,
                        center = Offset(size.width * 0.92f, size.height * 0.42f),
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(accent.copy(alpha = 0.14f), Color.Transparent),
                            center = Offset(size.width * 0.30f, size.height * 0.78f),
                            radius = size.width * 0.70f,
                        ),
                        radius = size.width * 0.70f,
                        center = Offset(size.width * 0.30f, size.height * 0.78f),
                    )
                } else {
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to accent.copy(alpha = 0.12f),
                            0.26f to Color.Transparent,
                            1f to Color.Transparent,
                        ),
                    )
                }
            }

            Column(
                Modifier
                    .fillMaxSize()
                    .then(if (immersive) Modifier else Modifier.statusBarsPadding()),
            ) {
                if (!immersive) {
                    // Classic clean header above the list
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { navController.popBackStack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = textPrimary)
                        }
                        Row(
                            Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(surfaceElevated)
                                    .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                MiniWaveGlyph(color = accent, modifier = Modifier.size(18.dp))
                            }
                            Column {
                                Text(
                                    "YouRadio",
                                    color = textPrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 19.sp,
                                    lineHeight = 20.sp,
                                )
                                Text(
                                    if (state.active) "${activeStation.name} · Live" else "Personal radio, evolved.",
                                    color = if (state.active) accent else textSecondary,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(onClick = { showInfoDialog = true }) {
                            Icon(Icons.Rounded.Info, contentDescription = "About YouRadio", tint = textSecondary, modifier = Modifier.size(21.dp))
                        }
                        IconButton(
                            onClick = {
                                Haptics.click()
                                YouRadioController.previewStationQueue(context, activeStation.type)
                            },
                            enabled = !state.loading,
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh recommendations", tint = textPrimary, modifier = Modifier.size(22.dp))
                        }
                    }
                }

                val immersiveTopPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 72.dp
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .align(Alignment.CenterHorizontally),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        top = if (immersive) immersiveTopPadding else 4.dp,
                        end = 16.dp,
                        bottom = bottomPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                // Active Station Hero Card
                item(key = "hero") {
                    val heroShape = RoundedCornerShape(if (immersive) 28.dp else 24.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (immersive) {
                                    Modifier.glassCardSurface(
                                        shape = heroShape,
                                        accent = accent,
                                        accentStrength = if (state.active) 0.42f else 0.24f,
                                    )
                                } else {
                                    Modifier
                                        .clip(heroShape)
                                        .background(
                                            Brush.linearGradient(
                                                colors = listOf(
                                                    accent.copy(alpha = 0.14f),
                                                    surface,
                                                    surface,
                                                ),
                                                start = Offset(0f, 0f),
                                                end = Offset(900f, 650f),
                                            ),
                                        )
                                        .border(
                                            width = 1.dp,
                                            color = if (state.active) accent.copy(alpha = 0.42f) else border,
                                            shape = heroShape,
                                        )
                                },
                            ),
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(84.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp)),
                                ) {
                                    RadioArtwork(npCover, accent, Modifier.fillMaxSize())
                                }
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    // Station identifier pill
                                    Row(
                                        Modifier
                                            .clip(CircleShape)
                                            .background(accent.copy(alpha = 0.16f))
                                            .border(0.75.dp, accent.copy(alpha = 0.4f), CircleShape)
                                            .padding(horizontal = 9.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            stationIcon(activeStation.type),
                                            contentDescription = null,
                                            tint = accent,
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Text(
                                            activeStation.name,
                                            color = accent,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                        )
                                    }
                                    Text(
                                        npTitle.ifBlank { activeStation.name },
                                        color = textPrimary,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        npArtist.ifBlank { activeStation.description },
                                        color = textSecondary,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    // Restrained audio waveform strip
                                    RadioWaveformBar(
                                        active = state.active,
                                        color = accent,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(14.dp)
                                            .padding(top = 2.dp),
                                    )
                                }
                            }

                            if (state.currentReason.isNotBlank()) {
                                Text(
                                    state.currentReason,
                                    color = textSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            // Primary Start/Stop + Refresh actions
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val onAccentText = if (isLightColor(accent)) Color(0xFF0A0D12) else Color.White
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(46.dp)
                                        .clip(RoundedCornerShape(23.dp))
                                        .background(if (state.active) surfaceElevated else accent)
                                        .border(
                                            width = if (state.active) 1.dp else 0.dp,
                                            color = if (state.active) border else Color.Transparent,
                                            shape = RoundedCornerShape(23.dp),
                                        )
                                        .clickable(role = Role.Button) {
                                            Haptics.click()
                                            if (state.active) {
                                                YouRadioController.stopRadio()
                                            } else {
                                                YouRadioController.startStation(context, activeStation.type, playImmediately = true)
                                            }
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Icon(
                                        if (state.active) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                        tint = if (state.active) textPrimary else onAccentText,
                                        modifier = Modifier.size(19.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (state.active) "Stop Radio" else "Start ${activeStation.name}",
                                        color = if (state.active) textPrimary else onAccentText,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .height(46.dp)
                                        .clip(RoundedCornerShape(23.dp))
                                        .background(surfaceElevated.copy(alpha = 0.85f))
                                        .border(1.dp, border, RoundedCornerShape(23.dp))
                                        .clickable(enabled = !state.loading, role = Role.Button) {
                                            Haptics.click()
                                            YouRadioController.previewStationQueue(context, activeStation.type)
                                        }
                                        .padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Refresh,
                                        contentDescription = "Regenerate queue",
                                        tint = textPrimary,
                                        modifier = Modifier.size(17.dp),
                                    )
                                    Text(
                                        "Refresh",
                                        color = textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }

                            HorizontalDivider(color = border.copy(alpha = 0.65f), thickness = 0.5.dp)

                            // Feedback isolation strip (This station vs Global)
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    Modifier
                                        .clip(CircleShape)
                                        .background(bg.copy(alpha = 0.55f))
                                        .border(0.5.dp, border, CircleShape)
                                        .padding(3.dp),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    FeedbackScopeChip(
                                        label = "This station",
                                        selected = feedbackScope == FeedbackScope.STATION,
                                        accent = accent,
                                        textMuted = textSecondary,
                                    ) { feedbackScope = FeedbackScope.STATION }
                                    FeedbackScopeChip(
                                        label = "Global",
                                        selected = feedbackScope == FeedbackScope.GLOBAL,
                                        accent = accent,
                                        textMuted = textSecondary,
                                    ) { feedbackScope = FeedbackScope.GLOBAL }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FeedbackIconBtn(
                                        icon = Icons.Rounded.ThumbDown,
                                        desc = "Dislike current track",
                                        selected = dislikedHere,
                                        enabled = currentId.isNotBlank(),
                                        accent = Color(0xFFF43F5E),
                                        bg = bg,
                                        border = border,
                                        muted = textSecondary,
                                    ) {
                                        YouRadioController.rateTrack(
                                            context = context,
                                            trackId = currentId,
                                            artistIds = YouRadioController.artistIdsFor(currentSong),
                                            albumId = YouRadioController.albumIdFor(currentSong),
                                            feedbackType = if (dislikedHere) FeedbackType.NEUTRAL else FeedbackType.DISLIKE,
                                            feedbackScope = feedbackScope,
                                        )
                                    }
                                    FeedbackIconBtn(
                                        icon = Icons.Rounded.ThumbUp,
                                        desc = "Like current track",
                                        selected = likedHere,
                                        enabled = currentId.isNotBlank(),
                                        accent = accent,
                                        bg = bg,
                                        border = border,
                                        muted = textSecondary,
                                    ) {
                                        YouRadioController.rateTrack(
                                            context = context,
                                            trackId = currentId,
                                            artistIds = YouRadioController.artistIdsFor(currentSong),
                                            albumId = YouRadioController.albumIdFor(currentSong),
                                            feedbackType = if (likedHere) FeedbackType.NEUTRAL else FeedbackType.LIKE,
                                            feedbackScope = feedbackScope,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 4 Stations (2x2 grid — each station retains its own distinct color identity)
                item(key = "stations") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                "Our Stations",
                                color = textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "Tap to switch",
                                color = textSecondary,
                                fontSize = 11.5.sp,
                            )
                        }
                        state.stations.chunked(2).forEach { pair ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                pair.forEach { station ->
                                    val selected = station.type == state.activeStationType
                                    val sAccent = Color(station.type.accentHex)
                                    StationTile(
                                        station = station,
                                        accent = sAccent,
                                        selected = selected,
                                        isLive = selected && state.active,
                                        immersive = immersive,
                                        surface = surface,
                                        border = border,
                                        textPrimary = textPrimary,
                                        textSecondary = textSecondary,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            Haptics.click()
                                            YouRadioController.switchStation(context, station.type)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // Fine-Tune Your Radio (compact horizontal layout matching reference)
                item(key = "controls") {
                    val controlsShape = RoundedCornerShape(if (immersive) 24.dp else 20.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (immersive) {
                                    Modifier.glassCardSurface(shape = controlsShape, accent = accent, accentStrength = 0.18f)
                                } else {
                                    Modifier
                                        .clip(controlsShape)
                                        .background(surface)
                                        .border(1.dp, border, controlsShape)
                                },
                            ),
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Equalizer,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(22.dp),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Fine-Tune Your Radio",
                                        color = textPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        lineHeight = 17.sp,
                                    )
                                    Text(
                                        "Adjust what you hear.",
                                        color = textSecondary,
                                        fontSize = 11.5.sp,
                                        lineHeight = 14.sp,
                                    )
                                }
                                Row(
                                    Modifier
                                        .clip(CircleShape)
                                        .background(if (immersive) Color.White.copy(alpha = 0.09f) else surfaceElevated)
                                        .border(
                                            0.75.dp,
                                            if (immersive) Color.White.copy(alpha = 0.20f) else border,
                                            CircleShape,
                                        )
                                        .clickable(role = Role.Button) {
                                            Haptics.click()
                                            YouRadioController.resetStationConfig(context, activeStation.type)
                                        }
                                        .padding(horizontal = 11.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = textPrimary, modifier = Modifier.size(14.dp))
                                    Text("Reset", color = textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }

                            TuneSliderRow(
                                icon = Icons.Rounded.Groups,
                                label = "Familiarity",
                                description = "What you know",
                                value = famSlider,
                                accent = accent,
                                immersive = immersive,
                                iconBg = if (immersive) Color.White.copy(alpha = 0.08f) else surfaceElevated,
                                textPrimary = textPrimary,
                                textMuted = textSecondary,
                                onValueChange = { famSlider = it },
                                onFinish = {
                                    YouRadioController.updateStationConfig(
                                        context,
                                        activeStation.type,
                                        StationConfig(famSlider.toDouble(), discSlider.toDouble(), energySlider.toDouble()),
                                    )
                                },
                            )
                            TuneSliderRow(
                                icon = Icons.Rounded.Explore,
                                label = "Discovery",
                                description = "Explore new music",
                                value = discSlider,
                                accent = accent,
                                immersive = immersive,
                                iconBg = if (immersive) Color.White.copy(alpha = 0.08f) else surfaceElevated,
                                textPrimary = textPrimary,
                                textMuted = textSecondary,
                                onValueChange = { discSlider = it },
                                onFinish = {
                                    YouRadioController.updateStationConfig(
                                        context,
                                        activeStation.type,
                                        StationConfig(famSlider.toDouble(), discSlider.toDouble(), energySlider.toDouble()),
                                    )
                                },
                            )
                            TuneSliderRow(
                                icon = Icons.Rounded.Bolt,
                                label = "Energy",
                                description = "Calm or energetic",
                                value = energySlider,
                                accent = accent,
                                immersive = immersive,
                                iconBg = if (immersive) Color.White.copy(alpha = 0.08f) else surfaceElevated,
                                textPrimary = textPrimary,
                                textMuted = textSecondary,
                                onValueChange = { energySlider = it },
                                onFinish = {
                                    YouRadioController.updateStationConfig(
                                        context,
                                        activeStation.type,
                                        StationConfig(famSlider.toDouble(), discSlider.toDouble(), energySlider.toDouble()),
                                    )
                                },
                            )

                            Text(
                                "Rebuilds upcoming tracks without stopping · ${state.profileTracksTracked} tracks · ${state.profileArtistsTracked} artists",
                                color = textSecondary.copy(alpha = 0.80f),
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Loading / error feedback
                if (state.loading) {
                    item(key = "loading") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Building ${activeStation.name}…", color = textSecondary, fontSize = 12.sp)
                            LinearProgressIndicator(
                                Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = accent,
                                trackColor = surfaceElevated,
                            )
                        }
                    }
                } else if (!state.error.isNullOrBlank()) {
                    item(key = "error") {
                        Surface(
                            color = Color(0xFF28191D),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, Color(0xFFF43F5E).copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                state.error!!,
                                color = Color(0xFFFDA4AF),
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }

                // Up Next Queue (single unified music-player card with clean dividers)
                item(key = "queue-header") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.Schedule,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            "Up Next",
                            color = textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.replenishing) {
                            CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp, color = accent)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            buildQueueMetaLabel(state.queue.size, totalQueueMs),
                            color = textSecondary,
                            fontSize = 12.sp,
                        )
                    }
                }

                if (state.queue.isEmpty() && !state.loading) {
                    item(key = "queue-empty") {
                        Surface(
                            color = surface,
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, border),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                "Tap Start ${activeStation.name} or Refresh to build your station queue.",
                                color = textSecondary,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 22.dp),
                            )
                        }
                    }
                } else if (state.queue.isNotEmpty()) {
                    item(key = "queue-card") {
                        val queueShape = RoundedCornerShape(if (immersive) 24.dp else 20.dp)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (immersive) {
                                        Modifier.glassCardSurface(shape = queueShape, accent = accent, accentStrength = 0.14f)
                                    } else {
                                        Modifier
                                            .clip(queueShape)
                                            .background(surface)
                                            .border(1.dp, border, queueShape)
                                    },
                                ),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                state.queue.forEachIndexed { idx, item ->
                                    val itemLiked = if (feedbackScope == FeedbackScope.GLOBAL) {
                                        item.trackId in state.globalLikedIds
                                    } else {
                                        item.trackId in state.stationLikedIds
                                    }
                                    val itemDisliked = if (feedbackScope == FeedbackScope.GLOBAL) {
                                        item.trackId in state.globalDislikedIds
                                    } else {
                                        item.trackId in state.stationDislikedIds
                                    }
                                    QueueRow(
                                        item = item,
                                        accent = accent,
                                        textPrimary = textPrimary,
                                        textSecondary = textSecondary,
                                        liked = itemLiked,
                                        disliked = itemDisliked,
                                        onPlay = {
                                            Haptics.click()
                                            YouRadioController.playQueueItem(context, item)
                                        },
                                        onDislike = {
                                            Haptics.click()
                                            YouRadioController.rateTrack(
                                                context = context,
                                                trackId = item.trackId,
                                                artistIds = item.artistIds,
                                                albumId = item.albumId,
                                                feedbackType = if (itemDisliked) FeedbackType.NEUTRAL else FeedbackType.DISLIKE,
                                                feedbackScope = feedbackScope,
                                            )
                                        },
                                        onLike = {
                                            Haptics.click()
                                            YouRadioController.rateTrack(
                                                context = context,
                                                trackId = item.trackId,
                                                artistIds = item.artistIds,
                                                albumId = item.albumId,
                                                feedbackType = if (itemLiked) FeedbackType.NEUTRAL else FeedbackType.LIKE,
                                                feedbackScope = feedbackScope,
                                            )
                                        },
                                    )
                                    if (idx < state.queue.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 68.dp, end = 12.dp),
                                            color = if (immersive) Color.White.copy(alpha = 0.09f) else border.copy(alpha = 0.6f),
                                            thickness = 0.5.dp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        }

        // Floating Liquid Glass header in Immersive mode (refracts scrolling cards & station orbs below).
        if (immersive) {
            val backInteraction = remember { MutableInteractionSource() }
            val infoInteraction = remember { MutableInteractionSource() }
            val refreshInteraction = remember { MutableInteractionSource() }
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .immersiveGlassSurface(CircleShape, interactionSource = backInteraction)
                        .clickable(
                            interactionSource = backInteraction,
                            indication = null,
                            role = Role.Button,
                        ) { navController.popBackStack() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = textPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Row(
                    modifier = Modifier
                        .height(42.dp)
                        .weight(1f)
                        .immersiveGlassSurface(CircleShape)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    MiniWaveGlyph(color = accent, modifier = Modifier.size(16.dp))
                    Text(
                        "YouRadio",
                        color = textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp,
                        maxLines = 1,
                    )
                    if (state.active) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(accent))
                        Text(
                            activeStation.name,
                            color = accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            activeStation.name,
                            color = textSecondary,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .immersiveGlassSurface(CircleShape, interactionSource = infoInteraction)
                        .clickable(
                            interactionSource = infoInteraction,
                            indication = null,
                            role = Role.Button,
                        ) { showInfoDialog = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Info,
                        contentDescription = "About YouRadio",
                        tint = textPrimary,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .alpha(if (state.loading) 0.5f else 1f)
                        .immersiveGlassSurface(CircleShape, interactionSource = refreshInteraction)
                        .clickable(
                            interactionSource = refreshInteraction,
                            indication = null,
                            enabled = !state.loading,
                            role = Role.Button,
                        ) {
                            Haptics.click()
                            YouRadioController.previewStationQueue(context, activeStation.type)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = "Refresh recommendations",
                        tint = textPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** Translucent layered dark glass surface with top inner sheen and diagonal specular rim for Immersive mode. */
private fun Modifier.glassCardSurface(
    shape: Shape,
    accent: Color,
    accentStrength: Float = 0.24f,
    baseColor: Color = Color(0xFF181822),
    baseAlpha: Float = 0.58f,
): Modifier = this
    .clip(shape)
    .background(baseColor.copy(alpha = baseAlpha))
    .background(
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.09f),
            0.35f to Color.White.copy(alpha = 0.02f),
            1f to Color.Transparent,
        ),
    )
    .background(
        Brush.linearGradient(
            colors = listOf(accent.copy(alpha = accentStrength * 0.45f), Color.Transparent),
            start = Offset(0f, 0f),
            end = Offset(620f, 420f),
        ),
    )
    .border(
        width = 1.dp,
        brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.26f),
                Color.White.copy(alpha = 0.07f),
                accent.copy(alpha = accentStrength),
            ),
            start = Offset(0f, 0f),
            end = Offset(700f, 520f),
        ),
        shape = shape,
    )

@Composable
private fun StationTile(
    station: RadioStation,
    accent: Color,
    selected: Boolean,
    isLive: Boolean,
    immersive: Boolean,
    surface: Color,
    border: Color,
    textPrimary: Color,
    textSecondary: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tileShape = RoundedCornerShape(if (immersive) 22.dp else 18.dp)
    Box(
        modifier = modifier
            .height(106.dp)
            .then(
                if (immersive) {
                    Modifier.glassCardSurface(
                        shape = tileShape,
                        accent = accent,
                        accentStrength = if (selected) 0.78f else 0.24f,
                        baseAlpha = if (selected) 0.62f else 0.50f,
                    )
                } else {
                    Modifier
                        .clip(tileShape)
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    accent.copy(alpha = if (selected) 0.24f else 0.10f),
                                    surface,
                                ),
                                start = Offset(0f, 0f),
                                end = Offset(450f, 260f),
                            ),
                        )
                        .border(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) accent.copy(alpha = 0.9f) else border,
                            shape = tileShape,
                        )
                },
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(accent.copy(alpha = if (selected) 0.24f else 0.15f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = stationIcon(station.type),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (isLive) {
                    Row(
                        Modifier
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.2f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(accent))
                        Text("Live", color = accent, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (selected) {
                    Box(
                        Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = accent, modifier = Modifier.size(14.dp))
                    }
                } else {
                    Box(
                        Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.06f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = textSecondary, modifier = Modifier.size(13.dp))
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    station.name,
                    color = textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    station.description,
                    color = textSecondary,
                    fontSize = 10.5.sp,
                    lineHeight = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun QueueRow(
    item: RadioQueueItem,
    accent: Color,
    textPrimary: Color,
    textSecondary: Color,
    liked: Boolean,
    disliked: Boolean,
    onPlay: () -> Unit,
    onDislike: () -> Unit,
    onLike: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onPlay)
            .padding(start = 12.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioArtwork(
            url = item.coverUri,
            accent = accent,
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(8.dp)),
        )
        Column(
            Modifier
                .weight(1f)
                .padding(start = 12.dp, end = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                item.title,
                color = textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                item.artist,
                color = textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.reason.isNotBlank()) {
                Text(
                    item.reason,
                    color = accent.copy(alpha = 0.88f),
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = onDislike,
            modifier = Modifier.size(38.dp),
        ) {
            Icon(
                Icons.Rounded.ThumbDown,
                contentDescription = "Dislike ${item.title}",
                tint = if (disliked) Color(0xFFF43F5E) else textSecondary.copy(alpha = 0.85f),
                modifier = Modifier.size(17.dp),
            )
        }
        IconButton(
            onClick = onLike,
            modifier = Modifier.size(38.dp),
        ) {
            Icon(
                Icons.Rounded.ThumbUp,
                contentDescription = "Like ${item.title}",
                tint = if (liked) accent else textSecondary.copy(alpha = 0.85f),
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

private fun stationIcon(type: StationType): ImageVector = when (type) {
    StationType.MY_UNIVERSE -> Icons.Rounded.AutoAwesome
    StationType.FAMILIAR_GROUND -> Icons.Rounded.Favorite
    StationType.RABBIT_HOLE -> Icons.Rounded.TrackChanges
    StationType.NEW_HORIZONS -> Icons.Rounded.Explore
}

private fun buildQueueMetaLabel(count: Int, totalMs: Long): String {
    if (count == 0) return "0 tracks"
    val tracksLabel = "$count ${if (count == 1) "track" else "tracks"}"
    if (totalMs <= 0L) return tracksLabel
    val totalMin = (totalMs / 60_000L).toInt()
    val hours = totalMin / 60
    val mins = totalMin % 60
    val durationLabel = when {
        hours > 0 && mins > 0 -> "~${hours}h ${mins}m"
        hours > 0 -> "~${hours}h"
        else -> "~${mins.coerceAtLeast(1)}m"
    }
    return "$tracksLabel · $durationLabel"
}

private fun isLightColor(c: Color): Boolean =
    (0.299f * c.red + 0.587f * c.green + 0.114f * c.blue) > 0.62f

@Composable
private fun MiniWaveGlyph(color: Color, modifier: Modifier = Modifier) {
    val heights = floatArrayOf(0.38f, 0.72f, 1.0f, 0.62f, 0.35f)
    Canvas(modifier) {
        val barCount = heights.size
        val barWidth = size.width / (barCount * 1.85f)
        val gap = (size.width - barCount * barWidth) / (barCount - 1)
        heights.forEachIndexed { idx, frac ->
            val bh = size.height * frac
            val x = idx * (barWidth + gap)
            val y = (size.height - bh) / 2f
            drawRoundRect(
                color = color,
                topLeft = Offset(x, y),
                size = Size(barWidth, bh),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

@Composable
private fun RadioWaveformBar(active: Boolean, color: Color, modifier: Modifier = Modifier) {
    val phase = if (active) {
        val transition = rememberInfiniteTransition(label = "radioWave")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (Math.PI * 2.0).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "wavePhase",
        ).value
    } else 0f

    Canvas(modifier) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val bars = 26
        val barWidth = (size.width / (bars * 1.95f)).coerceAtLeast(2f)
        val gap = (size.width - bars * barWidth) / (bars - 1)
        for (i in 0 until bars) {
            val base = 0.25f + 0.65f * abs(sin(i * 0.55f + 0.6f))
            val mod = if (active) 0.55f + 0.45f * abs(sin(phase + i * 0.42f)) else 0.55f
            val bh = (size.height * base * mod).coerceAtLeast(3f)
            val x = i * (barWidth + gap)
            val y = (size.height - bh) / 2f
            drawRoundRect(
                color = color.copy(alpha = if (active) 0.85f else 0.35f),
                topLeft = Offset(x, y),
                size = Size(barWidth, bh),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

@Composable
private fun FeedbackScopeChip(
    label: String,
    selected: Boolean,
    accent: Color,
    textMuted: Color,
    onClick: () -> Unit,
) {
    val textOnAccent = if (isLightColor(accent)) Color(0xFF0A0D12) else Color.White
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) accent else Color.Transparent)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            label,
            color = if (selected) textOnAccent else textMuted,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        )
    }
}

@Composable
private fun FeedbackIconBtn(
    icon: ImageVector,
    desc: String,
    selected: Boolean,
    enabled: Boolean,
    accent: Color,
    bg: Color,
    border: Color,
    muted: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(if (selected) accent.copy(alpha = 0.20f) else bg.copy(alpha = 0.55f))
            .border(1.dp, if (selected) accent else border, CircleShape)
            .alpha(if (enabled) 1f else 0.42f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = desc, tint = if (selected) accent else muted, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun TuneSliderRow(
    icon: ImageVector,
    label: String,
    description: String,
    value: Float,
    accent: Color,
    immersive: Boolean,
    iconBg: Color,
    textPrimary: Color,
    textMuted: Color,
    onValueChange: (Float) -> Unit,
    onFinish: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconBg)
                .then(
                    if (immersive) Modifier.border(0.75.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                    else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(17.dp))
        }
        Column(Modifier.width(104.dp)) {
            Text(
                label,
                color = textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                description,
                color = textMuted,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (immersive) {
            ThinSlider(
                value = value.coerceIn(0f, 1f),
                onValueChange = onValueChange,
                onValueChangeFinished = onFinish,
                modifier = Modifier.weight(1f),
                idleHeight = 6.dp,
                activeHeight = 11.dp,
                activeColor = accent,
                inactiveColor = Color.White.copy(alpha = 0.18f),
            )
        } else {
            CompactRadioSlider(
                value = value.coerceIn(0f, 1f),
                accent = accent,
                inactiveColor = textMuted.copy(alpha = 0.24f),
                onValueChange = onValueChange,
                onFinish = onFinish,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            "${(value * 100).roundToInt()}%",
            color = textPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            modifier = Modifier.width(36.dp),
        )
    }
}

/** Slim horizontal pill track with a crisp white circular thumb matching the compact Fine-Tune layout. */
@Composable
private fun CompactRadioSlider(
    value: Float,
    accent: Color,
    inactiveColor: Color,
    onValueChange: (Float) -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var widthPx by remember { mutableIntStateOf(1) }
    val thumbRPx = with(LocalDensity.current) { 7.5.dp.toPx() }
    val latestChange by rememberUpdatedState(onValueChange)
    val latestFinish by rememberUpdatedState(onFinish)
    val clamped = value.coerceIn(0f, 1f)
    fun fracAt(x: Float): Float {
        val usable = (widthPx.toFloat() - thumbRPx * 2f).coerceAtLeast(1f)
        return ((x - thumbRPx) / usable).coerceIn(0f, 1f)
    }

    Box(
        modifier = modifier
            .height(28.dp)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1) }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    latestChange(fracAt(offset.x))
                    latestFinish()
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset -> latestChange(fracAt(offset.x)) },
                    onDragEnd = { latestFinish() },
                    onDragCancel = { latestFinish() },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        latestChange(fracAt(change.position.x))
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxWidth().height(20.dp)) {
            val thumbR = 7.5.dp.toPx()
            val trackH = 5.dp.toPx()
            val usableW = (size.width - thumbR * 2f).coerceAtLeast(1f)
            val centerY = size.height / 2f
            val thumbX = thumbR + clamped * usableW

            drawRoundRect(
                color = inactiveColor,
                topLeft = Offset(thumbR, centerY - trackH / 2f),
                size = Size(usableW, trackH),
                cornerRadius = CornerRadius(trackH / 2f, trackH / 2f),
            )
            drawRoundRect(
                color = accent,
                topLeft = Offset(thumbR, centerY - trackH / 2f),
                size = Size((thumbX - thumbR).coerceAtLeast(0f), trackH),
                cornerRadius = CornerRadius(trackH / 2f, trackH / 2f),
            )
            drawCircle(
                color = accent.copy(alpha = 0.25f),
                radius = thumbR + 2.dp.toPx(),
                center = Offset(thumbX, centerY),
            )
            drawCircle(
                color = Color.White,
                radius = thumbR,
                center = Offset(thumbX, centerY),
            )
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun RadioArtwork(url: String, accent: Color, modifier: Modifier) {
    if (url.isBlank()) {
        Box(
            modifier.background(
                Brush.linearGradient(
                    listOf(accent.copy(alpha = 0.35f), Color(0xFF131722)),
                ),
            ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Sensors, contentDescription = null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(22.dp))
        }
    } else {
        GlideImage(
            model = url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    }
}
