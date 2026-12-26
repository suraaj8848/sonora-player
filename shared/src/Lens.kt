package app.sonora.player

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp

/**
 * The magnifying glass of a browser: two fingers apart enlarge the place under them, and the page keeps its layout.
 * It only moves the finished picture, so a finger never has to wait for a new layout. All of it runs on the screen's own thread.
 */
class Lens {
    var scale by mutableFloatStateOf(1f); private set
    /** Where the upper left corner of the app is, in pixels. Never above 0, so no empty edge can show. */
    var x by mutableFloatStateOf(0f); private set
    var y by mutableFloatStateOf(0f); private set

    // Where it is going. A turn of a wheel comes in jumps, and the picture glides after them.
    private var toScale = 1f
    private var toX = 0f
    private var toY = 0f
    private var size = IntSize.Zero
    private var gliding: Job? = null
    internal var scope: CoroutineScope? = null

    val on get() = toScale > 1f

    /** The view at the start of a pinch. While it is set, the phone enlarges a finished picture instead of drawing every letter anew. */
    internal class Still(val scale: Float, val x: Float, val y: Float)
    internal var still by mutableStateOf<Still?>(null); private set
    private var changed = 0L
    private fun hold() {
        if (!Platform.phone) return
        val s = scope ?: return
        changed = System.nanoTime()
        if (still != null) return
        still = Still(scale, x, y)
        // Sharp again as soon as the size rests.
        s.launch { while (System.nanoTime() - changed < 110_000_000 || gliding?.isActive == true) delay(30); still = null }
    }

    fun resize(s: IntSize) {
        if (s == size) return
        // The same part stays in view.
        if (size.width > 0 && size.height > 0) { toX *= s.width.toFloat() / size.width; toY *= s.height.toFloat() / size.height }
        size = s
        aim(toScale, toX, toY)
        jump()
    }

    private fun aim(s: Float, nx: Float, ny: Float) {
        toScale = s.coerceIn(1f, MOST)
        toX = nx.coerceIn(size.width * (1 - toScale), 0f)
        toY = ny.coerceIn(size.height * (1 - toScale), 0f)
    }
    private fun jump() { gliding?.cancel(); gliding = null; scale = toScale; x = toX; y = toY }

    private fun glide() {
        val s = scope ?: return jump()
        if (gliding?.isActive == true) return
        gliding = s.launch {
            var last = 0L
            while (true) {
                val now = withFrameNanos { it }
                // The same speed on every screen, however many pictures a second it shows.
                val part = 1 - exp(-((if (last == 0L) 16_000_000 else now - last).coerceIn(0, 50_000_000) / 1e6f) / GLIDE); last = now
                if (abs(toScale - scale) < .0005f && abs(toX - x) < .3f && abs(toY - y) < .3f) { scale = toScale; x = toX; y = toY; break }
                scale += (toScale - scale) * part; x += (toX - x) * part; y += (toY - y) * part
            }
        }
    }
    private fun show(soft: Boolean) = if (soft) glide() else jump()

    /** Makes everything `by` times as large. What is at `at` stays there. */
    fun zoom(at: Offset, by: Float, soft: Boolean = false) {
        if (!by.isFinite() || by <= 0 || !at.x.isFinite() || !at.y.isFinite()) return
        val s = (toScale * by).coerceIn(1f, MOST); val f = s / toScale
        if (s != toScale) hold()
        aim(s, at.x - (at.x - toX) * f, at.y - (at.y - toY) * f)
        show(soft)
    }
    /** Makes everything `to` times as large, counted from the normal size. */
    fun zoomTo(at: Offset, to: Float, soft: Boolean = false) { if (to.isFinite() && to > 0) zoom(at, to / toScale, soft) }

    /** Moves the view and says how much of it was possible. At an edge the page itself can go on. */
    fun pan(by: Offset, soft: Boolean = false): Offset {
        if (!on || !by.x.isFinite() || !by.y.isFinite()) return Offset.Zero
        val ox = toX; val oy = toY
        aim(toScale, toX + by.x, toY + by.y)
        val moved = Offset(toX - ox, toY - oy)
        if (moved != Offset.Zero) show(soft)
        return moved
    }

