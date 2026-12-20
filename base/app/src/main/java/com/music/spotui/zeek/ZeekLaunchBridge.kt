/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import androidx.navigation.NavController
import app.myspoti.MainActivity
import app.myspoti.engine.R
import com.music.spotui.ui.navigation.Routes
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Coordinates safe external navigation into Zeek, Liked Songs, and Search from launcher shortcuts,
 * widgets, and Quick Settings tiles — always keeping [Routes.Home] at the root of the back stack.
 */
object AppLaunchBridge {
    const val DEST_ZEEK = "zeek"
    const val DEST_LIKED = "liked"
    const val DEST_SEARCH = "search"
    const val EXTRA_DEST = "ensemble_shortcut_dest"
    const val EXTRA_START_DJ = "ensemble_start_dj"

    val pendingDestination = MutableStateFlow<String?>(null)
    val pendingStartDj = MutableStateFlow(false)

    fun request(dest: String?, startDj: Boolean = false) {
        if (startDj) pendingStartDj.value = true
        if (!dest.isNullOrBlank()) pendingDestination.value = dest
    }

    /** Registers dynamic launcher shortcuts using the active package ID (works for dev and Mix Lab). */
    fun registerShortcuts(context: Context) {
        runCatching {
            val app = context.applicationContext
            val manager = app.getSystemService(ShortcutManager::class.java) ?: return
            fun buildIntent(dest: String, startDj: Boolean = false) =
                Intent(app, MainActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    putExtra(EXTRA_DEST, dest)
                    if (startDj) putExtra(EXTRA_START_DJ, true)
                }
            val list = listOf(
                ShortcutInfo.Builder(app, "start_zeek_dj")
                    .setShortLabel(app.getString(R.string.shortcut_zeek_short))
                    .setLongLabel(app.getString(R.string.shortcut_zeek_long))
                    .setIcon(Icon.createWithResource(app, R.drawable.zeek_dj_logo))
                    .setIntent(buildIntent(DEST_ZEEK, startDj = true))
                    .build(),
                ShortcutInfo.Builder(app, "open_liked")
                    .setShortLabel(app.getString(R.string.shortcut_liked_short))
                    .setLongLabel(app.getString(R.string.shortcut_liked_long))
                    .setIcon(Icon.createWithResource(app, R.drawable.ic_home_filled))
                    .setIntent(buildIntent(DEST_LIKED))
                    .build(),
                ShortcutInfo.Builder(app, "open_search")
                    .setShortLabel(app.getString(R.string.shortcut_search_short))
                    .setLongLabel(app.getString(R.string.shortcut_search_long))
                    .setIcon(Icon.createWithResource(app, R.drawable.ic_search_big))
                    .setIntent(buildIntent(DEST_SEARCH))
                    .build(),
            )
            manager.dynamicShortcuts = list
        }
    }

    /** Pops back to the previous page, or safely lands on Home when no prior entry exists. */
    fun exitZeekSafely(navController: NavController) {
        if (!navController.popBackStack()) {
            navController.navigate(Routes.Home.route) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
        }
    }
}
