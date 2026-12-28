@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
package app.sonora.player

import androidx.compose.ui.test.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

/** The new sheets and pages of version 0.8.0, with imitated answers of YouTube and Spotify. */
class NewsUiTest : Screens() {
    private class Tube : Imitation {
        @Volatile var songs = emptyList<Song>(); @Volatile var wanted = emptyList<Wanted>(); @Volatile var page: (Ref, String?) -> Sheet = { _, _ -> Sheet(emptyList()) }
        @Volatile var all = 300; @Volatile var error: Exception? = null; @Volatile var shift = 0; @Volatile var asked = 0; @Volatile var failAt = -1
        private fun may() { asked++; error?.let { if (failAt < 0 || asked > failAt) throw it } }
        override fun search(text: String, kind: String): Results { may(); return Results(songs.filter { s -> Match.words(s.title).any { it in Match.words(text) } }.map { Hit(it) }) }
        override fun spotify(kind: String, id: String): Pair<String, List<Wanted>> { may(); return "Theirs" to wanted }
        override fun page(r: Ref, token: String?): Sheet { may(); return page.invoke(r, token) }
        override fun mix(list: String, video: String?, token: String?): Sheet { may(); val from = token?.toInt() ?: 0
            return Sheet(listOf(Shelf("", "rows", null, (from until minOf(from + 50, all)).map { Music.tile(Song("yt:" + "mix%08d".format(it + shift), "Mixed ${it + shift}", "DJ", "YouTube", 100_000, null)) })), after = "${from + 50}") }
    }
    private val tube = Tube()
    @After fun end() { Online.imitation = null; Prefs.setMix(100) }
    // All tests share one library, so each has songs of its own.
    private val base = next.getAndAdd(1000)
    private companion object { val next = java.util.concurrent.atomic.AtomicInteger(1000) }
    private fun s(n: Int, title: String, artist: String = "Band", sec: Int = 200) = Song("yt:" + "newui%06d".format(base + n), title, artist, "YouTube", sec * 1000L, null)
    private fun PlayerVm.list(name: String) = playlists.first { it.name == name }
    private fun PlayerVm.titles(name: String) = resolve(list(name).keys).map { it.title }
    private fun DesktopComposeUiTest.idle(n: Int = 25) = repeat(n) { step() }

    @Test fun aWrongSongIsSwapped() {
        val files = listOf("First", "Second", "Third", "Rightful").map { n -> File(Platform.music, "$n.flac").also { runTool("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=300:d=20", "-metadata", "title=Tune $n", it.path) } }
        try { app(1180, 900) { vm ->
            Online.imitation = tube; tap("Downloads"); see("Tune First"); wait("all there") { vm.songs.count { it.title.startsWith("Tune") } == 4 }
            val (a, b, c, right) = listOf("First", "Second", "Third", "Rightful").map { n -> vm.songs.first { it.title == "Tune $n" } }; val online = s(1, "Hello"); tube.songs = listOf(online, right, s(3, "Hello again"), s(9, "Lonely"))
            vm.createPlaylist("Trip", listOf(online, a, b, c)); vm.createPlaylist("Other", listOf(online)); wait("lists") { vm.playlists.size == 2 }
            tap("Library"); tap("Trip"); see("Hello"); tap("More options for Hello"); tap("Wrong song? Pick another"); see("Hello again"); picture("swap-sheet")
            // The first song of the list. The other playlist keeps its own.
            tap("Use Hello again"); wait("swapped") { vm.titles("Trip")[0] == "Hello again" }; assertEquals(listOf("Hello"), vm.titles("Other")); see("Undo"); picture("swap-done"); tap("Undo"); wait("and back") { vm.titles("Trip") == listOf("Hello", "Tune First", "Tune Second", "Tune Third") }
            // The one that is playing now, in the middle. It goes on with the right one.
            tap("Tune Second"); wait("plays") { vm.now.playing && vm.now.key == b.key && vm.position > 1500 }
            tap("More options for Tune Second", last = true); tap("Wrong song? Pick another"); tap("Clear", last = true); onAllNodes(hasSetTextAction()).onLast().performTextInput("tune rightful"); onAllNodes(hasSetTextAction()).onLast().performImeAction(); see("Use Tune Rightful"); tap("Use Tune Rightful")
            wait("the right one plays") { vm.now.key == right.key && vm.now.playing && vm.position < 5000 }; assertEquals(listOf("Hello", "Tune First", "Tune Rightful", "Tune Third"), vm.titles("Trip")); assertEquals(2, vm.now.index)
            // The last one, and what is there already cannot come twice.
            vm.swap(c, s(9, "Lonely"), vm.list("Trip")); wait("last") { vm.titles("Trip").last() == "Lonely" }; vm.swap(online, a, vm.list("Trip")); see("already in"); assertEquals(4, vm.titles("Trip").size)
            // Everywhere at once, from the player. Without internet the sheet says so.
            vm.swap(online, s(3, "Hello again"), null); wait("everywhere") { vm.titles("Other") == listOf("Hello again") && vm.titles("Trip")[0] == "Hello again" }; see("in all your playlists"); tap("Undo"); wait("both back") { vm.titles("Other") == listOf("Hello") && vm.titles("Trip")[0] == "Hello" }
            tube.error = UnknownHostException("x"); tap("More options for Hello"); tap("Wrong song? Pick another"); see("Try again"); picture("swap-offline"); tube.error = null; tap("Try again"); see("Hello again")
        } } finally { files.forEach { it.delete() } }
    }

