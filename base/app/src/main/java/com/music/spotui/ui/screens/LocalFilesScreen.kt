package com.music.spotui.ui.screens

import com.music.spotui.ui.theme.headerTint
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppAccent

import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.navigationBarsPadding
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalSortPref
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.local.LocalTrackSort
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.theme.AppBackground

/** "Local Files": the device's own audio files, played by [LocalPlayer]. */
@OptIn(ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
fun LocalFilesScreen(navController: NavController) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(LocalMusic.hasPermission(context)) }
    var askedOnce by remember { mutableStateOf(false) }
    var tracks by remember { mutableStateOf<List<LocalTrack>?>(null) }
    var find by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(LocalSortPref.load(context)) }
    var sorting by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val sortedTracks = remember(tracks, sort) { sort.sort(tracks.orEmpty()) }
    val shown = remember(sortedTracks, find) {
        sortedTracks.filter { com.music.spotui.ui.components.matchesFind(find, it.title, it.artist, it.album) }
    }
    fun exitSelection() {
        selecting = false
        selectedIds = emptySet()
    }
    fun toggleSelection(id: Long) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }
    LaunchedEffect(tracks) {
        val valid = tracks?.mapTo(HashSet()) { it.id } ?: return@LaunchedEffect
        if (selectedIds.any { it !in valid }) selectedIds = selectedIds.filterTo(HashSet()) { it in valid }
        if (valid.isEmpty() && selecting) exitSelection()
    }
    val deleteController = rememberLocalFileDeleteController(
        containerColor = tone(0xFF242424),
        titleColor = AppText,
        bodyColor = AppMuted,
    ) { result ->
        tracks = result.remainingTracks
        val stillThere = result.remainingTracks.mapTo(HashSet()) { it.id }
        if (!result.cancelled && result.failedCount == 0) {
            exitSelection()
        } else {
            selectedIds = selectedIds.filterTo(HashSet()) { it in stillThere }
            if (selectedIds.isEmpty()) selecting = false
        }
    }
    BackHandler(enabled = selecting) { if (!deleteController.isDeleting()) exitSelection() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok; askedOnce = true
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = LocalMusic.hasPermission(context) }
    LaunchedEffect(granted) {
        if (granted) {
            val loaded = LocalMusic.tracks(context, refresh = true)
            tracks = loaded
            com.music.spotui.data.local.LocalLibraryBridge.updateFromTracks(loaded)
        }
    }

    val np by SongPlayer.nowPlaying
    val playingLocal = LocalPlayer.active.value
    var adding by remember { mutableStateOf<LocalTrack?>(null) }
    adding?.let { t -> AddLocalToPlaylistSheet(t, onDismiss = { adding = null }) }
    if (sorting) LocalSortSheet(
        current = sort,
        onSelect = { chosen ->
            sort = chosen
            LocalSortPref.save(context, chosen)
            sorting = false
        },
        onDismiss = { sorting = false },
    )
    var choosingFolders by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    if (choosingFolders) LocalFoldersSheet(
        onChanged = {
            scope.launch {
                val loaded = LocalMusic.tracks(context)
                tracks = loaded
                com.music.spotui.data.local.LocalLibraryBridge.updateFromTracks(loaded)
            }
        },
        onDismiss = { choosingFolders = false },
    )

    Box(Modifier.fillMaxSize().background(AppBackground)) {
        when {
            !granted -> EmptyState(
                title = stringResource(R.string.local_files_empty_section_title),
                subtitle = stringResource(R.string.local_files_empty_section_subtitle),
                button = stringResource(if (askedOnce) R.string.local_files_empty_section_button_go_to_settings else R.string.local_files_empty_section_dialog_permission_rationale_accept),
            ) {
                if (askedOnce) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                else launcher.launch(LocalMusic.permission)
            }
            tracks?.isEmpty() == true -> EmptyState(
                title = stringResource(R.string.local_files_empty_section_no_files_title),
                subtitle = stringResource(R.string.local_files_none_subtitle),
                button = null,
            ) {}
            else -> LazyColumn(
                Modifier.padding(bottom = if (selecting) com.music.spotui.ui.components.bottomBarsSpace() + 84.dp else 0.dp)
                    .fillMaxSize(),
            ) {
                item {
                    Column(
                        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(headerTint(Color(0xFF2E5C46), 0f), AppBackground)))
                            .statusBarsPadding().padding(horizontal = 16.dp),
                    ) {
                        Spacer(Modifier.height(56.dp))
                        Image(
                            painterResource(R.drawable.local_files_cover), null,
                            modifier = Modifier.align(Alignment.CenterHorizontally).size(200.dp).clip(RoundedCornerShape(6.dp)),
                        )
                        Text(stringResource(R.string.local_files_title), color = AppText, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 20.dp))
                        val n = tracks?.size ?: 0
                        Text(pluralStringResource(R.plurals.local_files_count, n, n), color = AppMuted, fontSize = 14.sp,
                            modifier = Modifier.padding(top = 4.dp))
                        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.OutlinedButton(
                                onClick = { if (!selecting) choosingFolders = true },
                                enabled = !selecting,
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF7F7F7F)),
                            ) { Text(stringResource(R.string.local_folders_button), color = AppText, fontSize = 13.sp) }
                            Spacer(Modifier.weight(1f))
                            if (!selecting) {
                                Icon(painterResource(R.drawable.ic_player_shuffle), stringResource(R.string.play_mode_item_shuffle_title), tint = AppText,
                                    modifier = Modifier.size(28.dp).pressable { if (sortedTracks.isNotEmpty()) LocalPlayer.play(sortedTracks, sortedTracks.indices.random(), shuffle = true, continues = true) })
                                Spacer(Modifier.width(20.dp))
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.size(56.dp)
                                        .pressable(0.92f) {
                                            when {
                                                playingLocal && SongPlayer.isPlaying() -> SongPlayer.pause()
                                                playingLocal -> SongPlayer.play()
                                                sortedTracks.isNotEmpty() -> LocalPlayer.play(sortedTracks, 0, continues = true)
                                            }
                                        }
                                        .clip(CircleShape).background(com.music.spotui.ui.theme.AppAccent),
                                ) {
                                    com.music.spotui.ui.components.PlayPauseIcon(playingLocal && SongPlayer.isPlaying(),
                                        stringResource(R.string.content_description_play_button), tint = Color.Black, modifier = Modifier.size(26.dp))
                                }
                            } else {
                                Spacer(Modifier.height(56.dp))
                            }
                        }
                    }
                }
                item(key = "find") {
                    com.music.spotui.ui.components.FindInListField(find, { find = it }, stringResource(R.string.local_files_find_hint),
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
                item(key = "sort") {
                    if (selecting) {
                        val allShownSelected = shown.isNotEmpty() && shown.all { it.id in selectedIds }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(tone(0xFF1F1F1F))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "${selectedIds.size} selected",
                                color = AppText,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (allShownSelected) "Clear" else "Select all",
                                color = AppAccent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !deleteController.isDeleting()) {
                                        selectedIds = if (allShownSelected) emptySet() else shown.mapTo(HashSet()) { it.id }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Cancel",
                                color = AppMuted,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !deleteController.isDeleting()) { exitSelection() }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.pressable(0.96f) { sorting = true }.padding(vertical = 4.dp),
                            ) {
                                Icon(Icons.Default.SwapVert, contentDescription = null, tint = AppText, modifier = Modifier.size(18.dp))
                                Text(stringResource(localTrackSortLabel(sort)), color = AppText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(start = 6.dp))
                            }
                            Spacer(Modifier.weight(1f))
                            if (sortedTracks.isNotEmpty()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(tone(0xFF242424))
                                        .pressable(0.96f) { selecting = true }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Rounded.Checklist, contentDescription = null, tint = AppText, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Modify Files", color = AppText, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
                if (shown.isEmpty() && find.isNotBlank()) item(key = "find-empty") {
                    com.music.spotui.ui.components.FindInListEmpty(stringResource(R.string.assisted_curation_search_empty_view_no_result_title, find.trim()))
                }
                itemsIndexed(shown, key = { _, t -> t.id }) { _, t ->
                    val current = playingLocal && (np.uri == "local:${t.id}" || LocalPlayer.current()?.id == t.id)
                    val subtitle = localTrackSubtitle(t, sort)
                    val isSelected = selecting && t.id in selectedIds
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        // The whole folder plays from this song in the selected sort order, even when filtered.
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) AppAccent.copy(alpha = 0.12f) else Color.Transparent)
                            .combinedClickable(
                                enabled = !deleteController.isDeleting(),
                                onClick = {
                                    if (selecting) toggleSelection(t.id)
                                    else LocalPlayer.play(sortedTracks, sortedTracks.indexOf(t).coerceAtLeast(0), continues = true)
                                },
                                onLongClick = {
                                    if (!selecting) {
                                        selecting = true
                                        selectedIds = setOf(t.id)
                                    } else {
                                        toggleSelection(t.id)
                                    }
                                },
                            )
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        if (selecting) {
                            LocalSelectionBadge(
                                selected = isSelected,
                                accent = AppAccent,
                                borderColor = AppMuted,
                                modifier = Modifier.padding(end = 12.dp),
                            )
                        }
                        GlideImage(
                            model = t.artUri, contentDescription = null, contentScale = ContentScale.Crop,
                            loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.local_files_cover),
                            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)),
                        )
                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(t.title, color = if (current) com.music.spotui.ui.theme.AppAccent else AppText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (subtitle.isNotBlank()) Text(subtitle, color = AppMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (!selecting) {
                            Icon(painterResource(R.drawable.ic_add), stringResource(R.string.context_menu_add_to_playlist), tint = AppText,
                                modifier = Modifier.size(24.dp).pressable(0.92f) { adding = t })
                        }
                    }
                }
                if (!selecting) item { Spacer(Modifier.height(com.music.spotui.ui.components.bottomBarsSpace())) }
            }
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.statusBarsPadding().padding(12.dp).size(40.dp).clip(CircleShape)
                .background(AppBackground.copy(alpha = 0.4f)).pressable {
                    if (selecting) {
                        if (!deleteController.isDeleting()) exitSelection()
                    } else {
                        navController.navigateUp()
                    }
                },
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.accessibility_navigate_back), tint = AppText)
        }
        if (selecting) {
            LocalDeleteBottomBar(
                selectedCount = selectedIds.size,
                deleting = deleteController.isDeleting(),
                surfaceColor = tone(0xFF1F1F1F),
                borderColor = AppText,
                horizontalPadding = 16.dp,
                bottomPadding = com.music.spotui.ui.components.bottomBarsSpace() + 8.dp,
                onDelete = {
                    val targets = sortedTracks.filter { it.id in selectedIds }
                    deleteController.requestDelete(targets)
                },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun EmptyState(title: String, subtitle: String, button: String?, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
    ) {
        Image(painterResource(R.drawable.local_files_cover), null, modifier = Modifier.size(120.dp).clip(RoundedCornerShape(6.dp)))
        Text(title, color = AppText, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 24.dp))
        Text(subtitle, color = AppMuted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        if (button != null) Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(top = 24.dp).height(48.dp).pressable(0.96f, onClick = onClick)
                .clip(RoundedCornerShape(50)).background(AppText).padding(horizontal = 28.dp),
        ) {
            Text(button, color = com.music.spotui.ui.theme.AppBackground, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    }
}


/** The phone's music folders, each shown in Local Files or left out (WhatsApp audio…). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun LocalFoldersSheet(onChanged: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var folders by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var version by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { folders = LocalMusic.folders(context) }
    com.music.spotui.ui.components.LookSheet(onDismissRequest = onDismiss, containerColor = tone(0xFF282828)) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(stringResource(R.string.local_folders_title), color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp))
            Text(stringResource(R.string.local_folders_detail), color = AppMuted, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            LazyColumn {
                items(folders.size) { i ->
                    val (folder, count) = folders[i]
                    @Suppress("UNUSED_EXPRESSION") version
                    val shown = !com.music.spotui.data.local.LocalFolders.isExcluded(context, folder)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            val name = folder.trimEnd('/').substringAfterLast('/').ifBlank { folder.ifBlank { "/" } }
                            Text(name, color = AppText, fontSize = 15.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text("$folder · ${pluralStringResource(R.plurals.local_files_count, count, count)}", color = Color(0xFF9A9A9A),
                                fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        androidx.compose.material3.Switch(
                            checked = shown,
                            onCheckedChange = {
                                com.music.spotui.data.local.LocalFolders.set(context, folder, it)
                                version++
                                onChanged()
                            },
                            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = AppAccent),
                        )
                    }
                }
            }
        }
    }
}

internal fun localTrackSortLabel(sort: LocalTrackSort): Int = when (sort) {
    LocalTrackSort.ALBUM -> R.string.track_sort_album
    LocalTrackSort.ALPHABETICAL -> R.string.your_library_sort_order_alphabetical
    LocalTrackSort.ARTIST -> R.string.track_sort_artist
}

internal fun localTrackSubtitle(track: LocalTrack, sort: LocalTrackSort): String {
    val cleanArtist = track.artist.takeIf { it.isNotBlank() && !it.equals("<unknown>", ignoreCase = true) }
    val cleanAlbum = track.album.takeIf { it.isNotBlank() && !it.equals("<unknown>", ignoreCase = true) }
    return if (sort == LocalTrackSort.ALBUM && cleanAlbum != null) {
        listOfNotNull(cleanArtist, cleanAlbum).joinToString(" · ")
    } else {
        cleanArtist.orEmpty()
    }
}

/** "Sort by" sheet for Offline tracks: Album, Alphabetical, Artist. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun LocalSortSheet(
    current: LocalTrackSort,
    onSelect: (LocalTrackSort) -> Unit,
    onDismiss: () -> Unit,
) {
    com.music.spotui.ui.components.LookSheet(onDismissRequest = onDismiss, containerColor = tone(0xFF282828)) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                stringResource(R.string.filter_and_sort_sort_section_title),
                color = AppText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            for (option in LocalTrackSort.entries) {
                val selected = option == current
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { onSelect(option) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                ) {
                    Text(
                        stringResource(localTrackSortLabel(option)),
                        color = if (selected) AppAccent else AppText,
                        fontSize = 16.sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = AppAccent, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}
