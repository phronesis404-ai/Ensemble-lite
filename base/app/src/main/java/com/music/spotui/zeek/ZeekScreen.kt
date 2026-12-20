/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.collectAsState
import app.myspoti.automix.DjVibeSpec
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.automix.DjVibe
import app.myspoti.engine.R
import app.myspoti.power.EnergySettings
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.di.Graph
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.look.rememberArtworkColors
import com.music.spotui.ui.immersive.lyrics.QueueDragMath
import sh.calvin.reorderable.ReorderableItem

internal const val HEADING_SPLIT = "__zeek_split__"

internal data class DjQueueRow(
    val key: String,
    val item: SongPlayer.QueueItem,
    val queued: Boolean,
)

/** Stable keys across drags so Compose and ReorderableItem animate row swaps cleanly. */
internal fun buildUpcomingDjRows(
    queued: List<SongPlayer.QueueItem>,
    nextUp: List<SongPlayer.QueueItem>,
    limit: Int = ZeekSetStore.MAX_SET_SIZE,
): List<DjQueueRow> {
    val seen = HashMap<String, Int>()
    fun makeRow(item: SongPlayer.QueueItem, isQueued: Boolean): DjQueueRow {
        val base = "${item.provider}:${item.uid.ifBlank { item.uri }}"
        val count = (seen[base] ?: 0) + 1
        seen[base] = count
        return DjQueueRow(key = "$base#$count", item = item, queued = isQueued)
    }
    return buildList {
        queued.forEach { add(makeRow(it, isQueued = true)) }
        nextUp.forEach { add(makeRow(it, isQueued = false)) }
    }.take(limit)
}

internal fun splitKeysForDrag(rows: List<DjQueueRow>): List<String> = buildList {
    rows.filter { it.queued }.forEach { add(it.key) }
    add(HEADING_SPLIT)
    rows.filterNot { it.queued }.forEach { add(it.key) }
}

