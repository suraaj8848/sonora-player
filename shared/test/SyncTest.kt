package app.sonora.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.random.Random

/** Same rules as cloud/setup.sql, in memory, with a connection that can drop at the worst moments. */
private class FakeServer(val now: () -> Long) : Remote {
    val rows = HashMap<String, Entry>()
    var seq = 0L
    var failBefore = 0.0
    var failAfter = 0.0
    val r = Random(5)
    /** Runs while an answer is on its way back, like a user tapping during a sync. */
    var during: (String) -> Unit = {}
    override fun push(entries: List<Entry>): List<Entry> {
        if (r.nextDouble() < failBefore) throw IOException("lost before")
        for (e in entries) { val at = minOf(e.at, now()); if (at > (rows[e.id]?.at ?: 0)) rows[e.id] = Entry(e.id, e.data, at, ++seq) }
        if (r.nextDouble() < failAfter) throw IOException("lost after")
        return entries.map { rows.getValue(it.id) }.also { during("push") }
    }
    override fun pull(after: Long, limit: Int): List<Entry> {
        if (r.nextDouble() < failBefore) throw IOException("lost")
        return rows.values.filter { it.seq > after }.sortedBy { it.seq }.take(limit).also { during("pull") }
    }
}

class SyncTest {
    private var clock = 1_700_000_000_000L
    private fun song(n: Int) = Song("yt:" + "video%06d".format(n), "Song $n", "A", "", 1000, null)
    private inner class Device(name: String, skew: Long = 0) {
        val db = Db(memorySql())
        val engine = SyncEngine(db, "%016x".format(name.hashCode())) { clock + skew }.also { it.account("me") }
        fun view() = Triple(db.playlists().map { it.name to it.keys }.sortedBy { it.toString() }, db.liked().sorted(), db.sql.rows("SELECT song, SUM(count) FROM (SELECT song, count FROM plays UNION ALL SELECT song, count FROM plays_other) GROUP BY song ORDER BY song") { it.str(0) to it.int(1) })
        fun add(list: Long, n: Int) { db.saveTracks(listOf(song(n))); db.addItem(list, song(n).key) }
    }

    @Test fun editsOnBothDevicesAreKept() {
        val s = FakeServer { clock }
        val a = Device("a"); val b = Device("b")
        val gym = a.db.createPlaylist("Gym"); a.add(gym, 1); a.add(gym, 2); a.engine.sync(s); b.engine.sync(s)
        assertEquals(a.view(), b.view())
        clock += 1000
        a.add(gym, 3)
        val g = b.db.playlists()[0].id
        b.add(g, 4); b.db.setItems(g, b.db.playlists()[0].keys - song(1).key); b.db.setLiked(song(2).key, true)
        a.engine.sync(s); b.engine.sync(s); a.engine.sync(s)
        assertEquals(a.view(), b.view())
        assertEquals(setOf(2, 3, 4).map { song(it).key }.toSet(), a.db.playlists()[0].keys.toSet())
        assertEquals(listOf(song(2).key), a.db.liked())
    }

    /** Radios add many songs nobody asked for. They must not pile up, and nothing that is in use may go. */
    @Test fun onlyOldUnusedSongsAreForgotten() {
        val db = Device("a").db
        db.saveTracks((1..3000).map(::song))
        db.addItem(db.createPlaylist("Mix"), song(1).key); db.setLiked(song(2).key, true); db.countPlay(song(3).key); db.startBatch("s:4", "Song 4", listOf(song(4).key))
        db.tidy(listOf(song(5).key))
        assertEquals(((1..5) + (3000 - Db.SPARE..3000)).map { song(it).key }.toSet(), db.tracks().map { it.key }.toSet())
        assertEquals("Song 4", db.track(song(4).key)?.title)
        assertEquals(null, db.track(song(6).key))
    }

