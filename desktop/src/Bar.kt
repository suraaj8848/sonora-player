package app.sonora.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.NativeLongByReference
import java.awt.AWTEvent
import java.awt.Cursor
import java.awt.EventQueue
import java.awt.Frame
import java.awt.Toolkit
import java.awt.event.MouseEvent
import javax.swing.SwingUtilities

/**
 * The title bar belongs to Sonora: no strip in a colour of its own, only the three buttons on top of the page, in every theme.
 * The mouse is caught before the page gets it, so the window can also be moved and closed while a dialog lies over everything.
 * On Windows the system itself moves the window (`win.rs`), with its layouts and everything else people are used to.
 */
object Bar {
    const val HEIGHT = 34
    const val BUTTON = 46
    /** The edge that changes the size, on Linux. */
    private const val EDGE = 5

    enum class Part { Minimize, Maximize, Close }
    var over by mutableStateOf<Part?>(null)
    var held by mutableStateOf<Part?>(null)
    var full by mutableStateOf(false)

    private var window: Frame? = null
    private var close: () -> Unit = {}

    fun act(p: Part) {
        val w = window ?: return
        when (p) {
            Part.Minimize -> w.extendedState = w.extendedState or Frame.ICONIFIED
            Part.Maximize -> w.extendedState = w.extendedState xor Frame.MAXIMIZED_BOTH
            Part.Close -> close()
        }
    }

    fun start(w: Frame, close: () -> Unit) {
        this.close = close
        if (window != null) return
        window = w
        w.addWindowStateListener { full = w.extendedState and Frame.MAXIMIZED_BOTH == Frame.MAXIMIZED_BOTH }
        Toolkit.getDefaultToolkit().systemEventQueue.push(object : EventQueue() {
            override fun dispatchEvent(e: AWTEvent) { if (e !is MouseEvent || e.id == MouseEvent.MOUSE_WHEEL || !mine(e)) super.dispatchEvent(e) }
            override fun postEvent(e: AWTEvent) = super.postEvent(e)
        })
    }

    /** Which button lies at a place, in a window that is `width` wide. */
    fun at(x: Int, y: Int, width: Int): Part? = if (y !in 0 until HEIGHT || x >= width) null else Part.entries.getOrNull(2 - (width - 1 - x) / BUTTON)

    /** Which edge lies there, in the numbers window managers use, or -1. */
    fun edge(x: Int, y: Int, width: Int, height: Int): Int {
        val left = x < EDGE; val right = x >= width - EDGE; val top = y < EDGE; val bottom = y >= height - EDGE
        val near = EDGE * 3
        return when {
            top && x < near || left && y < near -> 0
            top && x >= width - near || right && y < near -> 2
            bottom && x >= width - near || right && y >= height - near -> 4
            bottom && x < near || left && y >= height - near -> 6
            top -> 1; right -> 3; bottom -> 5; left -> 7
            else -> -1
        }
    }
    private val SHAPES = intArrayOf(Cursor.NW_RESIZE_CURSOR, Cursor.N_RESIZE_CURSOR, Cursor.NE_RESIZE_CURSOR, Cursor.E_RESIZE_CURSOR, Cursor.SE_RESIZE_CURSOR, Cursor.S_RESIZE_CURSOR, Cursor.SW_RESIZE_CURSOR, Cursor.W_RESIZE_CURSOR)

    /** Where the button went down, while it is held in the bar. */
    private var down: java.awt.Point? = null
    private var shaped = false
    private var inside = false

