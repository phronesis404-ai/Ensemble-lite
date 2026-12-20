/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.local.LocalLibraryBridge
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.preferences.LocalFilesPref
import com.music.spotui.ui.theme.tone

/**
 * First-class in-app source card for device Local Files, matching streaming catalog tracks by
 * title, artist, album, duration, and audio quality metadata without copying or altering files.
 * Mirrors [ObsidianInAppSourceCard] inside Settings → Sources for both Classic and Immersive looks.
 */
@Composable
internal fun LocalFilesInAppSourceCard(
    look: SourceLook,
    onOpenLocalFiles: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val hasPerm = remember(LocalLibraryBridge.version) { LocalMusic.hasPermission(ctx) }
    val enabled = LocalLibraryBridge.matchEnabled
    val alwaysPrefer = LocalLibraryBridge.preferLocalAlways
    val preferBetter = LocalLibraryBridge.preferLocalWhenBetter
    val count = LocalLibraryBridge.indexedCount
    val lossless = LocalLibraryBridge.losslessCount
    val showInLib = LocalFilesPref.shown

    val statusText = when {
        !hasPerm -> "Audio permission needed to index offline files"
        !enabled -> "Disabled · enable to match tracks by metadata"
        count == 0 -> "No offline tracks indexed yet · tap Rescan"
        lossless > 0 -> "$count tracks indexed · $lossless lossless"
        else -> "$count tracks indexed · matched by title, artist & duration"
    }

    val accentTint = Color(0xFF10B981)
    val cardTint = lerp(tone(0xFF1D1D22), accentTint, 0.08f)

    Surface(
        color = cardTint,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.75.dp, accentTint.copy(alpha = 0.24f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Offline · Built-in Source",
                        color = look.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        statusText,
                        color = look.muted,
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { LocalLibraryBridge.setMatchEnabled(ctx, it) },
                )
            }

            if (enabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            "Always prefer offline matches",
                            color = look.text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "Plays matched offline files ahead of Obsidian & streaming.",
                            color = look.muted,
                            fontSize = 11.sp,
                        )
                    }
                    Switch(
                        checked = alwaysPrefer,
                        onCheckedChange = { LocalLibraryBridge.setPreferLocalAlways(ctx, it) },
                    )
                }

                if (!alwaysPrefer) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                "Prefer offline when higher quality",
                                color = look.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "Auto-switches when your file beats streaming fidelity.",
                                color = look.muted,
                                fontSize = 11.sp,
                            )
                        }
                        Switch(
                            checked = preferBetter,
                            onCheckedChange = { LocalLibraryBridge.setPreferLocalWhenBetter(ctx, it) },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        "Show in Library",
                        color = look.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        "Pins Offline beside Liked Songs in your Library.",
                        color = look.muted,
                        fontSize = 11.sp,
                    )
                }
                Switch(
                    checked = showInLib,
                    onCheckedChange = { LocalFilesPref.set(ctx, it) },
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(
                    onClick = onOpenLocalFiles,
                    border = BorderStroke(1.dp, accentTint.copy(alpha = 0.45f)),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (hasPerm) "Open Offline" else "Grant access", color = look.accent, fontSize = 13.sp)
                }
                if (hasPerm) {
                    OutlinedButton(
                        onClick = {
                            LocalLibraryBridge.rescanNow(ctx)
                            Toast.makeText(ctx, "Rescanning offline songs…", Toast.LENGTH_SHORT).show()
                        },
                        border = BorderStroke(1.dp, look.muted.copy(alpha = 0.35f)),
                    ) {
                        Text("Rescan", color = look.text, fontSize = 13.sp)
                    }
                }
                if (enabled && alwaysPrefer && hasPerm) {
                    Text(
                        "Primary",
                        color = accentTint,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.CenterVertically)
                            .clip(RoundedCornerShape(8.dp))
                            .background(accentTint.copy(alpha = 0.14f))
                            .border(0.75.dp, accentTint.copy(alpha = 0.32f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}