    @Test fun anOldImportIsRepaired() = app(1180, 900) { vm ->
        Online.imitation = tube
        val right = listOf(s(1, "Dai Dai", "Shakira", 223), s(2, "Yellow", "Coldplay", 266), s(3, "Iris", "Goo Goo Dolls", 290), s(4, "Africa", "TOTO", 295)); val wrong = s(20, "Mother Love", "Queen", 223); val own = s(30, "My own", "Me", 100)
        tube.songs = right; tube.wanted = right.map { Wanted(it.title, it.artist, it.durationMs) }
        vm.createPlaylist("Old", listOf(wrong, right[1], right[2], own)); wait("made") { vm.playlists.size == 1 }; val was = vm.titles("Old")
        tap("Library"); tap("Old"); tap("More options for Old"); picture("list-menu"); tap("Repair from Spotify"); see("Paste the link"); picture("repair-ask")
        onNode(hasSetTextAction() and hasText("Link of the Spotify playlist")).performTextInput("https://example.com/x"); idle(6); tap("Compare"); see("not a link to a Spotify playlist")
        onNode(hasSetTextAction() and hasText("Link of the Spotify playlist")).performTextReplacement("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=1"); tube.error = UnknownHostException("x"); tube.asked = 0; tube.failAt = 1; idle(6); tap("Compare"); see("Nothing was changed"); picture("repair-offline"); assertEquals(was, vm.titles("Old"))
        tube.error = null; tap("Compare"); see("Instead of Mother Love"); see("Was missing"); picture("repair-plan"); assertEquals("only shown so far", was, vm.titles("Old"))
        back(); idle(); assertEquals("closing changes nothing", was, vm.titles("Old")); assertEquals("the link is remembered", "playlist/37i9dQZF1DXcBWIGoYBM5M", vm.list("Old").spotify)
        tap("More options for Old"); tap("Repair from Spotify"); see("shows every change"); tap("Compare"); see("Change 2 songs"); tap("Africa"); see("Change 1 song"); tap("Africa"); tap("Change 2 songs")
        wait("repaired") { vm.titles("Old") == listOf("Dai Dai", "Yellow", "Iris", "Africa", "My own") }; see("Changed 2 songs"); tap("Undo"); wait("back") { vm.titles("Old") == was }
        tap("More options for Old"); tap("Repair from Spotify"); tap("Compare"); tap("Change 2 songs"); wait("again") { vm.titles("Old").size == 5 }; idle(60); tap("More options for Old"); tap("Repair from Spotify"); tap("Compare"); see("Nothing to repair"); picture("repair-fine"); tap("Done")
    }