@Composable
fun ZeekScreen(navController: NavController) {
    val vm: ZeekViewModel = viewModel()
    val current by vm.current
    val vibe by vm.vibe
    val loading by vm.loading
    val feedback by vm.feedback
    val djActive by ZeekSetStore.active
    val context = LocalContext.current
    val bottomPadding = bottomBarsSpace() + 16.dp
    val backgroundColor = if (EnergySettings.oledBlack) Color.Black else DjBackground
    val coverPalette = rememberArtworkColors(current.cover)
    val coverAccent = remember(coverPalette) {
        if (coverPalette.isFromCover) Immersive.accentFromPalette(coverPalette.colors) else null
    } ?: DjAccentFallback
    val coverAccentLight = androidx.compose.ui.graphics.lerp(coverAccent, Color.White, 0.28f)
    val coverAccentSoft = androidx.compose.ui.graphics.lerp(DjSurface, coverAccent, 0.20f)
    val coverRaised = androidx.compose.ui.graphics.lerp(DjRaisedFallback, coverAccent, 0.09f)
    val coverBorder = androidx.compose.ui.graphics.lerp(DjBorderFallback, coverAccent, 0.14f)
    val coverGlow = androidx.compose.ui.graphics.lerp(DjGlowFallback, coverAccent, 0.24f)

    val listState = rememberLazyListState()
    val drag = rememberDjQueueDrag(listState, bottomPadding, djActive)
    val displayRows = drag.displayRows
    val reorderState = drag.reorderState
    val draggingKey = drag.draggingKey
    val onDragStarted = drag.onDragStarted
    val onDragStopped = drag.onDragStopped

    var showVibePicker by remember { mutableStateOf(false) }
    var showTempoDialog by remember { mutableStateOf(false) }
    var showVoiceDialog by remember { mutableStateOf(false) }
    var showCustomVibeBuilder by remember { mutableStateOf(false) }
    var editingCustomVibe by remember { mutableStateOf<DjVibeSpec?>(null) }
    var showTasteManager by remember { mutableStateOf(false) }
    var showMoreSettings by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showObsidianDialog by remember { mutableStateOf(false) }
    var showAutomixPrompt by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (ZeekAutomixPrompt.checkAndConsume(context)) showAutomixPrompt = true
    }
    val customVibes by CustomVibeStore.vibes.collectAsState()
    val activeCustomId by CustomVibeStore.activeCustomId.collectAsState()
    val speechStatus by vm.speechController.status.collectAsState()
    val activeVibeLabel = customVibes.firstOrNull { it.id == activeCustomId }?.displayName ?: vibe.displayName
    val pendingStartDj by AppLaunchBridge.pendingStartDj.collectAsState()
    val likedCurrent = current.id.isNotBlank() && current.id in feedback.likedTracks
    val dislikedCurrent = current.id.isNotBlank() && current.id in feedback.dislikedTracks

    BackHandler { AppLaunchBridge.exitZeekSafely(navController) }

    val npTitle by Graph.currentSongState.title
    val npArtist by Graph.currentSongState.singer
    LaunchedEffect(SongPlayer.currentTrackId, npTitle, npArtist) { vm.loadIfNeeded(context) }
    LaunchedEffect(pendingStartDj, current.id, loading) {
        if (pendingStartDj && current.id.isNotBlank() && !loading) {
            AppLaunchBridge.pendingStartDj.value = false
            if (!djActive) vm.startDjMode(context)
        }
    }
    DisposableEffect(Unit) {
        onDispose { AppLaunchBridge.pendingStartDj.value = false }
    }

    if (showAutomixPrompt) {
        ZeekAutomixRecommendationDialog(
            immersive = false,
            onDismiss = { showAutomixPrompt = false },
            onEnable = {
                ZeekAutomixPrompt.enableAutomix()
                showAutomixPrompt = false
            },
        )
    }

    if (showObsidianDialog) {
        com.music.spotui.ui.screens.ObsidianSettingsDialog(
            onDismiss = { showObsidianDialog = false },
        )
    }

    if (showTempoDialog) {
        ZeekTempoDialog(
            onDismiss = { showTempoDialog = false },
            onChanged = { vm.onTempoSettingsChanged(context) },
        )
    }

    if (showVoiceDialog) {
        ZeekVoiceStudioSheet(
            currentTrackTitle = current.title,
            onDismiss = { showVoiceDialog = false },
        )
    }

    if (showCustomVibeBuilder) {
        CustomVibeBuilderDialog(
            initial = editingCustomVibe,
            onDismiss = { showCustomVibeBuilder = false; editingCustomVibe = null },
            onSave = { saved -> vm.chooseCustomVibe(saved, context) },
            onDelete = { id -> vm.deleteCustomVibe(id) },
        )
    }

    if (showTasteManager) {
        ZeekTasteManagerDialog(
            feedback = feedback,
            onRemove = vm::removeFeedbackTrack,
            onClearAll = vm::resetFeedback,
            onDismiss = { showTasteManager = false },
        )
    }

    if (showVibePicker) {
        AlertDialog(
            onDismissRequest = { showVibePicker = false },
            containerColor = DjSurface,
            titleContentColor = DjText,
            textContentColor = DjMuted,
            title = { Text("Choose your vibe", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        "Zeek keeps this direction for the session. Mix It Up finds fresh picks within it.",
                        fontSize = 12.sp,
                        color = DjMuted,
                    )
                    Spacer(Modifier.height(10.dp))
                    DjVibe.zeekModes.forEach { option ->
                        val selected = activeCustomId == null && option == vibe
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) DjAccentSoft else Color.Transparent)
                                .clickable {
                                    vm.chooseVibe(option, context)
                                    showVibePicker = false
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    vm.chooseVibe(option, context)
                                    showVibePicker = false
                                },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = DjAccent,
                                    unselectedColor = DjMuted,
                                ),
                            )
                            Text(
                                option.displayName,
                                color = if (selected) DjText else DjMuted,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                    }
                    if (customVibes.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text("Custom vibes", fontSize = 11.sp, color = DjAccentLight, fontWeight = FontWeight.Bold)
                        customVibes.forEach { spec ->
                            val selected = activeCustomId == spec.id
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) DjAccentSoft else Color.Transparent)
                                    .clickable {
                                        vm.chooseCustomVibe(spec, context)
                                        showVibePicker = false
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = {
                                        vm.chooseCustomVibe(spec, context)
                                        showVibePicker = false
                                    },
                                    colors = RadioButtonDefaults.colors(selectedColor = DjAccent, unselectedColor = DjMuted),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(spec.displayName, color = if (selected) DjText else DjMuted, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                                    Text("${spec.startBpm.toInt()}→${spec.targetBpm.toInt()} BPM", color = DjMuted, fontSize = 10.sp)
                                }
                                TextButton(onClick = {
                                    showVibePicker = false
                                    editingCustomVibe = spec
                                    showCustomVibeBuilder = true
                                }) { Text("Edit", color = DjAccentLight, fontSize = 11.sp) }
                            }
                        }
                    }
                    TextButton(
                        onClick = {
                            showVibePicker = false
                            editingCustomVibe = null
                            showCustomVibeBuilder = true
                        },
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = DjAccentLight, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Create custom vibe", color = DjAccentLight, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVibePicker = false }) {
                    Text("Done", color = DjAccentLight, fontWeight = FontWeight.Bold)
                }
            },
        )
    }

    CompositionLocalProvider(
        LocalDjAccent provides coverAccent,
        LocalDjAccentLight provides coverAccentLight,
        LocalDjAccentSoft provides coverAccentSoft,
        LocalDjRaised provides coverRaised,
        LocalDjBorder provides coverBorder,
        LocalDjGlowTop provides coverGlow,
    ) {
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to DjGlowTop,
                    0.28f to backgroundColor,
                    1f to backgroundColor,
                ),
            ),
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            // Compact header matching the sleek dark-violet Zeek identity.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { AppLaunchBridge.exitZeekSafely(navController) }) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.zeek_back),
                        tint = DjText,
                    )
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ZeekLogo(Modifier.size(28.dp), contentDescription = "Zeek DJ logo")
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(
                                "Zeek",
                                color = DjText,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 18.sp,
                                lineHeight = 19.sp,
                            )
                            Text(
                                stringResource(R.string.zeek_subtitle),
                                color = DjMuted,
                                fontSize = 10.sp,
                                lineHeight = 12.sp,
                            )
                        }
                    }
                }
                Box {
                    IconButton(onClick = { showOverflowMenu = true }) {
                        Icon(
                            Icons.Rounded.MoreVert,
                            contentDescription = "Zeek options",
                            tint = DjText,
                        )
                    }
                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false },
                        containerColor = DjSurface,
                        border = BorderStroke(1.dp, DjBorder),
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.zeek_save_playlist), color = DjText, fontSize = 14.sp) },
                            leadingIcon = { Icon(Icons.Rounded.PlaylistAdd, contentDescription = null, tint = DjAccentLight, modifier = Modifier.size(19.dp)) },
                            onClick = {
                                showOverflowMenu = false
                                vm.saveSetAsPlaylist(context)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.zeek_share_session), color = DjText, fontSize = 14.sp) },
                            leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null, tint = DjAccentLight, modifier = Modifier.size(19.dp)) },
                            onClick = {
                                showOverflowMenu = false
                                vm.shareSessionCard(context)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Taste history", color = DjText, fontSize = 14.sp) },
                            leadingIcon = { Icon(Icons.Rounded.History, contentDescription = null, tint = DjAccentLight, modifier = Modifier.size(19.dp)) },
                            onClick = {
                                showOverflowMenu = false
                                showTasteManager = true
                            },
                        )
                        HorizontalDivider(color = DjBorder.copy(alpha = 0.65f), thickness = 0.5.dp)
                        DropdownMenuItem(
                            text = { Text("Create custom vibe", color = DjText, fontSize = 14.sp) },
                            leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, tint = DjAccentLight, modifier = Modifier.size(19.dp)) },
                            onClick = {
                                showOverflowMenu = false
                                editingCustomVibe = null
                                showCustomVibeBuilder = true
                            },
                        )
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .align(Alignment.CenterHorizontally),
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "now-playing") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.zeek_now_playing),
                                color = DjMuted,
                                fontSize = 10.5.sp,
                                letterSpacing = 1.6.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.weight(1f))
                            if (djActive) {
                                Row(
                                    Modifier
                                        .clip(CircleShape)
                                        .background(DjAccentSoft)
                                        .border(0.75.dp, DjAccent.copy(alpha = 0.45f), CircleShape)
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Box(Modifier.size(5.dp).clip(CircleShape).background(DjAccentLight))
                                    Text("Live DJ", color = DjAccentLight, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        NowPlayingHeroCard(
                            current = current,
                            djActive = djActive,
                            loading = loading || ZeekSetActions.building.value || ZeekSetActions.queuing.value,
                            liked = likedCurrent,
                            disliked = dislikedCurrent,
                            onDislike = { vm.rateCurrent(liked = false, context = context) },
                            onSetMood = { vm.setTheMood(context) },
                            onLike = { vm.rateCurrent(liked = true, context = context) },
                        )
                    }
                }

                item(key = "mode-state") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        val building = ZeekSetActions.building.value
                        val queuing = ZeekSetActions.queuing.value
                        val busy = loading || building || queuing
                        val ctaEnabled = !busy && (djActive || current.id.isNotBlank())
                        val mixEnabled = !busy && current.id.isNotBlank()
                        val busyText = when {
                            queuing -> "Updating queue…"
                            building -> "Building DJ set…"
                            loading -> vm.statusLabel.value.ifBlank { "Finding tracks…" }
                            else -> ""
                        }
                        val ctaShape = RoundedCornerShape(26.dp)
                        val ctaBrush = when {
                            busy -> Brush.horizontalGradient(listOf(DjAccent.copy(alpha = 0.72f), DjAccent))
                            !ctaEnabled -> Brush.horizontalGradient(listOf(Color(0xFF1D1A24), Color(0xFF1D1A24)))
                            djActive -> Brush.horizontalGradient(listOf(DjRaised, DjRaised))
                            else -> Brush.horizontalGradient(listOf(DjAccent, DjAccentLight, DjAccent))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(if (mixEnabled) DjRaised else Color(0xFF1D1A24))
                                    .border(
                                        width = 1.dp,
                                        color = if (mixEnabled) DjBorder else Color.Transparent,
                                        shape = CircleShape,
                                    )
                                    .alpha(if (mixEnabled) 1f else 0.5f)
                                    .clickable(enabled = mixEnabled, role = Role.Button) {
                                        Haptics.click()
                                        vm.mixItUp(context)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_zeek_mix_it_up),
                                    contentDescription = "Mix It Up",
                                    tint = if (mixEnabled) DjText else Color(0xFF6B6478),
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp)
                                    .clip(ctaShape)
                                    .background(ctaBrush)
                                    .border(
                                        width = if (djActive) 1.dp else 0.75.dp,
                                        color = when {
                                            busy -> DjAccentLight.copy(alpha = 0.45f)
                                            !ctaEnabled -> Color.Transparent
                                            djActive -> DjBorder
                                            else -> Color.White.copy(alpha = 0.16f)
                                        },
                                        shape = ctaShape,
                                    )
                                    .clickable(enabled = ctaEnabled, role = Role.Button) {
                                        Haptics.click()
                                        if (djActive) vm.stopDjMode() else vm.startDjMode(context)
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                val contentTint = when {
                                    busy -> Color.White
                                    !ctaEnabled -> Color(0xFF6B6478)
                                    djActive -> DjText
                                    else -> Color.White
                                }
                                if (busy) {
                                    androidx.compose.material3.CircularProgressIndicator(
                                        color = Color.White,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(18.dp),
                                    )
                                } else {
                                    Icon(
                                        if (djActive) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                        tint = contentTint,
                                        modifier = Modifier.size(21.dp),
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    when {
                                        busy -> busyText
                                        djActive -> "Stop DJ"
                                        else -> "Start DJ"
                                    },
                                    color = contentTint,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        when {
                            busy -> {
                                LinearProgressIndicator(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                                    color = DjAccent,
                                    trackColor = DjRaised,
                                )
                            }
                            current.id.isBlank() -> Text(
                                "Start playing a track, choose a vibe, then let Zeek build the session.",
                                color = DjMuted,
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            )
                            !djActive && vm.suggestions.isEmpty() -> Text(
                                stringResource(R.string.zeek_no_recommendations),
                                color = DjMuted,
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            )
                            else -> Text(
                                if (djActive) "Zeek is selecting the next songs in your queue."
                                else "Like and dislike gently steer this session.",
                                color = DjMuted,
                                fontSize = 11.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                item(key = "vibe") {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DjVibe.zeekModes.forEach { option ->
                            val selected = activeCustomId == null && option == vibe
                            Surface(
                                color = if (selected) DjAccent else DjSurface,
                                shape = RoundedCornerShape(50),
                                border = BorderStroke(1.dp, if (selected) DjAccentLight.copy(alpha = 0.65f) else DjBorder),
                                modifier = Modifier.clip(RoundedCornerShape(50)).clickable { vm.chooseVibe(option, context) },
                            ) {
                                Text(
                                    option.displayName,
                                    color = if (selected) Color.White else DjMuted,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                                )
                            }
                        }
                        customVibes.forEach { spec ->
                            val selected = activeCustomId == spec.id
                            Surface(
                                color = if (selected) DjAccent else DjSurface,
                                shape = RoundedCornerShape(50),
                                border = BorderStroke(1.dp, if (selected) DjAccentLight.copy(alpha = 0.65f) else DjBorder),
                                modifier = Modifier.clip(RoundedCornerShape(50)).clickable { vm.chooseCustomVibe(spec, context) },
                            ) {
                                Text(
                                    spec.displayName,
                                    color = if (selected) Color.White else DjMuted,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                                )
                            }
                        }
                        Surface(
                            color = DjAccentSoft,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, DjAccent.copy(alpha = 0.45f)),
                            modifier = Modifier.clip(RoundedCornerShape(50)).clickable {
                                editingCustomVibe = null
                                showCustomVibeBuilder = true
                            },
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, tint = DjAccentLight, modifier = Modifier.size(14.dp))
                                Text("Custom", color = DjAccentLight, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                item(key = "steering-actions") {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ZeekMiniPill("Vibe · $activeVibeLabel", Icons.Rounded.Equalizer) { showVibePicker = true }
                        ZeekMiniPill("More familiar", null) { vm.steerDiscovery(-0.25, context) }
                        ZeekMiniPill("More obscure", null) { vm.steerDiscovery(0.25, context) }
                        ZeekMiniPill("Reset curve", null) { vm.resetCurve(context) }
                        ZeekMiniPill(stringResource(R.string.zeek_save_playlist), Icons.Rounded.PlaylistAdd) { vm.saveSetAsPlaylist(context) }
                        ZeekMiniPill(stringResource(R.string.zeek_share_session), Icons.Rounded.Share) { vm.shareSessionCard(context) }
                        ZeekMiniPill("Taste", Icons.Rounded.Tune) { showTasteManager = true }
                    }
                }

                item(key = "upcoming-heading") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 2.dp, end = 2.dp, top = 8.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "UPCOMING SONGS",
                            color = DjText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.4.sp,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            "${displayRows.size} ${if (displayRows.size == 1) "song" else "songs"}",
                            color = DjMuted,
                            fontSize = 12.sp,
                        )
                    }
                }

                if (displayRows.isEmpty()) {
                    item(key = "upcoming-empty") {
                        Text(
                            "Upcoming songs will appear here.",
                            color = DjMuted,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
                        )
                    }
                } else {
                    items(displayRows, key = { it.key }) { row ->
                        val pinnable = LocalPinnableContainer.current
                        val heldHere = draggingKey == row.key
                        DisposableEffect(pinnable, heldHere) {
                            val pin = if (heldHere) pinnable?.pin() else null
                            onDispose { pin?.release() }
                        }
                        ReorderableItem(reorderState, key = row.key, enabled = true) { isDragging ->
                            val density = LocalDensity.current
                            val elevationPx = with(density) { 10.dp.toPx() }
                            UpcomingTrackRow(
                                item = row.item,
                                isDragging = isDragging,
                                dimmed = draggingKey != null && !isDragging,
                                modifier = Modifier.graphicsLayer {
                                    shadowElevation = if (isDragging) elevationPx else 0f
                                },
                                handleModifier = Modifier.draggableHandle(
                                    onDragStarted = { onDragStarted(row.key) },
                                    onDragStopped = { onDragStopped(row.key) },
                                ),
                                onClick = { SongPlayer.skipTo(row.item) },
                            )
                        }
                    }
                }

                item(key = "more-toggle") {
                    Surface(
                        color = DjSurface,
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, DjBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable { showMoreSettings = !showMoreSettings },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(DjAccentSoft),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.Tune, contentDescription = null, tint = DjAccentLight, modifier = Modifier.size(18.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text("More", color = DjText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                Text(
                                    if (showMoreSettings) "Hide tempo & voice settings"
                                    else "Tempo matching, voice studio & preferences",
                                    color = DjMuted,
                                    fontSize = 12.sp,
                                )
                            }
                            Icon(
                                if (showMoreSettings) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (showMoreSettings) "Collapse settings" else "Expand settings",
                                tint = DjMuted,
                            )
                        }
                    }
                }

                if (showMoreSettings) {
                    item(key = "settings-card") {
                        Surface(
                            color = DjSurface,
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, DjBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    "TEMPO & PREFERENCES",
                                    color = DjMuted,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.4.sp,
                                )
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(DjRaised)
                                        .clickable { showObsidianDialog = true }
                                        .padding(horizontal = 12.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Rounded.Equalizer, contentDescription = null, tint = DjAccentLight, modifier = Modifier.size(18.dp))
                                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                        Text("Obsidian audio source", color = DjText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            com.music.spotui.extensions.ObsidianSource.summaryLine(),
                                            color = DjMuted,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = DjMuted)
                                }
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(DjRaised)
                                        .clickable { showTempoDialog = true }
                                        .padding(horizontal = 12.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Rounded.Speed, contentDescription = null, tint = DjAccentLight, modifier = Modifier.size(18.dp))
                                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                        Text("Tempo matching", color = DjText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            if (ZeekTempoPrefs.enabled) {
                                                "On · ±${(ZeekTempoPrefs.tempoRange.tolerance * 100).toInt()}%" +
                                                    if (ZeekTempoPrefs.halfDouble) " · half/double" else ""
                                            } else {
                                                "Off · Deezer, ReccoBeats, GetSongBPM & SonoVault"
                                            },
                                            color = DjMuted,
                                            fontSize = 11.sp,
                                        )
                                    }
                                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = DjMuted)
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(stringResource(R.string.zeek_voice), color = DjText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            stringResource(R.string.zeek_voice_desc),
                                            color = DjMuted,
                                            fontSize = 11.sp,
                                        )
                                    }
                                    Switch(
                                        checked = vm.voiceEnabled.value,
                                        onCheckedChange = vm::setVoice,
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Color.White,
                                            checkedTrackColor = DjAccent,
                                            uncheckedThumbColor = DjMuted,
                                            uncheckedTrackColor = DjRaised,
                                        ),
                                    )
                                }
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(DjRaised)
                                        .clickable { showVoiceDialog = true }
                                        .padding(horizontal = 12.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null, tint = DjAccentLight, modifier = Modifier.size(18.dp))
                                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                        Text(stringResource(R.string.zeek_voice_studio), color = DjText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "${speechStatus.activeVoiceName} · ${"%.2f".format(vm.voiceRate.value)}x",
                                            color = DjMuted,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = DjMuted)
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Time-of-day Home hint", color = DjText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        Text("Show ${ZeekTimeAware.shortLabel()} on your Home shortcut.", color = DjMuted, fontSize = 11.sp)
                                    }
                                    Switch(
                                        checked = ZeekTimeAware.enabled.value,
                                        onCheckedChange = ZeekTimeAware::setEnabled,
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Color.White,
                                            checkedTrackColor = DjAccent,
                                            uncheckedThumbColor = DjMuted,
                                            uncheckedTrackColor = DjRaised,
                                        ),
                                    )
                                }
                                if (vm.voiceEnabled.value) {
                                    TextButton(
                                        onClick = vm::testVoice,
                                        modifier = Modifier.align(Alignment.End),
                                    ) {
                                        Text(stringResource(R.string.zeek_voice_say), color = DjAccentLight, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun NowPlayingHeroCard(
    current: ZeekViewModel.PlayingTrack,
    djActive: Boolean,
    loading: Boolean,
    liked: Boolean,
    disliked: Boolean,
    onDislike: () -> Unit,
    onSetMood: () -> Unit,
    onLike: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(36.dp))
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        DjAccent.copy(alpha = if (djActive) 0.24f else 0.14f),
                        DjSurface,
                        DjSurface,
                    ),
                    radius = 580f,
                ),
            )
            .border(
                width = 1.dp,
                color = if (djActive) DjAccent.copy(alpha = 0.42f) else DjBorder,
                shape = RoundedCornerShape(36.dp),
            ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .size(112.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(16.dp)),
            ) {
                Artwork(
                    url = current.cover,
                    modifier = Modifier.fillMaxSize(),
                    fallback = true,
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                current.title.ifBlank { "Nothing playing yet" },
                color = DjText,
                fontSize = 19.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Text(
                current.artist.ifBlank { "Start a track and let Zeek find the flow" },
                color = DjMuted,
                fontSize = 13.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 3.dp),
            )
            if (current.id.isNotBlank()) {
                val displayBpm = if (ZeekTempoPrefs.enabled) current.effectiveBpm else current.bpm
                val bpmText = when {
                    current.bpm != null -> stringResource(
                        if (current.bpmVerified) R.string.zeek_bpm_verified else R.string.zeek_bpm_estimated,
                        current.bpm.toInt(),
                    )
                    displayBpm != null -> "${displayBpm.toInt()} BPM" + (current.tempoSource?.let { " · $it" } ?: "")
                    else -> "BPM unavailable"
                }
                Row(
                    Modifier
                        .padding(top = 8.dp)
                        .clip(CircleShape)
                        .background(DjRaised.copy(alpha = 0.85f))
                        .border(0.75.dp, DjBorder, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = DjAccentLight, fontWeight = FontWeight.SemiBold)) {
                                append("Now Playing")
                            }
                            withStyle(SpanStyle(color = DjMuted)) {
                                append("  ·  $bpmText")
                            }
                        },
                        fontSize = 11.sp,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(26.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FeedbackCircleAction(
                    label = "Dislike",
                    enabled = djActive && current.id.isNotBlank(),
                    selected = disliked,
                    onClick = onDislike,
                ) {
                    Icon(
                        Icons.Rounded.ThumbDown,
                        contentDescription = "Dislike",
                        tint = if (disliked) DjAccentLight else if (djActive && current.id.isNotBlank()) DjAccent else DjMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    val moodEnabled = !loading
                    Box(
                        modifier = Modifier
                            .size(62.dp)
                            .clip(CircleShape)
                            .background(
                                if (moodEnabled) {
                                    Brush.linearGradient(listOf(Color(0xFF311F59), DjAccentSoft))
                                } else {
                                    Brush.linearGradient(listOf(DjRaised, DjRaised))
                                },
                            )
                            .border(
                                width = 1.75.dp,
                                color = if (moodEnabled) DjAccent else DjBorder,
                                shape = CircleShape,
                            )
                            .alpha(if (moodEnabled) 1f else 0.5f)
                            .clickable(enabled = moodEnabled, role = Role.Button) {
                                Haptics.click()
                                onSetMood()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        ZeekLogo(Modifier.size(32.dp), contentDescription = "Set the Mood")
                    }
                    Text(
                        "Set the Mood",
                        color = if (moodEnabled) DjText else DjMuted,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                FeedbackCircleAction(
                    label = "Like",
                    enabled = djActive && current.id.isNotBlank(),
                    selected = liked,
                    onClick = onLike,
                ) {
                    Icon(
                        Icons.Rounded.ThumbUp,
                        contentDescription = "Like",
                        tint = if (liked) DjAccentLight else if (djActive && current.id.isNotBlank()) DjAccent else DjMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FeedbackCircleAction(
    label: String,
    enabled: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(if (selected) DjAccentSoft else DjRaised)
                .border(
                    width = if (selected) 1.25.dp else 0.75.dp,
                    color = if (selected) DjAccent else DjBorder,
                    shape = CircleShape,
                )
                .alpha(if (enabled) 1f else 0.45f)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            icon()
        }
        Text(label, color = if (enabled) DjMuted else DjMuted.copy(alpha = 0.6f), fontSize = 10.5.sp)
    }
}

@Composable
private fun UpcomingTrackRow(
    item: SongPlayer.QueueItem,
    isDragging: Boolean,
    dimmed: Boolean,
    modifier: Modifier = Modifier,
    handleModifier: Modifier,
    onClick: () -> Unit,
) {
    Surface(
        color = if (isDragging) DjRaised else DjSurface,
        shape = RoundedCornerShape(15.dp),
        border = BorderStroke(
            width = if (isDragging) 1.dp else 0.75.dp,
            color = if (isDragging) DjAccent else DjBorder.copy(alpha = 0.75f),
        ),
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (dimmed) 0.58f else 1f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(
                url = item.song.coverUri,
                modifier = Modifier.size(46.dp).clip(RoundedCornerShape(9.dp)),
                fallback = true,
            )
            Column(
                Modifier.weight(1f).padding(start = 12.dp, end = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val tempo = if (ZeekTempoPrefs.enabled) ZeekTempo.known[item.song.spotifyTrackId] else null
                val subtitle = item.song.singer + (tempo?.let { " · ${it.bpm.toInt()} BPM" } ?: "")
                Text(
                    item.song.title,
                    color = DjText,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    color = DjMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val tags = ZeekSetStore.reasonTagsFor(item.song.spotifyTrackId)
                if (tags.isNotEmpty()) {
                    Box(
                        Modifier
                            .padding(top = 2.dp)
                            .clip(CircleShape)
                            .background(DjAccentSoft)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            tags.joinToString(" · "),
                            color = DjAccentLight,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Box(
                modifier = handleModifier
                    .size(width = 40.dp, height = 46.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragHandle,
                    contentDescription = "Reorder ${item.song.title}",
                    tint = if (isDragging) DjAccentLight else DjMuted.copy(alpha = 0.78f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun ZeekMiniPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    onClick: () -> Unit,
) {
    Surface(
        color = DjSurface,
        shape = RoundedCornerShape(50),
        border = BorderStroke(0.75.dp, DjBorder),
        modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (icon != null) Icon(icon, contentDescription = null, tint = DjAccentLight, modifier = Modifier.size(14.dp))
            Text(label, color = DjText, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
        }
    }
}

// Darker shade of Ensemble's General UI (#121212 / #1F1F1F / #282828) with a violet Zeek accent.
private val DjBackground = Color(0xFF09080C)
private val DjGlowFallback = Color(0xFF171028)
internal val DjSurface = Color(0xFF121018)
private val DjRaisedFallback = Color(0xFF1B1726)
private val DjBorderFallback = Color(0xFF2B253A)
internal val DjText = Color(0xFFF5F3F9)
internal val DjMuted = Color(0xFF9F99AD)
private val DjAccentFallback = Color(0xFF9B6BFF)
private val DjAccentSoftFallback = Color(0xFF221838)
private val LocalDjAccent = staticCompositionLocalOf { DjAccentFallback }
private val LocalDjAccentLight = staticCompositionLocalOf { Color(0xFFC3A6FF) }
private val LocalDjAccentSoft = staticCompositionLocalOf { DjAccentSoftFallback }
private val LocalDjRaised = staticCompositionLocalOf { DjRaisedFallback }
private val LocalDjBorder = staticCompositionLocalOf { DjBorderFallback }
private val LocalDjGlowTop = staticCompositionLocalOf { DjGlowFallback }
private val DjAccent: Color @Composable get() = LocalDjAccent.current
internal val DjAccentLight: Color @Composable get() = LocalDjAccentLight.current
private val DjAccentSoft: Color @Composable get() = LocalDjAccentSoft.current
private val DjRaised: Color @Composable get() = LocalDjRaised.current
private val DjBorder: Color @Composable get() = LocalDjBorder.current
private val DjGlowTop: Color @Composable get() = LocalDjGlowTop.current

@Composable
private fun ZeekLogo(modifier: Modifier = Modifier, contentDescription: String?) {
    Image(
        painter = painterResource(R.drawable.zeek_dj_logo),
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(RoundedCornerShape(7.dp)),
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Artwork(url: String, modifier: Modifier, fallback: Boolean = false) {
    if (url.isBlank()) {
        Box(
            modifier.background(
                Brush.linearGradient(listOf(Color(0xFF191525), Color(0xFF261C3D), Color(0xFF39235E))),
            ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Equalizer,
                contentDescription = null,
                tint = DjAccentLight,
                modifier = Modifier.size(if (fallback) 26.dp else 22.dp),
            )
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

@Composable
private fun ZeekTempoDialog(onDismiss: () -> Unit, onChanged: () -> Unit) {
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    var apiKey by remember { mutableStateOf(ZeekTempoPrefs.sonoVaultKey) }
    var getSongBpmKey by remember { mutableStateOf(ZeekTempoPrefs.getSongBpmKey) }
    val hadKey = ZeekTempoPrefs.sonoVaultKey.isNotBlank()
    val hadGetSongKey = ZeekTempoPrefs.getSongBpmKey.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DjSurface,
        titleContentColor = DjText,
        textContentColor = DjMuted,
        title = { Text("Tempo & audio features", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "Looks up BPM on Deezer, ReccoBeats (free, keyless — also adds key, energy, danceability & valence), plus optional GetSongBPM and SonoVault keys. Unknown values are never guessed.",
                    fontSize = 12.sp,
                    color = DjMuted,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Match tempo", color = DjText, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text("Uses Deezer and enabled fallbacks.", color = DjMuted, fontSize = 11.sp)
                    }
                    Switch(
                        checked = ZeekTempoPrefs.enabled,
                        onCheckedChange = {
                            ZeekTempoPrefs.setEnabled(it)
                            onChanged()
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = DjAccent,
                            uncheckedThumbColor = DjMuted,
                            uncheckedTrackColor = DjRaised,
                        ),
                    )
                }
                if (ZeekTempoPrefs.enabled) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("ReccoBeats fallback (no key)", color = DjText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text("Batches Spotify IDs for BPM, key, energy & mood.", color = DjMuted, fontSize = 11.sp)
                        }
                        Switch(
                            checked = ZeekTempoPrefs.reccoBeatsEnabled,
                            onCheckedChange = {
                                ZeekTempoPrefs.setReccoBeatsEnabled(it)
                                onChanged()
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = DjAccent,
                                uncheckedThumbColor = DjMuted,
                                uncheckedTrackColor = DjRaised,
                            ),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("BPM range", color = DjText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            TempoRange.entries.forEach { range ->
                                val selected = range == ZeekTempoPrefs.tempoRange
                                Surface(
                                    color = if (selected) DjAccent else DjRaised,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, if (selected) DjAccentLight else DjBorder),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            ZeekTempoPrefs.setRange(range)
                                            onChanged()
                                        },
                                ) {
                                    Text(
                                        text = range.label.substringBefore(" "),
                                        color = if (selected) Color.White else DjMuted,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Half & double time", color = DjText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text("Count 70 BPM as a match for 140 BPM.", color = DjMuted, fontSize = 11.sp)
                        }
                        Switch(
                            checked = ZeekTempoPrefs.halfDouble,
                            onCheckedChange = {
                                ZeekTempoPrefs.setHalfDouble(it)
                                onChanged()
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = DjAccent,
                                uncheckedThumbColor = DjMuted,
                                uncheckedTrackColor = DjRaised,
                            ),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("GetSongBPM API key (optional)", color = DjText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        OutlinedTextField(
                            value = getSongBpmKey,
                            onValueChange = { getSongBpmKey = it },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            placeholder = { Text("api_key", color = DjMuted.copy(alpha = 0.7f)) },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = DjText,
                                unfocusedTextColor = DjText,
                                focusedBorderColor = DjAccent,
                                unfocusedBorderColor = DjBorder,
                                cursorColor = DjAccentLight,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "Tempo data by GetSongBPM.com",
                            color = DjAccentLight,
                            fontSize = 11.sp,
                            modifier = Modifier.clickable {
                                runCatching { uriHandler.openUri("https://getsongbpm.com") }
                            },
                        )
                        if (hadGetSongKey) {
                            TextButton(
                                onClick = {
                                    getSongBpmKey = ""
                                    ZeekTempoPrefs.setGetSongBpmKey("")
                                },
                            ) { Text("Clear GetSongBPM key", color = Color(0xFFFF6B6B), fontSize = 12.sp) }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("SonoVault API key (optional)", color = DjText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            placeholder = { Text("x-api-key", color = DjMuted.copy(alpha = 0.7f)) },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = DjText,
                                unfocusedTextColor = DjText,
                                focusedBorderColor = DjAccent,
                                unfocusedBorderColor = DjBorder,
                                cursorColor = DjAccentLight,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (hadKey) {
                            TextButton(
                                onClick = {
                                    apiKey = ""
                                    ZeekTempoPrefs.setSonoVaultKey("")
                                },
                            ) { Text("Clear saved key", color = Color(0xFFFF6B6B), fontSize = 12.sp) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val beforeSv = ZeekTempoPrefs.sonoVaultKey
                val beforeGs = ZeekTempoPrefs.getSongBpmKey
                ZeekTempoPrefs.setGetSongBpmKey(getSongBpmKey)
                ZeekTempoPrefs.setSonoVaultKey(apiKey)
                if ((apiKey.trim() != beforeSv && apiKey.trim().isNotEmpty()) ||
                    (getSongBpmKey.trim() != beforeGs && getSongBpmKey.trim().isNotEmpty())
                ) {
                    onChanged()
                }
                onDismiss()
            }) { Text("Done", color = DjAccentLight, fontWeight = FontWeight.Bold) }
        },
    )
}
