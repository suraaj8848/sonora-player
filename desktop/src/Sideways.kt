package app.sonora.player

import java.awt.AWTEvent
import java.awt.Component
import java.awt.EventQueue
import java.awt.MouseInfo
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import javax.swing.SwingUtilities
import kotlin.math.abs

/**
 * Two fingers to the left or right, or a wheel that tilts. Java does not know this movement: on Linux it arrives as mouse
 * buttons 4 and 5, on Windows not at all, so `win.rs` catches it. Here it becomes a turn of the wheel with Shift,
 * which is how the screens scroll a row of covers.
 */
object Sideways {
    fun listen(window: Window) {
        this.window = window
        if (windows) return
        Toolkit.getDefaultToolkit().addAWTEventListener({ e ->
            // The real side buttons of a mouse are 6 and 7 here.
            if (e is MouseEvent && e.id == MouseEvent.MOUSE_PRESSED && (e.button == 4 || e.button == 5)) turn(e.component, e.x, e.y, if (e.button == 4) -1.0 else 1.0)
        }, AWTEvent.MOUSE_EVENT_MASK)
    }

    private var window: Window? = null

    /** A turn of the wheel moves a page about this many pixels. */
    private const val TURN = 100.0
    private var way = 0.0 to 0.0
    private var asked = false
    /** From a touchpad of Windows, in pixels. Everything that comes before the screen has time for it is done in one go. */
    @Synchronized fun slid(x: Double, y: Double) {
        way = way.first + x to way.second + y
        if (asked) return
        asked = true
        EventQueue.invokeLater { val (a, b) = synchronized(this) { asked = false; way.also { way = 0.0 to 0.0 } }; if (a != 0.0) here(-a / TURN, true); if (b != 0.0) here(-b / TURN, false) }
    }

    /** From Windows, in turns of the wheel. Touchpads send small parts of one. */
    fun moved(turns: Double) = EventQueue.invokeLater { here(turns, true) }

    private fun here(turns: Double, side: Boolean) {
        val w = window?.takeIf { it.isShowing } ?: return
        val p = MouseInfo.getPointerInfo()?.location ?: return
        SwingUtilities.convertPointFromScreen(p, w)
        val at = SwingUtilities.getDeepestComponentAt(w, p.x, p.y) ?: return
        val q = SwingUtilities.convertPoint(w, p, at)
        turn(at, q.x, q.y, turns, side)
    }

    private fun turn(c: Component, x: Int, y: Int, turns: Double, side: Boolean = true) {
        Toolkit.getDefaultToolkit().systemEventQueue.postEvent(MouseWheelEvent(c, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(), if (side) InputEvent.SHIFT_DOWN_MASK else 0, x, y, 0, 0, 0, false,
            MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, turns.toInt(), turns))
    }

    private var across = false
    private var last = 0L
    /** Fingers never move quite straight. The direction a swipe began with counts until they rest. */
    fun astray(x: Float, y: Float, now: Long): Boolean {
        val side = abs(x) > abs(y)
        if (now - last > 180) across = side
        if (side != across) return true
        last = now
        return false
    }
}
