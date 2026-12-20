/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.runtime.collectAsState
import app.myspoti.automix.DjVibeSpec
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.automix.DjVibe
import app.myspoti.engine.R
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.look.rememberArtworkColors
import com.music.spotui.ui.immersive.components.ImmersiveButton
import com.music.spotui.ui.immersive.components.ImmersiveCircleButton
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.pages.ImmersiveGroupRow
import com.music.spotui.ui.immersive.pages.ImmersivePageFrame
import com.music.spotui.ui.immersive.pages.ImmersiveSegmentedControl
import com.music.spotui.ui.immersive.pages.ImmersiveSwitchRow
import com.music.spotui.ui.immersive.pages.immersiveGroup
import com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog
import com.music.spotui.ui.immersive.shell.ImmersiveLargeTitle
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveChromeScroll
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.di.Haptics
import sh.calvin.reorderable.ReorderableItem

private val LocalZeekAccent = staticCompositionLocalOf { Immersive.Accent }

/**
 * Zeek in the Immersive look: the Apple Music language (a large title over a glass top bar, a big
 * cover, an inline Start / Turn off DJ Mode button, pill chips, flat rows and inset groups).
 *
 * Behaviour is the Classic screen's: the same view model, the same queue drag (`rememberDjQueueDrag`).
 */
