package app.sonora.player

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The rules behind downloads, deleted playlists and the notes that sync, without any screen or internet. */
class LibraryTest {
    private fun song(n: Int) = Song("yt:" + "video%06d".format(n), "Song $n", "A", "YouTube", 200_000, null)
    private fun k(vararg n: Int) = n.map { song(it).key }
    private fun Db.list(name: String, vararg n: Int): Long { saveTracks(n.map(::song)); return createPlaylist(name).also { setItems(it, k(*n)) } }
    private fun Db.done(vararg n: Int) = n.forEach { setDownload(song(it).key, Download.DONE, 100, "file:/x$it", size = 10) }
    private fun Db.keys(id: String) = batches().find { it.id == id }?.keys

    @Test fun oneFilePerSongAndOnlyUnusedOnesGo() {
        val db = Db(memorySql())
        val a = db.list("A", 1, 2, 3); val b = db.list("B", 2, 3, 4)
        db.startBatch("p:$a", "A", k(1, 2, 3)); db.startBatch("p:$b", "B", k(2, 3, 4)); db.startBatch("s:x", "Song 2", k(2)); db.startBatch("s:y", "Song 9", k(9))
        assertEquals(k(1, 2, 3, 4, 9).toSet(), db.downloads().map { it.key }.toSet())
        val (groups, singles) = once(db.batches())
        assertEquals("each song is listed once, under the oldest list", listOf(k(1, 2, 3), k(4)), groups.map { it.second }); assertEquals(listOf("s:y"), singles.map { it.id })
        db.done(1, 2, 3, 4)
        db.deletePlaylist(a)
        assertEquals("only the song no other list has", k(1), db.shrinkBatches().map { it.key })
        assertEquals("the others move to the next list", listOf(k(2, 3, 4)), once(db.batches()).first.map { it.second })
        db.deletePlaylist(b)
        assertEquals(k(3, 4).toSet(), db.shrinkBatches().map { it.key }.toSet())
        assertEquals("still wanted by itself", setOf("s:x", "s:y"), db.batches().map { it.id }.toSet())
    }

    @Test fun pausingAndCancellingOneListLeavesTheOthersAlone() {
        val db = Db(memorySql())
        val a = db.list("A", 1, 2, 3); val b = db.list("B", 3, 4)
        db.startBatch("p:$a", "A", k(1, 2, 3)); db.startBatch("p:$b", "B", k(3, 4)); db.done(1)
        db.pauseBatches(listOf("p:$a"), true)
        assertEquals(song(3).key, db.nextDownload(false)); assertTrue(db.wantedNow(song(3).key)); assertFalse(db.wantedNow(song(2).key))
        db.setDownload(song(3).key, Download.FAILED, error = "x"); db.done(4)
        assertNull("everything else is paused or finished", db.nextDownload(false))
        val p = Downloads.progress(db.batches(), db.downloads().associateBy { it.key }); assertEquals(listOf(2, 1, 1, 4), listOf(p.done, p.failed, p.left, p.total)); assertEquals("2 of 4 songs", "$p")
        db.retryBatches(listOf("p:$b")); assertEquals(song(3).key, db.nextDownload(false))
        db.pauseBatches(listOf("p:$a"), false); assertEquals("oldest list first, in its order", song(2).key, db.nextDownload(false))
        db.endBatches(listOf("p:$a"), keep = true); assertEquals(k(1), db.keys("p:$a")); assertEquals("only the song nobody wants any more", k(2), db.shrinkBatches().map { it.key })
        db.endBatches(listOf("p:$b"), keep = false); assertEquals(k(3, 4).toSet(), db.shrinkBatches().map { it.key }.toSet()); assertEquals(k(1), db.downloads().map { it.key })
    }

    @Test fun automaticListsGrowAndWaitForWifi() {
        val db = Db(memorySql())
        val a = db.list("A", 1); db.startBatch("p:$a", "A", k(1), auto = true); db.done(1)
        assertFalse(db.growBatches())
        db.saveTracks(listOf(song(2), song(3))); db.addItem(a, song(2).key); assertTrue(db.growBatches()); assertEquals(k(1, 2), db.keys("p:$a"))
        assertNull("not on mobile data", db.nextDownload(true)); assertEquals(song(2).key, db.nextDownload(false))
        db.setItems(a, k(2)); assertEquals("a song that left the list goes", k(1), db.shrinkBatches().map { it.key })
        db.startBatch("a:-1", "Liked songs", emptyList(), auto = true); db.shrinkBatches(); assertNotNull("an empty automatic list stays", db.keys("a:-1"))
        db.setLiked(song(3).key, true); assertTrue(db.growBatches()); assertEquals(k(3), db.keys("a:-1"))
    }

