package app.sonora.player

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities

/** Two ways to enlarge, as in a browser. Ctrl with + or - or with the wheel changes the size of everything in steps. Two fingers on the touchpad are a magnifying glass. */
val lens = Lens()

/** Names the size once the steps are over. */
private val rest = javax.swing.Timer(350) {
    Messages.show(if (Zoom.percent == 100) "Normal size" else "Size ${Zoom.percent}%. Ctrl+0 brings back the normal size.")
}.apply { isRepeats = false }

/** True when the key was meant for the size. The + sits on different keys, with and without Shift. */
fun Zoom.key(e: KeyEvent): Boolean {
    if (e.type != KeyEventType.KeyDown || !e.isCtrlPressed || e.isAltPressed) return false
    when (e.key) {
        Key.Equals, Key.Plus, Key.NumPadAdd -> larger()
        Key.Minus, Key.NumPadSubtract -> smaller()
        Key.Zero, Key.NumPad0 -> { lens.reset(); to(100) }
        else -> return false
    }
    rest.restart()
    return true
}

/** Some wheels turn in tiny parts. A step comes after a whole turn, so the layout changes once and not a hundred times. */
private var turned = 0f
fun Zoom.wheel(turns: Float) {
    if (!turns.isFinite()) return
    if (turned * turns < 0) turned = 0f
    turned += turns
    if (kotlin.math.abs(turned) < .99f) return
    if (turned < 0) larger() else smaller()
    turned = 0f
    rest.restart()
}

/** The pointer rests while two fingers move, so it is the place they mean. */
private var pointer: Offset? = null
private var room = IntSize.Zero
private val spot get() = pointer ?: Offset(room.width / 2f, room.height / 2f)
private var before = 1f

/** Two fingers on the touchpad. `scale` compares their distance with the one they started at. */
fun Lens.pinch(phase: Pinch.Phase, m: Pinch.Move) = when (phase) {
    Pinch.Phase.BEGIN -> { stop(); before = scale }
    // The fingers may wander while they pinch, and the view comes along.
    Pinch.Phase.MOVE -> { zoomTo(spot, before * m.scale.toFloat()); pan(Offset(m.x.toFloat(), m.y.toFloat())); Unit }
    Pinch.Phase.END -> rest()
}

/** The same from Windows, which counts a pinch in parts of a turn of the wheel. */
private val settle = javax.swing.Timer(160) { lens.rest() }.apply { isRepeats = false }
fun Lens.pinched(turns: Double) { zoom(spot, kotlin.math.exp(turns).toFloat(), soft = true); settle.restart() }

/** One turn of the wheel moves the enlarged view this far. */
private val NOTCH = 100.dp

@Composable
fun Zoomed(top: androidx.compose.ui.unit.Dp = 0.dp, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    val step = with(d) { NOTCH.toPx() }
    Box(Modifier.onSizeChanged { room = it }.pointerInput(step) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                val c = e.changes.first()
                if (e.type == PointerEventType.Exit) continue
                pointer = c.position
                if (e.type != PointerEventType.Scroll) continue
                val by = e.changes.fold(Offset.Zero) { sum, it -> sum + it.scrollDelta }
                val done = when {
                    e.keyboardModifiers.isCtrlPressed -> { Zoom.wheel(by.y); true }
                    // At its edge the enlarged view lets the page scroll on.
                    lens.pan(-by * step, soft = true) != Offset.Zero -> true
                    else -> Sideways.astray(by.x, by.y, c.uptimeMillis)
                }
                if (done) e.changes.forEach { it.consume() }
            }
        }
    }) {
        Magnified(lens) { CompositionLocalProvider(LocalDensity provides Density(d.density * Zoom.percent / 100, d.fontScale), LocalTop provides top * 100 / Zoom.percent) { content() } }
    }
}

/** Two fingers on the touchpad. Java leaves pinches out on Linux, so this asks the display server for them (XInput 2.4). Without them nothing happens. */
object Pinch {
    enum class Phase { BEGIN, MOVE, END }
    /** How far apart the fingers are, compared with the start, and how far they went together. */
    class Move(val scale: Double, val x: Double = 0.0, val y: Double = 0.0)

