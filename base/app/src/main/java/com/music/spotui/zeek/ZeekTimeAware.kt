/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.myspoti.automix.DjVibe
import java.util.Calendar

/**
 * Local-clock time-of-day vibe suggestion for the Home Zeek shortcut chip.
 * Purely on-device; never sends location or schedule data anywhere.
 */
object ZeekTimeAware {
    private const val PREFS = "zeek_time_aware"
    private const val KEY_ENABLED = "enabled"

    private var prefs: android.content.SharedPreferences? = null
    val enabled = mutableStateOf(true)

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        enabled.value = prefs?.getBoolean(KEY_ENABLED, true) ?: true
    }

    fun setEnabled(value: Boolean) {
        enabled.value = value
        prefs?.edit()?.putBoolean(KEY_ENABLED, value)?.apply()
    }

    fun suggestedVibe(hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): DjVibe = when (hourOfDay) {
        in 5..10 -> DjVibe.ASCEND
        in 11..16 -> DjVibe.PARTY
        in 17..20 -> DjVibe.WORKOUT
        in 21..23 -> DjVibe.NIGHT_DRIVE
        else -> DjVibe.CHILL
    }

    fun shortLabel(hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): String = when (hourOfDay) {
        in 5..10 -> "Morning · Ascend"
        in 11..16 -> "Afternoon · Vibe"
        in 17..20 -> "Evening · Workout"
        in 21..23 -> "Night Drive"
        else -> "Late · Chill"
    }
}