    @Test fun duplicatesAreShownAndRemoved() = app(1180, 900) { vm ->
        vm.createPlaylist("Twice", listOf(s(1, "Yellow", "Coldplay"), s(2, "Hello", "Adele"), s(3, "Yellow", "Coldplay"), s(4, "Yellow (Live)", "Coldplay", 280), s(5, "Hello", "Lionel Richie"))); wait("made") { vm.playlists.size == 1 }; val was = vm.list("Twice").keys
        tap("Library"); tap("Twice"); tap("More options for Twice"); tap("Find duplicates"); see("1 song is here more than once"); picture("twins"); tap("Tick extra copies"); see("Remove 1 song"); picture("twins-ticked"); tap("Remove 1 song")
        wait("gone") { vm.list("Twice").keys == was - s(3, "").key }; tap("Undo"); wait("back in its place") { vm.list("Twice").keys == was }
        vm.createPlaylist("Once", listOf(s(1, "Yellow", "Coldplay"), s(5, "Hello", "Lionel Richie"))); wait("two") { vm.playlists.size == 2 }; tap("Library"); tap("Once"); tap("More options for Once"); tap("Find duplicates"); see("No song is in this playlist twice"); tap("Done")
    }

    @Test fun mixesAreImportedAndRefreshed() = app(1180, 900) { vm ->
        Online.imitation = tube
        val link = "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVMdQw4w9WgXcQ"
        vm.submit(link); see("YouTube mix found"); see("100"); picture("mix-card"); fun field() = onNode(hasSetTextAction() and hasText("Number of songs"))
        for (bad in listOf("0", "501", "abc", "")) { field().performTextReplacement(bad); idle(6); see(MixLink.ASK); onNode(hasText("Import as a playlist")).assertIsNotEnabled() }; picture("mix-wrong-number")
        field().performTextReplacement("70"); idle(6); tap("Import as a playlist"); wait("imported") { vm.playlists.size == 1 }; val p = { vm.playlists.first() }; assertEquals(70, p().keys.size); see("Imported 70 songs"); assertEquals("only for this one", 100, Prefs.mix())
        tap("Open"); see("Mixed 1"); val was = p().keys
        // The mix is another one later. Nothing happens by itself.
        tube.shift = 20; vm.refresh(); idle(60); assertEquals(was, p().keys)
        tube.error = UnknownHostException("x"); vm.refreshMix(p(), 70, true); see("stays as it is"); assertEquals(was, p().keys); tube.asked = 0; tube.failAt = 1; tube.error = IOException("busy"); vm.refreshMix(p(), 70, true); see("did not give the whole mix"); assertEquals(was, p().keys); tube.error = null; tube.failAt = -1
        tap("More options for ${p().name}"); tap("Refresh from YouTube"); see("Replace all"); picture("mix-refresh"); tap("Add new songs"); wait("added") { p().keys.size == 90 }; assertEquals(was, p().keys.take(70)); see("Added 20 songs"); tap("Undo"); wait("taken back") { p().keys == was }
        idle(60); tap("More options for ${p().name}"); tap("Refresh from YouTube"); tap("Replace all"); wait("replaced") { p().keys.size == 70 && p().keys != was }; tap("Undo"); wait("the old one") { p().keys == was }
        // An end before the number, and a personal mix.
        tube.all = 30; vm.submit("https://www.youtube.com/playlist?list=RDMMabcdefghijk"); see("personal mix"); picture("mix-personal"); tap("Import as a playlist"); wait("short") { vm.playlists.size == 2 }; see("YouTube has no more"); assertEquals(30, vm.list("My Mix").keys.size)
        // The number in the settings.
        tap("Settings"); reach("Songs to import from a mix"); val set = onNode(hasSetTextAction() and hasText("1 to 500")); set.performTextReplacement("501"); idle(6); see(MixLink.ASK); assertEquals(100, Prefs.mix()); set.performTextReplacement("5"); idle(6); assertEquals(5, Prefs.mix()); picture("mix-setting")
    }