    /** True when the mouse is at the bar or an edge, and the page must not hear of it. */
    private fun mine(e: MouseEvent): Boolean {
        val w = window ?: return false
        if (e.component?.let { it === w || SwingUtilities.getWindowAncestor(it) === w } != true) return false
        val p = SwingUtilities.convertPoint(e.component, e.point, w)
        val i = w.insets
        val x = p.x - i.left; val y = p.y - i.top; val width = w.width - i.left - i.right; val height = w.height - i.top - i.bottom
        val part = at(x, y, width)
        val edge = if (windows || full || !w.isResizable) -1 else edge(x, y, width, height)
        val here = edge >= 0 || y in 0 until HEIGHT && x in 0 until width
        when (e.id) {
            MouseEvent.MOUSE_DRAGGED -> {
                val from = down ?: return false
                over = part
                if (held == null && !windows && from.distance(e.point) > 3) { down = null; Mover.go(8, w) }
                return true
            }
            MouseEvent.MOUSE_RELEASED -> {
                if (down == null) return false
                down = null
                held?.let { if (it == part) act(it) }
                held = null
                return true
            }
            MouseEvent.MOUSE_CLICKED -> return here
            MouseEvent.MOUSE_PRESSED -> {
                if (!here) return false
                if (e.button != MouseEvent.BUTTON1) return true
                if (edge >= 0) { Mover.go(edge, w); return true }
                down = e.point
                held = part
                if (part == null && !windows && e.clickCount % 2 == 0) { down = null; act(Part.Maximize) }
                return true
            }
        }
        // Moving, coming in or leaving.
        if (e.id == MouseEvent.MOUSE_EXITED) { over = null; inside = false; return false }
        over = part
        if (edge >= 0) { e.component.cursor = Cursor.getPredefinedCursor(SHAPES[edge]); shaped = true }
        // No shape of its own again, instead of the arrow: that would hide every shape the page asks for from then on.
        else if (shaped) { e.component.cursor = null; shaped = false }
        if (!here) { inside = false; return false }
        // The page hears once that the pointer is gone, so nothing there stays lit.
        if (!inside) { inside = true; e.component.dispatchEvent(MouseEvent(e.component, MouseEvent.MOUSE_EXITED, e.`when`, e.modifiersEx, e.x, e.y, 0, false)) }
        return true
    }
}

/** Asks the window manager of Linux to move the window or change its size, so its own snapping and tiling work. */
private object Mover {
    private interface X : Library {
        fun XOpenDisplay(name: String?): Pointer?
        fun XDefaultRootWindow(d: Pointer): NativeLong
        fun XInternAtom(d: Pointer, name: String, only: Int): NativeLong
        fun XQueryPointer(d: Pointer, w: NativeLong, root: NativeLongByReference, child: NativeLongByReference, x: IntByReference, y: IntByReference, wx: IntByReference, wy: IntByReference, mask: IntByReference): Int
        fun XSendEvent(d: Pointer, w: NativeLong, propagate: Int, mask: NativeLong, event: Pointer): Int
        fun XUngrabPointer(d: Pointer, time: NativeLong): Int
        fun XFlush(d: Pointer): Int
    }
    private val x by lazy { runCatching { Native.load("X11", X::class.java) }.getOrNull() }
    private val display by lazy { x?.XOpenDisplay(null) }

    /** Java still holds the mouse from the press. As long as it does, nobody else can take it. */
    private fun letGo() = runCatching {
        val k = Class.forName("sun.awt.X11.XToolkit")
        fun ask(name: String) = k.getMethod(name).invoke(null)
        val d = k.getDeclaredMethod("getDisplay").apply { isAccessible = true }.invoke(null) as Long
        val lock = Class.forName("sun.awt.SunToolkit")
        lock.getMethod("awtLock").invoke(null)
        try { x!!.XUngrabPointer(Pointer(d), NativeLong(0)); x!!.XFlush(Pointer(d)) } finally { lock.getMethod("awtUnlock").invoke(null) }
    }

    fun go(way: Int, w: java.awt.Window) {
        val x = x ?: return; val d = display ?: return
        letGo()
        val root = x.XDefaultRootWindow(d)
        val px = IntByReference(); val py = IntByReference()
        x.XQueryPointer(d, root, NativeLongByReference(), NativeLongByReference(), px, py, IntByReference(), IntByReference(), IntByReference())
        val e = Memory(192).apply {
            clear(); setInt(0, 33); setInt(16, 1); setPointer(24, d); setNativeLong(32, NativeLong(Native.getWindowID(w)))
            setNativeLong(40, x.XInternAtom(d, "_NET_WM_MOVERESIZE", 0)); setInt(48, 32)
            // The place, what to do, the left button, and that a program asks.
            listOf(px.value, py.value, way, 1, 1).forEachIndexed { i, v -> setNativeLong(56L + 8 * i, NativeLong(v.toLong())) }
        }
        x.XSendEvent(d, root, 0, NativeLong((1L shl 20) or (1L shl 19)), e)
        x.XFlush(d)
    }
}

