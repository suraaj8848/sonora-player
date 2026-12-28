@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
package app.sonora.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/** The hands and eyes of the tests that click through the real screens. */
abstract class Screens {
    protected val ways = mutableListOf<Way>()
    /** The phone's back button, or Escape. False when there is nowhere to go, which is when the phone leaves the app. */
    protected fun DesktopComposeUiTest.back(): Boolean { val w = runOnIdle { ways.lastOrNull { it.on } } ?: return false; runOnUiThread { w.back() }; repeat(12) { step() }; return true }
    protected fun app(w: Int = 1180, h: Int = 1000, test: DesktopComposeUiTest.(PlayerVm) -> Unit) = runDesktopComposeUiTest(w, h) {
        Online.init(); PcLink.init()
        val tone = File(Platform.music, "tone.flac").also { if (!it.exists()) runTool("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=300:d=30", "-metadata", "title=Local tone", it.path) }
        val engine = PcEngine()
        lateinit var vm: PlayerVm
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) // as on Android, where it begins at once
        javax.swing.SwingUtilities.invokeAndWait { vm = PlayerVm(scope, engine) }
        // The player ticks all the time, so the test must not wait for the screens to stand still.
        mainClock.autoAdvance = false
        setContent { CompositionLocalProvider(LocalBack provides ways) { AppTheme(vm.accent, vm.mode, vm.style) { Framed { LeavesFields { Zoomed(Bar.HEIGHT.dp) { Root(vm, Access(true, {}, {}), null) {} } } } } } }
        // The other test classes share this library, in any order.
        try { test(vm) } finally { engine.pause(); engine.close(); tone.delete(); Db.get().run { playlists().forEach { deletePlaylist(it.id) }; emptyTrash(Long.MAX_VALUE) } }
    }
    protected fun DesktopComposeUiTest.step() { mainClock.advanceTimeBy(64); Thread.sleep(15) }
    protected fun DesktopComposeUiTest.see(text: String, seconds: Int = 10, part: Boolean = true) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (System.nanoTime() < end) { step(); if (count(text, part) > 0) return }
        picture("missing"); throw AssertionError("not on screen: $text")
    }
    protected fun DesktopComposeUiTest.count(text: String, part: Boolean = true) = onAllNodes((hasText(text, part) or hasContentDescription(text, part)), true).fetchSemanticsNodes(false).size
    protected fun DesktopComposeUiTest.tap(text: String, part: Boolean = false, last: Boolean = false) {
        see(text, part = part)
        val n = onAllNodes(hasText(text, part) or hasContentDescription(text, part))
        val i = if (last) n.fetchSemanticsNodes().size - 1 else 0
        n[i].performClick(); repeat(12) { step() }
    }
    /** Turns the wheel over the row of buttons in the player. */
    protected fun DesktopComposeUiTest.aside() { onAllNodes(hasContentDescription("Share") and hasClickAction()).onLast().performMouseInput { moveTo(center); scroll(8f) }; repeat(30) { step() } }
    /** Scrolls the page until something is well inside the window. */
    protected fun DesktopComposeUiTest.reach(text: String) {
        repeat(40) {
            val h = onRoot().fetchSemanticsNode().size.height
            val at = onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes(false).firstOrNull()?.boundsInRoot
            if (at != null && at.height > 0 && at.bottom < h - 90 && at.top > 90) return
            onAllNodes(hasScrollAction()).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, 260f) }; repeat(8) { step() }
        }
        picture("missing"); throw AssertionError("not reached by scrolling: $text")
    }
    protected fun DesktopComposeUiTest.wait(what: String, seconds: Int = 15, f: () -> Boolean) { repeat(seconds * 60) { if (f()) return; step() }; picture("missing"); throw AssertionError("not reached: $what") }
    protected fun DesktopComposeUiTest.picture(name: String) { File("build/pictures").mkdirs(); ImageIO.write(captureToImage().toAwtImage(), "png", File("build/pictures/$name.png")) }

    protected fun PlayerVm.found() = (search as? Search.Found)?.sheet?.shelves.orEmpty().flatMap { it.tiles }
    protected val net = runCatching { java.net.InetAddress.getByName("music.youtube.com") }.isSuccess
}