    @Test fun deletedPlaylistsComeBackWithEverything() {
        val db = Db(memorySql())
        val a = db.list("A", 1, 2, 3); db.note(a, "pin", true); db.note(a, "art", "data:x"); db.setSource(a, "VLxyz", k(1, 2, 3)); db.startBatch("p:$a", "A", k(1, 2, 3)); db.done(1, 2, 3)
        val bin = db.deletePlaylist(a)!!
        assertEquals(listOf("A" to 3), db.deleted().map { it.name to it.songs }); assertTrue(db.playlists().isEmpty())
        val id = db.restore(bin)!!
        db.playlists().single().let { assertEquals(k(1, 2, 3), it.keys); assertTrue(it.pinned); assertEquals("data:x", it.art); assertEquals("VLxyz", it.source); assertEquals(3, db.seen(it).size) }
        assertTrue("nothing has to be downloaded again", db.shrinkBatches().isEmpty()); assertEquals(k(1, 2, 3), db.keys("p:$id")); assertTrue(db.deleted().isEmpty())
    }

    @Test fun anotherCopyTakesThePlaceEverywhere() {
        val db = Db(memorySql())
        val a = db.list("A", 1, 2, 3); val b = db.list("B", 2, 7); db.setLiked(song(2).key, true); repeat(3) { db.countPlay(song(2).key) }; db.startBatch("p:$a", "A", k(1, 2, 3)); db.setExtra("e:${song(2).key}", "eq")
        db.replaceSong(song(2).key, song(7))
        val l = db.playlists().associateBy { it.id }
        assertEquals("same place", k(1, 7, 3), l[a]!!.keys); assertEquals("not twice", k(7), l[b]!!.keys); assertEquals(k(7), db.liked()); assertEquals("eq", db.extra("e:${song(7).key}")); assertEquals(3, db.sql.rows("SELECT count FROM plays WHERE song=?", song(7).key) { it.int(0) }.first())
        assertTrue(song(7).key in db.downloads().map { it.key }); assertFalse(song(2).key in db.downloads().map { it.key })
    }

    @Test fun aLibraryOfTheVersionBeforeKeepsItsDownloads() {
        val sql = memorySql(); val db = Db(sql)
        val a = db.list("Whole", 1, 2); val b = db.list("Part", 2, 3, 4)
        listOf("heard", "origin", "known", "seen", "extra", "trash", "lyric", "news", "jobsong", "job").forEach { sql.exec("DROP TABLE $it") }; sql.exec("ALTER TABLE download DROP COLUMN size")
        for ((n, s) in listOf(1 to 1, 2 to 1, 3 to 1, 5 to 0)) sql.exec("INSERT INTO download(song,state,progress,uri,at) VALUES(?,?,0,?,?)", song(n).key, s, "file:/x$n", n)
        Db.prepare(sql, 5)
        assertEquals(k(1, 2), db.keys("p:$a")); assertNull(db.keys("p:$b"))
        assertEquals(setOf("p:$a", "s:${song(3).key}", "s:${song(5).key}"), db.batches().map { it.id }.toSet())
        assertTrue("no file is lost", db.shrinkBatches().isEmpty()); assertEquals(song(5).key, db.nextDownload(false))
    }

    @Test fun notesTravelBetweenDevices() {
        var clock = 1_700_000_000_000L
        val hub = object : Remote { val rows = LinkedHashMap<String, Entry>(); var seq = 0L
            override fun push(entries: List<Entry>) = entries.map { e -> if (e.at > (rows[e.id]?.at ?: 0)) rows[e.id] = e.copy(seq = ++seq); rows[e.id]!! }
            override fun pull(after: Long, limit: Int) = rows.values.filter { it.seq > after }.sortedBy { it.seq }.take(limit) }
        val a = Db(memorySql()); val b = Db(memorySql())
        val ea = SyncEngine(a, "a".repeat(16)) { clock }.also { it.account("h") }; val eb = SyncEngine(b, "b".repeat(16)) { clock }.also { it.account("h") }
        fun meet() { clock += 1000; ea.sync(hub); eb.sync(hub); ea.sync(hub) }
        val p = a.list("Trip", 1, 2); a.note(p, "pin", true); a.note(p, "art", "data:image/jpeg;base64,AAAA"); a.setSource(p, "VLabc", k(1, 2)); a.setExtra("t:${song(1).key}", "{\"a\":5000,\"z\":0}"); a.setExtra("b:${song(2).key}", "90000")
        meet()
        b.playlists().single().let { assertTrue(it.pinned); assertEquals("data:image/jpeg;base64,AAAA", it.art); assertEquals("VLabc", it.source); assertEquals(2, b.seen(it).size) }
        assertEquals("90000", b.extra("b:${song(2).key}")); assertEquals("{\"a\":5000,\"z\":0}", b.extra("t:${song(1).key}"))
        clock += 1000; b.setExtra("t:${song(1).key}", null); b.note(b.playlists()[0].id, "pin", false); meet()
        assertNull("a removed trim is removed on both", a.extra("t:${song(1).key}")); assertFalse(a.playlists()[0].pinned)
        clock += 1000; b.deletePlaylist(b.playlists()[0].id); meet()
        assertTrue(a.playlists().isEmpty()); assertEquals("deleted on the other device, and still there to restore", listOf("Trip" to 2), a.deleted().map { it.name to it.songs })
        clock += 1000; a.restore(a.deleted()[0].id); meet()
        assertEquals(k(1, 2), b.playlists().single().keys); assertEquals("VLabc", b.playlists().single().source)
    }