    /** The fingers are gone. The normal size is easy to hit. */
    fun rest() { if (on && toScale < 1.06f) { hold(); aim(1f, 0f, 0f); glide() } }
    /** Back to the normal size. True when there was something to do. */
    fun reset(): Boolean { if (!on) return false; stop(); hold(); aim(1f, 0f, 0f); glide(); return true }

    /** Whether the view can still go that way. */
    private fun roomX(v: Float) = abs(v) > 40 && (if (v > 0) -toX else toX - size.width * (1 - toScale)) > 1
    private fun roomY(v: Float) = abs(v) > 40 && (if (v > 0) -toY else toY - size.height * (1 - toScale)) > 1
    private var flying: Job? = null
    fun stop() { flying?.cancel(); flying = null }
    /** Goes on by itself after a quick swipe, slower and slower. */
    fun fly(v: Velocity): Boolean {
        val s = scope ?: return false
        if (!on || abs(v.x) + abs(v.y) < 80) return false
        if (!roomX(v.x) && !roomY(v.y)) return false
        stop()
        flying = s.launch {
            launch { var was = 0f; AnimationState(0f, v.x).animateDecay(exponentialDecay(1.6f)) { if (pan(Offset(value - was, 0f)).x == 0f && value != was) cancelAnimation(); was = value } }
            launch { var was = 0f; AnimationState(0f, v.y).animateDecay(exponentialDecay(1.6f)) { if (pan(Offset(0f, value - was)).y == 0f && value != was) cancelAnimation(); was = value } }
        }
        return true
    }

    /** The part of the finger's way on the screen that nobody has used yet. */
    internal var owed = Offset.Zero
    /** A finger moves the page, and not a wheel. It stays true after the finger is gone, because a list reports its last step late. */
    internal var touching = false
    internal var thrown = Velocity.Zero
    /** The directions a list has taken over. */
    internal var alongX = false
    internal var alongY = false
    internal val listed get() = alongX || alongY

    /**
     * One finger on a list moves the view first, and the list goes on when the view is at its edge.
     * The list sits in the picture that moves, so what it reports is not how far the finger went. Only the way on the screen counts.
     */
    internal val lists = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || !touching || !on) return Offset.Zero
            val dx = available.x != 0f; val dy = available.y != 0f
            val way = if (listed) Offset(if (dx) owed.x else 0f, if (dy) owed.y else 0f) else available * scale
            owed = if (listed) Offset(if (dx) 0f else owed.x, if (dy) 0f else owed.y) else Offset.Zero
            alongX = alongX || dx; alongY = alongY || dy
            val left = (way - pan(way)) / scale
            return Offset(if (dx) available.x - left.x else 0f, if (dy) available.y - left.y else 0f)
        }
        override suspend fun onPreFling(available: Velocity): Velocity {
            val v = thrown.also { thrown = Velocity.Zero }
            if (!on || !listed) return Velocity.Zero
            if (alongY && roomY(v.y) || alongX && roomX(v.x)) { fly(v); return available }
            fly(Velocity(if (alongX) 0f else v.x, if (alongY) 0f else v.y))
            return available - Velocity(if (alongX) v.x / scale else available.x, if (alongY) v.y / scale else available.y)
        }
    }

    companion object {
        const val MOST = 5f
        /** After this many milliseconds almost two thirds of the way are done. */
        private const val GLIDE = 38f
    }
}

@Composable
fun Magnified(lens: Lens, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    SideEffect { lens.scope = scope }
    // What is enlarged counts in larger pixels, but a finger still has to go the same way before it scrolls.
    val usual = LocalViewConfiguration.current
    val fingers = remember(usual, lens) { object : ViewConfiguration by usual { override val touchSlop get() = usual.touchSlop / lens.scale } }
    Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged(lens::resize).pointerInput(lens) { twoFingers(lens) }.pointerInput(lens) { oneFinger(lens) }.nestedScroll(lens.lists)) {
        // The numbers are read while drawing, so a change causes no new layout.
        Box(Modifier.fillMaxSize().graphicsLayer {
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = lens.scale; scaleY = lens.scale; translationX = lens.x; translationY = lens.y
        }.then(if (Platform.phone) Modifier.stills(lens) else Modifier)) { CompositionLocalProvider(LocalViewConfiguration provides fingers) { content() } }
    }
}

