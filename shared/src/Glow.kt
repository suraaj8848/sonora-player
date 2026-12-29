package app.sonora.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sin

/** The main colour of a picture: the strongest hue, where colourful pixels count more. A picture without colours gives its grey. */
fun mainColour(pixels: IntArray): Color {
    val weight = FloatArray(24)
    val sum = Array(24) { FloatArray(3) }
    val all = FloatArray(3)
    for (p in pixels) {
        val r = (p shr 16 and 255) / 255f; val g = (p shr 8 and 255) / 255f; val b = (p and 255) / 255f
        all[0] += r; all[1] += g; all[2] += b
        val max = maxOf(r, g, b); val range = max - minOf(r, g, b)
        if (max < 0.15f || range < 0.2f * max) continue
        val hue = when (max) { r -> (g - b) / range + 6; g -> (b - r) / range + 2; else -> (r - g) / range + 4 } * 4
        val i = hue.toInt() % 24
        val w = range / max * range
        weight[i] += w; sum[i][0] += r * w; sum[i][1] += g * w; sum[i][2] += b * w
    }
    val n = pixels.size.coerceAtLeast(1)
    // Neighbours are nearly the same colour, so they count together.
    val best = weight.indices.maxBy { weight[it] + (weight[(it + 1) % 24] + weight[(it + 23) % 24]) / 2 }
    if (weight[best] < n * 0.012f) { val grey = (all[0] + all[1] + all[2]) / 3 / n; return Color(grey, grey, grey) }
    return Color(sum[best][0] / weight[best], sum[best][1] / weight[best], sum[best][2] / weight[best])
}

/** The colour, dark enough for white text or light enough for black text. */
fun Color.behind(dark: Boolean): Color {
    var c = copy(alpha = 1f)
    if (dark) while (c.luminance() > 0.085f) c = lerp(c, Color.Black, 0.08f) else while (c.luminance() < 0.55f) c = lerp(c, Color.White, 0.08f)
    // A nearly black cover would leave the page without any light.
    if (dark && c.luminance() < 0.012f) c = lerp(c, Color(0xFF5A5A66), 0.45f)
    return c
}

/** Plain covers for songs without a picture. The same name always gets the same colour. */
private val PAINTS = listOf(0xFF3F5E78, 0xFF7A4B3A, 0xFF4C6B4F, 0xFF7B3B47, 0xFF8A6A2F, 0xFF40686B, 0xFF5B5470, 0xFF6B6257).map { Color(it) }
fun paint(name: String) = PAINTS[(name.hashCode() and Int.MAX_VALUE) % PAINTS.size]

/** The colour of cards, buttons and fields. The background shows through a little. */
@Composable
fun soft(strong: Boolean = false) = if (classic) MaterialTheme.colorScheme.run { if (strong) surfaceContainerHighest else surfaceContainerHigh } else MaterialTheme.colorScheme.onSurface.copy(alpha = if (strong) 0.15f else 0.09f)

/** Rows of menus and settings lie on whatever is behind them. */
@Composable
fun ListItem(headline: @Composable () -> Unit, modifier: Modifier = Modifier, supportingContent: @Composable (() -> Unit)? = null, leadingContent: @Composable (() -> Unit)? = null, trailingContent: @Composable (() -> Unit)? = null) =
    androidx.compose.material3.ListItem(headline, modifier, supportingContent = supportingContent, leadingContent = leadingContent, trailingContent = trailingContent, colors = if (classic) androidx.compose.material3.ListItemDefaults.colors() else androidx.compose.material3.ListItemDefaults.colors(containerColor = Color.Transparent))

object Tints {
    private val known = object : LinkedHashMap<String, Color>(32, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Color>) = size > 200 }
    fun known(art: String) = synchronized(known) { known[art] }
    suspend fun find(context: PlatformContext, art: String): Color? = known(art) ?: withContext(Dispatchers.Default) {
        val c = pixels(context, picture(art) ?: return@withContext null)?.all?.let(::mainColour) ?: return@withContext null
        c.also { synchronized(known) { known[art] = it } }
    }
}

/** The colour that goes behind things that belong to this cover. It changes softly, and `other` is used when there is no picture. */
@Composable
fun rememberTint(art: String?, other: Color): Color {
    val context = LocalPlatformContext.current
    var found by remember { mutableStateOf(art?.let(Tints::known) ?: if (art == null) other else null) }
    LaunchedEffect(art, other) { found = art?.let { Tints.find(context, it) } ?: other }
    val c = MaterialTheme.colorScheme
    val dark = c.background.luminance() < 0.5f
    return animateColorAsState(found?.behind(dark) ?: c.surfaceContainerHigh, tween(500)).value
}

/** Everything inside lies on that colour, so texts and buttons become white (or black in the light theme). */
@Composable
fun OnTint(tint: Color, content: @Composable () -> Unit) {
    val ink = if (tint.luminance() < 0.3f) Color.White else Color(0xFF141414)
    val paper = if (ink == Color.White) Color(0xFF141414) else Color.White
    MaterialTheme(MaterialTheme.colorScheme.copy(primary = ink, onPrimary = paper, onSurface = ink, onBackground = ink, surface = tint, onSurfaceVariant = ink.copy(alpha = 0.78f),
        surfaceContainerHigh = ink.copy(alpha = 0.13f), surfaceContainerHighest = ink.copy(alpha = 0.18f), primaryContainer = lerp(tint, ink, 0.2f), onPrimaryContainer = ink), typography = MaterialTheme.typography) {
        CompositionLocalProvider(LocalContentColor provides ink, content = content)
    }
}