    @Test fun sponsorBlockMarksAreReadForThisVideoOnly() {
        fun v(id: String, vararg s: String) = "{\"videoID\":\"$id\",\"segments\":[${s.joinToString(",")}]}"
        fun s(a: Double, b: Double, type: String = "skip") = "{\"category\":\"intro\",\"actionType\":\"$type\",\"segment\":[$a,$b]}"
        val t = "[" + v("other", s(0.0, 99.0)) + "," + v("mine", s(60.0, 70.0), s(0.2, 9.8), s(65.0, 80.5), s(100.0, 100.2), s(90.0, 95.0, "mute")) + "]"
        assertEquals(listOf(Skip(0, 9800), Skip(60_000, 80_500)), Skips.parse(t, "mine")); assertTrue(Skips.parse(t, "nobody").isEmpty())
    }

    @Test fun readsATakeoutArchive() {
        val zip = ByteArrayOutputStream().also { b -> ZipOutputStream(b).use { z ->
            fun put(n: String, t: String) { z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() }
            val d = "Takeout/YouTube and YouTube Music/"
            put(d + "playlists/Road trip-videos.csv", "Video ID,Playlist Video Creation Timestamp\ndQw4w9WgXcQ,2024-01-01T10:00:00+00:00\nfJ9rUzIMcZQ ,2024-01-02T10:00:00+00:00\ndQw4w9WgXcQ,2024-01-03T10:00:00+00:00\n")
            put(d + "playlists/playlists.csv", "Playlist ID,Add new videos to top,Playlist Title (Original)\nPL123,False,Road trip\n")
            put(d + "Playlists/Mein Mix-videos.csv", "\uFEFFVideo-ID,Zeitstempel\njNQXAC9IVRw,x\n")
            put(d + "subscriptions/subscriptions.csv", "Channel Id,Channel Url,Channel Title\nUCabcabcabc,http://x,X\n")
            put(d + "videos/film.mp4", "x".repeat(100_000)); put(d + "playlists/Empty-videos.csv", "Video ID,Playlist Video Creation Timestamp\n")
        } }.toByteArray()
        assertTrue(Takeout.isZip(zip.copyOf(4))); assertFalse(Takeout.isZip("Trac".toByteArray()))
        assertEquals(listOf("Road trip" to listOf("dQw4w9WgXcQ", "fJ9rUzIMcZQ"), "Mein Mix" to listOf("jNQXAC9IVRw")), Takeout.read(zip.inputStream()).map { it.name to it.ids })
        assertNull("other tables are no playlists", Takeout.list("My_export.csv", "Track Name,Artist Name(s)\nGet Lucky,Daft Punk\n"))
        assertTrue(Takeout.read(zip.copyOf(20).inputStream()).isEmpty())
    }

    @Test fun recognisesTheSameSong() {
        val s = Song("yt:aaaaaaaaaaa", "Get Lucky (Official Video)", "Daft Punk", "", 248_000, null)
        assertTrue(Rescue.same(s, Song("yt:b", "Get Lucky (feat. Pharrell Williams)", "Daft Punk", "", 250_000, null)))
        assertFalse("another song", Rescue.same(s, Song("yt:b", "One More Time", "Daft Punk", "", 250_000, null))); assertFalse("a ten hour version", Rescue.same(s, Song("yt:b", "Get Lucky", "Daft Punk", "", 36_000_000, null)))
    }

    @Test fun downloadsCanBeSorted() {
        fun s(k: String, title: String, artist: String, album: String, length: Long) = Song(k, title, artist, album, length, null)
        val all = listOf(s("a", "banana", "Zed", "Two", 300), s("b", "Apple", "young", "three", 100), s("c", "cherry", "Xu", "One", 200), s("d", "date", "Xu", "One", 200))
        val added = mapOf("a" to 10L, "b" to 30L, "c" to 20L) // nobody knows when d came
        fun order(how: Int) = sortDownloads(all, how, added).joinToString("") { it.key }
        assertEquals(listOf("bacd", "bcad", "acbd", "cdba", "cdba", "bcda"), DOWNLOAD_SORTS.indices.map(::order))
        val groups = all.groupBy { it.artist }
        assertEquals(listOf("Xu young Zed", "Xu young Zed", "young Xu Zed"), GROUP_SORTS.indices.map { h -> sortGroups(groups, h, added).joinToString(" ") { it.first } })
    }

    @Test fun sortsAndSizes() {
        assertEquals("820 KB", size(820_000)); assertEquals("640 MB", size(640_000_000)); assertEquals("1.5 GB", size(1_500_000_000)); assertEquals(3_260_000, Downloads.estimate(listOf(song(1))))
    }
}
