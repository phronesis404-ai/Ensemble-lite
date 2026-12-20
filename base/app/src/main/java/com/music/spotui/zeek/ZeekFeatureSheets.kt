/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.automix.DjVibeSpec
import app.myspoti.automix.ZeekFeedback
import com.music.spotui.data.local.ListenHistory

private val FsBg = Color(0xFF14111D)
private val FsRaised = Color(0xFF1E192B)
private val FsText = Color(0xFFF5F3F9)
private val FsMuted = Color(0xFFA7A0B8)
private val FsAccent = Color(0xFF9B6BFF)
private val FsAccentLight = Color(0xFFC8AEFF)

/**
 * Dialog for creating or deleting a custom Zeek vibe curve (start/end BPM & energy, discovery bias, focus genres).
 */
@Composable
fun CustomVibeBuilderDialog(
    initial: DjVibeSpec? = null,
    onDismiss: () -> Unit,
    onSave: (DjVibeSpec) -> Unit,
    onDelete: ((String) -> Unit)? = null,
) {
    var name by remember { mutableStateOf(initial?.displayName.orEmpty()) }
    var startBpm by remember { mutableFloatStateOf((initial?.startBpm ?: 100.0).toFloat()) }
    var targetBpm by remember { mutableFloatStateOf((initial?.targetBpm ?: 128.0).toFloat()) }
    var startEnergy by remember { mutableFloatStateOf((initial?.startEnergy ?: 0.35).toFloat()) }
    var targetEnergy by remember { mutableFloatStateOf((initial?.targetEnergy ?: 0.80).toFloat()) }
    var bias by remember { mutableFloatStateOf((initial?.discoveryBias ?: 0.0).toFloat()) }
    var genres by remember { mutableStateOf(initial?.focusGenres?.joinToString(", ").orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FsBg,
        title = { Text(if (initial == null) "New custom vibe" else "Edit custom vibe", color = FsText, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(28) },
                    label = { Text("Vibe name") },
                    placeholder = { Text("Late Studio") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                CurveSliderRow("Start BPM", "${startBpm.toInt()} BPM", startBpm, 65f..185f) { startBpm = it }
                CurveSliderRow("Target BPM", "${targetBpm.toInt()} BPM", targetBpm, 65f..185f) { targetBpm = it }
                CurveSliderRow("Start energy", "${(startEnergy * 100).toInt()}%", startEnergy, 0.05f..1f) { startEnergy = it }
                CurveSliderRow("Target energy", "${(targetEnergy * 100).toInt()}%", targetEnergy, 0.05f..1f) { targetEnergy = it }
                CurveSliderRow(
                    "Discovery",
                    when {
                        bias <= -0.15f -> "Familiar"
                        bias >= 0.15f -> "Obscure"
                        else -> "Balanced"
                    },
                    bias,
                    -0.5f..0.5f,
                ) { bias = it }
                OutlinedTextField(
                    value = genres,
                    onValueChange = { genres = it.take(96) },
                    label = { Text("Focus genres (optional)") },
                    placeholder = { Text("synthwave, indie, funk") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val saved = CustomVibeStore.save(
                        name = name.ifBlank { "Custom Vibe" },
                        startBpm = startBpm.toDouble(),
                        targetBpm = targetBpm.toDouble(),
                        startEnergy = startEnergy.toDouble(),
                        targetEnergy = targetEnergy.toDouble(),
                        discoveryBias = bias.toDouble(),
                        focusGenresCsv = genres,
                        existingId = initial?.id,
                    )
                    onSave(saved)
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = FsAccent),
                shape = CircleShape,
            ) { Text("Save", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            Row {
                if (initial != null && onDelete != null) {
                    TextButton(onClick = { onDelete(initial.id); onDismiss() }) {
                        Text("Delete", color = Color(0xFFF87171))
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel", color = FsMuted) }
            }
        },
    )
}

@Composable
private fun CurveSliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(label, color = FsMuted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(valueLabel, color = FsAccentLight, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(thumbColor = FsAccent, activeTrackColor = FsAccent),
        )
    }
}

/**
 * Taste History manager: inspect and remove individual liked/disliked tracks or reset history.
 */
@Composable
fun ZeekTasteManagerDialog(
    feedback: ZeekFeedback,
    onRemove: (trackId: String, liked: Boolean) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val labelMap = remember(feedback) {
        val map = mutableMapOf<String, String>()
        ListenHistory.all().forEach { listen ->
            val id = when {
                listen.key.startsWith("spotify:track:") -> listen.key.removePrefix("spotify:track:").substringBefore('|')
                else -> listen.key
            }
            if (id.isNotBlank() && listen.title.isNotBlank()) {
                map[id] = if (listen.artist.isNotBlank()) "${listen.title} · ${listen.artist}" else listen.title
            }
        }
        map
    }
    val items = remember(feedback) {
        feedback.likedTracks.map { it to true } + feedback.dislikedTracks.map { it to false }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FsBg,
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Zeek Taste History", color = FsText, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("${items.size}", color = FsAccentLight, fontSize = 13.sp)
            }
        },
        text = {
            if (items.isEmpty()) {
                Text("No liked or disliked tracks saved yet.", color = FsMuted, fontSize = 13.sp)
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(items, key = { "${it.second}_${it.first}" }) { (id, liked) ->
                        Surface(
                            color = FsRaised,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(0.5.dp, Color(0xFF2E2740)),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (liked) Icons.Rounded.ThumbUp else Icons.Rounded.ThumbDown,
                                    contentDescription = null,
                                    tint = if (liked) Color(0xFF4ADE80) else Color(0xFFF87171),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    labelMap[id] ?: "Track $id",
                                    color = FsText,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                                )
                                IconButton(onClick = { onRemove(id, liked) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Remove", tint = FsMuted, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done", color = FsAccentLight, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            if (items.isNotEmpty()) {
                TextButton(onClick = { onClearAll(); onDismiss() }) {
                    Text("Clear all", color = Color(0xFFF87171))
                }
            }
        },
    )
}

/** Short scannable pills summarizing why Zeek picked an upcoming track. */
internal fun compactReasonTags(reasons: List<String>): List<String> = buildList {
    for (reason in reasons) {
        val lower = reason.lowercase()
        val tag = when {
            "deeper cut" in lower -> "Deep cut"
            "focus genre" in lower -> "Focus genre"
            "liked this track" in lower -> "Liked"
            "harmonically compatible" in lower -> "Harmonic"
            "moves toward" in lower && "tempo" in lower -> "Curve fit"
            "tempo sits close" in lower -> "Tempo match"
            "artist connection" in lower -> "Seed match"
            "shares a genre" in lower -> "Genre fit"
            "same album" in lower -> "Same album"
            else -> null
        }
        if (tag != null && tag !in this) add(tag)
        if (size >= 2) break
    }
}