    /** Reordering on both devices while apart must give the newer order, not a mixture. */
    @Test fun newestOrderWinsAsAWhole() {
        for (newer in listOf("a", "b")) {
            val s = FakeServer { clock }
            val a = Device("a"); val b = Device("b")
            val la = a.db.createPlaylist("Mix"); (1..6).forEach { a.add(la, it) }
            a.engine.sync(s); b.engine.sync(s)
            val lb = b.db.playlists()[0].id
            fun keys(vararg n: Int) = n.map { song(it).key }
            val first = keys(3, 1, 2, 4, 5, 6); val second = keys(1, 2, 6, 5, 4, 3)
            clock += 1000; if (newer == "b") a.db.setItems(la, first) else b.db.setItems(lb, second); a.engine.record(); b.engine.record()
            clock += 1000; if (newer == "b") b.db.setItems(lb, second) else a.db.setItems(la, first); a.engine.record(); b.engine.record()
            a.engine.sync(s); b.engine.sync(s); a.engine.sync(s)
            val want = if (newer == "b") second else first
            assertEquals(want, a.db.playlists()[0].keys); assertEquals(want, b.db.playlists()[0].keys)
            // A song added on one side while the other reorders goes to the end, and a removed one stays removed.
            clock += 1000; a.add(la, 7); a.db.setItems(la, a.db.playlists()[0].keys - song(2).key); a.engine.record()
            clock += 1000; b.db.setItems(lb, b.db.playlists()[0].keys.reversed()); b.engine.record()
            b.engine.sync(s); a.engine.sync(s); b.engine.sync(s)
            assertEquals(want.reversed() - song(2).key + song(7).key, a.db.playlists()[0].keys)
            assertEquals(a.view(), b.view())
        }
    }

    @Test fun localFilesKeepTheirPlaceWhenTheOtherSideReorders() {
        val s = FakeServer { clock }
        val a = Device("a"); val b = Device("b")
        val l = a.db.createPlaylist("Mix"); a.add(l, 1); a.db.addItem(l, "123"); a.add(l, 2); a.add(l, 3)
        a.engine.sync(s); b.engine.sync(s); clock += 1000
        b.db.setItems(b.db.playlists()[0].id, listOf(3, 2, 1).map { song(it).key }); b.engine.sync(s); a.engine.sync(s)
        assertEquals(listOf(song(3).key, "123", song(2).key, song(1).key), a.db.playlists()[0].keys)
        val seq = s.seq; repeat(3) { a.engine.sync(s); b.engine.sync(s) }
        assertEquals("devices keep answering each other", seq, s.seq)
    }

    @Test fun listeningHistoryAddsUpAndTheOtherDeviceCanContinue() {
        val s = FakeServer { clock }
        val a = Device("a"); val b = Device("b")
        for ((d, n) in listOf(a to 3, b to 2)) { d.db.saveTracks(listOf(song(1))); repeat(n) { d.db.countPlay(song(1).key) } }
        b.db.saveTracks(listOf(song(2))); repeat(4) { b.db.countPlay(song(2).key) }
        a.engine.playing("Phone", listOf(song(1), song(2)), 1, 42_000); clock += 5
        a.engine.sync(s); b.engine.sync(s); a.engine.sync(s)
        assertEquals(listOf(song(1).key, song(2).key), a.db.mostPlayed()); assertEquals(a.view(), b.view())
        assertEquals("Phone", b.engine.resume()!!.name); assertEquals(42_000L, b.engine.resume()!!.position); assertEquals(song(2).key, b.engine.resume()!!.let { it.songs[it.index].key })
        assertEquals(null, a.engine.resume())
        b.engine.playing("PC", listOf(song(1)), 0, 1); assertEquals(null, b.engine.resume())
    }

