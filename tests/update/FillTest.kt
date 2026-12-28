package app.sonora.player

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Fills the library of an old version, and looks after an update whether everything is still there. Works with every version since 0.7. */
class FillTest {
    private val arguments = InstrumentationRegistry.getArguments(); private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private fun song(n: Int) = Song("yt:" + "fill%07d".format(n), "Fill $n", "Artist $n", "YouTube", 200_000, null)
    private val file get() = File(c.filesDir, "fill.m4a")

    @Test fun fill() { assumeTrue(arguments.getString("step") == "fill")
        val db = Db.get(); db.saveTracks((1..300).map(::song))
        val a = db.createPlaylist("Gym"); db.setItems(a, (1..250).map { song(it).key }); val b = db.createPlaylist("Köln 🎵"); db.setItems(b, listOf(9, 7, 8).map { song(it).key }); db.note(b, "pin", true)
        (5..25).forEach { db.setLiked(song(it).key, true) }; repeat(4) { db.countPlay(song(3).key) }; db.setExtra("t:${song(1).key}", "{\"a\":5000,\"z\":0}"); db.save(Saved(Ref("VLPLfill"), "Theirs", "x", null, false))
        file.writeBytes(ByteArray(5000) { 7 }); db.startBatch("p:$b", "Köln 🎵", listOf(song(7).key)); db.pauseBatches(listOf("p:$b"), true); db.setDownload(song(7).key, Download.DONE, 100, "file:${file.path}", size = 5000)
        db.deletePlaylist(db.createPlaylist("Old one").also { db.setItems(it, listOf(song(2).key)) }); Platform.settings("ui").run { this["accent"] = "3"; this["fade"] = "4" }; Secrets.save("not-a-real-key", "yt")
        // Android writes settings to the disk a moment later, and this app ends with the test.
        Thread.sleep(2000)
    }

    @Test fun check() { assumeTrue(arguments.getString("step") == "check"); val db = Db.get(); val l = db.playlists().associateBy { it.name }
        assertEquals(arguments.getString("version"), c.packageManager.getPackageInfo(c.packageName, 0).versionName)
        assertEquals(setOf("Gym", "Köln 🎵"), l.keys); assertEquals((1..250).map { song(it).key }, l["Gym"]!!.keys); assertEquals(listOf(9, 7, 8).map { song(it).key }, l["Köln 🎵"]!!.keys); assertTrue(l["Köln 🎵"]!!.pinned)
        assertEquals((5..25).map { song(it).key }.toSet(), db.liked().toSet()); assertEquals(4, db.sql.rows("SELECT count FROM plays WHERE song=?", song(3).key) { it.int(0) }.first()); assertEquals("{\"a\":5000,\"z\":0}", db.extra("t:${song(1).key}")); assertEquals("Theirs", db.saved().first { it.page.id == "VLPLfill" }.title)
        assertEquals(Download.DONE, db.download(song(7).key)?.state); assertEquals(5000, file.length()); assertEquals("Old one", db.deleted().first().name); assertEquals("3", Platform.settings("ui")["accent"]); assertEquals("4", Platform.settings("ui")["fade"]); assertEquals("not-a-real-key", Secrets.load("yt"))
        assertEquals("ok", db.sql.rows("PRAGMA integrity_check") { it.str(0) }.first()); assertEquals("Fill 200", db.track(song(200).key)?.title)
    }
}