    private fun list(vararg n: Int, title: String = "Owner's list", next: String? = null) = Sheet(listOf(Shelf("", "rows", null, n.map { Music.tile(s(it, "Track $it")) })), title, "Playlist", next = next)

    @Test fun aSavedPlaylistFollowsItsOwner() = app(1180, 900) { vm ->
        Online.imitation = tube; val r = Ref("VLPLowner"); fun sheet() = (vm.pages[r] as? Load.Ready)?.sheet?.songs?.map { it.title.removePrefix("Track ").toInt() }
        fun again(what: String, f: () -> Boolean) { val l = vm.pages[r]; if (l is Load.Ready) vm.pages[r] = l.copy(at = 0); vm.load(r); wait(what, f = f) }
        tube.page = { _, _ -> list(1, 2, 3) }; vm.open(Place.Online(r)); see("Track 1"); tap("Save"); wait("saved") { vm.isSaved(r) }; wait("remembered") { Db.get().known(r.id)?.songs?.size == 3 }
        Db.get().run { saveTracks(listOf(s(2, "Track 2"))); startBatch("o:${r.id}", "Owner's list", listOf(s(2, "").key)); setDownload(s(2, "").key, Download.DONE, 100, "file:/nowhere", size = 3) }
        tube.page = { _, _ -> list(1, 2, 3, 4) }; again("added") { sheet() == listOf(1, 2, 3, 4) }; tube.page = { _, _ -> list(4, 1, 3) }; again("removed and moved") { sheet() == listOf(4, 1, 3) }; see("Track 4"); assertEquals("the download stays", Download.DONE, Db.get().download(s(2, "").key)?.state)
        // A list in two parts is never shown half while it is read again.
        tube.page = { _, t -> if (t == null) list(1, 2, next = "x") else list(3, 4, 5) }; again("both parts") { sheet() == listOf(1, 2, 3, 4, 5) }; wait("known") { Db.get().known(r.id)?.songs?.size == 5 }
        tube.error = UnknownHostException("x"); vm.pages.remove(r); vm.load(r); see("These are the songs from"); assertEquals(listOf(1, 2, 3, 4, 5), sheet()); assertEquals("no internet is no reason to keep it", 0, count("Keep as my own playlist")); picture("saved-offline")
        for (gone in listOf<Exception?>(Online.Answered(404), null)) { tube.error = gone; tube.page = { _, _ -> Sheet(emptyList()) }; vm.pages.remove(r); vm.load(r); see("deleted this playlist or made it private"); assertEquals(listOf(1, 2, 3, 4, 5), sheet()) }
        picture("saved-gone"); tap("Keep as my own playlist"); wait("mine") { vm.playlists.any { it.name == "Owner's list" && it.keys.size == 5 } }; see("now your own playlist"); assertNull(vm.list("Owner's list").source)
        // One that was never saved has nothing to show.
        val other = Ref("VLPLother"); vm.open(Place.Online(other)); see("deleted by its owner, or it is private")
        vm.toggleSaved(r, (vm.pages[r] as Load.Ready).sheet)
    }

    @Test fun theRecapShowsMonthsAndYears() = app(1180, 900) { vm ->
        tap("Library"); tap("Listening recap"); see("Nothing here yet"); picture("recap-empty"); back()
        val db = Db.get(); db.saveTracks((1..8).map { s(it, "Track $it", "Band ${it % 3}") }); for (i in 1..8) db.hear(s(i, "").key, "2026-12", 9 - i, (9 - i) * 200_000L); db.hear(s(1, "").key, "2025-06", 4, 3_900_000); vm.refresh(); idle(30)
        tap("Listening recap"); see("December 2026"); see("Top artists"); see("Top songs"); see("8 times"); see("2 h 00 min"); picture("recap"); tap("June 2025"); see("1 h 05 min"); see("4 times"); tap("2026"); see("8 times"); tap("Add to my playlists"); wait("made") { vm.playlists.any { it.name == "Top songs 2026" && it.keys.size == 8 } }
        db.sql.exec("DELETE FROM heard")
    }

