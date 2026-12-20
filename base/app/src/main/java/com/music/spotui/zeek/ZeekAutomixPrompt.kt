/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.music.spotui.automix.AutoMix
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog

/**
 * One-time first-open recommendation inside DJ Mode encouraging the user to enable AutoMix
 * for beat-matched, seamless DJ transitions between tracks.
 */
object ZeekAutomixPrompt {
    private const val PREFS = "zeek_dj_prompts"
    private const val KEY_SHOWN = "automix_recommended_shown"

    /** Pure decision helper for unit tests. */
    internal fun shouldShow(alreadyShown: Boolean, automixEnabled: Boolean): Boolean =
        !alreadyShown && !automixEnabled

    fun checkAndConsume(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val shown = prefs.getBoolean(KEY_SHOWN, false)
        val automixOn = AutoMix.on
        if (!shouldShow(shown, automixOn)) {
            if (!shown && automixOn) {
                prefs.edit().putBoolean(KEY_SHOWN, true).apply()
            }
            return false
        }
        prefs.edit().putBoolean(KEY_SHOWN, true).apply()
        return true
    }

    fun enableAutomix() {
        AutoMix.set(true)
    }
}

@Composable
internal fun ZeekAutomixRecommendationDialog(
    immersive: Boolean,
    onDismiss: () -> Unit,
    onEnable: () -> Unit,
) {
    val title = "Enable AutoMix for DJ Mode?"
    val body = "AutoMix analyzes tempo, key, and energy so Zeek transitions seamlessly between tracks with beat-matched blends instead of hard cuts."
    if (immersive) {
        ImmersiveAlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title, fontWeight = FontWeight.Bold) },
            text = { Text(body, style = Immersive.Subhead) },
            confirmButton = {
                TextButton(onClick = onEnable) {
                    Text("Enable AutoMix", color = Immersive.Accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("Not now", color = Immersive.TextSecondary)
                }
            },
        )
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = DjSurface,
            titleContentColor = DjText,
            textContentColor = DjMuted,
            title = { Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp) },
            text = { Text(body, fontSize = 13.sp, lineHeight = 19.sp, color = DjMuted) },
            confirmButton = {
                TextButton(onClick = onEnable) {
                    Text("Enable AutoMix", color = DjAccentLight, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("Not now", color = Color(0xFFB3B3B3))
                }
            },
        )
    }
}
