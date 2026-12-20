/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ensemble.zeekvoice.CommentaryFrequency
import app.ensemble.zeekvoice.EdgeTtsSettings
import app.ensemble.zeekvoice.EdgeTtsVoice
import app.ensemble.zeekvoice.EistAudioFormat
import app.ensemble.zeekvoice.EistTtsSettings
import app.ensemble.zeekvoice.EistTtsVoice
import app.ensemble.zeekvoice.EistUsageInfo
import app.ensemble.zeekvoice.TtsProvider
import app.ensemble.zeekvoice.VoiceRepository
import app.ensemble.zeekvoice.VoiceStyle
import app.ensemble.zeekvoice.ZeekSpeechController
import com.music.spotui.ui.components.LookSheet
import java.util.Locale

private val VsBg = Color(0xFF100D18)
private val VsCard = Color(0xFF181424)
private val VsRaised = Color(0xFF221C33)
private val VsBorder = Color(0xFF31284A)
private val VsText = Color(0xFFF5F3F9)
private val VsMuted = Color(0xFFA7A0B8)
private val VsAccent = Color(0xFF9B6BFF)
private val VsAccentLight = Color(0xFFC8AEFF)
private val VsOk = Color(0xFF4ADE80)
private val VsWarn = Color(0xFFFBBF24)

