package app.nectar.calls.matrix

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import app.nectar.R
import app.nectar.core.matrix.calls.ShareStroke
import kotlin.math.max

/**
 * What others draw on the screen you share, over whatever app you're showing.
 * Touches go straight through. Android only allows that after you turn on
 * "Display over other apps"; until then a notification offers it, the first
 * time someone draws in a call. Main thread only.
 */
class SharedDrawings(private val context: Context) : AutoCloseable {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var view: StrokesView? = null
    private var asked = false

    fun show(strokes: List<ShareStroke>, call: String) {
        if (strokes.isEmpty()) return hide()
        if (!Settings.canDrawOverlays(context)) {
            if (!asked) ask(strokes.last().name, call)
            asked = true
            return
        }
        val shown = view ?: StrokesView(context).also {
            try {
                windows.addView(it, layout())
            } catch (_: RuntimeException) {
                return // Android changed its mind; the others still see the drawings.
            }
            view = it
        }
        shown.strokes = strokes
    }

    private fun hide() {
        view?.let(windows::removeView)
        view = null
    }

    override fun close() {
        hide()
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    private fun layout() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // Any less see-through, and Android 12+ keeps touches from what's below.
        alpha = 0.8f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // The whole screen, as it's shared: bars and camera cutout included.
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }
    }

    private fun ask(who: String, call: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Drawing on your screen", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When someone draws on the screen you share, and Nectar can't show it yet."
            },
        )
        val settings = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
        val open = PendingIntent.getActivity(context, 2, settings, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val text = "Tap and allow Nectar to display over other apps, and you'll see it too."
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_nectar)
                .setContentTitle("${who.ifBlank { call.ifBlank { "Someone" } }} is drawing on your screen")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    @SuppressLint("ViewConstructor")
    private class StrokesView(context: Context) : View(context) {
        var strokes: List<ShareStroke> = emptyList()
            set(value) {
                field = value
                invalidate()
            }

        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = 13 * resources.displayMetrics.scaledDensity
        }

        override fun onDraw(canvas: Canvas) {
            line.strokeWidth = max(3 * resources.displayMetrics.density, width / 320f)
            val gap = 8 * resources.displayMetrics.density
            for (stroke in strokes) {
                line.color = OPAQUE or stroke.color
                label.color = line.color
                val x = stroke.points[0] * width
                val y = stroke.points[1] * height
                val path = Path().apply { moveTo(x, y) }
                for (i in stroke.points.indices step 2) path.lineTo(stroke.points[i] * width, stroke.points[i + 1] * height)
                canvas.drawPath(path, line)
                if (stroke.name.isNotEmpty()) canvas.drawText(stroke.name, x + gap, y - gap, label)
            }
        }
    }

    private companion object {
        const val CHANNEL = "calls_drawing"
        const val NOTIFICATION_ID = 0x7ca12
        const val OPAQUE = 0xFF shl 24
    }
}