    @Test fun aBackupIsSavedAndRestored() = app(1180, 900) { vm ->
        val file = File.createTempFile("backup", ".sonora"); val was = Files.save to Files.open
        try {
            Files.save = { assertTrue(it, it.matches(Regex("Sonora-backup-\\d{4}-\\d\\d-\\d\\d\\.sonora"))); file }; Files.open = { file }
            vm.createPlaylist("Kept", (1..3).map { s(it, "Track $it") }); vm.like(s(7, "Loved")); vm.theme(newAccent = 3); wait("made") { vm.playlists.size == 1 && vm.liked.size == 1 }
            tap("Settings"); reach("Save a backup"); picture("backup-settings"); tap("Save a backup"); see("Backup saved"); assertTrue(file.length() > 100)
            vm.deletePlaylist(vm.list("Kept")); vm.like(s(7, "Loved")); vm.theme(newAccent = 1); wait("empty") { vm.playlists.isEmpty() && vm.liked.isEmpty() }
            tap("Restore from a file"); see("Restore this backup?"); see("1 playlist with 3 songs"); picture("backup-restore"); tap("Cancel"); idle(); assertTrue(vm.playlists.isEmpty())
            tap("Restore from a file"); tap("Restore"); wait("back") { vm.titlesOrNull("Kept")?.size == 3 && vm.liked.size == 1 && vm.accent == 3 }; tap("Restore from a file"); tap("Restore"); see("is here already"); assertEquals(1, vm.playlists.size)
            file.writeBytes(file.readBytes().let { it.copyOf(it.size / 2) }); tap("Restore from a file"); see("Nothing was changed"); assertEquals(0, count("Restore this backup?")); assertEquals(1, vm.playlists.size)
        } finally { Files.save = was.first; Files.open = was.second; file.delete(); vm.theme(newAccent = ACCENTS.indexOfFirst { it.first == "YouTube red" }) }
    }
    private fun PlayerVm.titlesOrNull(name: String) = playlists.find { it.name == name }?.let { p -> resolve(p.keys) }

    @Test fun theNewPagesFitOnAPhone() = app(412, 880) { vm ->
        Online.imitation = tube; tube.songs = listOf(s(41, "Yellow", "Coldplay"), s(42, "Yellow (Live)", "Coldplay", 290)); vm.createPlaylist("Evening", listOf(s(1, "Yellow", "Coldplay"), s(3, "Yellow", "Coldplay"), s(4, "Clocks", "Coldplay"))); wait("made") { vm.playlists.size == 1 }
        val db = Db.get(); for (i in 1..4) db.hear(s(if (i == 2) 4 else i, "").key, "2026-12", 9 - i, (9 - i) * 200_000L)
        vm.open(Place.Mine(vm.list("Evening").id)); see("Clocks"); vm.over = Over.Swap(vm.byKey.getValue(s(1, "").key), vm.list("Evening")); see("Yellow (Live)"); idle(); picture("phone-swap"); vm.over = Over.Twins(vm.list("Evening").id); see("more than once"); idle(); picture("phone-twins"); vm.over = Over.Repair(vm.list("Evening").id); see("Compare"); idle(); picture("phone-repair"); vm.over = null; idle()
        vm.open(Place.Recap); see("Top artists"); idle(); picture("phone-recap"); vm.submit("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVMdQw4w9WgXcQ"); see("mix found"); picture("phone-mix"); vm.show(Tab.Settings); reach("Save a backup"); picture("phone-backup"); db.sql.exec("DELETE FROM heard")
        // A new version, as every screen shows it.
        Versions.offer.value = Newer("9.9.9", "x", "https://example.invalid/x", 80_000_000, "0".repeat(64), "## New\n- Something nice"); see("Version 9.9.9 is ready"); picture("phone-update"); tap("Not now"); assertNull(Versions.offer.value); assertFalse(count("Version 9.9.9 is ready") > 0)
    }
}
