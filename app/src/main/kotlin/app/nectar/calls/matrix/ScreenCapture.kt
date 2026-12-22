package app.nectar.calls.matrix

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Turns the shared screen (or app) into JPEG frames for the call page, which
 * turns them back into video; see CallPage.SCREEN_SHARE for why.
 *
 * Only the newest picture is ever sent, and only once the page has dealt with
 * the one before, so a slow phone shares fewer frames rather than late ones.
 *
 * @param onFrame called on the main thread
 * @param onStopped the user stopped sharing from Android's own controls. Main thread; not after [stop].
 */
class ScreenCapture(
    private val context: Context,
    private val projection: MediaProjection,
    private val onFrame: (ByteArray) -> Unit,
    private val onStopped: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("nectar-screen").apply { start() }
    private val worker = Handler(thread.looper)

    // Everything below belongs to the worker thread, once started.
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var latest: Image? = null
    private var pageReady = true
    private var lastSent = 0L
    private val sendLater = Runnable(::sendIfDue)
    @Volatile private var stopped = false

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (stopped) return
            release()
            main.post(onStopped)
        }

        // Android 14+: the size of what's shared, which may be one app's window.
        override fun onCapturedContentResize(width: Int, height: Int) = resize(width, height)
    }

    private val rotation = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            val (width, height) = screenSize()
            worker.post { resize(width, height) }
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    /** The size of the first frames. */
    fun start(): Pair<Int, Int> {
        val (screenWidth, screenHeight) = screenSize()
        val (width, height) = fit(screenWidth, screenHeight)
        projection.registerCallback(callback, worker)
        val first = newReader(width, height)
        reader = first
        display = projection.createVirtualDisplay(
            "Nectar screen sharing",
            width,
            height,
            context.resources.configuration.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            first.surface,
            null,
            worker,
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) context.registerComponentCallbacks(rotation)
        return width to height
    }

    /** The page has shown the last frame. */
    fun acknowledge() {
        worker.post {
            pageReady = true
            sendIfDue()
        }
    }

    fun stop() {
        if (stopped) return
        worker.post {
            release()
            projection.stop()
        }
    }

    private fun release() {
        if (stopped) return
        stopped = true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) context.unregisterComponentCallbacks(rotation)
        worker.removeCallbacks(sendLater)
        display?.release()
        latest?.close()
        latest = null
        reader?.close()
        thread.quitSafely()
    }

    private fun newReader(width: Int, height: Int): ImageReader =
        // Three: one held, one being drawn, one spare.
        ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ source ->
                if (source !== reader) return@setOnImageAvailableListener
                val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                latest?.close()
                latest = image
                sendIfDue()
            }, worker)
        }

    private fun resize(contentWidth: Int, contentHeight: Int) {
        val old = reader ?: return
        if (stopped || contentWidth <= 0 || contentHeight <= 0) return
        val (width, height) = fit(contentWidth, contentHeight)
        if (width == old.width && height == old.height) return
        latest?.close()
        latest = null
        val new = newReader(width, height)
        reader = new
        // Android 14 allows one virtual display per consent, so this one changes shape.
        display?.resize(width, height, context.resources.configuration.densityDpi)
        display?.surface = new.surface
        old.close()
    }

    private fun sendIfDue() {
        if (stopped || !pageReady) return
        val image = latest ?: return
        val wait = lastSent + FRAME_MS - SystemClock.elapsedRealtime()
        if (wait > 0) {
            worker.removeCallbacks(sendLater)
            worker.postDelayed(sendLater, wait)
            return
        }
        latest = null
        lastSent = SystemClock.elapsedRealtime()
        pageReady = false
        val jpeg = image.use(::encode)
        main.post { if (!stopped) onFrame(jpeg) }
    }

    private fun encode(image: Image): ByteArray {
        val plane = image.planes[0]
        // Rows can be padded; the bitmap has to be as wide as a padded row.
        val stride = plane.rowStride / plane.pixelStride
        val padded = Bitmap.createBitmap(stride, image.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        val bitmap = if (stride == image.width) padded else Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        return ByteArrayOutputStream(256 * 1024).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            bitmap.recycle()
            padded.recycle()
            out.toByteArray()
        }
    }

    private fun screenSize(): Pair<Int, Int> {
        val windows = context.getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windows.maximumWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windows.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    internal companion object {
        /** Up to 15 frames a second. */
        private const val FRAME_MS = 66L
        private const val JPEG_QUALITY = 80

        /** Sharp enough to read text, small enough to keep up. */
        private const val MAX_SIDE = 1600

        /** Scales down to [MAX_SIDE]; video needs even sizes. */
        fun fit(width: Int, height: Int): Pair<Int, Int> {
            val scale = (MAX_SIDE.toDouble() / max(width, height)).coerceAtMost(1.0)
            fun even(side: Int) = max(2, (side * scale).roundToInt() / 2 * 2)
            return even(width) to even(height)
        }
    }
}
