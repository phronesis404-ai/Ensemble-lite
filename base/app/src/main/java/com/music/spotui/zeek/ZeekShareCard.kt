/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Generates a shareable 1080x1920 Zeek DJ session recap card featuring the vibe, BPM/energy curve
 * sparkline, and top tracks played/queued. Shared via FileProvider (`cache/shared/`).
 */
object ZeekShareCard {
    private const val W = 1080
    private const val H = 1920

    data class SessionTrack(val title: String, val artist: String, val bpm: Int? = null)

    suspend fun share(
        context: Context,
        vibeName: String,
        bpmPoints: List<Double>,
        tracks: List<SessionTrack>,
        totalCount: Int,
        chooserTitle: String = "Share Zeek session",
    ) {
        val file = withContext(Dispatchers.IO) {
            runCatching {
                val bmp = render(vibeName, bpmPoints, tracks, totalCount)
                try {
                    val dir = File(context.cacheDir, "shared").apply { mkdirs() }
                    File(dir, "zeek_session_card.png").also { out ->
                        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                } finally {
                    bmp.recycle()
                }
            }.getOrNull()
        } ?: return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, chooserTitle).apply {
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    private fun render(
        vibeName: String,
        bpmPoints: List<Double>,
        tracks: List<SessionTrack>,
        totalCount: Int,
    ): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Deep violet-black studio gradient
        paint.shader = LinearGradient(
            0f, 0f, 0f, H.toFloat(),
            intArrayOf(Color.rgb(26, 17, 46), Color.rgb(11, 9, 16), Color.rgb(8, 7, 12)),
            null,
            Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), paint)
        paint.shader = null

        // Subtle radial glow
        paint.color = Color.argb(46, 155, 107, 255)
        c.drawCircle(W * 0.5f, 340f, 360f, paint)

        // Header badge
        paint.color = Color.rgb(195, 166, 255)
        paint.textSize = 36f
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0.14f
        c.drawText("ZEEK DJ SESSION", 84f, 150f, paint)
        paint.letterSpacing = 0f

        // Vibe Title
        paint.color = Color.WHITE
        paint.textSize = 96f
        c.drawText(vibeName.take(18), 84f, 265f, paint)

        val bpmLabel = if (bpmPoints.isNotEmpty()) {
            val lo = bpmPoints.minOrNull()?.toInt() ?: 0
            val hi = bpmPoints.maxOrNull()?.toInt() ?: 0
            if (lo == hi) "$lo BPM" else "$lo–$hi BPM"
        } else "Dynamic flow"
        paint.color = Color.rgb(174, 166, 194)
        paint.textSize = 40f
        paint.typeface = Typeface.DEFAULT
        c.drawText("$totalCount tracks · $bpmLabel", 84f, 330f, paint)

        // BPM / Energy curve card
        val curveCard = RectF(84f, 405f, W - 84f, 760f)
        paint.color = Color.rgb(20, 17, 30)
        c.drawRoundRect(curveCard, 36f, 36f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = Color.argb(120, 155, 107, 255)
        c.drawRoundRect(curveCard, 36f, 36f, paint)
        paint.style = Paint.Style.FILL

        val pts = bpmPoints.takeIf { it.size >= 2 } ?: listOf(96.0, 108.0, 114.0, 122.0, 126.0, 120.0)
        val minV = (pts.minOrNull() ?: 80.0) - 8.0
        val maxV = ((pts.maxOrNull() ?: 130.0) + 8.0).coerceAtLeast(minV + 10.0)
        val left = curveCard.left + 64f
        val right = curveCard.right - 64f
        val top = curveCard.top + 86f
        val bottom = curveCard.bottom - 76f
        val linePath = Path()
        val areaPath = Path()
        pts.forEachIndexed { idx, value ->
            val x = left + (right - left) * (idx.toFloat() / (pts.size - 1).coerceAtLeast(1))
            val norm = ((value - minV) / (maxV - minV)).toFloat().coerceIn(0f, 1f)
            val y = bottom - norm * (bottom - top)
            if (idx == 0) {
                linePath.moveTo(x, y)
                areaPath.moveTo(x, bottom)
                areaPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                areaPath.lineTo(x, y)
            }
        }
        areaPath.lineTo(right, bottom)
        areaPath.close()

        paint.shader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(Color.argb(115, 155, 107, 255), Color.argb(10, 155, 107, 255)),
            null,
            Shader.TileMode.CLAMP,
        )
        c.drawPath(areaPath, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 7f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = Color.rgb(195, 166, 255)
        c.drawPath(linePath, paint)
        paint.style = Paint.Style.FILL

        paint.color = Color.rgb(160, 152, 180)
        paint.textSize = 28f
        c.drawText("FLOW ARC", left, curveCard.top + 52f, paint)

        // Tracklist card
        val listTop = 830f
        paint.color = Color.rgb(195, 166, 255)
        paint.textSize = 30f
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        c.drawText("HIGHLIGHTS", 84f, listTop, paint)

        var y = listTop + 76f
        tracks.take(7).forEachIndexed { idx, track ->
            paint.color = Color.rgb(126, 98, 200)
            paint.textSize = 38f
            paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            c.drawText("%02d".format(idx + 1), 84f, y, paint)

            paint.color = Color.WHITE
            paint.textSize = 42f
            c.drawText(track.title.take(28), 160f, y - 4f, paint)

            paint.color = Color.rgb(164, 156, 184)
            paint.textSize = 32f
            paint.typeface = Typeface.DEFAULT
            val meta = track.artist.take(30) + (track.bpm?.let { " · $it BPM" } ?: "")
            c.drawText(meta, 160f, y + 38f, paint)
            y += 126f
        }

        // Footer wordmark
        paint.color = Color.argb(190, 255, 255, 255)
        paint.textSize = 40f
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        paint.textAlign = Paint.Align.CENTER
        paint.letterSpacing = 0.12f
        c.drawText("Ensemble · Zeek DJ", W / 2f, H - 110f, paint)
        return out
    }
}
