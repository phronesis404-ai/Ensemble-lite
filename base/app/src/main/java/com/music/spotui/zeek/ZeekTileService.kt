/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.myspoti.MainActivity
import app.myspoti.engine.R

/**
 * Android Quick Settings tile for one-tap access to Zeek DJ from the notification shade.
 */
class ZeekTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(AppLaunchBridge.EXTRA_DEST, AppLaunchBridge.DEST_ZEEK)
            putExtra(AppLaunchBridge.EXTRA_START_DJ, !ZeekSetStore.active.value)
        }
        AppLaunchBridge.request(AppLaunchBridge.DEST_ZEEK, startDj = !ZeekSetStore.active.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this,
                404,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val active = ZeekSetStore.active.value
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Zeek DJ"
        tile.subtitle = if (active) {
            CustomVibeStore.activeCustomVibe()?.displayName ?: ZeekSetStore.vibe.value.displayName
        } else {
            ZeekTimeAware.shortLabel()
        }
        tile.icon = Icon.createWithResource(this, R.drawable.msp_ic_notification)
        tile.updateTile()
    }
}