private val RED = Color(0xFFC42B1C)

/** The three buttons, on top of everything. */
@Composable
fun BoxScope.WindowButtons() {
    val c = MaterialTheme.colorScheme
    // No colour of its own: whatever the page shows goes on behind the buttons. Only an enlarged page can put anything there, so the buttons then get a little shade.
    val shade = if (lens.scale > 1.001f) c.background.copy(alpha = 0.45f) else Color.Transparent
    Row(Modifier.align(Alignment.TopEnd).height(Bar.HEIGHT.dp).background(shade, androidx.compose.foundation.shape.RoundedCornerShape(bottomStart = 10.dp))) {
        Bar.Part.entries.forEach { p ->
            val lit = Bar.over == p && (Bar.held == null || Bar.held == p); val pressed = lit && Bar.held == p
            val back = when { !lit -> Color.Transparent; p == Bar.Part.Close -> if (pressed) RED.copy(alpha = 0.8f) else RED; else -> c.onBackground.copy(alpha = if (pressed) 0.18f else 0.1f) }
            val ink = if (lit && p == Bar.Part.Close) Color.White else c.onBackground.copy(alpha = 0.85f)
            val name = if (p == Bar.Part.Maximize && Bar.full) "Restore the window" else "${p.name} the window"
            Box(Modifier.size(Bar.BUTTON.dp, Bar.HEIGHT.dp).background(back).semantics { contentDescription = name; role = Role.Button; onClick { Bar.act(p); true } }, Alignment.Center) {
                Canvas(Modifier.size(10.dp)) {
                    val s = size.width; val thick = 1.dp.toPx()
                    when (p) {
                        Bar.Part.Minimize -> drawLine(ink, Offset(0f, s / 2), Offset(s, s / 2), thick)
                        Bar.Part.Maximize -> if (!Bar.full) drawRect(ink, Offset.Zero, Size(s, s), style = Stroke(thick)) else {
                            val g = 2.dp.toPx()
                            drawRect(ink, Offset(0f, g), Size(s - g, s - g), style = Stroke(thick))
                            drawLine(ink, Offset(g, 0f), Offset(s, 0f), thick); drawLine(ink, Offset(s, 0f), Offset(s, s - g), thick)
                        }
                        Bar.Part.Close -> { drawLine(ink, Offset.Zero, Offset(s, s), thick); drawLine(ink, Offset(s, 0f), Offset(0f, s), thick) }
                    }
                }
            }
        }
    }
}

/** The page with the buttons on it. Without a frame of the system, a thin line shows on Linux where the window ends. */
@Composable
fun Framed(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize()) {
    val here = androidx.compose.ui.platform.LocalDensity.current
    // A player that covers the whole window shows them again on itself, in their usual size also when the page is zoomed.
    CompositionLocalProvider(LocalButtons provides { val room = this; CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides here) { room.WindowButtons() } }) { content() }
    WindowButtons()
    if (!windows && !Bar.full) Box(Modifier.fillMaxSize().border(1.dp, MaterialTheme.colorScheme.onBackground.copy(alpha = 0.16f)))
}

/** Tells Windows how high the bar is and whether the theme is dark. */
@Composable
fun NativeFrame(window: java.awt.Window) {
    if (!windows) return
    val scale = androidx.compose.ui.platform.LocalDensity.current.density
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    LaunchedEffect(scale, dark) { runCatching { WinMedia.frame(Native.getWindowID(window), (Bar.HEIGHT * scale).toInt(), (Bar.BUTTON * scale).toInt(), dark) } }
}
