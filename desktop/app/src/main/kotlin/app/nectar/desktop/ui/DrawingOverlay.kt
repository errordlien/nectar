package app.nectar.desktop.ui

import app.nectar.core.matrix.calls.ShareStroke
import app.nectar.desktop.calls.ScreenTools
import app.nectar.desktop.calls.SharedThing
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Path2D
import javax.swing.JComponent
import javax.swing.JWindow
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * The drawings, on your real screen: a see-through window exactly over what
 * you share, which clicks fall through unless you're drawing yourself. It's
 * only there while there's something to see. UI thread only.
 *
 * Plain Swing, because Windows draws a see-through Swing window by its pixels,
 * which is what lets the rest of it be nothing at all.
 *
 * @param onDraw a line's number and its next points, as parts of the picture's size
 * @param onShown it came on screen, over whatever was on top
 */
class DrawingOverlay(
    private val thing: SharedThing,
    private val onDraw: (Int, List<Float>) -> Unit,
    private val onShown: () -> Unit,
) : AutoCloseable {
    private var strokes = emptyList<ShareStroke>()
    private var pen = false
    private var closed = false
    private val canvas = Canvas()
    private val window = JWindow().apply {
        background = CLEAR
        focusableWindowState = false
        isAlwaysOnTop = true
        contentPane = canvas
        name = NAME
        // Something to be until it's put in place.
        setSize(16, 16)
    }

    /** Follows a window being moved, and fades old lines. */
    private val timer = Timer(FOLLOW_MS) { update() }

    fun show(strokes: List<ShareStroke>) {
        this.strokes = strokes
        update()
    }

    /** Whether you draw on your screen yourself; clicks then stop reaching what's below. */
    fun setPen(on: Boolean) {
        if (pen == on) return
        pen = on
        canvas.cursor = Cursor.getPredefinedCursor(if (on) Cursor.CROSSHAIR_CURSOR else Cursor.DEFAULT_CURSOR)
        if (window.isVisible) ScreenTools.clickThrough(window, !on)
        update()
    }

    private fun update() {
        if (closed) return
        val wanted = pen || strokes.isNotEmpty()
        if (!wanted) {
            timer.stop()
            window.isVisible = false
            return
        }
        if (!window.isDisplayable) window.pack()
        val placed = ScreenTools.cover(window, thing)
        if (placed && !window.isVisible) {
            // Before it shows: it must never swallow a click by accident.
            ScreenTools.clickThrough(window, !pen)
            window.isVisible = true
            ScreenTools.clickThrough(window, !pen)
            ScreenTools.leaveOutOfCapture(window)
            // Showing it can put it back where Swing thinks it was.
            ScreenTools.cover(window, thing)
            onShown()
        } else if (!placed) {
            window.isVisible = false
        }
        if (!timer.isRunning) timer.start()
        canvas.repaint()
    }

    override fun close() {
        closed = true
        timer.stop()
        window.dispose()
    }

    private inner class Canvas : JComponent() {
        private var line = 0

        init {
            isOpaque = false
            val mouse = object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent) {
                    if (!pen || !SwingUtilities.isLeftMouseButton(e)) return
                    line++
                    draw(e)
                }

                override fun mouseDragged(e: MouseEvent) {
                    if (pen && SwingUtilities.isLeftMouseButton(e)) draw(e)
                }
            }
            addMouseListener(mouse)
            addMouseMotionListener(mouse)
        }

        private fun draw(e: MouseEvent) {
            if (width > 0 && height > 0) onDraw(line, listOf(e.x.toFloat() / width, e.y.toFloat() / height))
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.composite = AlphaComposite.Src
                // Clicks fall through pixels with nothing in them at all.
                g2.color = if (pen) ALMOST_CLEAR else CLEAR
                g2.fillRect(0, 0, width, height)
                g2.composite = AlphaComposite.SrcOver
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                paintStrokes(g2, strokes, width, height, System.nanoTime() / 1_000_000)
            } finally {
                g2.dispose()
            }
        }
    }

    companion object {
        /** Tells the overlay apart from Nectar's other windows. */
        const val NAME = "nectar-drawings"
        private const val FOLLOW_MS = 100
        private const val FADE_FROM_MS = 9_000L
        private const val FADE_MS = 1_000f
        private val CLEAR = Color(0, 0, 0, 0)
        private val ALMOST_CLEAR = Color(0, 0, 0, 1)

        internal fun paintStrokes(g: Graphics2D, strokes: List<ShareStroke>, width: Int, height: Int, now: Long) {
            // As thick, next to the picture, as the others see it.
            g.stroke = BasicStroke(maxOf(3f, width / 320f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 13)
            for (stroke in strokes) {
                val left = 1 - (now - stroke.changedAt - FADE_FROM_MS) / FADE_MS
                g.color = Color(stroke.color shr 16 and 0xFF, stroke.color shr 8 and 0xFF, stroke.color and 0xFF, (left.coerceIn(0f, 1f) * 255).toInt())
                val path = Path2D.Float()
                val (x, y) = stroke.points[0] * width to stroke.points[1] * height
                path.moveTo(x, y)
                for (i in stroke.points.indices step 2) path.lineTo(stroke.points[i] * width, stroke.points[i + 1] * height)
                g.draw(path)
                if (stroke.name.isNotEmpty()) g.drawString(stroke.name, x + 10, y - 10)
            }
        }
    }
}