@Composable
fun ImmersiveZeekScreen(navController: NavController) {
    val vm: ZeekViewModel = viewModel()
    val current by vm.current
    val vibe by vm.vibe
    val loading by vm.loading
    val feedback by vm.feedback
    val djActive by ZeekSetStore.active
    val context = LocalContext.current
    val listState = rememberLazyListState()
    // Room under the list for the tab bar and the mini player.
    val bottomPadding = Immersive.BottomChrome
    val drag = rememberDjQueueDrag(listState, bottomPadding, djActive)

    val npTitle by Graph.currentSongState.title
    val npArtist by Graph.currentSongState.singer
    val pendingStartDj by AppLaunchBridge.pendingStartDj.collectAsState()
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

    BackHandler { AppLaunchBridge.exitZeekSafely(navController) }

    val hasTrack = current.id.isNotBlank()
    val likedCurrent = hasTrack && current.id in feedback.likedTracks
    val dislikedCurrent = hasTrack && current.id in feedback.dislikedTracks
    var showKeyDialog by remember { mutableStateOf(false) }
    var showGetSongBpmDialog by remember { mutableStateOf(false) }
    var showMoreSettings by remember { mutableStateOf(false) }
    var showVoiceDialog by remember { mutableStateOf(false) }
    var showCustomVibeBuilder by remember { mutableStateOf(false) }
    var editingCustomVibe by remember { mutableStateOf<DjVibeSpec?>(null) }
    var showTasteManager by remember { mutableStateOf(false) }
    var showObsidianDialog by remember { mutableStateOf(false) }
    var showAutomixPrompt by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (ZeekAutomixPrompt.checkAndConsume(context)) showAutomixPrompt = true
    }
    val customVibes by CustomVibeStore.vibes.collectAsState()
    val activeCustomId by CustomVibeStore.activeCustomId.collectAsState()
    val voiceRate by vm.voiceRate
    val coverPalette = rememberArtworkColors(current.cover)
    val coverAccent = remember(coverPalette) {
        if (coverPalette.isFromCover) Immersive.accentFromPalette(coverPalette.colors) else null
    } ?: Immersive.Accent

    CompositionLocalProvider(LocalZeekAccent provides coverAccent) {
    ImmersivePageFrame {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = immersiveTopContentPadding(), bottom = bottomPadding),
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            LocalZeekAccent.current.copy(alpha = 0.22f),
                            LocalZeekAccent.current.copy(alpha = 0.09f),
                            Color.Transparent,
                        ),
                        startY = 0f,
                        endY = 900f,
                    ),
                )
                .immersiveHazeSource()
                .immersiveChromeScroll(),
        ) {
            item(key = "title", contentType = "title") {
                ImmersiveLargeTitle(
                    title = stringResource(R.string.zeek_title),
                    subtitle = stringResource(R.string.zeek_subtitle),
                )
            }

            item(key = "hero", contentType = "hero") {
                val heroBusy = loading || ZeekSetActions.building.value || ZeekSetActions.queuing.value
                NowPlayingHero(
                    current = current,
                    djActive = djActive,
                    loading = heroBusy,
                    liked = likedCurrent,
                    disliked = dislikedCurrent,
                    onDislike = { vm.rateCurrent(liked = false, context = context) },
                    onSetMood = { vm.setTheMood(context) },
                    onLike = { vm.rateCurrent(liked = true, context = context) },
                )
            }

            item(key = "dj-toggle", contentType = "dj-toggle") {
                val building = ZeekSetActions.building.value
                val queuing = ZeekSetActions.queuing.value
                val busy = loading || building || queuing
                val enabled = !busy && (djActive || hasTrack)
                val mixEnabled = !busy && hasTrack
                val label = when {
                    queuing -> "Updating queue…"
                    building -> "Building DJ set…"
                    loading -> vm.statusLabel.value.ifBlank { "Finding tracks…" }
                    djActive -> "Stop DJ"
                    else -> "Start DJ"
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter).padding(top = 4.dp, bottom = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(com.music.spotui.ui.immersive.components.ImmersiveActionButtonHeight)
                                .alpha(if (mixEnabled) 1f else 0.45f)
                                .clip(CircleShape)
                                .background(Immersive.Raised)
                                .immersiveClickable(
                                    onClick = { Haptics.click(); vm.mixItUp(context) },
                                    enabled = mixEnabled,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_zeek_mix_it_up),
                                contentDescription = stringResource(R.string.zeek_mix_it_up),
                                tint = Immersive.Text,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        ImmersiveButton(
                            text = label,
                            onClick = { Haptics.click(); if (djActive) vm.stopDjMode() else vm.startDjMode(context) },
                            modifier = Modifier.weight(1f).alpha(if (enabled || busy) 1f else 0.45f),
                            icon = if (djActive && !busy) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            filled = !djActive,
                            shape = CircleShape,
                            enabled = enabled,
                        )
                    }
                    if (busy) {
                        Spacer(Modifier.height(6.dp))
                        androidx.compose.material3.LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().clip(CircleShape),
                            color = LocalZeekAccent.current,
                            trackColor = Immersive.Raised,
                        )
                    }
                }
            }

            item(key = "vibes", contentType = "vibes") {
                VibeChips(
                    selected = vibe,
                    customVibes = customVibes,
                    activeCustomId = activeCustomId,
                    onSelect = { vm.chooseVibe(it, context) },
                    onSelectCustom = { vm.chooseCustomVibe(it, context) },
                    onCreateCustom = { editingCustomVibe = null; showCustomVibeBuilder = true },
                )
            }

            item(key = "steering-bar", contentType = "steering") {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Immersive.Gutter, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        "More familiar" to { vm.steerDiscovery(-0.25, context) },
                        "More obscure" to { vm.steerDiscovery(0.25, context) },
                        "Reset curve" to { vm.resetCurve(context) },
                        context.getString(R.string.zeek_save_playlist) to { vm.saveSetAsPlaylist(context) },
                        context.getString(R.string.zeek_share_session) to { vm.shareSessionCard(context) },
                        "Taste" to { showTasteManager = true },
                    ).forEach { (label, action) ->
                        Text(
                            label,
                            style = Immersive.Caption.copy(color = Immersive.Text, fontWeight = FontWeight.Medium),
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Immersive.Raised)
                                .immersiveClickable(onClick = action)
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }

            item(key = "status", contentType = "status") {
                StatusLine(loading = loading, hasTrack = hasTrack, djActive = djActive, noSuggestions = vm.suggestions.isEmpty())
            }

            item(key = "up-next-header", contentType = "header") {
                Row(
                    Modifier.fillMaxWidth().padding(start = Immersive.Gutter, end = Immersive.Gutter, top = 20.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Up next", style = Immersive.Title, modifier = Modifier.weight(1f))
                    val count = drag.displayRows.size
                    Text("$count ${if (count == 1) "song" else "songs"}", style = Immersive.Caption)
                }
            }

            if (drag.displayRows.isEmpty()) {
                item(key = "up-next-empty", contentType = "empty") {
                    Text(
                        "Upcoming songs will appear here.",
                        style = Immersive.Subhead,
                        modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 10.dp),
                    )
                }
            } else {
                items(drag.displayRows, key = { it.key }) { row ->
                    val pinnable = LocalPinnableContainer.current
                    val heldHere = drag.draggingKey == row.key
                    DisposableEffect(pinnable, heldHere) {
                        val pin = if (heldHere) pinnable?.pin() else null
                        onDispose { pin?.release() }
                    }
                    ReorderableItem(drag.reorderState, key = row.key, enabled = true) { isDragging ->
                        val liftPx = with(LocalDensity.current) { 12.dp.toPx() }
                        UpNextRow(
                            item = row.item,
                            isDragging = isDragging,
                            dimmed = drag.draggingKey != null && !isDragging,
                            modifier = Modifier.graphicsLayer { shadowElevation = if (isDragging) liftPx else 0f },
                            handleModifier = Modifier.draggableHandle(
                                onDragStarted = { drag.onDragStarted(row.key) },
                                onDragStopped = { drag.onDragStopped(row.key) },
                            ),
                            onClick = { SongPlayer.skipTo(row.item) },
                        )
                    }
                }
            }

            immersiveGroup(key = "more-toggle") {
                row {
                    ImmersiveGroupRow(
                        title = "More",
                        detail = if (showMoreSettings) {
                            "Hide tempo & voice settings"
                        } else {
                            "Tempo matching, voice studio & preferences"
                        },
                        onClick = { showMoreSettings = !showMoreSettings },
                        trailing = {
                            Icon(
                                if (showMoreSettings) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (showMoreSettings) "Collapse settings" else "Expand settings",
                                tint = Immersive.TextSecondary,
                            )
                        },
                    )
                }
            }

            if (showMoreSettings) {
                immersiveGroup(
                    key = "tempo",
                    header = "Tempo matching",
                    footer = "Zeek looks up each song's BPM on Deezer (and SonoVault when you add a key) and prefers " +
                        "songs that blend with the one playing. A song with no known tempo is never guessed at; " +
                        "it is ranked on genre, artist and your likes instead.",
                ) {
                    row {
                        ImmersiveSwitchRow(
                            title = "Match tempo",
                            checked = ZeekTempoPrefs.enabled,
                            onChecked = {
                                ZeekTempoPrefs.setEnabled(it)
                                vm.onTempoSettingsChanged(context)
                            },
                            detail = "Sends song titles and artists to Deezer to read their BPM.",
                        )
                    }
                    if (ZeekTempoPrefs.enabled) {
                        row {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("BPM range", style = Immersive.Body, modifier = Modifier.weight(1f))
                                    Text("±${(ZeekTempoPrefs.tempoRange.tolerance * 100).toInt()}%", style = Immersive.Subhead)
                                }
                                Spacer(Modifier.height(10.dp))
                                ImmersiveSegmentedControl(
                                    options = listOf("Tight", "Normal", "Wide"),
                                    selectedIndex = ZeekTempoPrefs.range,
                                    onSelect = {
                                        ZeekTempoPrefs.setRange(TempoRange.entries[it])
                                        vm.onTempoSettingsChanged(context)
                                    },
                                    trackColor = Color.Black.copy(alpha = 0.28f),
                                )
                            }
                        }
                        row {
                            ImmersiveSwitchRow(
                                title = "Half and double time",
                                checked = ZeekTempoPrefs.halfDouble,
                                onChecked = {
                                    ZeekTempoPrefs.setHalfDouble(it)
                                    vm.onTempoSettingsChanged(context)
                                },
                                detail = "Count 70 BPM as a match for 140 BPM.",
                            )
                        }
                        row {
                            ImmersiveSwitchRow(
                                title = "ReccoBeats fallback",
                                checked = ZeekTempoPrefs.reccoBeatsEnabled,
                                onChecked = {
                                    ZeekTempoPrefs.setReccoBeatsEnabled(it)
                                    vm.onTempoSettingsChanged(context)
                                },
                                detail = "Free & keyless. Batches Spotify IDs for BPM, key, energy & mood.",
                            )
                        }
                        row {
                            ImmersiveGroupRow(
                                title = "GetSongBPM key",
                                detail = "Optional fallback (BPM, key, danceability). Credit: GetSongBPM.com",
                                value = if (ZeekTempoPrefs.getSongBpmKey.isBlank()) "Not set" else "Set",
                                chevron = true,
                                onClick = { showGetSongBpmDialog = true },
                            )
                        }
                        row {
                            ImmersiveGroupRow(
                                title = "SonoVault key",
                                detail = "Optional fallback when Deezer, ReccoBeats & GetSongBPM miss.",
                                value = if (ZeekTempoPrefs.sonoVaultKey.isBlank()) "Not set" else "Set",
                                chevron = true,
                                onClick = { showKeyDialog = true },
                            )
                        }
                    }
                }

                immersiveGroup(key = "voice", header = "Source, Voice Studio & Preferences") {
                    row {
                        ImmersiveGroupRow(
                            title = "Obsidian audio source",
                            detail = com.music.spotui.extensions.ObsidianSource.summaryLine(),
                            chevron = true,
                            onClick = { showObsidianDialog = true },
                        )
                    }
                    row {
                        ImmersiveSwitchRow(
                            title = stringResource(R.string.zeek_voice),
                            checked = vm.voiceEnabled.value,
                            onChecked = vm::setVoice,
                            detail = stringResource(R.string.zeek_voice_desc),
                        )
                    }
                    row {
                        ImmersiveGroupRow(
                            title = stringResource(R.string.zeek_voice_studio),
                            detail = "Browse offline & online AI voices, models, custom profiles · ${"%.2f".format(voiceRate)}x",
                            chevron = true,
                            onClick = { showVoiceDialog = true },
                        )
                    }
                    row {
                        ImmersiveSwitchRow(
                            title = "Time-of-day Home hint",
                            checked = ZeekTimeAware.enabled.value,
                            onChecked = ZeekTimeAware::setEnabled,
                            detail = "Show ${ZeekTimeAware.shortLabel()} on your Home shortcut.",
                        )
                    }
                    if (vm.voiceEnabled.value) {
                        row {
                            ImmersiveGroupRow(
                                title = stringResource(R.string.zeek_voice_say),
                                chevron = true,
                                onClick = vm::testVoice,
                            )
                        }
                    }
                }
            }
        }

        ImmersiveTopBar(
            title = stringResource(R.string.zeek_title),
            listState = listState,
            onBack = { AppLaunchBridge.exitZeekSafely(navController) },
        )

    }
    }

    if (showAutomixPrompt) {
        ZeekAutomixRecommendationDialog(
            immersive = true,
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

    if (showGetSongBpmDialog) {
        val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
        var text by remember { mutableStateOf(ZeekTempoPrefs.getSongBpmKey) }
        val hadKey = ZeekTempoPrefs.getSongBpmKey.isNotBlank()
        ImmersiveAlertDialog(
            onDismissRequest = { showGetSongBpmDialog = false },
            title = { Text("GetSongBPM API key") },
            text = {
                Column {
                    Text(
                        "Optional fallback when Deezer and ReccoBeats miss. Stored on this device.",
                        style = Immersive.Subhead,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Tempo data by GetSongBPM.com",
                        style = Immersive.Caption.copy(color = LocalZeekAccent.current),
                        modifier = Modifier.immersiveClickable(onClick = {
                            runCatching { uriHandler.openUri("https://getsongbpm.com") }
                        }),
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        placeholder = { Text("api_key", color = Immersive.TextTertiary) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Immersive.Text,
                            unfocusedTextColor = Immersive.Text,
                            focusedBorderColor = LocalZeekAccent.current,
                            unfocusedBorderColor = Immersive.Separator,
                            cursorColor = LocalZeekAccent.current,
                        ),
                    )
                    if (hadKey) {
                        TextButton(
                            onClick = {
                                ZeekTempoPrefs.setGetSongBpmKey("")
                                showGetSongBpmDialog = false
                            },
                            modifier = Modifier.padding(top = 4.dp),
                        ) {
                            Text("Clear saved key", color = Immersive.Destructive)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val before = ZeekTempoPrefs.getSongBpmKey
                    ZeekTempoPrefs.setGetSongBpmKey(text)
                    if (text.trim() != before && text.trim().isNotEmpty()) {
                        vm.onTempoSettingsChanged(context)
                    }
                    showGetSongBpmDialog = false
                }) {
                    Text("Save", color = LocalZeekAccent.current, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showGetSongBpmDialog = false }) { Text("Cancel", color = Immersive.TextSecondary) }
            },
        )
    }

    if (showKeyDialog) {
        var text by remember { mutableStateOf(ZeekTempoPrefs.sonoVaultKey) }
        val hadKey = ZeekTempoPrefs.sonoVaultKey.isNotBlank()
        ImmersiveAlertDialog(
            onDismissRequest = { showKeyDialog = false },
            title = { Text("SonoVault API key") },
            text = {
                Column {
                    Text("Used only when Deezer reports no BPM for a song. Stored on this device.", style = Immersive.Subhead)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        placeholder = { Text("x-api-key", color = Immersive.TextTertiary) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Immersive.Text,
                            unfocusedTextColor = Immersive.Text,
                            focusedBorderColor = LocalZeekAccent.current,
                            unfocusedBorderColor = Immersive.Separator,
                            cursorColor = LocalZeekAccent.current,
                        ),
                    )
                    if (hadKey) {
                        TextButton(
                            onClick = {
                                ZeekTempoPrefs.setSonoVaultKey("")
                                showKeyDialog = false
                            },
                            modifier = Modifier.padding(top = 4.dp),
                        ) {
                            Text("Clear saved key", color = Immersive.Destructive)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val before = ZeekTempoPrefs.sonoVaultKey
                    ZeekTempoPrefs.setSonoVaultKey(text)
                    if (text.trim() != before && text.trim().isNotEmpty()) {
                        vm.onTempoSettingsChanged(context)
                    }
                    showKeyDialog = false
                }) {
                    Text("Save", color = LocalZeekAccent.current, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showKeyDialog = false }) { Text("Cancel", color = Immersive.TextSecondary) }
            },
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
}

@Composable
private fun NowPlayingHero(
    current: ZeekViewModel.PlayingTrack,
    djActive: Boolean,
    loading: Boolean,
    liked: Boolean,
    disliked: Boolean,
    onDislike: () -> Unit,
    onSetMood: () -> Unit,
    onLike: () -> Unit,
) {
    val hasTrack = current.id.isNotBlank()
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ImmersiveCover(
            url = current.cover,
            modifier = Modifier.fillMaxWidth(0.62f).heightIn(max = 280.dp).aspectRatio(1f),
            shape = Immersive.CoverLarge,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            current.title.ifBlank { "Nothing playing yet" },
            style = Immersive.Title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            current.artist.ifBlank { "Start a track and let Zeek find the flow" },
            style = Immersive.Subhead,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 2.dp),
        )
        tempoLabel(current)?.let { label ->
            Text(
                label,
                style = Immersive.Caption.copy(color = LocalZeekAccent.current, fontWeight = FontWeight.SemiBold),
                modifier = Modifier
                    .padding(top = 10.dp)
                    .clip(CircleShape)
                    .background(Immersive.Raised)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        val canRate = djActive && hasTrack
        val canSetMood = !loading
        Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically) {
            ImmersiveCircleButton(
                icon = Icons.Rounded.ThumbDown,
                contentDescription = "Dislike",
                onClick = { if (canRate) onDislike() },
                modifier = Modifier.alpha(if (canRate) 1f else 0.4f),
                tint = if (disliked) LocalZeekAccent.current else Immersive.TextSecondary,
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .alpha(if (canSetMood) 1f else 0.45f)
                        .clip(CircleShape)
                        .background(LocalZeekAccent.current.copy(alpha = 0.18f))
                        .immersiveClickable(onClick = { Haptics.click(); onSetMood() }, enabled = canSetMood),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(R.drawable.zeek_dj_logo),
                        contentDescription = "Set the Mood",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(30.dp).clip(Immersive.CoverSmall),
                    )
                }
                Text(
                    text = "Set the Mood",
                    style = Immersive.Caption,
                    color = Immersive.TextSecondary,
                    maxLines = 1,
                )
            }
            ImmersiveCircleButton(
                icon = Icons.Rounded.ThumbUp,
                contentDescription = "Like",
                onClick = { if (canRate) onLike() },
                modifier = Modifier.alpha(if (canRate) 1f else 0.4f),
                tint = if (liked) LocalZeekAccent.current else Immersive.TextSecondary,
            )
        }
    }
}

/** "124 BPM · Deezer", "128 BPM · verified" for audio the app analysed, null when unknown or disabled. */
private fun tempoLabel(current: ZeekViewModel.PlayingTrack): String? {
    val bpm = if (ZeekTempoPrefs.enabled) current.effectiveBpm else current.bpm
    if (bpm == null) return null
    val source = when {
        current.bpm != null -> if (current.bpmVerified) "verified" else "estimated"
        else -> current.tempoSource
    }
    return "${bpm.toInt()} BPM" + (source?.let { " · $it" } ?: "")
}

/** The six built-in modes plus custom vibes and a + Custom builder chip. */
@Composable
private fun VibeChips(
    selected: DjVibe,
    customVibes: List<DjVibeSpec>,
    activeCustomId: String?,
    onSelect: (DjVibe) -> Unit,
    onSelectCustom: (DjVibeSpec) -> Unit,
    onCreateCustom: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Immersive.Gutter, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DjVibe.zeekModes.forEach { option ->
            val chosen = activeCustomId == null && option == selected
            Text(
                option.displayName,
                style = Immersive.Subhead.copy(
                    color = if (chosen) Color.White else Immersive.TextSecondary,
                    fontWeight = FontWeight.SemiBold,
                ),
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (chosen) LocalZeekAccent.current else Immersive.Raised)
                    .immersiveClickable(onClick = { onSelect(option) }, role = Role.Tab)
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            )
        }
        customVibes.forEach { spec ->
            val chosen = activeCustomId == spec.id
            Text(
                spec.displayName,
                style = Immersive.Subhead.copy(
                    color = if (chosen) Color.White else Immersive.TextSecondary,
                    fontWeight = FontWeight.SemiBold,
                ),
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (chosen) LocalZeekAccent.current else Immersive.Raised)
                    .immersiveClickable(onClick = { onSelectCustom(spec) }, role = Role.Tab)
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(CircleShape)
                .background(Immersive.Raised)
                .immersiveClickable(onClick = onCreateCustom)
                .padding(horizontal = 13.dp, vertical = 9.dp),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, tint = LocalZeekAccent.current, modifier = Modifier.size(16.dp))
            Text(" Custom", style = Immersive.Subhead.copy(color = LocalZeekAccent.current, fontWeight = FontWeight.SemiBold))
        }
    }
}