    @Test fun editsMadeDuringASyncAreNotLost() {
        for (moment in listOf("push", "pull")) {
            val s = FakeServer { clock }
            val a = Device("a"); val b = Device("b")
            a.add(a.db.createPlaylist("First"), 1); a.engine.sync(s); b.engine.sync(s)
            clock += 1000; a.db.renamePlaylist(a.db.playlists()[0].id, "From A"); a.engine.sync(s)
            clock += 1000
            if (moment == "push") b.db.setLiked(song(1).key, true)
            s.during = { if (it == moment) { s.during = {}; clock += 1000; val p = b.db.playlists()[0]; b.db.renamePlaylist(p.id, "From B"); b.add(p.id, 2); b.db.setLiked(song(1).key, false) } }
            b.engine.sync(s); b.engine.sync(s); a.engine.sync(s)
            assertEquals(moment, listOf("From B"), a.db.playlists().map { it.name })
            assertEquals(moment, listOf(song(1).key, song(2).key), a.db.playlists()[0].keys)
            assertEquals(moment, emptyList<String>(), a.db.liked())
            assertEquals(moment, a.view(), b.view())
        }
    }

    @Test fun localFilesStayOnTheirDevice() {
        val s = FakeServer { clock }
        val a = Device("a"); val b = Device("b")
        val l = a.db.createPlaylist("Mix"); a.db.addItem(l, "123"); a.add(l, 1)
        a.engine.sync(s); b.engine.sync(s); b.engine.sync(s); a.engine.sync(s)
        assertEquals(listOf("123", song(1).key), a.db.playlists()[0].keys)
        assertEquals(listOf(song(1).key), b.db.playlists()[0].keys)
    }

    @Test fun signingInMergesAndSwitchingAccountDeletesNothing() {
        val s = FakeServer { clock }
        val a = Device("a"); val b = Device("b")
        a.add(a.db.createPlaylist("Phone"), 1); b.add(b.db.createPlaylist("PC"), 2)
        a.engine.sync(s); b.engine.sync(s); a.engine.sync(s)
        assertEquals(listOf("PC", "Phone"), a.db.playlists().map { it.name })
        assertEquals(a.view(), b.view())
        val other = FakeServer { clock }
        a.engine.account("someone else"); a.engine.sync(other)
        assertEquals(2, a.db.playlists().size)
        b.engine.sync(s)
        assertEquals(2, b.db.playlists().size)
    }

    @Test fun garbageFromServerIsIgnored() {
        val s = FakeServer { clock }
        val u = "0".repeat(8) + "-0000-0000-0000-" + "0".repeat(12)
        val bad = listOf("x" to "{}", "l:$u" to "{}", "l:$u" to "[", "i:$u:yt:../../x" to "{\"pos\":1,\"title\":\"x\"}", "k:yt:dQw4w9WgXcQ" to "{\"at\":\"x\"}", "o:$u" to "{\"keys\":\"yt:short\"}", "p:0123456789abcdef:yt:dQw4w9WgXcQ" to "{\"count\":\"x\"}", "r:0123456789abcdef" to "{\"name\":1}", "l:'; DROP TABLE item;--" to "{\"name\":\"x\"}")
        bad.forEachIndexed { i, (id, d) -> s.rows["$i"] = Entry(id, d, 5, ++s.seq) }
        val a = Device("a"); a.engine.sync(s)
        assertEquals(emptyList<Playlist>(), a.db.playlists())
        a.add(a.db.createPlaylist("Fine"), 1); a.engine.sync(s)
        assertEquals(1, a.db.playlists().size)
    }