/** While two fingers move: the whole page as one picture, and on top of it the part that was in view, as sharp as it was. */
@Composable
private fun Modifier.stills(lens: Lens): Modifier {
    val page = rememberGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
    val part = rememberGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
    return drawWithContent {
        val s = lens.still ?: return@drawWithContent drawContent()
        page.record { this@drawWithContent.drawContent() }
        drawLayer(page)
        if (s.scale > 1.01f) {
            part.record { withTransform({ translate(s.x, s.y); scale(s.scale, s.scale, Offset.Zero) }) { this@drawWithContent.drawContent() } }
            withTransform({ scale(1 / s.scale, 1 / s.scale, Offset.Zero); translate(-s.x, -s.y) }) { drawLayer(part) }
        }
    }
}

/** Before anything on the page hears of it, because a page would take two fingers for scrolling. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.twoFingers(lens: Lens) = awaitEachGesture {
    val first = awaitFirstDown(false, PointerEventPass.Initial)
    lens.touching = first.type == PointerType.Touch
    if (!lens.touching) return@awaitEachGesture
    lens.stop(); lens.alongX = false; lens.alongY = false; lens.thrown = Velocity.Zero; lens.owed = Offset.Zero
    val speed = VelocityTracker().apply { addPointerInputChange(first) }
    var zoom = 1f; var pan = Offset.Zero; var going = false
    do {
        val e = awaitPointerEvent(PointerEventPass.Initial)
        if (e.changes.count { it.pressed && it.previousPressed } >= 2) {
            val z = e.calculateZoom(); val p = e.calculatePan()
            if (!going) {
                zoom *= z; pan += p
                going = abs(1 - zoom) * e.calculateCentroidSize(false) > viewConfiguration.touchSlop || lens.on && pan.getDistance() > viewConfiguration.touchSlop
            }
            if (going) { lens.zoom(e.calculateCentroid(false), z); lens.pan(p) }
        }
        else if (e.changes.size == 1 && lens.on) { speed.addPointerInputChange(e.changes[0]); lens.owed += e.changes[0].positionChange(); if (!e.changes[0].pressed) lens.thrown = speed.calculateVelocity() }
        // Also after one of the fingers is up: the other one must not press or scroll anything any more.
        if (going) e.changes.forEach { it.consume() }
    } while (e.changes.any { it.pressed })
    if (going) lens.rest()
}

/** One finger moves the enlarged view where nothing else wants it: beside the scrolling of a list, or on an empty place. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.oneFinger(lens: Lens) = awaitEachGesture {
    val first = awaitFirstDown(false)
    if (first.type != PointerType.Touch || !lens.on) return@awaitEachGesture
    var way = Offset.Zero; var mine = false; var taken = false
    while (true) {
        val e = awaitPointerEvent()
        if (e.changes.size > 1) return@awaitEachGesture
        val c = e.changes[0]; val by = c.positionChangeIgnoreConsumed()
        if (!c.pressed) { if (mine) lens.fly(lens.thrown); return@awaitEachGesture }
        // A list goes only up and down, or only to the sides. The other direction belongs to the view.
        if (lens.listed) { lens.pan(Offset(if (lens.alongX) 0f else by.x, if (lens.alongY) 0f else by.y)); continue }
        // A slider, something that is being dragged, or a list that will say so in a moment.
        taken = taken || c.isConsumed
        if (taken) continue
        way += by
        // Lists come first: they begin a little earlier.
        if (!mine && way.getDistance() > viewConfiguration.touchSlop * 1.3f) mine = lens.pan(by) != Offset.Zero || return@awaitEachGesture
        else if (mine) lens.pan(by)
        if (mine) c.consume()
    }
}
