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

/** Clicks through the real screens, drawn into memory only. Run inside tests/quiet-sound.sh. */
class UiTest {
    private val ways = mutableListOf<Way>()
    /** The phone's back button, or Escape. False when there is nowhere to go, which is when the phone leaves the app. */
    private fun DesktopComposeUiTest.back(): Boolean { val w = runOnIdle { ways.lastOrNull { it.on } } ?: return false; runOnUiThread { w.back() }; repeat(12) { step() }; return true }
    private fun app(w: Int = 1180, h: Int = 1000, test: DesktopComposeUiTest.(PlayerVm) -> Unit) = runDesktopComposeUiTest(w, h) {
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
    private fun DesktopComposeUiTest.step() { mainClock.advanceTimeBy(64); Thread.sleep(15) }
    private fun DesktopComposeUiTest.see(text: String, seconds: Int = 10, part: Boolean = true) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (System.nanoTime() < end) { step(); if (count(text, part) > 0) return }
        picture("missing"); throw AssertionError("not on screen: $text")
    }
    private fun DesktopComposeUiTest.count(text: String, part: Boolean = true) = onAllNodes((hasText(text, part) or hasContentDescription(text, part)), true).fetchSemanticsNodes(false).size
    private fun DesktopComposeUiTest.tap(text: String, part: Boolean = false, last: Boolean = false) {
        see(text, part = part)
        val n = onAllNodes(hasText(text, part) or hasContentDescription(text, part))
        val i = if (last) n.fetchSemanticsNodes().size - 1 else 0
        n[i].performClick(); repeat(12) { step() }
    }
    /** Turns the wheel over the row of buttons in the player. */
    private fun DesktopComposeUiTest.aside() { onAllNodes(hasContentDescription("Share") and hasClickAction()).onLast().performMouseInput { moveTo(center); scroll(8f) }; repeat(30) { step() } }
    /** Scrolls the page until something is well inside the window. */
    private fun DesktopComposeUiTest.reach(text: String) {
        repeat(40) {
            val h = onRoot().fetchSemanticsNode().size.height
            val at = onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes(false).firstOrNull()?.boundsInRoot
            if (at != null && at.height > 0 && at.bottom < h - 90 && at.top > 90) return
            onAllNodes(hasScrollAction()).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, 260f) }; repeat(8) { step() }
        }
        picture("missing"); throw AssertionError("not reached by scrolling: $text")
    }
    private fun DesktopComposeUiTest.wait(what: String, seconds: Int = 15, f: () -> Boolean) { repeat(seconds * 60) { if (f()) return; step() }; picture("missing"); throw AssertionError("not reached: $what") }
    private fun DesktopComposeUiTest.picture(name: String) { File("build/pictures").mkdirs(); ImageIO.write(captureToImage().toAwtImage(), "png", File("build/pictures/$name.png")) }

    private fun PlayerVm.found() = (search as? Search.Found)?.sheet?.shelves.orEmpty().flatMap { it.tiles }
    private val net = runCatching { java.net.InetAddress.getByName("music.youtube.com") }.isSuccess

    @Test fun localMusicPlaylistsEqualizerAndThemes() = app { vm ->
        tap("Downloads"); see("Local tone"); tap("Local tone"); wait("plays") { vm.now.playing }
        tap("More options for Local tone"); tap("Add to playlist"); tap("New playlist", last = true); see("Name"); onNode(hasSetTextAction() and hasText("Name")).performTextInput("My list"); tap("Save")
        wait("saved") { vm.playlists.any { it.name == "My list" && it.keys.size == 1 } }
        tap("Artists"); see("Unknown artist"); tap("Albums"); see("Unknown album"); picture("downloads")
        tap("Library"); see("Recently played"); picture("library"); tap("My list"); see("Local tone"); picture("my-list"); tap("More options for My list"); tap("Rename"); onNode(hasSetTextAction() and hasText("My list")).performTextReplacement("Better"); tap("Save"); see("Better")
        tap("More options for Better"); tap("Pin to the top"); wait("pinned") { vm.playlists.first().pinned }
        tap("More options for Better"); tap("Delete"); wait("deleted") { vm.playlists.none { it.name == "Better" } && vm.place == null }; see("Undo"); picture("undo"); tap("Undo"); wait("back again") { vm.playlists.any { it.name == "Better" && it.keys.size == 1 && it.pinned } }
        vm.deletePlaylist(vm.playlists.first { it.name == "Better" }); wait("deleted again") { vm.deleted.size == 1 }
        tap("Library"); tap("Recently deleted"); see("Playlists stay here for 30 days"); picture("recently-deleted"); tap("Restore"); wait("restored") { vm.playlists.any { it.name == "Better" } && vm.deleted.isEmpty() }; tap("Close")
        tap("Equalizer"); tap("Rock"); assertTrue(Eq.state.value.bands[0].gain > 0); see("Beats"); see("Room"); picture("equalizer"); Eq.set(Eq.state.value.copy(level = true)); tap("Party"); assertTrue(Eq.state.value.beats > 0.5f && Eq.state.value.level); tap("Flat"); assertEquals(EqSettings(level = true), Eq.state.value); Eq.set(EqSettings())
        tap("Settings"); tap("Spotify green"); assertEquals("Spotify green", ACCENTS[vm.accent].first); tap("Light"); assertEquals(2, vm.mode); picture("settings-light"); tap("Black"); tap("YouTube red")
        see("Sync with your phone"); reach("Pair a phone"); tap("Pair a phone"); see("The code works once"); picture("pairing"); tap("Cancel"); wait("closed") { PcLink.state.value.invite == null }
        reach(Platform.music.path); see(Platform.music.path)
    }

    private fun fake(n: Int) = Song("yt:" + "fake%07d".format(n), "Song ${"%02d".format(n)}", "Artist ${n % 3}", "YouTube", 60_000L + (20 - n) * 1000, null)

    /** Ticking, sorting, searching, dragging, covers and the download controls. No internet is needed. */
    @Test fun listsAndDownloadControls() = app { vm ->
        val songs = (1..12).map(::fake)
        vm.createPlaylist("Big", songs); vm.createPlaylist("Other", songs.take(3)); wait("two lists") { vm.playlists.size == 2 }
        tap("Library"); tap("Big"); see("Song 01"); tap("My order"); tap("Newest first"); see("Song 12"); picture("sorted")
        tap("Newest first"); tap("My order"); tap("Find in this list"); onNode(hasSetTextAction() and hasText("Find in this list")).performTextInput("11"); wait("one is left") { count("More options for Song") == 1 }; tap("Close search in this list")
        // Dragging by the handle.
        onNode(hasContentDescription("Drag Song 01"), true).performTouchInput { down(center); repeat(20) { moveBy(androidx.compose.ui.geometry.Offset(0f, 8f)) }; }
        repeat(6) { step() }; picture("dragging"); onNode(hasContentDescription("Drag Song 01"), true).performTouchInput { up() }
        wait("moved") { vm.playlists.first { it.name == "Big" }.keys.indexOf(songs[0].key) in 1..4 }; assertEquals(12, vm.playlists.first { it.name == "Big" }.keys.toSet().size)
        // Ticking several.
        onNode(hasText("Song 02")).performTouchInput { longClick() }; repeat(6) { step() }; tap("Song 03"); tap("Song 04"); see("3 selected"); picture("selected")
        tap("Remove selected from this playlist"); wait("removed") { vm.playlists.first { it.name == "Big" }.keys.size == 9 }; tap("Undo"); wait("and back") { vm.playlists.first { it.name == "Big" }.keys.size == 12 }
        // The mouse way: the right button opens the menu.
        onNode(hasText("Song 05")).performMouseInput { rightClick() }; see("Play next"); picture("menu"); onAllNodes(isRoot()).onLast().performMouseInput { click(androidx.compose.ui.geometry.Offset(700f, 60f)) }; repeat(30) { step() }; assertEquals("a click beside the menu closes it", 0, count("Play next"))
        assertNull("the right button plays nothing", vm.now.key)
        onNode(hasText("Song 02")).performTouchInput { longClick() }; repeat(6) { step() }; see("1 selected"); tap("Song 03"); tap("Add selected to a playlist"); tap("Other", last = true); see("Already in"); assertTrue(vm.picked.isEmpty())
        // Downloads with their controls. The songs do not exist, so nothing arrives.
        Downloads.pauseAll(true); val big = vm.playlists.first { it.name == "Big" }; val other = vm.playlists.first { it.name == "Other" }
        Db.get().run { sql.transaction { startBatch("p:${big.id}", "Big", big.keys); startBatch("p:${other.id}", "Other", other.keys); pauseBatches(listOf("p:${big.id}", "p:${other.id}"), true); songs.take(4).forEach { sql.exec("UPDATE download SET state=1, progress=100, uri=?, size=3000000 WHERE song=?", "file:/nowhere/${it.id}", it.key) }; sql.exec("UPDATE download SET state=2, error='This song is not available.' WHERE song=?", songs[11].key) } }
        Downloads.bump(); see("Paused • 4 of 12 songs"); see("1 failed"); see("Try again"); picture("download-bar")
        tap("Downloads"); tap("Downloaded"); see("Everything"); see("Playlists"); tap("Show songs of Big"); see("Song 05"); picture("downloads-groups")
        // The playlist keeps its own order (Song 01 was dragged down) until another one is chosen.
        fun above(a: String, b: String) = onAllNodes(hasText(a)).onFirst().fetchSemanticsNode().boundsInRoot.top < onAllNodes(hasText(b)).onFirst().fetchSemanticsNode().boundsInRoot.top
        assertTrue("own order", above("Song 02", "Song 01")); tap("My order"); tap("Title"); assertTrue("by title", above("Song 01", "Song 02")); tap("Title"); tap("My order"); assertTrue("own order again", above("Song 02", "Song 01"))
        tap("Hide songs of Big"); tap("Show songs of Other"); see("stored only once"); tap("Hide songs of Other")
        tap("Cancel download of Big"); see("Cancel, keep 4 songs"); picture("cancel-download"); tap("Cancel, keep 4 songs"); wait("only the finished ones are left") { vm.batch("p:${big.id}")?.keys?.size == 4 }
        tap("Remove download of Big"); tap("Remove"); wait("the rest belongs to the other list") { vm.batch("p:${big.id}") == null && vm.downloads.size == 3 && vm.downloads.values.all { it.state == Download.DONE } }
        tap("Download my library", last = true); see("Song", 5); tap("Close"); tap("Settings"); tap("End of this song"); assertTrue(Sleep.song.value); tap("End of this song"); assertTrue(!Sleep.song.value); picture("settings"); reach("Skip non-music parts"); picture("settings-2"); reach("Delete all downloads"); tap("Delete all downloads"); tap("Delete all"); wait("all gone") { vm.batches.isEmpty() && vm.downloads.isEmpty() }
        // A cover of the user's own.
        val png = java.io.ByteArrayOutputStream().also { ImageIO.write(java.awt.image.BufferedImage(900, 600, java.awt.image.BufferedImage.TYPE_INT_RGB).apply { createGraphics().run { color = java.awt.Color.ORANGE; fillRect(0, 0, 900, 600) } }, "png", it) }.toByteArray()
        vm.cover(big, PickedFile("c.png") { png.inputStream() }); wait("cover") { vm.playlists.first { it.name == "Big" }.art?.startsWith("data:image/jpeg") == true }; tap("Library"); repeat(20) { step() }; picture("cover")
        vm.cover(big, PickedFile("c.png") { "no picture".byteInputStream() }); see("not a picture")
    }

    /** Every screen in every theme, with a song on. */
    private fun DesktopComposeUiTest.themes(vm: PlayerVm, size: String, wide: Boolean, styles: List<Style>) {
        assumeTrue("no internet", net)
        wait("home", 30) { vm.pages[Music.HOME] is Load.Ready }; vm.load(Music.EXPLORE); wait("explore", 30) { vm.pages[Music.EXPLORE] is Load.Ready }
        vm.submit("coldplay yellow", "music_songs"); wait("results", 30) { vm.found().isNotEmpty() }; val hits = vm.found().mapNotNull { it.song }.take(6)
        vm.createPlaylist("Evening", hits); wait("playlist") { vm.playlists.any { it.name == "Evening" } }; vm.play(hits)
        // YouTube does not play for GitHub's computers. The pages look the same with a file from here.
        if (runCatching { wait("plays", 40) { vm.now.playing && vm.position > 300 } }.isFailure) { println("no sound from YouTube"); vm.play(vm.songs.filter { !it.online }.take(1)); wait("plays") { vm.now.playing && vm.position > 300 } }; vm.toggle()
        vm.theme(newAccent = ACCENTS.indexOfFirst { it.first == "Emerald" }, newMode = 1)
        for (s in styles) {
            vm.show(Tab.Settings); see("Theme"); tap(s.name); assertEquals(s, vm.style); assertEquals("a theme leaves the colour alone", "Emerald", ACCENTS[vm.accent].first); assertEquals(1, vm.mode)
            assertEquals(s.name, org.json.JSONObject(File(Platform.data, "ui.json").readText()).optString("style"))
            repeat(60) { step() }; picture("$size-${s.name}-5settings")
            vm.show(Tab.Home); see("Listen again", 20); repeat(80) { step() }; picture("$size-${s.name}-1home"); if (s == Style.Studio) see("Play something")
            vm.show(Tab.Explore); see("Moods & genres"); repeat(70) { step() }; picture("$size-${s.name}-2explore")
            vm.show(Tab.Library); see("Liked songs"); repeat(40) { step() }; picture("$size-${s.name}-3library")
            vm.open(Place.Mine(vm.playlists.first { it.name == "Evening" }.id)); repeat(60) { step() }; see("Evening"); picture("$size-${s.name}-4list")
            vm.show(Tab.Equalizer); see("Preamp"); repeat(20) { step() }; picture("$size-${s.name}-6eq")
            if (s.upright) { val was = Eq.state.value.bands[0].gain; onNode(hasContentDescription("31 Hz"), true).performTouchInput { click(topCenter + androidx.compose.ui.geometry.Offset(0f, 4f)) }; repeat(5) { step() }; assertTrue("the upright slider moves: $was", Eq.state.value.bands[0].gain > 14f); Eq.set(EqSettings()) }
            if (wide) tap("Lyrics, video and queue") else onNode(hasText(vm.now.item!!.title) and hasText(vm.now.item!!.artist)).performClick()
            repeat(90) { step() }; see(if (s == Style.Classic) "Queue" else "Up next"); picture("$size-${s.name}-7player")
            if (wide) tap("Lyrics, video and queue") else tap("Close the player"); repeat(50) { step() }
        }
        vm.style(Style.Classic); vm.theme(newAccent = ACCENTS.indexOfFirst { it.first == "YouTube red" }, newMode = 3)
    }
    @Test fun themesOnThePc() = app(1180, 760) { vm -> themes(vm, "pc", true, Style.entries.take(3)) }
    @Test fun moreThemesOnThePc() = app(1180, 760) { vm -> themes(vm, "pc", true, Style.entries.drop(3)) }
    @Test fun themesOnThePhone() = app(412, 880) { vm -> themes(vm, "phone", false, Style.entries.take(3)) }
    @Test fun moreThemesOnThePhone() = app(412, 880) { vm -> themes(vm, "phone", false, Style.entries.drop(3)) }

    /** Every theme with every colour, light, dark and black. */
    private fun DesktopComposeUiTest.colours(vm: PlayerVm, size: String) {
        assumeTrue("no internet", net)
        vm.load(Music.EXPLORE); wait("explore", 30) { vm.pages[Music.EXPLORE] is Load.Ready }; vm.submit("coldplay viva la vida", "music_songs"); wait("results", 30) { vm.found().isNotEmpty() }
        vm.play(vm.found().mapNotNull { it.song }.take(4)); wait("plays", 40) { vm.now.playing && vm.position > 300 }; vm.toggle()
        ACCENTS.forEachIndexed { i, (name, _) ->
            val s = Style.entries[i % Style.entries.size]; val mode = 1 + i % 3
            vm.style(s); vm.theme(newAccent = i, newMode = mode); assertEquals(s, vm.style); assertEquals(i, vm.accent)
            vm.show(Tab.Library); see("Liked songs"); repeat(45) { step() }; picture("$size-colour$i-$name-${s.name}-$mode")
        }
        // The big player in the light theme, where white text on a light page would be lost.
        for (s in Style.entries) {
            vm.style(s); vm.theme(newMode = 2); vm.show(Tab.Home); see("Listen again", 20); repeat(45) { step() }; picture("$size-light-${s.name}-home")
            if (size == "pc") tap("Lyrics, video and queue") else onNode(hasText(vm.now.item!!.title) and hasText(vm.now.item!!.artist)).performClick()
            repeat(60) { step() }; see(if (s == Style.Classic) "Queue" else "Up next"); picture("$size-light-${s.name}-player")
            if (size == "pc") tap("Lyrics, video and queue") else tap("Close the player"); repeat(40) { step() }
        }
        vm.style(Style.Classic); vm.theme(newAccent = ACCENTS.indexOfFirst { it.first == "YouTube red" }, newMode = 3)
    }
    @Test fun coloursOnThePc() = app(1180, 760) { vm -> colours(vm, "pc") }
    @Test fun coloursOnThePhone() = app(412, 880) { vm -> colours(vm, "phone") }

    /** What the YouTube key changes. The numbers and pictures are real, but Google's own answer is played from them, because the test has no key. */
    @Test fun withAndWithoutTheKey() = app(412, 880) { vm ->
        assumeTrue("no internet", net)
        vm.theme(newAccent = ACCENTS.indexOfFirst { it.first == "YouTube red" }, newMode = 3)
        vm.show(Tab.Settings); reach("YouTube API key"); see("Optional. Adds views"); repeat(20) { step() }; picture("key-0-settings")
        vm.submit("coldplay", "music_songs"); wait("results", 30) { vm.found().isNotEmpty() }; repeat(18) { step() }; assertTrue(vm.found().all { it.avatar == null }); picture("key-0-results")
        wait("the first ones are looked up one by one", 45) { vm.found().count { it.avatar != null } >= 6 }; repeat(200) { step() }; picture("key-0-later")
        var known = emptyList<Hit>()
        val f = okhttp3.OkHttpClient::class.java.getDeclaredField("interceptors").apply { isAccessible = true }; val before = f.get(Online.http)
        f.set(Online.http, listOf(okhttp3.Interceptor { c ->
            val u = c.request().url; if (u.host != "www.googleapis.com") return@Interceptor c.proceed(c.request())
            // The real numbers of exactly the songs the app asks for, as many as fit on the screen.
            if (u.encodedPath.endsWith("videos") && u.queryParameter("part") != "id") known = kotlinx.coroutines.runBlocking { u.queryParameter("id")!!.split(",").take(11).map { Online.look(Hit(Song("yt:$it", "", "", "", 0, null))) } }.filter { it.views > 0 && it.avatar != null }
            val items = known.mapIndexed { i, h -> if (u.encodedPath.endsWith("videos")) """{"id":"${h.song.key.removePrefix("yt:")}","snippet":{"channelId":"c$i"},"statistics":{"viewCount":"${h.views}"}}""" else """{"id":"c$i","snippet":{"thumbnails":{"default":{"url":"${h.avatar}"}}}}""" }
            okhttp3.Response.Builder().request(c.request()).protocol(okhttp3.Protocol.HTTP_2).code(200).message("").body("{\"items\":[${items.joinToString(",")}]}".toByteArray().let { okhttp3.ResponseBody.run { it.toResponseBody() } }).build()
        }))
        try {
            vm.show(Tab.Settings); reach("YouTube API key"); onNode(hasSetTextAction() and hasText("Paste key")).performTextInput("test-key"); repeat(10) { step() }; picture("key-1-typed"); reach("Check and save"); tap("Check and save"); see("Key saved. It works."); see("A key is saved"); repeat(10) { step() }; picture("key-1-settings")
            vm.submit("coldplay ", "music_songs"); wait("views at once", 30) { vm.found().count { it.avatar != null } >= 9 }; repeat(40) { step() }; picture("key-1-results")
        } finally { f.set(Online.http, before); Secrets.save("", "yt") }
    }

    /** White text on the colour of any cover, and black text in the light theme. */
    @Test fun textIsReadableOnEveryCover() {
        fun ratio(a: Float, b: Float) = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
        val r = java.util.Random(7)
        repeat(3000) {
            val c = androidx.compose.ui.graphics.Color(r.nextFloat(), r.nextFloat(), r.nextFloat()); fun l(x: androidx.compose.ui.graphics.Color) = 0.2126f * lin(x.red) + 0.7152f * lin(x.green) + 0.0722f * lin(x.blue)
            assertTrue("$c", ratio(l(c.behind(true)), 1f) > 7f); assertTrue("$c", ratio(l(c.behind(false)), 0.007f) > 7f)
        }
        val red = 0xFFCC2020.toInt(); val grey = 0xFF808080.toInt()
        assertTrue(mainColour(IntArray(900) { if (it % 4 == 0) red else grey }).let { it.red > .7f && it.green < .2f }); assertTrue(mainColour(IntArray(900) { grey }).let { it.red == it.green }); mainColour(IntArray(0))
        val white = Pixels(20, 10, IntArray(200) { -1 }); assertTrue(white.soft(5).all.all { it == -1 }); assertEquals(1f, white.lightest(), .01f); assertEquals(0f, Pixels(1, 1, intArrayOf(0xFF000000.toInt())).soft(5).lightest(), .01f)
    }
    @Test fun largeCoversAreSharp() {
        val a = "https://yt3.googleusercontent.com/7RK5=w120-h120-l90-rj"
        assertEquals("https://yt3.googleusercontent.com/7RK5=w720-h720-l90-rj", sharp(a)); assertEquals("https://lh3.googleusercontent.com/x=w720-h720", sharp("https://lh3.googleusercontent.com/x=w60-h60"))
        for (x in listOf(null, 5, "", "https://i.ytimg.com/vi/abc/hqdefault.jpg", "data:image/jpeg;base64,=w60-h60", "https://lh3.googleusercontent.com/x=w800-h800", "https://lh3.googleusercontent.com/x=w400-h225", "https://lh3.googleusercontent.com/x=w99999999999-h99999999999", "/home/a=w60-h60.jpg")) assertNull("$x", sharp(x))
        if (net) assertTrue(java.net.URI("https://yt3.googleusercontent.com/7RK5kFu8RjjulsxsPCJ55wmJLchKaaIRAYih0ldj--RGbnOOdA0U2vmLWyVfjPW82nR-Dwm2r8PhEi61=w720-h720-l90-rj").toURL().openStream().use { ImageIO.read(it) }.width >= 500)
    }
    private fun lin(v: Float) = if (v <= .04045f) v / 12.92f else Math.pow((v + .055) / 1.055, 2.4).toFloat()

    /** Every press of back takes exactly the last step away. Pages and results are made up, so no internet is needed. */
    @Test fun backGoesOneStepAtATime() = app(430, 900) { vm ->
        fun page(n: String, count: Int = 30) = Ref("VL$n").also { r -> vm.pages[r] = Load.Ready(Sheet(listOf(Shelf("", "loose", null, (1..count).map { Tile("$n song $it", "x", null, false, fake(it).copy(key = "yt:$n${"%06d".format(it)}".take(14), title = "$n song $it"), null) })), title = "Page $n")) }
        fun at() = vm.tab to (vm.place as? Place.Online)?.page?.id
        fun answer(vararg pages: Ref) { vm.trail.last().look.run { job?.cancel(); found = Search.Found(Sheet(listOf(Shelf("", "loose", null, (1..40).map { Tile("$asked hit $it", "x", null, false, fake(it), null) } + pages.map { p -> Tile("$asked list ${p.id}", "x", null, false, null, p) })))) }; repeat(12) { step() } }
        val a = page("A"); val b = page("B"); val c = page("C"); vm.pages[Music.EXPLORE] = Load.Ready(Sheet(listOf(Shelf("", "loose", null, listOf(Tile("Playlist A", "x", null, false, null, a), Tile("Playlist B", "x", null, false, null, b))))))
        assertTrue("leaves the app from Home", !back())
        // Home, Explore, a playlist, and the same way back.
        tap("Explore"); tap("Playlist A"); see("A song 1"); assertEquals(Tab.Explore to "VLA", at())
        assertTrue(back()); see("Playlist B"); assertEquals(Tab.Explore to null, at()); assertTrue(back()); assertEquals(Tab.Home to null, at()); assertTrue(!back())
        // Another branch from the middle of the way, and sections in the order they were visited.
        tap("Library"); tap("Explore"); tap("Playlist A"); back(); tap("Playlist B"); see("B song 1"); tap("Downloads"); tap("Settings")
        for (want in listOf(Tab.Downloads to null, Tab.Explore to "VLB", Tab.Explore to null, Tab.Library to null, Tab.Home to null)) { assertTrue(back()); assertEquals(want, at()) }
        assertTrue(!back())
        // Search: a result, back to the same results at the same height, another result.
        tap("Explore"); onNode(hasSetTextAction()).performClick(); onNode(hasSetTextAction()).performTextInput("first"); onNode(hasSetTextAction()).performImeAction(); repeat(5) { step() }; answer(a, b); see("first hit 1")
        reach("first list VLB"); tap("first list VLB"); see("B song 1"); assertEquals(0, count("first hit 1", false))
        tap("Back"); see("first list VLB"); assertEquals("not at the same height", 0, count("first hit 1", false)); tap("first list VLA"); see("A song 1"); back()
        // Another search is another step. Words that were only typed do not count.
        onNode(hasSetTextAction()).performTextReplacement("second"); onNode(hasSetTextAction()).performImeAction(); repeat(5) { step() }; answer(c); see("second hit 1"); assertEquals("second", vm.query)
        onNode(hasSetTextAction()).performTextReplacement("thi"); repeat(5) { step() }; back(); assertEquals("second", vm.query); see("second hit 1")
        back(); assertEquals("first", vm.query); see("first list VLB"); assertEquals(Tab.Search to null, at()); back(); assertEquals(Tab.Explore to null, at()); assertEquals("", vm.query); back(); assertTrue(!back())
        // The chips narrow the same search, so they are no step.
        vm.submit("chips"); answer(a); vm.submit("chips", "albums"); answer(b); back(); assertEquals(Tab.Home to null, at())
        // Open things close first: the ticked songs, then the page.
        tap("Explore"); tap("Playlist A"); see("A song 1"); vm.picked += "yt:x"; repeat(12) { step() }; back(); assertTrue(vm.picked.isEmpty()); assertEquals(Tab.Explore to "VLA", at()); back(); back()
        // A playlist that was deleted meanwhile is skipped.
        vm.createPlaylist("Gone"); wait("made") { vm.playlists.any { it.name == "Gone" } }; tap("Library"); vm.open(Place.Mine(vm.playlists.first { it.name == "Gone" }.id)); see("Gone"); tap("Downloads"); vm.deletePlaylist(vm.playlists.first { it.name == "Gone" }); wait("deleted") { vm.playlists.none { it.name == "Gone" } }
        back(); wait("skipped") { at() == Tab.Library to null && vm.place == null }; back(); assertEquals(Tab.Home to null, at()); assertTrue(!back())
        // A very long way stays bounded and still ends at Home.
        repeat(100) { vm.open(Place.Online(if (it % 2 == 0) a else b)) }; var n = 0; while (vm.canGoBack) { vm.back(); n++ }; assertTrue("$n", n in 50..60); assertEquals(Tab.Home to null, at())
    }

    /** Ctrl with + and - changes the size of everything, also of menus and dialogs, and the size is remembered. */
    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test fun zoomWithTheKeyboard() = app(1180, 760) { vm ->
        fun press(k: androidx.compose.ui.input.key.Key, ctrl: Boolean = true, shift: Boolean = false, alt: Boolean = false) = runOnUiThread { Zoom.key(androidx.compose.ui.input.key.KeyEvent(k, androidx.compose.ui.input.key.KeyEventType.KeyDown, isCtrlPressed = ctrl, isShiftPressed = shift, isAltPressed = alt)) }.also { repeat(12) { step() } }
        fun height(t: String) = onAllNodes(hasText(t)).fetchSemanticsNodes().first().boundsInRoot.height
        val k = androidx.compose.ui.input.key.Key
        fun saved() = org.json.JSONObject(File(Platform.data, "ui.json").readText()).optString("zoom")
        tap("Settings"); see("Theme"); val normal = height("Theme"); assertEquals(100, Zoom.percent)
        // Without Ctrl these are ordinary letters, and other keys are left alone.
        assertTrue(!press(k.Equals, ctrl = false) && !press(k.Minus, ctrl = false) && !press(k.Equals, alt = true) && !press(k.A) && !press(k.DirectionUp)); assertEquals(100, Zoom.percent)
        assertTrue(press(k.Equals, shift = true)); assertTrue(press(k.Equals)); assertTrue(press(k.NumPadAdd)); assertEquals(150, Zoom.percent); see("Size 150%")
        assertEquals(1.5f, height("Theme") / normal, .08f); wait("remembered") { saved() == "150" }; picture("zoom-150")
        // Menus and dialogs grow as well.
        tap("Library"); tap("New playlist", last = true); see("Name"); val big = height("Save"); picture("zoom-150-dialog"); tap("Cancel")
        repeat(20) { press(k.Plus) }; assertEquals(200, Zoom.percent); picture("zoom-200"); see("Library")
        assertTrue(press(k.Zero)); assertEquals(100, Zoom.percent); see("Normal size"); tap("New playlist", last = true); see("Name"); assertEquals(1.5f, big / height("Save"), .08f); tap("Cancel")
        repeat(20) { press(k.NumPadSubtract) }; assertEquals(50, Zoom.percent); picture("zoom-50"); press(k.Minus); assertEquals(50, Zoom.percent)
        // The wheel goes in the same steps, and tiny turns count once they make a whole one.
        runOnUiThread { press(k.Zero); repeat(3) { Zoom.wheel(-1f) } }; assertEquals(150, Zoom.percent); runOnUiThread { repeat(4) { Zoom.wheel(.25f) } }; assertEquals(125, Zoom.percent)
        runOnUiThread { repeat(3) { Zoom.wheel(.25f) }; Zoom.wheel(-.25f); Zoom.wheel(Float.NaN); Zoom.wheel(.5f) }; assertEquals(125, Zoom.percent); runOnUiThread { repeat(90) { Zoom.wheel(1f) } }; assertEquals(50, Zoom.percent)
        press(k.NumPad0); wait("remembered") { saved() == "100" }
    }

    /** Two fingers enlarge the place under the pointer. The layout stays, the wheel moves the view first and the page after it. */
    @Test fun magnifyingGlass() = app(1180, 760) { vm ->
        fun box(t: String) = onAllNodes(hasText(t)).fetchSemanticsNodes().first().let { it.positionInRoot to it.size }
        fun fingers(vararg m: Pinch.Move, end: Boolean = true) = runOnUiThread { lens.pinch(Pinch.Phase.BEGIN, Pinch.Move(1.0)); m.forEach { lens.pinch(Pinch.Phase.MOVE, it) }; if (end) lens.pinch(Pinch.Phase.END, m.last()) }
        fun calm() = wait("rests") { step(); val a = Triple(lens.scale, lens.x, lens.y); repeat(3) { step() }; a == Triple(lens.scale, lens.x, lens.y) }
        tap("Settings"); see("Colour"); val root = onAllNodes(isRoot())[0]; val (p, size) = box("Colour"); val spot = androidx.compose.ui.geometry.Offset(p.x + 5, p.y + 5)
        root.performMouseInput { moveTo(spot) }; repeat(3) { step() }
        fingers(Pinch.Move(1.4), Pinch.Move(2.0)); calm(); assertEquals(2f, lens.scale, .001f); assertEquals(100, Zoom.percent)
        val (q, larger) = box("Colour"); assertEquals("no new layout", size, larger); assertEquals(spot.x - 10, q.x, 1.5f); assertEquals(spot.y - 10, q.y, 1.5f); picture("lens-200")
        // A click reaches what is seen there.
        val chip = onAllNodes(hasText("Emerald")).fetchSemanticsNodes().first().boundsInRoot; root.performMouseInput { click(chip.center) }; repeat(4) { step() }; assertEquals("Emerald", ACCENTS[vm.accent].first)
        // The wheel moves the view to its edge, and then the page scrolls.
        val y = lens.y; root.performMouseInput { moveTo(spot); scroll(1f) }; calm(); assertEquals(y - 100, lens.y, 1f)
        repeat(30) { root.performMouseInput { scroll(1f) } }; calm(); assertEquals(-760f, lens.y, 1f); see("Sleep timer"); assertTrue("the page scrolled", box("Sleep timer").first.y < 760f)
        root.performMouseInput { scroll(-3f, ScrollWheel.Horizontal) }; repeat(20) { root.performMouseInput { scroll(-5f, ScrollWheel.Horizontal) } }; calm(); assertEquals(0f, lens.x, 1f)
        // Never past the ends, whatever arrives, and nearly normal becomes normal.
        fingers(Pinch.Move(900.0)); calm(); assertEquals(Lens.MOST, lens.scale, .001f); picture("lens-500")
        fingers(Pinch.Move(Double.NaN), Pinch.Move(0.0), Pinch.Move(-3.0), Pinch.Move(Double.POSITIVE_INFINITY), Pinch.Move(1.0, Double.NaN, 1.0)); calm(); assertEquals(Lens.MOST, lens.scale, .001f)
        fingers(Pinch.Move(1.03 / 5)); calm(); assertEquals(Triple(1f, 0f, 0f), Triple(lens.scale, lens.x, lens.y)); assertEquals(100, Zoom.percent)
        // Both together, and Ctrl+0 ends both.
        fingers(Pinch.Move(3.0)); runOnUiThread { Zoom.larger(); Zoom.larger() }; calm(); assertEquals(3f, lens.scale, .001f); assertEquals(125, Zoom.percent)
        runOnUiThread { lens.reset(); Zoom.to(100) }; calm(); assertEquals(1f, lens.scale, 0f)
    }

    /** Far more fingers than a touchpad has, from many threads, while the screen is busy: nothing blocks and no part of the way is lost. */
    @Test fun aFloodOfFingers() {
        var x = 0.0; var moves = 0; var ends = 0; val hand = Pinch.Hand { p, m -> if (p == Pinch.Phase.MOVE) { x += m.x; moves++; if (moves % 50 == 0) Thread.sleep(2) } else ends++ }
        val t = System.nanoTime(); val all = List(8) { Thread { repeat(50_000) { i -> hand.give(if (i % 500 == 499) Pinch.Phase.END else Pinch.Phase.MOVE, Pinch.Move(1.5, 1.0, 0.0)) } }.apply { start() } }
        all.forEach { it.join(20_000); assertTrue("a thread hangs", !it.isAlive) }
        val done = java.util.concurrent.CountDownLatch(1); javax.swing.SwingUtilities.invokeLater { done.countDown() }; assertTrue("the screen hangs", done.await(20, java.util.concurrent.TimeUnit.SECONDS))
        javax.swing.SwingUtilities.invokeAndWait { assertEquals(8 * (50_000 - 100).toDouble(), x, 0.0); assertEquals(800, ends) }
        println("400000 signals became $moves steps in ${(System.nanoTime() - t) / 1_000_000} ms")
    }

    /** Everything at once and without sense: the app must stay usable and never show an empty edge. */
    @Test fun wildFingers() = app(1180, 760) { vm ->
        val r = java.util.Random(7); var worst = 0L; tap("Settings")
        repeat(900) { i ->
            val t = System.nanoTime()
            runOnUiThread {
                when (r.nextInt(12)) {
                    0 -> lens.pinch(Pinch.Phase.BEGIN, Pinch.Move(1.0)); 1 -> lens.pinch(Pinch.Phase.END, Pinch.Move(r.nextDouble()))
                    in 2..5 -> lens.pinch(Pinch.Phase.MOVE, Pinch.Move(r.nextDouble() * 4, r.nextGaussian() * 90, r.nextGaussian() * 90))
                    6 -> lens.pan(androidx.compose.ui.geometry.Offset(r.nextFloat() * 4000 - 2000, r.nextFloat() * 4000 - 2000), r.nextBoolean())
                    7 -> lens.pinched(r.nextGaussian()); 8 -> lens.fly(androidx.compose.ui.unit.Velocity(r.nextFloat() * 9000 - 4500, r.nextFloat() * 9000 - 4500))
                    9 -> if (i % 9 == 0) { if (r.nextBoolean()) Zoom.larger() else Zoom.smaller() }; 10 -> if (i % 5 == 0) vm.show(Tab.entries[r.nextInt(Tab.entries.size)]); else -> if (i % 7 == 0) lens.reset()
                }
            }
            step(); worst = maxOf(worst, System.nanoTime() - t)
            assertTrue("$i: ${lens.scale} ${lens.x} ${lens.y}", lens.scale in 1f..Lens.MOST && lens.x <= .5f && lens.y <= .5f && lens.x >= 1180 * (1 - lens.scale) - 1.5f && lens.y >= 760 * (1 - lens.scale) - 1.5f)
        }
        println("worst step ${worst / 1_000_000} ms"); runOnUiThread { lens.reset(); Zoom.to(100) }; wait("normal again") { step(); lens.scale == 1f }
        tap("Library"); see("New playlist"); tap("Settings"); see("Theme"); assertTrue("${worst / 1_000_000} ms", worst < 3_000_000_000)
    }

    private val side = "Width of the sidebar"
    private val right = "Width of the player"
    private fun DesktopComposeUiTest.edge(n: String) = onAllNodes(hasContentDescription(n), true).fetchSemanticsNodes().single().boundsInRoot.center.x
    /** In small steps like a hand. The edge moves along, so every step starts where the edge is now. */
    private fun DesktopComposeUiTest.pull(n: String, to: Float, steps: Int = 12) {
        val node = onNode(hasContentDescription(n), true); node.performMouseInput { moveTo(center); press() }; val from = edge(n)
        repeat(steps) { i -> val want = from + (to - from) * (i + 1) / steps; val at = edge(n); node.performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(center.x + (want - at), center.y)) }; repeat(2) { step() } }
        node.performMouseInput { release() }; repeat(6) { step() }
    }
    private fun DesktopComposeUiTest.twice(n: String) { mainClock.advanceTimeBy(1000); onNode(hasContentDescription(n), true).performMouseInput { doubleClick() }; repeat(6) { step() } }
    private fun DesktopComposeUiTest.centred(end: Float = 1180f) {
        val s = onAllNodes(hasSetTextAction()).fetchSemanticsNodes().first().boundsInRoot
        assertEquals("the search is in the middle", (edge(side) + end) / 2, s.center.x, 2f); assertTrue("$s", s.left >= edge(side) && s.right <= end)
    }
    private fun DesktopComposeUiTest.player(vm: PlayerVm) { tap("Downloads"); tap("Local tone"); wait("plays") { vm.now.playing }; vm.toggle(); tap("Lyrics, video and queue") }

    @Test fun sidebarCanBeDragged() = app(1180, 760) { vm ->
        fun ui() = org.json.JSONObject(File(Platform.data, "ui.json").readText())
        see("New playlist"); assertEquals(232f, edge(side), 1.5f); centred(); picture("panels-normal")
        pull(side, 380f); assertEquals(380f, edge(side), 2f); centred(); assertEquals(380.0, ui().optDouble("sidebar"), 2.0); picture("panels-wide")
        // Past the ends the edge stays, and comes along again once the hand is back.
        pull(side, 900f); assertEquals(460f, edge(side), 1.5f); centred()
        pull(side, 170f); assertEquals(208f, edge(side), 1.5f); see("New playlist"); picture("panels-least")
        // Pulled very narrow it becomes icons, and back again.
        pull(side, 60f); assertEquals(72f, edge(side), 1.5f); assertEquals(0, count("New playlist")); centred(); assertEquals("true", ui().optString("sidebar-small")); picture("panels-icons")
        tap("Library"); assertEquals(Tab.Library, vm.tab); tap("Make the sidebar wide"); assertEquals(208f, edge(side), 1.5f)
        tap("Make the sidebar small"); pull(side, 300f); assertEquals(300f, edge(side), 2f); see("New playlist"); assertEquals("false", ui().optString("sidebar-small"))
        // A new start reads the same width again.
        assertEquals(300f, SidePanel("sidebar", 232f, 208f, 460f, 72f).width(2000f), 2f)
        // One click changes nothing, two bring back the normal width.
        mainClock.advanceTimeBy(1000); onNode(hasContentDescription(side), true).performMouseInput { click() }; repeat(6) { step() }; assertEquals(300f, edge(side), 2f)
        twice(side); assertEquals(232f, edge(side), 1.5f); assertEquals(232, ui().optInt("sidebar"))
    }

    private fun panels(styles: List<Style>) = app(1180, 760) { vm ->
        player(vm)
        for (s in styles) {
            val normal = if (s == Style.Studio) 88f else 232f
            vm.style(s); repeat(20) { step() }; assertEquals(normal, edge(side), 1.5f); assertEquals(780f, edge(right), 2f); centred(edge(right))
            pull(right, 600f); assertEquals(600f, edge(right), 2f); centred(edge(right)); picture("panels-$s-player")
            pull(right, 1170f); assertEquals(880f, edge(right), 2f); pull(side, 420f); assertEquals(420f, edge(side), 2f); centred(edge(right)); picture("panels-$s-both")
            // The page keeps its share, whatever is pulled.
            pull(right, 100f); assertTrue("page ${edge(right) - edge(side)}", edge(right) - edge(side) >= 318f); see("Local tone"); picture("panels-$s-page")
            twice(right); twice(side); assertEquals(normal, edge(side), 1.5f); assertEquals(780f, edge(right), 2f)
        }
    }
    @Test fun bothPanelsCanBeDragged() = panels(Style.entries.take(3))
    @Test fun bothPanelsCanBeDraggedInMoreThemes() = panels(Style.entries.drop(3))

    /** With a zoom the same rules hold, also where the window becomes so small that it counts as a phone. */
    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test fun panelsWithZoom() = app(1180, 760) { vm ->
        val k = androidx.compose.ui.input.key.Key
        fun zoom(key: androidx.compose.ui.input.key.Key) { runOnUiThread { Zoom.key(androidx.compose.ui.input.key.KeyEvent(key, androidx.compose.ui.input.key.KeyEventType.KeyDown, isCtrlPressed = true)) }; repeat(12) { step() } }
        player(vm); zoom(k.Plus); zoom(k.Plus); assertEquals(125, Zoom.percent)
        pull(side, 500f); pull(right, 200f); assertTrue("${edge(side)} ${edge(right)} ${Zoom.percent}", edge(right) - edge(side) >= 318f * 1.25f); centred(edge(right)); picture("panels-zoomed")
        zoom(k.Plus); assertEquals(0, count(side)); see("Local tone"); picture("panels-zoomed-phone")
    }

    /** Two fingers sideways move the first long row of a page, and a little up or down with it does not move the page. */
    private fun DesktopComposeUiTest.swipes(vm: PlayerVm, page: Ref) {
        val row = (vm.pages[page] as Load.Ready).sheet.shelves.first { it.kind == "cards" && it.tiles.size > 8 }
        val first = row.tiles[0].title
        fun place() = onAllNodes(hasText(first), true).fetchSemanticsNodes(false).firstOrNull()?.boundsInRoot
        repeat(30) { if (place() == null) { onRoot().performMouseInput { moveTo(center); scroll(2f) }; repeat(12) { step() } } }
        val was = place()!!
        onRoot().performMouseInput { moveTo(was.center); repeat(3) { scroll(1f, androidx.compose.ui.test.ScrollWheel.Horizontal); scroll(0.3f) } }; repeat(30) { step() }
        val now = place(); assertTrue("$first: $was, then $now", now == null || now.right < was.right - 40 && now.top == was.top)
    }

    @Test fun aSwipeKeepsItsDirection() {
        val s = Sideways
        assertEquals(listOf(false, false, true, false), listOf(s.astray(1f, 0f, 1000), s.astray(1f, 0.4f, 1050), s.astray(0f, 1f, 1100), s.astray(1f, 0f, 1150)))
        assertEquals(listOf(false, true, false), listOf(s.astray(0f, 1f, 2000), s.astray(1f, 0f, 2050), s.astray(1f, 0f, 2300)))
    }

    @Test fun homeExploreAndPages() = app { vm ->
        assumeTrue("no internet", net)
        wait("home", 30) { ((vm.pages[Music.HOME] as? Load.Ready)?.sheet?.shelves?.size ?: 0) >= 2 }; see("Workout"); repeat(80) { step() }; picture("home"); swipes(vm, Music.HOME)
        tap("Workout"); wait("mood", 30) { vm.pages.any { (k, l) -> k.params != null && l is Load.Ready } }; tap("Workout")
        tap("Explore"); wait("explore", 30) { vm.pages[Music.EXPLORE] is Load.Ready }; see("New releases"); repeat(80) { step() }; picture("explore"); swipes(vm, Music.EXPLORE)
        // Podcast, artist, album: open, save, play.
        vm.submit("rap", "podcasts"); wait("podcasts", 30) { vm.found().isNotEmpty() }
        val pod = vm.found().first { it.page?.id?.startsWith("MPSP") == true }; vm.go(pod, emptyList()); see("Save", 30); repeat(60) { step() }; picture("podcast"); tap("Save"); wait("podcast saved") { vm.saved.any { it.page.id == pod.page!!.id } }
        val sheet = (vm.pages[pod.page] as Load.Ready).sheet; assertTrue(sheet.songs.isNotEmpty())
        tap("Back"); vm.submit("eminem", "artists"); wait("artists", 30) { vm.found().firstOrNull()?.title == "Eminem" }
        val artist = vm.found()[0]; assertTrue(artist.round); vm.go(artist, emptyList()); see("Top songs", 30); repeat(60) { step() }; picture("artist"); tap("Save"); wait("artist saved") { vm.saved.size == 2 }
        tap("Play", last = false); wait("artist plays", 40) { vm.now.playing }; assertTrue(vm.now.item!!.artist, vm.now.item!!.artist.contains("Eminem"))
        vm.submit("the marshall mathers lp", "albums"); wait("albums", 30) { vm.found().any { it.page?.id?.startsWith("MPREb") == true } }
        vm.open(Place.Online(vm.found().first { it.page != null }.page!!)); wait("album", 30) { ((vm.pages.values.last { true } as? Load.Ready) != null) && vm.place.let { p -> (vm.pages[(p as Place.Online).page] as? Load.Ready)?.sheet?.songs?.size ?: 0 } > 5 }; repeat(60) { step() }; picture("album")
        tap("Library"); tap("Podcasts"); see(pod.title); tap("Artists"); see("Eminem"); tap("Artists"); picture("library-saved")
        vm.saved.forEach { vm.toggleSaved(it.page, Sheet(emptyList())) }; wait("removed") { vm.saved.isEmpty() }
    }

    /** The row under the title: counts, comments, and a download button that goes grey. */
    @Test fun whatCanBeDoneWithTheSong() = app(1180, 900) { vm ->
        assumeTrue("no internet", net)
        // Another person's key is never in the code. The file is named from outside, and the answer is the same without one.
        System.getenv("SONORA_TEST_KEY")?.let { File(it).takeIf(File::exists)?.let { f -> Secrets.save(f.readText().trim(), "yt") } }
        try {
            val s = Song("yt:jNQXAC9IVRw", "Me at the zoo", "jawed", "", 19_000, null)
            vm.play(listOf(s)); wait("plays", 40) { vm.now.playing }; runOnIdle { vm.toggle() } // It is short, and the next song would come.
            for (style in listOf(Style.Classic, Style.Cinema, Style.Gallery)) {
                runOnIdle { vm.style(style) }; repeat(20) { step() }
                if (count("Share") == 0) tap("Lyrics, video and queue")
                see("views", 30); see("Comments"); see("Mix"); picture("actions-$style")
            }
            assertTrue("likes are counted", count("Like", false) == 1 && Regex("\\d+(\\.\\d)?M").containsMatchIn(texts()))
            tap("Comments", last = true); wait("comments", 30) { count("Likes") > 2 }; picture("comments"); back()
            // Before, during and after.
            fun buttons(name: String) = onAllNodes(hasContentDescription(name) and hasClickAction()).fetchSemanticsNodes(false)
            assertEquals("in the player and in the bar", 2, buttons("Download").size)
            tap("Download"); wait("downloaded", 90) { vm.downloads[s.key]?.state == Download.DONE }; repeat(20) { step() }; picture("actions-downloaded")
            assertEquals(2, buttons("Already downloaded").size); assertEquals(0, buttons("Download").size)
            assertTrue("grey and without effect", buttons("Already downloaded").all { it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled) })
            // The heart: one tap for Liked songs, and from there on to every other list. The thumb with the number shows the same.
            tap("Put into Liked songs"); wait("liked") { s.key in vm.liked }; see("Change"); assertEquals(1, count("Unlike", false)); picture("heart"); tap("Change"); see("Save to"); see("Done"); picture("save")
            tap("New playlist", last = true); see("Name"); onNode(hasSetTextAction() and hasText("Name")).performTextInput("Zoo"); onAllNodes(hasText("Save") and hasClickAction()).onLast().performClick(); wait("made") { vm.playlists.any { it.name == "Zoo" && s.key in it.keys } }
            runOnIdle { vm.saving = s }; see("Save to"); repeat(40) { step() }; tap("Zoo", last = true); wait("out again") { vm.playlists.first { it.name == "Zoo" }.keys.isEmpty() }; tap("Zoo", last = true); wait("and in") { vm.playlists.first { it.name == "Zoo" }.keys == listOf(s.key) }; tap("Done"); wait("closed") { step(); vm.saving == null }
            // Every button of the row is there, in the order of YouTube Music, and nothing of it is a second line.
            val y0 = onAllNodes(hasContentDescription("Share")).fetchSemanticsNodes(false).first().positionInRoot.y
            val row = listOf("Unlike", "Dislike", "Comments", "Share", "Already downloaded", "Save to a playlist", "Lyrics", "Start radio", "Live chat").map { n -> onAllNodes(hasContentDescription(n)).fetchSemanticsNodes(false).map { it.positionInRoot }.filter { kotlin.math.abs(it.y - y0) < 4 }.also { assertTrue("$n is in the row", it.isNotEmpty()) }.first() }
            assertEquals("one line", 1, row.map { it.y.toInt() }.toSet().size); assertEquals("in order", row.map { it.x }.sorted(), row.map { it.x })
            val x0 = row.last().x; aside()
            assertTrue("the wheel moves it", onAllNodes(hasContentDescription("Live chat")).fetchSemanticsNodes(false).last().positionInRoot.x < x0 - 60); picture("actions-moved")
            runOnIdle { vm.dislike(s) }; wait("no longer liked") { s.key !in vm.liked && s.key in vm.disliked }; runOnIdle { vm.dislike(s) }
            runOnIdle { vm.removeDownload(s) }; wait("free again") { step(); buttons("Download").size == 2 }
        } finally { Secrets.save("", "yt") }
    }
    private fun DesktopComposeUiTest.texts() = onAllNodes(hasText("", true), true).fetchSemanticsNodes(false).joinToString("|") { n -> n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text).orEmpty().joinToString { it.text } }

    @Test fun searchPlayVideoLyricsAndDownload() = app { vm ->
        assumeTrue("no internet", net)
        onNode(hasSetTextAction()).performTextInput("rap"); wait("suggestions") { vm.suggestions.isNotEmpty() }; onNode(hasSetTextAction()).performImeAction()
        wait("mixed results", 30) { vm.found().isNotEmpty() }
        val ids = vm.found().mapNotNull { it.page?.id }
        assertTrue("songs", vm.found().any { it.song != null }); assertTrue("playlists: $ids", ids.any { it.startsWith("VL") }); assertTrue("podcasts: $ids", ids.any { it.startsWith("MPSP") }); assertTrue("artists: $ids", ids.any { it.startsWith("UC") })
        assertTrue("episodes", vm.found().any { it.song != null && it.sub.startsWith("Episode") })
        wait("channel pictures", 60) { vm.found().any { it.avatar != null } }; repeat(60) { step() }; picture("search-all")
        for (k in listOf("albums", "featured", "playlists", "episodes", "profiles", "videos")) { vm.submit("rap", k); wait("results: $k", 30) { vm.found().size > 3 || vm.search is Search.Failed }; assertTrue(k, vm.search is Search.Found) }
        vm.submit("rick astley never gonna give you up", "music_songs"); wait("results", 30) { vm.found().isNotEmpty() }
        wait("views without a key", 40) { vm.found()[0].let { "views" in it.sub && it.avatar != null } }; see("views"); picture("search")
        val first = vm.found()[0].song!!
        tap(first.title); wait("plays", 40) { vm.now.playing && vm.position > 500 }
        println("clock: ${vm.position} ms after start"); val c = System.nanoTime(); val from = vm.position
        tap("Lyrics, video and queue"); see("Queue")
        val drift = (vm.position - from) - (System.nanoTime() - c) / 1_000_000; assertTrue("the clock runs $drift ms off", drift in -1500..400)
        aside(); tap("Lyrics", last = true); wait("lyrics", 20) { count("Never gonna let you down") > 0 }; picture("lyrics")
        assertTrue("Play is one line beside the open player", onAllNodes(hasText("Play") and hasClickAction()).fetchSemanticsNodes(false).all { it.size.height < it.size.width })
        tap("Video", last = true); wait("video") { vm.now.video }
        // Pictures lie outside of Java's own memory, so only the whole program shows whether they are given back.
        fun memory() = File("/proc/self/status").takeIf { it.exists() }?.readLines()?.first { it.startsWith("VmRSS") }?.filter { it.isDigit() }?.let { it.toLong() / 1024 } ?: 0L
        repeat(120) { step() }; val before = memory()
        repeat(500) { step() }; picture("video"); assertTrue("sound goes on during video", vm.now.playing); val grown = memory() - before; println("memory during video: $before MB, then $grown MB more"); assertTrue("memory grew by $grown MB during the video", grown < 250); val a = vm.position; repeat(60) { step() }; assertTrue(vm.position > a)
        // A clip that really moves: two pictures of the same place must differ.
        tap("Video", last = true); wait("back to sound") { !vm.now.video }
        vm.play(listOf(Song("yt:dQw4w9WgXcQ", "Moving", "Test", "", 212_000, null)), at = 40_000); wait("the clip plays", 40) { vm.now.playing && vm.now.key == "yt:dQw4w9WgXcQ" }; tap("Video", last = true); wait("clip as video") { vm.now.video }; repeat(400) { step() }
        fun shot() = captureToImage().toAwtImage().let { i -> IntArray(300 * 160) { i.getRGB(830 + it % 300, 30 + it / 300) } }
        val one = shot(); picture("video-clip"); repeat(90) { step() }; val two = shot()
        val moved = one.indices.count { one[it] != two[it] } * 100 / one.size; println("$moved % of the video changed in two seconds"); assertTrue("the video moves: $moved %", moved > 20)
        tap("Video", last = true); wait("back to sound") { !vm.now.video }; vm.toggle()
        tap("More options for ${first.title}"); tap("Download", last = true); wait("download", 60) { vm.downloads[first.key]?.state == Download.DONE }
        tap("Downloads"); tap("Downloaded"); see(first.title); vm.like(first); wait("liked") { first.key in vm.liked }
        // One song goes on with similar ones.
        vm.play(listOf(first)); wait("similar songs follow", 40) { vm.now.queue.size > 5 }; vm.toggle()
        Downloads.remove(first.key)
    }

    @Test fun linksLongListsAndImports() = app { vm ->
        assumeTrue("no internet", net)
        vm.submit("https://youtu.be/jNQXAC9IVRw"); wait("link", 30) { vm.found().singleOrNull()?.title == "Me at the zoo" }
        vm.submit("https://www.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"); wait("playlist link", 60) { vm.place != null && ((vm.pages[(vm.place as Place.Online).page] as? Load.Ready)?.sheet?.let { it.next == null && it.songs.size > 100 } == true) }; println("playlist: ${(vm.pages[(vm.place as Place.Online).page] as Load.Ready).sheet.songs.size}"); picture("playlist")
        // The rest of the list was still on its way when these were pressed.
        val list = (vm.place as Place.Online).page; val total = (vm.pages[list] as Load.Ready).sheet.songs.size; vm.pages.remove(list); vm.back()
        vm.open(Place.Online(list)); wait("the first part", 30) { vm.pages[list] is Load.Ready }; val part = (vm.pages[list] as Load.Ready).sheet.songs.size; assertTrue("$part of $total", part < total)
        tap("Shuffle", last = false); tap("Add to my playlists")
        wait("the whole list is added", 60) { vm.playlists.find { it.name == "Popular Music Videos" }?.keys?.size == total }; wait("and plays", 30) { vm.now.queue.size == total }; vm.toggle()
        vm.deletePlaylist(vm.playlists.first { it.name == "Popular Music Videos" })
        // A list that stops halfway says so.
        vm.pages[list] = Load.Ready((vm.pages[list] as Load.Ready).sheet.let { s -> s.copy(shelves = s.shelves.map { it.copy(tiles = it.tiles.take(3)) }, next = "broken") }); see("The rest could not be loaded", 30); picture("stuck")
        var acted = false; vm.whole(list) { acted = true }; see("The rest of the list could not be loaded"); assertTrue(!acted)
        val csv = "Track Name,Artist Name(s),Duration (ms)\n\"Get Lucky\",\"Daft Punk\",369626\nTake On Me,a-ha,225280\n"
        vm.importFile(PickedFile("My_export.csv") { csv.byteInputStream() }, false)
        wait("import", 60) { vm.playlists.find { it.name == "My export" }?.keys?.size == 2 }
    }

    /** Reported by the owner: with every click on the bar, the row below twitched for a tenth of a second. */
    @Test fun jumpingInASongMovesNothing() = app(1180, 760) { vm ->
        tap("Downloads"); tap("Local tone"); wait("plays") { vm.now.playing }
        fun places() = listOf("Previous", "Next", "Shuffle").map { n -> onAllNodes(hasContentDescription(n)).onFirst().fetchSemanticsNode().boundsInRoot }
        repeat(10) { step() }; val before = places()
        for (at in listOf(12_000L, 3_000L, 21_000L, 500L, 15_000L)) {
            vm.seek(at)
            repeat(25) { mainClock.advanceTimeBy(16); Thread.sleep(8); assertEquals("after a jump to $at, loading ${vm.now.loading}", before, places()) }
        }
        wait("still plays") { vm.now.playing }
    }

    @Test fun downloadsHaveASortMenu() {
        val files = listOf(Triple("aaa", 2, 3_000L), Triple("bbb", 1, 1_000L), Triple("ccc", 3, 2_000L)).map { (n, long, at) ->
            File(Platform.music, "$n.flac").also { runTool("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=300:d=$long", "-metadata", "title=Sorted $n", it.path); it.setLastModified(1_700_000_000_000 + at * 1000) } }
        try { app(1180, 900) { vm ->
            tap("Downloads"); see("Sorted aaa"); wait("all there") { vm.songs.count { it.title.startsWith("Sorted") } == 3 }
            fun shown() = listOf("aaa", "bbb", "ccc").sortedBy { n -> onAllNodes(hasText("Sorted $n")).onFirst().fetchSemanticsNode().boundsInRoot.top }.joinToString(" ")
            assertEquals("aaa bbb ccc", shown()); picture("downloads-sort-0")
            tap("Sort"); see("Newest first"); picture("downloads-sort-menu"); tap("Newest first"); assertEquals("aaa ccc bbb", shown())
            tap("Sort"); tap("Oldest first"); assertEquals("bbb ccc aaa", shown())
            tap("Sort"); tap("Length"); assertEquals("bbb aaa ccc", shown()); picture("downloads-sort-length")
            tap("Library"); tap("Downloads"); see("Length"); assertEquals("remembered", "bbb aaa ccc", shown())
            tap("Sorted aaa"); wait("plays") { vm.now.playing }; assertEquals("the queue has the order of the list", listOf("Sorted bbb", "Sorted aaa", "Sorted ccc"), vm.now.queue.map { it.title }.filter { it.startsWith("Sorted") })
            tap("Artists"); see("Unknown artist"); tap("Songs"); tap("Sort"); tap("Title"); assertEquals("aaa bbb ccc", shown())
        } } finally { files.forEach { it.delete() } }
    }

    /** The circle comes only when loading takes long, and the button keeps its size. */
    @Test fun thePlayButtonDoesNotFlicker() = runDesktopComposeUiTest(300, 200) {
        var n by androidx.compose.runtime.mutableStateOf(Playback(playing = true))
        mainClock.autoAdvance = false
        setContent { androidx.compose.material3.MaterialTheme { androidx.compose.foundation.layout.Row { PlayIcon(n); androidx.compose.material3.Text("beside") } } }
        fun beside() = onNodeWithText("beside").fetchSemanticsNode().boundsInRoot
        mainClock.advanceTimeBy(100); val before = beside()
        n = Playback(loading = true); mainClock.advanceTimeBy(200)
        onNodeWithContentDescription("Pause").assertExists(); assertEquals(before, beside())
        mainClock.advanceTimeBy(500); onNodeWithContentDescription("Pause").assertDoesNotExist(); assertEquals(before, beside())
        n = Playback(playing = true); mainClock.advanceTimeBy(100); onNodeWithContentDescription("Pause").assertExists()
        n = Playback(); mainClock.advanceTimeBy(100); onNodeWithContentDescription("Play").assertExists(); assertEquals(before, beside())
    }

    /** Reported by the owner: a space in the search box also paused the music. */
    @Test fun theSpaceBarKnowsWhenSomebodyWrites() = app(1180, 760) { vm ->
        repeat(10) { step() }; assertTrue("nobody writes at the start", !Typing.on)
        fun box() = onAllNodes(hasSetTextAction()).onFirst()
        box().performClick(); repeat(5) { step() }; assertTrue("in the search box", Typing.on)
        box().performTextInput("two words"); repeat(5) { step() }; assertTrue("while writing", Typing.on)
        tap("Library"); repeat(5) { step() }; assertTrue("after a click elsewhere", !Typing.on); assertEquals("the click still works", Tab.Library, vm.tab)
        vm.createPlaylist("Space"); wait("made") { vm.playlists.any { it.name == "Space" } }
        tap("Space"); tap("More options for Space"); tap("Rename"); wait("in the dialog") { Typing.on }
        tap("Cancel"); wait("the dialog is gone") { !Typing.on }
    }

    @Test fun narrowWindowLooksLikeThePhone() = app(430, 900) { vm -> if (net) { wait("home", 30) { vm.pages[Music.HOME] is Load.Ready }; repeat(80) { step() }; picture("narrow-home") }; tap("Downloads"); see("Local tone"); tap("Local tone"); wait("plays") { vm.now.playing }; repeat(5) { step() }; picture("narrow"); tap("Settings"); see("Colour"); tap("Equalizer"); see("Preamp"); tap("Library"); see("Liked songs"); repeat(20) { step() }; picture("narrow-library") }
}