    /** Random edits on three devices with wrong clocks and dropped connections must always end up identical. */
    @Test fun devicesAlwaysAgreeInTheEnd() {
        var kept = 0
        repeat(25) { seed ->
            val r = Random(seed)
            val s = FakeServer { clock }.apply { failBefore = 0.2; failAfter = 0.2 }
            val devices = listOf(Device("a"), Device("b", 3_600_000), Device("c", -3_600_000))
            repeat(120) {
                clock += r.nextLong(5000)
                val d = devices.random(r)
                val lists = d.db.playlists()
                val p = lists.randomOrNull(r)
                when (r.nextInt(11)) {
                    9 -> { val x = song(r.nextInt(12)); d.db.saveTracks(listOf(x)); d.db.countPlay(x.key) }
                    10 -> if (p != null) d.db.setItems(p.id, p.keys.shuffled(r))
                    0 -> d.db.createPlaylist("L${r.nextInt(99)}")
                    1 -> if (p != null && r.nextInt(3) == 0) d.db.deletePlaylist(p.id)
                    2 -> if (p != null) d.db.renamePlaylist(p.id, "R${r.nextInt(99)}")
                    3, 4, 5 -> if (p != null) d.add(p.id, r.nextInt(12))
                    6 -> if (p != null) d.db.setItems(p.id, p.keys.shuffled(r).drop(1))
                    7 -> { val x = song(r.nextInt(12)); d.db.saveTracks(listOf(x)); d.db.setLiked(x.key, r.nextBoolean()) }
                    else -> d.engine.record()
                }
                s.during = { if (r.nextInt(3) == 0) { clock += 7; val x = song(r.nextInt(12)); d.db.saveTracks(listOf(x)); d.db.setLiked(x.key, r.nextBoolean()); d.db.playlists().randomOrNull(r)?.let { q -> d.add(q.id, r.nextInt(12)) } } }
                if (r.nextInt(3) == 0) runCatching { d.engine.sync(s) }.onFailure { if (it !is IOException) throw it }
            }
            s.during = {}
            s.failBefore = 0.0; s.failAfter = 0.0
            repeat(3) { devices.forEach { it.engine.sync(s) } }
            assertEquals("seed $seed", devices[0].view(), devices[1].view())
            assertEquals("seed $seed", devices[0].view(), devices[2].view())
            val before = s.seq
            devices.forEach { it.engine.sync(s) }
            assertEquals("seed $seed keeps writing", before, s.seq)
            kept += devices[0].view().first.sumOf { it.second.size }
            devices.forEach { it.db.sql.close() }
        }
        assertTrue("only $kept songs left to compare", kept > 100)
    }

    /** One phone, and two PCs that never meet, such as Linux and Windows on the same machine. */
    @Test fun aPhoneCarriesEverythingBetweenTwoPcs() {
        var kept = 0
        repeat(25) { seed ->
            val r = Random(seed + 100)
            val servers = List(2) { FakeServer { clock }.apply { failBefore = 0.15; failAfter = 0.15 } }
            val phone = Device("phone"); val pcs = listOf(Device("linux"), Device("windows", if (seed % 2 == 0) 0 else 1_800_000))
            phone.engine.forgetAccount(); var on = 0
            fun meet(n: Int) { on = n; phone.engine.visit("hub$n"); phone.engine.sync(servers[n], "hub$n") }
            fun edit(d: Device) {
                val p = d.db.playlists().randomOrNull(r); val x = song(r.nextInt(12)); d.db.saveTracks(listOf(x))
                when (r.nextInt(8)) {
                    0 -> d.db.createPlaylist("L${r.nextInt(99)}")
                    1 -> if (p != null && r.nextInt(3) == 0) d.db.deletePlaylist(p.id)
                    2 -> if (p != null) d.db.renamePlaylist(p.id, "R${r.nextInt(99)}")
                    3, 4 -> if (p != null) d.add(p.id, r.nextInt(12))
                    5 -> if (p != null) d.db.setItems(p.id, p.keys.shuffled(r).drop(1))
                    6 -> d.db.setLiked(x.key, r.nextBoolean())
                    else -> d.db.countPlay(x.key)
                }
            }
            repeat(120) {
                clock += r.nextLong(5000)
                // Only one of the PCs runs at a time.
                if (r.nextInt(12) == 0) on = 1 - on
                edit(if (r.nextBoolean()) phone else pcs[on])
                if (r.nextInt(4) == 0) runCatching { pcs[on].engine.sync(servers[on]) }.onFailure { if (it !is IOException) throw it }
                if (r.nextInt(3) == 0) runCatching { meet(on) }.onFailure { if (it !is IOException) throw it }
            }
            servers.forEach { it.failBefore = 0.0; it.failAfter = 0.0 }
            clock += 4_000_000
            repeat(3) { for (n in 0..1) { pcs[n].engine.sync(servers[n]); meet(n); pcs[n].engine.sync(servers[n]) } }
            assertEquals("seed $seed", phone.view(), pcs[0].view()); assertEquals("seed $seed", phone.view(), pcs[1].view())
            val before = servers.map { it.seq }
            for (n in 0..1) { pcs[n].engine.sync(servers[n]); meet(n) }
            assertEquals("seed $seed keeps writing", before, servers.map { it.seq })
            kept += phone.view().first.sumOf { it.second.size }
            (pcs + phone).forEach { it.db.sql.close() }
        }
        assertTrue("only $kept songs left to compare", kept > 100)
    }

