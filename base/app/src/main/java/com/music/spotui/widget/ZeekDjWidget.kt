/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.myspoti.MainActivity
import app.myspoti.engine.R
import com.music.spotui.zeek.AppLaunchBridge
import com.music.spotui.zeek.CustomVibeStore
import com.music.spotui.zeek.ZeekSetStore
import com.music.spotui.zeek.ZeekTimeAware

/**
 * Compact 2x1 home-screen widget showing Zeek DJ status and launching your active or suggested vibe.
 */
class ZeekDjWidget : AppWidgetProvider() {
    companion object {
        /** Triggers an immediate widget refresh whenever Zeek DJ active state or vibe changes. */
        fun refresh(context: Context) {
            runCatching {
                val app = context.applicationContext
                val mgr = AppWidgetManager.getInstance(app) ?: return
                val ids = mgr.getAppWidgetIds(ComponentName(app, ZeekDjWidget::class.java))
                if (ids.isEmpty()) return
                val intent = Intent(app, ZeekDjWidget::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                }
                app.sendBroadcast(intent)
            }
        }
    }
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val active = ZeekSetStore.active.value
        val subtitle = if (active) {
            "On · ${CustomVibeStore.activeCustomVibe()?.displayName ?: ZeekSetStore.vibe.value.displayName}"
        } else {
            ZeekTimeAware.shortLabel()
        }
        val launch = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(AppLaunchBridge.EXTRA_DEST, AppLaunchBridge.DEST_ZEEK)
            putExtra(AppLaunchBridge.EXTRA_START_DJ, !active)
        }
        val pending = PendingIntent.getActivity(
            context,
            51,
            launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        ids.forEach { id ->
            val views = RemoteViews(context.packageName, R.layout.widget_zeek_dj).apply {
                setTextViewText(R.id.zeek_widget_subtitle, subtitle)
                setOnClickPendingIntent(R.id.zeek_widget_root, pending)
            }
            manager.updateAppWidget(id, views)
        }
    }
}
