package app.sonora.player

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.graphics.ImageBitmap
import org.junit.Assert.assertTrue
import org.junit.Test

/** How long one picture of the window takes without a graphics card. */
class SpeedTest {
    @OptIn(ExperimentalComposeUiApi::class)
    private fun time(content: @Composable (Int) -> Unit): Double {
        var n by mutableIntStateOf(0)
        val scene = ImageComposeScene(1180, 760, Density(1f)) { MaterialTheme(darkColorScheme()) { Box(Modifier.fillMaxSize()) { content(n); Text("$n") } } }
        try { repeat(70) { n++; scene.render(it * 16_000_000L).close() }; val all = LongArray(40) { n++; val t = System.nanoTime(); scene.render((70L + it) * 16_000_000).close(); System.nanoTime() - t }; all.sort(); return all[20] / 1e6 } finally { scene.close() }
    }
    @Test fun theBackgroundIsCheap() {
        val r = java.util.Random(1); val scene = Pixels(160, 160, IntArray(25600) { (255 shl 24) or r.nextInt(0xFFFFFF) }).soft(5).let { Scene(it.image(), it.lightest()) }
        Scenes.put("speed", scene)
        val plain = time { }; val still = time { Backdrop("speed", 0.9f, 0.8f) }; val moving = time { Backdrop("speed", 0.5f + it % 40 / 100f, 0.8f) }
        println("one picture: plain %.1f ms, with background %.1f ms, background changing %.1f ms".format(plain, still, moving))
        assertTrue("$still", still < plain + 15)
    }

    /** Fingers that pinch, on a full page: the magnifying glass against a new layout for every size, which is how a pinch worked before. */
    @Test fun pinchingIsSmooth() {
        val glass = Lens()
        @Composable fun page() { Column(Modifier.fillMaxSize()) { repeat(24) { i -> Row(Modifier.fillMaxWidth().height(30.dp)) { repeat(6) { k -> Column(Modifier.weight(1f)) { Text("Song $i $k of the long list", maxLines = 1); Text("Artist $k", style = MaterialTheme.typography.bodySmall, maxLines = 1) } } } } } }
        val plain = time { page() }
        val lensed = time { n -> SideEffect { glass.zoomTo(androidx.compose.ui.geometry.Offset(500f, 300f), 1f + n % 60 / 20f) }; Magnified(glass) { page() } }
        val laid = time { n -> CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides Density(1f + n % 60 / 60f)) { page() } }
        println("one picture without a graphics card: still %.1f ms, magnifying glass %.1f ms, new layout %.1f ms".format(plain, lensed, laid))
        assertTrue("$lensed", lensed < 16)
    }
}
