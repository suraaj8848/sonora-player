package app.sonora.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/** A small picture as numbers: one ARGB value for every point. */
class Pixels(val w: Int, val h: Int, val all: IntArray)

/** Softens a picture. Three passes of a plain average look like a real lens. Works on every Android version, and once per cover is enough. */
fun Pixels.soft(radius: Int): Pixels {
    if (radius < 1 || w < 2 || h < 2) return this
    var from = all.copyOf(); var to = IntArray(all.size)
    fun line(start: Int, step: Int, n: Int) {
        var r = 0; var g = 0; var b = 0
        fun add(i: Int, k: Int) { val p = from[start + i.coerceIn(0, n - 1) * step]; r += k * (p shr 16 and 255); g += k * (p shr 8 and 255); b += k * (p and 255) }
        for (i in -radius..radius) add(i, 1)
        val d = 2 * radius + 1
        for (i in 0 until n) { to[start + i * step] = (255 shl 24) or (r / d shl 16) or (g / d shl 8) or b / d; add(i + radius + 1, 1); add(i - radius, -1) }
    }
    repeat(3) {
        for (y in 0 until h) line(y * w, 1, w)
        from = to.also { to = from }
        for (x in 0 until w) line(x, w, h)
        from = to.also { to = from }
    }
    return Pixels(w, h, from)
}

/** How light the lightest parts are, from 0 to 1. Single bright points do not count. */
fun Pixels.lightest(): Float {
    val count = IntArray(256)
    for (p in all) count[((p shr 16 and 255) * 54 + (p shr 8 and 255) * 183 + (p and 255) * 19) shr 8]++
    var left = all.size / 20
    for (i in 255 downTo 0) { left -= count[i]; if (left < 0) return i / 255f }
    return 0f
}

class Scene(val image: ImageBitmap, val lightest: Float)

object Scenes {
    /** The last few covers. Each takes about 150 KB. */
    private val known = object : LinkedHashMap<String, Scene>(8, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Scene>) = size > 6 }
    fun put(art: String, s: Scene) { synchronized(known) { known[art] = s } }
    fun known(art: String) = synchronized(known) { known[art] }
    suspend fun find(context: PlatformContext, art: String): Scene? = known(art) ?: withContext(Dispatchers.Default) {
        val p = pixels(context, picture(art) ?: return@withContext null, 160)?.soft(5) ?: return@withContext null
        Scene(p.image(), p.lightest()).also { put(art, it) }
    }
}

/** The mixed background of one place. It is as large as the window and lies outside of Java's own memory, so while an edge is dragged each one has to be given back at once. */
private class Mixed {
    private var last: ImageBitmap? = null
    fun of(w: Int, h: Int): ImageBitmap = last?.takeIf { it.width == w && it.height == h } ?: ImageBitmap(w, h).also { close(); last = it }
    fun close() { last?.let(Platform::release); last = null }
}

/**
 * The cover, softened, behind a whole screen. It is darkened just enough for white text (lightened in the light theme) and runs out into the plain colour.
 * `strength` says how much of it is left at the top, `reach` how far down it goes: 1 is the whole height.
 */
@Composable
fun Backdrop(art: String?, strength: Float, reach: Float, modifier: Modifier = Modifier) {
    val context = LocalPlatformContext.current
    val base = MaterialTheme.colorScheme.background
    val dark = base.luminance() < 0.5f
    var scene by remember { mutableStateOf(art?.let(Scenes::known)) }
    LaunchedEffect(art) { scene = art?.let { Scenes.find(context, it) } }
    Crossfade(scene, modifier.fillMaxSize().clipToBounds(), tween(700)) { s ->
        if (s == null) return@Crossfade
        val draw: DrawScope.() -> Unit = {
            val tall = size.height * reach
            // As wide as the screen, cut to the middle.
            val scale = max(size.width / s.image.width, tall / s.image.height)
            val w = (s.image.width * scale).roundToInt(); val h = (s.image.height * scale).roundToInt()
            drawImage(s.image, dstOffset = IntOffset(((size.width - w) / 2).roundToInt(), ((tall - h) / 2).roundToInt().coerceAtMost(0)), dstSize = IntSize(w, h), filterQuality = FilterQuality.Low)
            val rest = Size(size.width, size.height)
            if (dark) drawRect(Color.Black.copy(alpha = (1f - 0.5f / s.lightest.coerceAtLeast(0.5f))), size = rest)
            val veil = (if (dark) 1f - strength else 1f - strength * 0.35f).coerceIn(0f, 1f)
            drawRect(Brush.verticalGradient(0f to base.copy(alpha = veil), 0.45f to base.copy(alpha = veil + (1f - veil) * 0.45f), 1f to base, startY = 0f, endY = tall), size = rest)
        }
        if (Platform.mobile) Canvas(Modifier.fillMaxSize(), draw)
        // A PC may have to do without a graphics card. Mixed once, then only copied.
        else { val mixed = remember { Mixed() }; DisposableEffect(Unit) { onDispose { mixed.close() } }; Spacer(Modifier.fillMaxSize().drawWithCache {
            val w = size.width.roundToInt().coerceAtLeast(1); val h = size.height.roundToInt().coerceAtLeast(1)
            val ready = mixed.of(w, h)
            CanvasDrawScope().draw(this, layoutDirection, androidx.compose.ui.graphics.Canvas(ready), Size(w.toFloat(), h.toFloat()), draw)
            onDrawBehind { drawImage(ready, filterQuality = FilterQuality.None) }
        }) }
    }
}