    @Test fun forgettingOnePcKeepsTheOtherAndALostPcIsFilledAgain() {
        val a = FakeServer { clock }; val b = FakeServer { clock }; val p = Device("p"); p.engine.forgetAccount()
        val gym = p.db.createPlaylist("Gym"); p.add(gym, 1)
        p.engine.visit("A"); p.engine.sync(a, "A"); clock += 1000; p.engine.visit("B"); p.engine.sync(b, "B")
        assertEquals(a.rows.mapValues { it.value.data }, b.rows.mapValues { it.value.data })
        // What is meant for one PC never goes to the other.
        assertTrue(runCatching { p.engine.sync(a, "A") }.exceptionOrNull() is IOException)
        clock += 1000; p.add(gym, 2); p.db.setLiked(song(1).key, true); p.engine.sync(b, "B"); clock += 1000; p.db.setLiked(song(1).key, false); p.engine.sync(b, "B")
        p.engine.forget("B", "A"); assertEquals("A", p.engine.user); assertTrue(p.engine.waiting()); p.engine.sync(a, "A")
        assertTrue(a.rows.keys.any { it.endsWith(song(2).key) }); assertEquals(null, a.rows["k:" + song(1).key]?.data)
        // The PC comes back empty: it gets everything, and nothing is deleted here.
        a.rows.clear(); a.seq = 0; val was = p.view(); p.engine.restart(); p.engine.sync(a, "A"); assertEquals(was, p.view()); assertTrue(a.rows.keys.count { it.startsWith("i:") } == 2)
        p.engine.forget("A", null); assertEquals(null, p.engine.user); assertEquals(was, p.view())
    }

    @Test fun savedArtistsAndPodcastsSyncAndTheNewestEditWins() {
        val s = FakeServer { clock }
        val a = Device("a"); val b = Device("b")
        fun keep(d: Device, id: String) = d.db.save(Saved(Ref(id, "p=="), "Title $id", "Podcast", "https://x/y.jpg", id.startsWith("UC")))
        keep(a, "UCabcdef"); keep(a, "MPSPabc"); a.engine.sync(s); b.engine.sync(s)
        assertEquals(a.db.saved().toSet(), b.db.saved().toSet()); assertEquals(2, b.db.saved().size)
        clock += 1000; b.db.unsave("UCabcdef"); clock += 1000; keep(a, "MPREb_xyz")
        b.engine.sync(s); a.engine.sync(s); b.engine.sync(s)
        assertEquals(setOf("MPSPabc", "MPREb_xyz"), a.db.saved().map { it.page.id }.toSet()); assertEquals(a.db.saved().toSet(), b.db.saved().toSet())
        s.rows["s:../../x"] = Entry("s:../../x", "{}", clock, ++s.seq); s.rows["s:UCbroken"] = Entry("s:UCbroken", "{\"at\":\"x\"}", clock, ++s.seq)
        a.engine.sync(s); assertEquals(2, a.db.saved().size)
    }
}