/**
 * Zeek Voice Studio: configure Microsoft Edge TTS (primary online)
 * or Éist TTS (secondary online). Each provider keeps its own separated voice list and settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZeekVoiceStudioSheet(
    currentTrackTitle: String = "",
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val controller = remember {
        ZeekSpeechController.get(context) { gain ->
            com.music.spotui.di.SongPlayer.setVoiceDuckGain(gain)
        }
    }

    val enabled by controller.repository.enabled.collectAsState()
    val provider by controller.repository.provider.collectAsState()
    val autoFallbackOnline by controller.repository.autoFallbackOnline.collectAsState()
    val voiceVolume by controller.repository.voiceVolume.collectAsState()
    val rate by controller.repository.rate.collectAsState()
    val pitch by controller.repository.pitch.collectAsState()
    val frequency by controller.repository.frequency.collectAsState()
    val style by controller.repository.style.collectAsState()
    val edgeSettings by controller.repository.edgeSettings.collectAsState()
    val eistSettings by controller.repository.eistSettings.collectAsState()

    val edgeVoices by controller.edgeVoices.collectAsState()
    val edgeLoading by controller.edgeVoicesLoading.collectAsState()
    val eistVoices by controller.eistVoices.collectAsState()
    val eistLoading by controller.eistVoicesLoading.collectAsState()
    val eistUsage by controller.eistUsage.collectAsState()
    val eistUsageLoading by controller.eistUsageLoading.collectAsState()
    val cacheBytes by controller.cacheBytes.collectAsState()
    val status by controller.status.collectAsState()

    var edgeLangFilter by remember { mutableStateOf("en") }
    var eistLangFilter by remember { mutableStateOf("en") }

    LaunchedEffect(provider) {
        if (provider == TtsProvider.EDGE_TTS) controller.refreshEdgeVoices(force = false)
        if (provider == TtsProvider.EIST_TTS) controller.refreshEistVoices(force = false)
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LookSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = VsBg,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(VsAccent.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.VolumeUp, null, tint = VsAccentLight, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Zeek Voice Studio", color = VsText, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Neural DJ voices (Edge TTS & Éist)",
                        color = VsMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = enabled,
                    onCheckedChange = { controller.setEnabled(it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = VsAccent,
                        uncheckedTrackColor = VsRaised,
                        uncheckedBorderColor = VsBorder,
                    ),
                )
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, "Close", tint = VsMuted)
                }
            }

            HorizontalDivider(color = VsBorder)

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item(key = "selected-card") {
                    ActiveVoiceCard(
                        voiceName = status.activeVoiceName.ifBlank { controller.resolveActiveVoiceLabel() },
                        provider = provider,
                        speaking = status.speaking,
                        synthesizing = status.synthesizing,
                        fromCache = status.fromCache,
                        fallbackFrom = status.fallbackFrom,
                        lastError = status.lastError,
                        style = style,
                        voiceVolume = voiceVolume,
                        rate = rate,
                        pitch = pitch,
                        onHear = { controller.testActiveVoice(currentTrackTitle.ifBlank { "Midnight Drive" }) },
                        onStop = { controller.stop() },
                        onStyle = { controller.setStyle(it) },
                        onVoiceVolume = { controller.setVoiceVolume(it) },
                        onRate = { controller.setRate(it) },
                        onPitch = { controller.setPitch(it) },
                    )
                }

                item(key = "provider-selector") {
                    ProviderSelectorCard(
                        selected = provider,
                        autoFallbackOnline = autoFallbackOnline,
                        onSelect = { controller.setProvider(it) },
                        onToggleFallback = { controller.setAutoFallbackOnline(it) },
                    )
                }

                item(key = "frequency") {
                    StudioCard {
                        Text(
                            "HOW OFTEN ZEEK SPEAKS",
                            color = VsMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.8.sp,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CommentaryFrequency.entries.forEach { freq ->
                                val selected = freq == frequency
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { controller.setFrequency(freq) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) VsAccent else VsRaised,
                                    border = BorderStroke(1.dp, if (selected) VsAccentLight else VsBorder),
                                ) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 6.dp, vertical = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            freq.displayName,
                                            color = if (selected) Color.White else VsText,
                                            fontSize = 12.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            textAlign = TextAlign.Center,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(frequency.description, color = VsMuted, fontSize = 12.sp)
                    }
                }

                when (provider) {
                    TtsProvider.EDGE_TTS -> {
                        item(key = "edge-settings") {
                            EdgeSettingsCard(
                                settings = edgeSettings,
                                loading = edgeLoading,
                                totalVoices = edgeVoices.size,
                                selectedLang = edgeLangFilter,
                                languages = remember(edgeVoices) {
                                    listOf("All") + edgeVoices.map { it.languageCode }.distinct().sorted()
                                },
                                onFilterLang = { edgeLangFilter = it },
                                onUpdate = { controller.updateEdgeSettings(it, activateProvider = false) },
                                onRefreshVoices = { controller.refreshEdgeVoices(force = true) },
                            )
                        }
                        val filteredEdge = edgeVoices.filter { v ->
                            edgeLangFilter == "All" || v.languageCode.equals(edgeLangFilter, ignoreCase = true)
                        }
                        if (filteredEdge.isEmpty()) {
                            item(key = "edge-empty") {
                                EmptyHintCard("No Edge voices match \"$edgeLangFilter\".")
                            }
                        } else {
                            items(filteredEdge, key = { "edge:${it.shortName}" }) { voice ->
                                VoiceOptionRow(
                                    title = voice.displayName,
                                    subtitle = "${voice.locale} · ${voice.gender.ifBlank { "Neural" }} · Microsoft Edge",
                                    selected = edgeSettings.voice == voice.shortName,
                                    onPreview = { controller.previewEdgeVoice(voice) },
                                    onSelect = {
                                        controller.updateEdgeSettings(
                                            edgeSettings.copy(voice = voice.shortName, language = voice.locale),
                                            activateProvider = true,
                                        )
                                    },
                                )
                            }
                        }
                    }

                    TtsProvider.EIST_TTS -> {
                        item(key = "eist-settings") {
                            EistSettingsCard(
                                settings = eistSettings,
                                usage = eistUsage,
                                usageLoading = eistUsageLoading,
                                voicesLoading = eistLoading,
                                totalVoices = eistVoices.size,
                                selectedLang = eistLangFilter,
                                languages = remember(eistVoices) {
                                    listOf("All") + eistVoices.map { it.language.lowercase(Locale.ROOT) }.distinct().sorted()
                                },
                                onFilterLang = { eistLangFilter = it },
                                onSaveSettings = { controller.updateEistSettings(it, activateProvider = false) },
                                onRefreshVoices = { controller.refreshEistVoices(force = true) },
                                onCheckUsage = { controller.refreshEistUsage() },
                                onOpenSignup = {
                                    try {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(EistTtsSettings.SIGNUP_URL))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    } catch (_: ActivityNotFoundException) {
                                        Toast.makeText(context, EistTtsSettings.SIGNUP_URL, Toast.LENGTH_LONG).show()
                                    }
                                },
                            )
                        }
                        val filteredEist = eistVoices.filter { v ->
                            eistLangFilter == "All" || v.language.equals(eistLangFilter, ignoreCase = true)
                        }
                        if (filteredEist.isEmpty()) {
                            item(key = "eist-empty") {
                                EmptyHintCard("No Éist voices match \"$eistLangFilter\".")
                            }
                        } else {
                            items(filteredEist, key = { "eist:${it.id}" }) { voice ->
                                VoiceOptionRow(
                                    title = voice.displayName,
                                    subtitle = "${voice.language.uppercase(Locale.ROOT)} · ${voice.gender.ifBlank { "Voice" }} · Éist",
                                    selected = eistSettings.voice == voice.id,
                                    onPreview = { controller.previewEistVoice(voice) },
                                    onSelect = {
                                        controller.updateEistSettings(
                                            eistSettings.copy(voice = voice.id),
                                            activateProvider = true,
                                        )
                                    },
                                )
                            }
                        }
                        item(key = "eist-attribution") {
                            Text(
                                EistTtsSettings.ATTRIBUTION_LINE,
                                color = VsMuted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                item(key = "cache-footer") {
                    StudioCard {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Audio cache", color = VsText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${Formatter.formatShortFileSize(context, cacheBytes)} cached · max 16 MB",
                                    color = VsMuted,
                                    fontSize = 11.sp,
                                )
                            }
                            TextButton(onClick = { controller.clearAudioCache() }) {
                                Icon(Icons.Rounded.DeleteOutline, null, tint = VsMuted, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Clear", color = VsAccentLight, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveVoiceCard(
    voiceName: String,
    provider: TtsProvider,
    speaking: Boolean,
    synthesizing: Boolean,
    fromCache: Boolean,
    fallbackFrom: TtsProvider?,
    lastError: String?,
    style: VoiceStyle,
    voiceVolume: Float,
    rate: Float,
    pitch: Float,
    onHear: () -> Unit,
    onStop: () -> Unit,
    onStyle: (VoiceStyle) -> Unit,
    onVoiceVolume: (Float) -> Unit,
    onRate: (Float) -> Unit,
    onPitch: (Float) -> Unit,
) {
    StudioCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "ACTIVE VOICE",
                    color = VsMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    voiceName,
                    color = VsText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusChip(provider.shortLabel, if (provider.isOnline) VsAccentLight else VsOk)
                    if (fromCache) StatusChip("Cached", VsOk)
                    if (fallbackFrom != null) StatusChip("Fallback from ${fallbackFrom.shortLabel}", VsWarn)
                    if (synthesizing) StatusChip("Generating…", VsAccentLight)
                }
            }
            Spacer(Modifier.width(12.dp))
            if (speaking || synthesizing) {
                OutlinedButton(
                    onClick = onStop,
                    border = BorderStroke(1.dp, VsBorder),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.Stop, null, tint = VsText, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Stop", color = VsText, fontSize = 12.sp)
                }
            } else {
                Button(
                    onClick = onHear,
                    colors = ButtonDefaults.buttonColors(containerColor = VsAccent),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Hear Zeek", color = Color.White, fontSize = 12.sp)
                }
            }
        }

        if (!lastError.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = VsWarn.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, VsWarn.copy(alpha = 0.35f)),
            ) {
                Text(
                    lastError,
                    color = VsWarn,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VoiceStyle.entries.forEach { preset ->
                val selected = preset == style
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onStyle(preset) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) VsAccent else VsRaised,
                    border = BorderStroke(1.dp, if (selected) VsAccentLight else VsBorder),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            preset.displayName,
                            color = if (selected) Color.White else VsText,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        SliderRow(
            label = "Volume",
            valueLabel = "${(voiceVolume * 100f).toInt()}%",
            value = voiceVolume,
            range = VoiceRepository.MIN_VOICE_VOLUME..VoiceRepository.MAX_VOICE_VOLUME,
            labelWidth = 50.dp,
            onChange = onVoiceVolume,
        )
        SliderRow(
            label = "Pace",
            valueLabel = String.format(Locale.US, "%.2f×", rate),
            value = rate,
            range = VoiceRepository.MIN_RATE..VoiceRepository.MAX_RATE,
            labelWidth = 50.dp,
            onChange = onRate,
        )
        SliderRow(
            label = "Pitch",
            valueLabel = String.format(Locale.US, "%.2f×", pitch),
            value = pitch,
            range = VoiceRepository.MIN_PITCH..VoiceRepository.MAX_PITCH,
            labelWidth = 50.dp,
            onChange = onPitch,
        )
    }
}

@Composable
private fun ProviderSelectorCard(
    selected: TtsProvider,
    autoFallbackOnline: Boolean,
    onSelect: (TtsProvider) -> Unit,
    onToggleFallback: (Boolean) -> Unit,
) {
    StudioCard {
        Text(
            "SPEECH PROVIDER",
            color = VsMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TtsProvider.entries.forEach { option ->
                val active = option == selected
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelect(option) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (active) VsAccent else VsRaised,
                    border = BorderStroke(1.dp, if (active) VsAccentLight else VsBorder),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp, horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            Icons.Rounded.CloudQueue,
                            null,
                            tint = if (active) Color.White else VsAccentLight,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            option.shortLabel,
                            color = if (active) Color.White else VsText,
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(selected.subtitle, color = VsMuted, fontSize = 12.sp)
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = VsBorder)
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Online backup fallback",
                    color = VsText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "Switch between Edge TTS and Éist if one fails. Stays quiet when offline.",
                    color = VsMuted,
                    fontSize = 11.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = autoFallbackOnline,
                onCheckedChange = onToggleFallback,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = VsAccent,
                    uncheckedTrackColor = VsRaised,
                    uncheckedBorderColor = VsBorder,
                ),
            )
        }
    }
}

@Composable
private fun EdgeSettingsCard(
    settings: EdgeTtsSettings,
    loading: Boolean,
    totalVoices: Int,
    selectedLang: String,
    languages: List<String>,
    onFilterLang: (String) -> Unit,
    onUpdate: (EdgeTtsSettings) -> Unit,
    onRefreshVoices: () -> Unit,
) {
    StudioCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Microsoft Edge TTS", color = VsText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text("$totalVoices neural voices · no API key required", color = VsMuted, fontSize = 11.sp)
            }
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = VsAccentLight,
                )
            } else {
                IconButton(onClick = onRefreshVoices) {
                    Icon(Icons.Rounded.Refresh, "Refresh voices", tint = VsMuted, modifier = Modifier.size(18.dp))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        SliderRow(
            label = "Edge rate",
            valueLabel = EdgeTtsSettings.formatRatePercent(settings.ratePercent),
            value = settings.ratePercent.toFloat(),
            range = EdgeTtsSettings.MIN_RATE_PERCENT.toFloat()..EdgeTtsSettings.MAX_RATE_PERCENT.toFloat(),
            labelWidth = 64.dp,
            onChange = { onUpdate(settings.copy(ratePercent = it.toInt())) },
        )
        SliderRow(
            label = "Edge pitch",
            valueLabel = EdgeTtsSettings.formatPitchHz(settings.pitchHz),
            value = settings.pitchHz.toFloat(),
            range = EdgeTtsSettings.MIN_PITCH_HZ.toFloat()..EdgeTtsSettings.MAX_PITCH_HZ.toFloat(),
            labelWidth = 64.dp,
            onChange = { onUpdate(settings.copy(pitchHz = it.toInt())) },
        )
        Spacer(Modifier.height(8.dp))
        LanguageFilterRow(languages, selectedLang, onFilterLang)
    }
}

@Composable
private fun EistSettingsCard(
    settings: EistTtsSettings,
    usage: EistUsageInfo?,
    usageLoading: Boolean,
    voicesLoading: Boolean,
    totalVoices: Int,
    selectedLang: String,
    languages: List<String>,
    onFilterLang: (String) -> Unit,
    onSaveSettings: (EistTtsSettings) -> Unit,
    onRefreshVoices: () -> Unit,
    onCheckUsage: () -> Unit,
    onOpenSignup: () -> Unit,
) {
    var apiKeyInput by remember(settings.apiKey) { mutableStateOf(settings.apiKey) }
    var showKey by remember { mutableStateOf(false) }

    StudioCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Éist TTS (model eist-1)", color = VsText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text("$totalVoices voices · free personal API key", color = VsMuted, fontSize = 11.sp)
            }
            if (voicesLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = VsAccentLight,
                )
            } else {
                IconButton(onClick = onRefreshVoices) {
                    Icon(Icons.Rounded.Refresh, "Refresh voices", tint = VsMuted, modifier = Modifier.size(18.dp))
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = apiKeyInput,
            onValueChange = {
                apiKeyInput = it
                onSaveSettings(settings.copy(apiKey = it.trim()))
            },
            label = { Text("Éist API key (stored on device only)", fontSize = 12.sp) },
            placeholder = { Text("Paste key from eist.app/text-to-speech", fontSize = 12.sp) },
            singleLine = true,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showKey = !showKey }) {
                    Icon(
                        if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        "Toggle key visibility",
                        tint = VsMuted,
                    )
                }
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = VsText,
                unfocusedTextColor = VsText,
                focusedBorderColor = VsAccent,
                unfocusedBorderColor = VsBorder,
                focusedLabelColor = VsAccentLight,
                unfocusedLabelColor = VsMuted,
                cursorColor = VsAccentLight,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onOpenSignup) {
                Text("Get free key at eist.app", color = VsAccentLight, fontSize = 12.sp)
            }
            TextButton(onClick = onCheckUsage, enabled = !usageLoading) {
                Text(if (usageLoading) "Checking…" else "Check usage", color = VsAccentLight, fontSize = 12.sp)
            }
        }

        if (usage != null) {
            Text(
                String.format(
                    Locale.US,
                    "Today: %.0fs used · %.0fs left of %.0fs",
                    usage.usedSeconds,
                    usage.leftSeconds,
                    usage.limitSeconds,
                ),
                color = VsOk,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(4.dp))
        }

        Text("Audio format", color = VsMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EistAudioFormat.entries.forEach { fmt ->
                val selected = fmt == settings.format
                Surface(
                    modifier = Modifier.clickable { onSaveSettings(settings.copy(format = fmt)) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) VsAccent else VsRaised,
                    border = BorderStroke(1.dp, if (selected) VsAccentLight else VsBorder),
                ) {
                    Text(
                        fmt.displayLabel,
                        color = if (selected) Color.White else VsText,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        LanguageFilterRow(languages, selectedLang, onFilterLang)
    }
}

@Composable
private fun LanguageFilterRow(
    languages: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        languages.forEach { lang ->
            val active = lang.equals(selected, ignoreCase = true)
            Surface(
                modifier = Modifier.clickable { onSelect(lang) },
                shape = RoundedCornerShape(999.dp),
                color = if (active) VsAccent.copy(alpha = 0.25f) else VsRaised,
                border = BorderStroke(1.dp, if (active) VsAccentLight else VsBorder),
            ) {
                Text(
                    if (lang == "All") "All" else lang.uppercase(Locale.ROOT),
                    color = if (active) VsAccentLight else VsMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@Composable
private fun VoiceOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onPreview: () -> Unit,
    onSelect: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) VsAccent.copy(alpha = 0.14f) else VsCard,
        border = BorderStroke(1.dp, if (selected) VsAccentLight else VsBorder),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = VsText,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    color = VsMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = onPreview, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.PlayArrow, "Preview", tint = VsAccentLight, modifier = Modifier.size(18.dp))
            }
            if (selected) {
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(VsAccent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Check, "Selected", tint = Color.White, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    labelWidth: Dp = 64.dp,
    onChange: (Float) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            color = VsMuted,
            fontSize = 11.sp,
            modifier = Modifier.width(labelWidth),
            maxLines = 1,
        )
        Spacer(Modifier.width(8.dp))
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = VsAccentLight,
                activeTrackColor = VsAccent,
                inactiveTrackColor = VsRaised,
            ),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            valueLabel,
            color = VsText,
            fontSize = 11.sp,
            textAlign = TextAlign.End,
            modifier = Modifier.width(46.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun StatusChip(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.16f),
    ) {
        Text(
            label,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun EmptyHintCard(message: String) {
    StudioCard {
        Text(message, color = VsMuted, fontSize = 12.sp)
    }
}

@Composable
private fun StudioCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = VsCard,
        border = BorderStroke(1.dp, VsBorder),
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}