    /**
     * Brings the fingers from any thread to the screen's own one. It never waits and holds no lock, so nothing can block.
     * Only the newest size counts when the screen is slower than the fingers, but no part of their way is lost.
     */
    class Hand(private val act: (Phase, Move) -> Unit) {
        private val move = AtomicReference<Move?>()
        private fun moved() { move.getAndSet(null)?.let { act(Phase.MOVE, it) } }
        fun give(phase: Phase, m: Move) {
            if (phase != Phase.MOVE) SwingUtilities.invokeLater { moved(); act(phase, m) }
            else if (move.getAndUpdate { old -> if (old == null) m else Move(m.scale, old.x + m.x, old.y + m.y) } == null) SwingUtilities.invokeLater(::moved)
        }
    }

    private interface X : Library {
        fun XOpenDisplay(name: String?): Pointer?
        fun XQueryExtension(d: Pointer, name: String, code: IntByReference, event: IntByReference, error: IntByReference): Int
        fun XNextEvent(d: Pointer, event: Pointer): Int
        fun XGetEventData(d: Pointer, event: Pointer): Int
        fun XFreeEventData(d: Pointer, event: Pointer)
        fun XFlush(d: Pointer): Int
    }
    private interface Xi : Library {
        fun XIQueryVersion(d: Pointer, major: IntByReference, minor: IntByReference): Int
        fun XISelectEvents(d: Pointer, window: NativeLong, masks: Pointer, count: Int): Int
    }

    private const val BEGIN = 27
    private const val GENERIC = 35

    /** The phase and the scale of an event, or null when it is something else. The places are those of XIGesturePinchEvent on 64-bit Linux. */
    fun read(kind: Int, data: Pointer): Pair<Phase, Move>? = Phase.entries.getOrNull(kind - BEGIN)?.let { it to Move(data.getDouble(152), data.getDouble(120), data.getDouble(128)) }

    /** Listens until the app ends. `ready` hears whether the display server offers pinches. */
    fun listen(window: java.awt.Window, ready: (Boolean) -> Unit = {}, act: (Phase, Move) -> Unit) {
        val id = runCatching { Native.getWindowID(window) }.getOrNull() ?: return ready(false)
        Thread(null, {
            val fine = runCatching {
                val x = Native.load("X11", X::class.java)
                val xi = Native.load("Xi", Xi::class.java)
                // A connection of its own, so the window's own events are never touched.
                val d = x.XOpenDisplay(null) ?: return@runCatching null
                val code = IntByReference()
                if (x.XQueryExtension(d, "XInputExtension", code, IntByReference(), IntByReference()) == 0) return@runCatching null
                val major = IntByReference(2); val minor = IntByReference(4)
                if (xi.XIQueryVersion(d, major, minor) != 0 || major.value * 100 + minor.value < 204) return@runCatching null
                val bits = Memory(4).apply { clear(); setByte(3, 0b111000) }
                // All pointers, the length of the bits, the bits: begin, move and end.
                val mask = Memory(16).apply { setInt(0, 1); setInt(4, 4); setPointer(8, bits) }
                if (xi.XISelectEvents(d, NativeLong(id), mask, 1) != 0) return@runCatching null
                x.XFlush(d)
                Triple(x, d, code.value)
            }.getOrNull()
            ready(fine != null)
            val (x, d, code) = fine ?: return@Thread
            val event = Memory(192)
            val hand = Hand(act)
            while (true) {
                x.XNextEvent(d, event)
                if (event.getInt(0) != GENERIC || event.getInt(32) != code || x.XGetEventData(d, event) == 0) continue
                val got = read(event.getInt(36), event.getPointer(48))
                x.XFreeEventData(d, event)
                val (phase, m) = got ?: continue
                hand.give(phase, m)
            }
        }, "pinch", 512 * 1024).apply { isDaemon = true }.start()
    }
}
