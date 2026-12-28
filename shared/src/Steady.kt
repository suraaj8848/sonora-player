package app.sonora.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** How long the player may load before it says so. A jump inside a song takes about a tenth of a second, and a circle for that long is only a flicker. */
const val SHORT_WAIT = 400L

/** What the play button shows. It always takes the same room, so nothing beside it moves. */
@Composable
fun PlayIcon(n: Playback, size: Dp = 24.dp) {
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(n.loading) { if (n.loading) { delay(SHORT_WAIT); slow = true } else slow = false }
    Box(Modifier.size(size), Alignment.Center) {
        if (n.loading && slow) CircularProgressIndicator(Modifier.size(size * 0.84f), LocalContentColor.current)
        else (n.playing || n.loading).let { Icon(if (it) Icons.Default.Pause else Icons.Default.PlayArrow, if (it) "Pause" else "Play", Modifier.size(size)) }
    }
}

/** A time that keeps the room of the longest one, so that the bar beside it does not move when a digit is added. */
@Composable
fun SteadyTime(now: String, longest: String) = Box(contentAlignment = Alignment.CenterEnd) {
    val style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
    Text(longest.map { if (it.isDigit()) '0' else it }.joinToString(""), Modifier.alpha(0f).clearAndSetSemantics {}, style = style, maxLines = 1)
    Text(now, style = style, maxLines = 1)
}

/** Knows whether somebody is writing. Then the space bar belongs to the text and not to the player. */
object Typing {
    private val fields = mutableSetOf<Any>()
    internal var inside = false
    val on get() = fields.isNotEmpty()
    internal fun set(field: Any, focused: Boolean) { if (focused) fields += field else fields -= field }
}

/** For every text field. */
@Composable
fun Modifier.typing(): Modifier {
    val me = remember { Any() }
    DisposableEffect(me) { onDispose { Typing.set(me, false) } }
    return onFocusChanged { Typing.set(me, it.hasFocus) }
        .pointerInput(me) { awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) Typing.inside = true } }
}

/** On a PC, a click anywhere else ends writing, and the space bar plays and pauses again. The click itself is handled first. */
@Composable
fun LeavesFields(content: @Composable () -> Unit) {
    val focus = LocalFocusManager.current
    Box(Modifier.fillMaxSize()
        .pointerInput(Unit) { awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) Typing.inside = false } }
        .pointerInput(Unit) { awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Final).type == PointerEventType.Release && Typing.on && !Typing.inside) focus.clearFocus() } },
        propagateMinConstraints = true) { content() }
}