@Composable
private fun StatusLine(loading: Boolean, hasTrack: Boolean, djActive: Boolean, noSuggestions: Boolean) {
    val message = when {
        loading -> "Zeek is finding tracks for this vibe…"
        !hasTrack -> "Start playing a track, choose a vibe, then let Zeek build the session."
        !djActive && noSuggestions -> stringResource(R.string.zeek_no_recommendations)
        djActive -> "Zeek is selecting the next songs in your queue."
        else -> "Like and dislike gently steer this session."
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter, vertical = 4.dp)) {
        Text(message, style = Immersive.Caption, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        if (loading) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().clip(CircleShape),
                color = LocalZeekAccent.current,
                trackColor = Immersive.Raised,
            )
        }
    }
}

@Composable
private fun UpNextRow(
    item: SongPlayer.QueueItem,
    isDragging: Boolean,
    dimmed: Boolean,
    modifier: Modifier,
    handleModifier: Modifier,
    onClick: () -> Unit,
) {
    val tempo = if (ZeekTempoPrefs.enabled) ZeekTempo.known[item.song.spotifyTrackId] else null
    val subtitle = item.song.singer + (tempo?.let { " · ${it.bpm.toInt()} BPM" } ?: "")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Immersive.Gutter - 8.dp)
            .alpha(if (dimmed) 0.55f else 1f)
            .clip(Immersive.Card)
            .background(if (isDragging) Immersive.Raised else Color.Transparent)
            .immersiveClickable(onClick = onClick, pressedScale = 0.99f)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ImmersiveCover(url = item.song.coverUri, modifier = Modifier.size(52.dp), shape = Immersive.CoverSmall)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(item.song.title, style = Immersive.BodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = Immersive.Subhead, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val tags = ZeekSetStore.reasonTagsFor(item.song.spotifyTrackId)
            if (tags.isNotEmpty()) {
                Text(
                    tags.joinToString(" · "),
                    style = Immersive.Caption.copy(color = LocalZeekAccent.current),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(handleModifier.size(width = 44.dp, height = 44.dp), contentAlignment = Alignment.Center) {
            Icon(
                Icons.Rounded.DragHandle,
                contentDescription = "Reorder ${item.song.title}",
                tint = if (isDragging) LocalZeekAccent.current else Immersive.TextTertiary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