/** Colour that flows down from the top of the window, also behind the clock of the phone. It fades as the list below moves up. */
@Composable
fun Glow(colour: Color, list: LazyListState, height: Dp = 360.dp) {
    var top by remember { mutableFloatStateOf(0f) }
    Box(Modifier.fillMaxWidth().height(height).onGloballyPositioned { top = it.positionInRoot().y }.drawBehind {
        val first = if (list.firstVisibleItemIndex == 0) list.layoutInfo.visibleItemsInfo.firstOrNull() else null
        val left = if (first == null) (if (list.firstVisibleItemIndex == 0) 1f else 0f) else (1f - list.firstVisibleItemScrollOffset / first.size.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        if (left > 0f) drawRect(Brush.verticalGradient(listOf(colour, colour.copy(alpha = 0.55f), colour.copy(alpha = 0f)), -top, size.height), Offset(0f, -top), Size(size.width, size.height + top), left)
    })
}

/** The colour of a page in Classic. On the PC it begins at the very top of the window, so the title bar and the search box lie on it like everything else. */
@Composable
fun Upward(colour: Color, height: Dp) {
    val whole = LocalTop.current > 0.dp
    var top by remember { mutableFloatStateOf(0f) }
    Box(Modifier.fillMaxWidth().height(height).onGloballyPositioned { top = if (whole) it.positionInRoot().y else 0f }.drawBehind {
        drawRect(Brush.verticalGradient(listOf(colour, Color.Transparent), -top, size.height), Offset(0f, -top), Size(size.width, size.height + top))
    })
}

private const val BEAT = 125L
/** Three small bars that dance while the song plays. */
@Composable
fun Dancing(moving: Boolean, size: Dp, colour: Color = Color.White) {
    var t by remember { mutableLongStateOf(0L) }
    // Waiting for a frame stops this while the app is in the background.
    // Every step draws the whole window of the PC again, so it makes few of them, and all the bars on the screen make theirs together.
    LaunchedEffect(moving) { while (moving) { withFrameNanos { t = if (Platform.mobile) it / 1_000_000 else System.currentTimeMillis() / BEAT * BEAT }; delay(if (Platform.mobile) 24 else BEAT - System.currentTimeMillis() % BEAT) } }
    Canvas(Modifier.size(size)) {
        val w = this.size.width / 5
        repeat(3) { i ->
            val h = this.size.height * if (moving) 0.25f + 0.75f * abs(sin(t / (260.0 + 70 * i) + i * 1.7)).toFloat() else 0.3f
            drawRoundRect(colour, Offset(w * 2 * i, this.size.height - h), Size(w, h), CornerRadius(w / 2))
        }
    }
}

/** A song's cover in a list. The song that is on gets the dancing bars. */
@Composable
fun SongArt(vm: PlayerVm, key: String?, art: String?, name: String, size: Dp, round: Boolean = false, on: Boolean = key != null && vm.now.key == key) = Box(contentAlignment = Alignment.Center) {
    @Suppress("NAME_SHADOWING") val on = on && !classic
    Art(art, size, round = round, name = name, icon = !on)
    if (on) Box(Modifier.matchParentSize().clip(if (round) RoundedCornerShape(50) else corner(size)).background(Color.Black.copy(alpha = 0.5f)), Alignment.Center) { Dancing(vm.now.on, size * 0.36f) }
}

/** Grey shapes in the places where covers and titles are about to appear. */
@Composable
fun Waiting(cards: Boolean) {
    if (classic) return Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) { androidx.compose.material3.CircularProgressIndicator() }
    val glow by rememberInfiniteTransition().animateFloat(0.35f, 0.9f, infiniteRepeatable(tween(850), RepeatMode.Reverse))
    val grey = MaterialTheme.colorScheme.surfaceContainerHigh
    @Composable fun bar(w: Dp, h: Dp) = Box(Modifier.size(w, h).clip(RoundedCornerShape(h / 2)).background(grey))
    Column(Modifier.fillMaxWidth().graphicsLayer { alpha = glow }.padding(16.dp)) {
        if (cards) repeat(3) { i ->
            Spacer(Modifier.height(12.dp)); bar(if (i % 2 == 0) 170.dp else 130.dp, 22.dp)
            Row(Modifier.padding(top = 16.dp, bottom = 14.dp).wrapContentWidth(Alignment.Start, true), Arrangement.spacedBy(16.dp)) {
                repeat(if (LocalWide.current) 6 else 3) { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Box(Modifier.size(148.dp).clip(corner(148.dp)).background(grey)); bar(110.dp, 12.dp); bar(72.dp, 10.dp) } }
            }
        } else repeat(7) {
            Row(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) { Box(Modifier.size(52.dp).clip(corner(52.dp)).background(grey)); Column(verticalArrangement = Arrangement.spacedBy(9.dp)) { bar(190.dp, 13.dp); bar(120.dp, 11.dp) } }
        }
    }
}

@Composable
fun corner(size: Dp) = if (classic) RoundedCornerShape(if (size > 80.dp) 8.dp else 4.dp) else RoundedCornerShape(if (size > 200.dp) 10.dp else if (size > 80.dp) 8.dp else 5.dp)

fun greeting(hour: Int) = when (hour) { in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"; else -> "Good evening" }

/** Where the song is, twice a second. It rests while the app is in the background. */
@Composable
fun rememberPosition(vm: PlayerVm): MutableLongState {
    val at = remember { mutableLongStateOf(vm.position) }
    val jump by vm.engine.jumps.collectAsState()
    LaunchedEffect(vm.now.item, vm.now.on, jump) { while (true) { withFrameNanos { }; at.longValue = vm.position; delay(500) } }
    return at
}
