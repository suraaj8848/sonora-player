package app.sonora.player

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlin.math.roundToInt

/** The height of the title bar that Sonora draws itself on the PC. The pages begin below it, their colours at the very top. */
val LocalTop = androidx.compose.runtime.compositionLocalOf { 0.dp }

/** The buttons of the window, for whatever covers all of it. The phone has none. */
val LocalButtons = androidx.compose.runtime.compositionLocalOf<@Composable androidx.compose.foundation.layout.BoxScope.() -> Unit> { {} }

/** A panel beside the page whose edge can be dragged. Sizes are in dp. With `slim`, a panel pulled very narrow turns into a strip of icons that wide. */
class SidePanel(private val name: String, private val normal: Float, val least: Float, private val most: Float, private val slim: Float = 0f, private val slimAtFirst: Boolean = false) {
    private val prefs = Platform.settings("ui")
    private var size by mutableFloatStateOf(prefs.int(name, normal.toInt()).toFloat().coerceIn(least, most))
    var small by mutableStateOf(slim > 0 && prefs.on("$name-small", slimAtFirst)); private set

    /** What is shown when there is room for `limit`. A smaller window doesn't change the size that is remembered. */
    fun width(limit: Float) = if (small) slim else size.coerceAtMost(limit.coerceAtLeast(least))

    /** Where the hand is, which may be further than the panel can follow. */
    private var hand = 0f
    fun grab(limit: Float) { hand = width(limit) }
    fun drag(by: Float, limit: Float) {
        hand += by
        small = slim > 0 && hand < (slim + least) / 2
        if (!small) size = hand.coerceIn(least, most.coerceAtMost(limit.coerceAtLeast(least)))
    }
    fun drop() { prefs[name] = "${size.roundToInt()}"; prefs["$name-small"] = "$small" }
    fun reset() { size = normal; small = slim > 0 && slimAtFirst; drop() }
    fun fold(on: Boolean) { small = on; drop() }
}

object Panels {
    /** The page never gets narrower than this. */
    const val PAGE = 320f
    private val side = SidePanel("sidebar", 232f, 208f, 460f, 72f)
    /** Studio has a slim sidebar of its own, so it remembers its own width. */
    private val studio = SidePanel("sidebar-studio", 232f, 208f, 460f, 88f, true)
    val player = SidePanel("player", 400f, 300f, 680f)
    fun side(style: Style) = if (style == Style.Studio) studio else side
}

/** Reads the width while laying out, so dragging doesn't build the screens anew. */
fun Modifier.wide(width: () -> Float) = layout { m, c ->
    val w = width().dp.roundToPx().coerceIn(0, c.maxWidth)
    val p = m.measure(c.copy(minWidth = w, maxWidth = w))
    layout(w, p.height) { p.place(0, 0) }
}

/** The line between a panel and the page. Drag it to change the width; two clicks bring back the normal one. */
@Composable
fun Edge(panel: SidePanel, label: String, onLeft: Boolean, limit: () -> Float) {
    val touches = remember { MutableInteractionSource() }
    val over by touches.collectIsHoveredAsState()
    var held by remember { mutableStateOf(false) }
    val room by rememberUpdatedState(limit)
    // The line is thin, the part that can be grabbed is wider.
    Box(Modifier.width(1.dp).fillMaxHeight().zIndex(2f), Alignment.Center) {
        VerticalDivider()
        // While it is held it reaches everywhere, so the pointer keeps its shape when the hand is quicker or goes further than the panel.
        Box(Modifier.requiredWidth(if (held) 8000.dp else 11.dp).fillMaxHeight().semantics { contentDescription = label }.hoverable(touches).pointerHoverIcon(Platform.sideways).pointerInput(panel, onLeft) {
            var last = -1000L
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                if (down.uptimeMillis - last < 350) { last = -1000L; panel.reset(); return@awaitEachGesture }
                var moved = 0f
                held = true
                panel.grab(room())
                try {
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        val by = c.positionChange().x.toDp().value
                        c.consume()
                        moved += by
                        if (by != 0f) panel.drag(if (onLeft) by else -by, room())
                        if (!c.pressed) break
                    }
                } finally { held = false; panel.drop() }
                last = if (abs(moved) < 3) down.uptimeMillis else -1000L
            }
        }, Alignment.Center) { if (over || held) Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary)) }
    }
}
