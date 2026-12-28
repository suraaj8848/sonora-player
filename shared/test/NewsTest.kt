package app.sonora.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** The rules of version 0.8.0: another song, repair, backup, duplicates, recap and mixes. Without a screen or internet. */
class NewsTest {
    private fun song(n: Int) = Song("yt:" + "news%07d".format(n), "Song $n", "Artist ${n % 7}", "YouTube", 200_000, null)
    private fun k(vararg n: Int) = n.map { song(it).key }
    private fun Db.list(name: String, vararg n: Int): Long { saveTracks(n.map(::song)); return createPlaylist(name).also { setItems(it, k(*n)) } }
    private fun Db.keys(id: Long) = playlists().first { it.id == id }.keys
    private class Hub : Remote { val rows = LinkedHashMap<String, Entry>(); var seq = 0L
        override fun push(entries: List<Entry>) = entries.map { e -> if (e.at > (rows[e.id]?.at ?: 0)) rows[e.id] = e.copy(seq = ++seq); rows[e.id]!! }
        override fun pull(after: Long, limit: Int) = rows.values.filter { it.seq > after }.sortedBy { it.seq }.take(limit) }
    private val A = "a".repeat(16); private val B = "b".repeat(16)
    private class Memory : Settings { val m = HashMap<String, String>(); override fun get(k: String) = m[k]; override fun set(k: String, v: String?) { if (v == null) m.remove(k) else m[k] = v } }

    // ---- 1. Wrong song? Pick another

    @Test fun aSwappedSongKeepsItsPlaceAndUndoBringsItBack() {
        val db = Db(memorySql()); val a = db.list("A", 1, 2, 3, 4, 5); val b = db.list("B", 1, 5)
        for ((n, at) in listOf(1 to 0, 3 to 2, 5 to 4)) {
            val was = db.keys(a)
            assertTrue(db.swapItem(a, song(n).key, song(90))); assertEquals(song(90).key, db.keys(a)[at]); assertEquals("only this one", was - song(n).key, db.keys(a) - song(90).key)
            assertEquals("the other list keeps its song", k(1, 5), db.keys(b))
            assertTrue(db.swapItem(a, song(90).key, song(n))); assertEquals(was, db.keys(a))
        }
        assertFalse("already in the list", db.swapItem(a, song(1).key, song(2))); assertFalse("not there", db.swapItem(a, song(77).key, song(78))); assertEquals(k(1, 2, 3, 4, 5), db.keys(a))
    }

    @Test fun aSwappedDownloadIsFetchedAndTheOldFileGoes() {
        val db = Db(memorySql()); val a = db.list("A", 1, 2, 3); db.startBatch("p:$a", "A", k(1, 2, 3)); k(1, 2, 3).forEach { db.setDownload(it, Download.DONE, 100, "file:/$it", size = 5) }
        db.swapItem(a, song(2).key, song(9))
        assertEquals("the new one is fetched", song(9).key, db.nextDownload(false)); assertTrue("until then the old file stays, for Undo", db.download(song(2).key)?.uri != null)
        db.swapItem(a, song(9).key, song(2)); assertEquals("Undo: nothing is lost", k(9), db.shrinkBatches().map { it.key }); assertEquals(Download.DONE, db.download(song(2).key)?.state)
        db.swapItem(a, song(2).key, song(9)); assertEquals(k(2), db.shrinkBatches().map { it.key })
    }

    @Test fun swappingEverywhereCanBeTakenBackExactly() {
        val db = Db(memorySql()); val a = db.list("A", 1, 2, 3); val b = db.list("B", 9, 2, 4); val c = db.list("C", 9, 8)
        db.setLiked(song(2).key, true); repeat(3) { db.countPlay(song(2).key) }; repeat(2) { db.countPlay(song(9).key) }; db.startBatch("p:$a", "A", k(1, 2, 3)); db.setExtra("t:${song(2).key}", "trim")
        fun all() = listOf(db.keys(a), db.keys(b), db.keys(c), db.liked(), db.sql.rows("SELECT song, count FROM plays ORDER BY song") { it.str(0) + it.long(1) }, db.batches().map { it.keys.sorted() }, db.extra("t:${song(2).key}"), db.extra("t:${song(9).key}"))
        val was = all(); val undo = db.swapAll(song(2), song(9))
        assertEquals(k(1, 9, 3), db.keys(a)); assertEquals("not twice", k(9, 4), db.keys(b)); assertEquals(k(9), db.liked())
        undo(); assertEquals(was, all())
        db.swapAll(song(2), song(9)).also { db.addItem(a, song(5).key) }(); assertEquals("songs that were added in the meantime stay", k(1, 2, 3, 5), db.keys(a))
    }

    @Test fun aSwapSurvivesASync() {
        var clock = 1_700_000_000_000L; val hub = Hub(); val a = Db(memorySql()); val b = Db(memorySql())
        val ea = SyncEngine(a, A) { clock }.also { it.account("h") }; val eb = SyncEngine(b, B) { clock }.also { it.account("h") }
        fun meet() { clock += 1000; ea.sync(hub); eb.sync(hub); ea.sync(hub) }
        val p = a.list("Trip", 1, 2, 3); a.note(p, "sp", "playlist/abc"); a.note(p, "mix", "100 RDx y"); meet()
        assertEquals("playlist/abc", b.playlists()[0].spotify); assertEquals("100 RDx y", b.playlists()[0].mix)
        clock += 1000; a.swapItem(p, song(2).key, song(9)); meet(); meet()
        assertEquals(k(1, 9, 3), a.keys(p)); assertEquals(k(1, 9, 3), b.playlists()[0].keys); assertEquals("its name came along", "Song 9", b.track(song(9).key)?.title)
    }

    // ---- 2. Repair

    private fun w(t: String, a: String, s: Int) = Wanted(t, a, s * 1000L)
    private fun s(n: Int, t: String, a: String, s: Int) = Song("yt:" + "real%07d".format(n), t, a, "YouTube", s * 1000L, null)
    private val original = listOf(w("Dai Dai", "Shakira, Burna Boy", 223), w("Yellow", "Coldplay", 266), w("Iris", "The Goo Goo Dolls", 289), w("Thunder", "Imagine Dragons", 187), w("Africa", "TOTO", 295), w("Hello", "Adele", 295))
    private val right = listOf(s(1, "Dai Dai", "Shakira & Burna Boy", 224), s(2, "Yellow", "Coldplay", 267), s(3, "Iris", "Goo Goo Dolls", 290), s(4, "Thunder", "Imagine Dragons", 188), s(5, "Africa", "TOTO", 296), s(6, "Hello", "Adele", 296))
    private val wrong = mapOf(0 to s(11, "BbY WOW", "KAROL G", 223), 4 to s(15, "Mother Love", "Queen", 295))
    private fun imported(db: Db): Long { val l = right.mapIndexed { i, x -> wrong[i] ?: x }.filterIndexed { i, _ -> i != 5 }; db.saveTracks(l); return db.createPlaylist("Old").also { db.setItems(it, l.map { x -> x.key }) } }
    private fun mine(db: Db, p: Long) = db.keys(p).map { db.track(it)!! }

    @Test fun aPlaylistWithWrongSongsIsRepaired() = runBlocking {
        val db = Db(memorySql()); val p = imported(db); val was = db.keys(p); val asked = ArrayList<String>()
        val plan = Repair.plan(original, mine(db, p)) { asked += it.title; right[original.indexOf(it)] }
        assertEquals("nothing is changed by looking", was, db.keys(p)); assertEquals(6, plan.total); assertEquals(3, plan.right)
        assertEquals(listOf("Dai Dai" to "BbY WOW", "Africa" to "Mother Love", "Hello" to null), plan.changes.map { it.new.title to it.old?.title })
        assertTrue("right songs are not asked about: $asked", asked.none { it in listOf("Yellow", "Iris", "Thunder") })
        val done = Repair.apply(db, p, plan.changes); assertEquals(3, done.size); assertEquals(right.map { it.key }, db.keys(p))
        assertEquals("the names are known from now on", "Shakira, Burna Boy", db.origins(db.uid(p)!!)[right[0].key]?.artist)
        Repair.undo(db, p, was, done); assertEquals(was, db.keys(p))
        assertEquals("only what is ticked", listOf("Africa"), Repair.apply(db, p, plan.changes.filter { it.new.title == "Africa" }).map { it.new.title }); assertEquals(right[4].key, db.keys(p)[4]); assertEquals(wrong[0]!!.key, db.keys(p)[0])
    }

    @Test fun repairLeavesAloneWhatItDoesNotKnow() = runBlocking {
        val db = Db(memorySql()); val p = imported(db); val own = (50..60).map(::song); db.saveTracks(own); own.forEach { db.addItem(p, it.key) }; val was = db.keys(p)
        val plan = Repair.plan(original.take(5), mine(db, p)) { right[original.indexOf(it)] }
        assertEquals(listOf(wrong[0], wrong[4]), plan.changes.map { it.old }); Repair.apply(db, p, plan.changes); assertEquals("songs of the user stay", own.map { it.key }, db.keys(p).takeLast(11))
        val none = Repair.plan(original, right) { fail("asked for ${it.title}"); null }; assertEquals(0, none.changes.size); assertEquals(6, none.right)
        val lost = Repair.plan(original, mine(db, p).filter { it.title != "Africa" }) { null }; assertTrue(lost.changes.isEmpty()); assertTrue(lost.lost.any { it.title == "Africa" })
        assertEquals(was.size, db.keys(p).size)
    }

    @Test fun lossOfInternetOrCancelChangesNothing() = runBlocking {
        val db = Db(memorySql()); val p = imported(db); val was = db.keys(p); var n = 0
        for (e in listOf(UnknownHostException("x"), CancellationException("x"))) { n = 0; try { Repair.plan(original, mine(db, p)) { if (n++ == 1) throw e; right[original.indexOf(it)] }; fail("no error") } catch (x: Exception) { assertEquals(e.javaClass, x.javaClass) }; assertEquals(was, db.keys(p)) }
    }

    @Test fun aLongListIsComparedQuickly() {
        val wanted = (1..1000).map { Wanted("Tune $it", "Band ${it % 90}", 150_000L + it * 97 % 100_000) }; val mine = wanted.mapIndexed { i, w -> Song("yt:" + "long%07d".format(i), w.title, w.artist, "YouTube", w.durationMs + 300, null) }
        val t = System.nanoTime(); val l = Repair.pair(wanted, mine); val ms = (System.nanoTime() - t) / 1_000_000
        assertTrue(l.withIndex().all { (i, p) -> p.song === mine[i] }); println("LIST compared in $ms ms"); assertTrue("$ms ms", ms < 15_000)
    }

    // ---- 4. Backup

    private fun full(): Pair<Db, Pair<Memory, Memory>> {
        val db = Db(memorySql()); val a = db.list("Gym", 1, 2, 3); db.list("Köln 🎵", 3, 4); db.list("Empty"); db.note(a, "pin", true); db.note(a, "sp", "playlist/x"); db.origin(db.uid(a)!!, song(1).key, Wanted("Real name", "X", 1000))
        db.setLiked(song(2).key, true); db.setLiked(song(7).also { db.saveTracks(listOf(it)) }.key, true); db.countPlay(song(1).key); db.countPlay(song(1).key); db.hear(song(1).key, "2026-11", 2, 400_000)
        db.save(Saved(Ref("VLPLabc"), "Theirs", "by X", null, false)); db.setExtra("t:${song(1).key}", "{\"a\":1}"); db.setExtra("e:${song(1).key}", "eq")
        return db to (Memory().apply { this["accent"] = "3"; this["dl_wifi"] = "true"; this["yt"] = "AIzaSECRETSECRET"; this["key"] = "AIzaSECRETSECRET"; this["searches"] = "private words" } to Memory().apply { this["current"] = "{\"x\":1}" })
    }
    private fun view(db: Db) = listOf(db.playlists().map { listOf(it.name, it.keys, it.pinned, it.spotify) }.sortedBy { "$it" }, db.liked().sorted(), db.saved().map { it.title }, db.heard().map { "$it" }.sorted(), db.mostPlayed(), db.extras("t"), db.extras("e"), db.track(song(1).key)?.title,
        db.sql.rows("SELECT song, SUM(count) FROM (SELECT song, count FROM plays UNION ALL SELECT song, count FROM plays_other) GROUP BY song ORDER BY song") { it.str(0) + it.long(1) })

    @Test fun aBackupBringsEverythingBackAndNothingTwice() {
        val (db, prefs) = full(); val file = Vault.write(db, prefs.first, prefs.second, A, "0.8.0"); val c = Vault.read(file)
        assertEquals(3, c.playlists); assertEquals(5, c.songs); assertEquals(2, c.liked)
        val new = Db(memorySql()); val d = Vault.restore(new, c, B) { false }
        assertEquals(3, d.playlists); assertEquals(view(db), view(new)); assertEquals("Real name", new.origins(new.uid(new.playlists().first { it.name == "Gym" }.id)!!)[song(1).key]?.title)
        repeat(2) { val e = Vault.restore(new, c, B) { false }; assertEquals(0, e.playlists + e.songs + e.liked) }; assertEquals("a second time changes nothing", view(db), view(new))
        Vault.restore(db, c, A) { false }; assertEquals("on the device it was made on", view(new), view(db))
        val ui = Memory(); val eq = Memory(); Vault.settings(c, ui, eq); assertEquals(mapOf("accent" to "3", "dl_wifi" to "true"), ui.m); assertEquals(prefs.second.m, eq.m)
    }

    @Test fun aBackupOnlyAddsToAFullApp() {
        val (db, prefs) = full(); val c = Vault.read(Vault.write(db, prefs.first, prefs.second, A, "0.8.0"))
        val b = Db(memorySql()); val gym = b.list("Gym", 3, 8); b.list("Mine", 5); b.setLiked(song(5).key, true); repeat(4) { b.countPlay(song(1).also { b.saveTracks(listOf(it)) }.key) }
        Vault.restore(b, c, B) { false }
        assertEquals("the same name is the same playlist", k(3, 8, 1, 2), b.keys(gym)); assertEquals(k(5), b.playlists().first { it.name == "Mine" }.keys); assertEquals(4, b.playlists().size); assertEquals(k(2, 5, 7).toSet(), b.liked().toSet())
        assertEquals("both devices count", 6L, b.sql.rows("SELECT SUM(count) FROM (SELECT count FROM plays WHERE song=? UNION ALL SELECT count FROM plays_other WHERE song=?)", song(1).key, song(1).key) { it.long(0) }.first())
        val twins = Db(memorySql()); twins.list("Same", 1); twins.list("Same", 2); val e = Db(memorySql()); Vault.restore(e, Vault.read(Vault.write(twins, Memory(), Memory(), A, "x")), B) { false }; assertEquals("two lists of one name stay two", listOf(k(1), k(2)), e.playlists().map { it.keys }.sortedBy { it[0] })
    }

    @Test fun musicFilesOfTheOtherDeviceAreLeftOut() {
        val db = Db(memorySql()); val local = Song("file:/music/a.mp3", "Mine", "Me", "", 1000, null); db.saveTracks(listOf(local)); val p = db.list("Mixed", 1); db.addItem(p, local.key); val c = Vault.read(Vault.write(db, Memory(), Memory(), A, "x"))
        val b = Db(memorySql()); val d = Vault.restore(b, c, B) { false }; assertEquals(1, d.files); assertEquals(k(1), b.playlists()[0].keys)
        val same = Db(memorySql()); assertEquals(0, Vault.restore(same, c, A) { it == local.key }.files); assertEquals(k(1) + local.key, same.playlists()[0].keys)
    }

    @Test fun noKeyAndNothingPrivateIsInTheFile() {
        val (db, prefs) = full(); val text = GZIPInputStream(Vault.write(db, prefs.first, prefs.second, A, "0.8.0").inputStream()).readBytes().toString(Charsets.UTF_8)
        assertFalse(text.contains("AIza")); assertFalse(text.contains("private words")); assertFalse(text.contains("SECRET")); assertEquals(setOf("accent", "dl_wifi"), JSONObject(text).getJSONObject("ui").keys().asSequence().toSet())
    }

    @Test fun aDamagedFileChangesNothing() {
        val (db, prefs) = full(); val good = Vault.write(db, prefs.first, prefs.second, A, "0.8.0"); val r = kotlin.random.Random(3)
        fun refused(b: ByteArray, what: String) { try { Vault.read(b); fail("accepted: $what") } catch (e: Vault.Damaged) { assertTrue(e.message!!.contains("Nothing was changed")) } }
        for (n in 0 until good.size step (good.size / 40 + 1)) refused(good.copyOf(n), "cut at $n")
        // The first ten bytes are only the heading of the archive and say nothing about its content. A few bits further on mean nothing either: then all of the content has to be there.
        val whole = Vault.read(good).o.toString()
        repeat(300) { val b = good.copyOf(); val i = 10 + r.nextInt(b.size - 10); b[i] = (b[i].toInt() xor (1 shl r.nextInt(8))).toByte(); if (runCatching { Vault.read(b).o.toString() }.getOrNull() != whole) refused(b, "bit at $i") }
        fun packed(s: String) = java.io.ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(s.toByteArray()) } }.toByteArray()
        refused(ByteArray(0), "empty"); refused("hello".toByteArray(), "text"); refused(packed("{}"), "another file"); refused(packed("{\"sonora\":1,\"playlists\":[{\"name\":5}]}"), "half a list"); refused(packed("[1]"), "a list"); refused(packed("{\"sonora\":1,\"liked\":[{\"k\":\"yt:x\"}]}"), "no date")
        // Whole, but with nonsense in it: harmless.
        val b = Db(memorySql()); Vault.restore(b, Vault.read(packed("{\"sonora\":1,\"liked\":[{\"k\":\"yt:../../etc\",\"t\":\"x\",\"at\":1}],\"notes\":{\"x:evil\":\"1\",\"t:yt:short\":\"1\"},\"plays\":[{\"k\":\"yt:abcdefghijk\",\"t\":\"t\",\"d\":\"'; DROP\",\"n\":1,\"last\":1}],\"ui\":{\"evil\":\"1\"}}")), B) { false }
        assertTrue(b.liked().isEmpty()); assertTrue(b.extras("x").isEmpty() && b.extras("t").isEmpty()); assertTrue(b.mostPlayed().isEmpty())
    }

    // ---- 5. Duplicates

    private var n = 0
    private fun t(title: String, artist: String, seconds: Int = 200) = Song("yt:" + "twin%07d".format(n++), title, artist, "YouTube", seconds * 1000L, null)
    private fun groups(vararg s: Song) = Match.twins(s.toList()).map { g -> g.map { it.song.title + (if (it.version.isEmpty()) "" else " [${it.version}]") } }

    @Test fun duplicatesAndOtherVersionsAreFound() {
        assertEquals(listOf(listOf("Yellow", "Yellow")), groups(t("Yellow", "Coldplay"), t("Clocks", "Coldplay"), t("Yellow", "Coldplay")))
        assertEquals(listOf(listOf("Yellow", "Yellow (Live in Buenos Aires) [Live]", "Yellow - Kygo Remix [Remix]")), groups(t("Yellow", "Coldplay"), t("Yellow (Live in Buenos Aires)", "Coldplay", 280), t("Yellow - Kygo Remix", "Coldplay", 300)))
        assertEquals("the name of the video", 1, groups(t("Coldplay - Yellow (Official Video)", "Coldplay", 270), t("Yellow", "Coldplay", 267)).size)
        assertEquals("somebody else's channel", 1, groups(t("Coldplay - Yellow", "MusicForYou", 268), t("Yellow", "Coldplay", 267)).size)
        assertEquals("remastered", 1, groups(t("Africa - Remastered 2011", "TOTO"), t("Africa", "TOTO")).size)
        assertEquals("guests", 1, groups(t("Get Lucky (feat. Pharrell Williams)", "Daft Punk"), t("Get Lucky", "Daft Punk, Pharrell Williams & Nile Rodgers")).size)
    }

    @Test fun differentSongsOfTheSameNameAreNoDuplicates() {
        assertEquals(emptyList<Any>(), groups(t("Hello", "Adele"), t("Hello", "Lionel Richie"), t("Hello", "Martin Solveig & Dragonette")))
        assertEquals(emptyList<Any>(), groups(t("Hurt", "Johnny Cash"), t("Hurt", "Nine Inch Nails"), t("Hurt You", "Johnny Cash")))
        assertEquals(emptyList<Any>(), groups(t("Untitled", "Unknown artist", 100), t("Untitled", "Unknown artist", 200)))
        assertEquals("parts are different songs", emptyList<Any>(), groups(t("Another Brick in the Wall, Pt. 1", "Pink Floyd"), t("Another Brick in the Wall, Pt. 2", "Pink Floyd")))
    }

    @Test fun extraCopiesNeverTakeAVersionOrTheLastCopy() {
        val a = t("Yellow", "Coldplay"); val b = t("Yellow", "Coldplay"); val live = t("Yellow (Live)", "Coldplay", 280); val c = t("Yellow", "Coldplay").copy(downloaded = true)
        val g = Match.twins(listOf(a, b, live)).single(); assertEquals(listOf(b), Match.extra(g)); assertEquals("the downloaded one stays", listOf(a, b), Match.extra(Match.twins(listOf(a, b, live, c)).single()))
    }

    @Test fun aThousandSongsAreCheckedAtOnce() {
        val l = (0 until 1000).map { t("Tune ${it % 950}", "Band ${it % 950 % 40}") }; val from = System.nanoTime(); val g = Match.twins(l); val ms = (System.nanoTime() - from) / 1_000_000
        assertEquals(50, g.size); assertTrue(g.all { it.size == 2 }); assertTrue("$ms ms", ms < 5000); val gone = g.flatMap(Match::extra).toSet(); assertEquals(50, gone.size); assertEquals(950, (l - gone).size)
    }

    // ---- 6. Recap

    private val utc = ZoneId.of("UTC")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12, min: Int = 0) = ZonedDateTime.of(y, m, d, h, min, 0, 0, utc).toInstant().toEpochMilli()
    /** Plays `ms` of a song in small steps. */
    private fun Listener.play(clock: LongArray, song: String, length: Long, ms: Long, turn: Any = Any(), speed: Double = 1.0) { var left = ms; while (left > 0) { val p = minOf(100, left); clock[0] += p; tick(turn, song, length, p.toDouble(), p * speed); left -= p } }

    @Test fun theNumbersMatchAKnownHistory() {
        val db = Db(memorySql()); val clock = longArrayOf(at(2026, 11, 30, 10)); val l = Listener({ clock[0] }, utc, db::hear); db.saveTracks((1..5).map(::song)); val known = db.tracks().associateBy { it.key }
        repeat(3) { l.play(clock, song(1).key, 200_000, 200_000) }; l.play(clock, song(2).key, 200_000, 100_000); l.play(clock, song(3).key, 200_000, 99_000); l.save()
        val r = Recap.of(db.heard(), "2026-11", known)
        assertEquals(799_000, r.ms); assertEquals("a skipped song is no play", 4, r.plays); assertEquals(listOf(song(1) to 3, song(2) to 1), r.songs); assertEquals(listOf("Artist 1" to 3, "Artist 2" to 1), r.artists.map { it.name to it.plays })
        assertEquals("a pause is no second play", 1, Db(memorySql()).also { d -> val x = Listener({ clock[0] }, utc, d::hear); val turn = Any(); x.play(clock, "yt:a", 200_000, 150_000, turn); x.save(); x.play(clock, "yt:a", 200_000, 50_000, turn); x.save() }.heard().sumOf { it.plays })
        assertEquals("ten hours count after four minutes", 1, Db(memorySql()).also { d -> val x = Listener({ clock[0] }, utc, d::hear); x.play(clock, "yt:a", 36_000_000, 241_000); x.save() }.heard().sumOf { it.plays })
        assertEquals("double speed", 1 to 60_000L, Db(memorySql()).also { d -> val x = Listener({ clock[0] }, utc, d::hear); x.play(clock, "yt:a", 200_000, 60_000, speed = 2.0); x.save() }.heard().let { h -> h.sumOf { it.plays } to h.sumOf { it.ms } })
    }

    @Test fun monthsAndYearsAreKeptApart() {
        val db = Db(memorySql()); val clock = longArrayOf(at(2026, 12, 31, 23, 58)); val l = Listener({ clock[0] }, utc, db::hear)
        // Two minutes before midnight and four after it.
        l.play(clock, song(1).key, 360_000, 360_000); l.save(); clock[0] = at(2027, 2, 1); l.play(clock, song(2).key, 200_000, 200_000); l.save()
        val h = db.heard().associateBy { it.month }; assertEquals(setOf("2026-12", "2027-01", "2027-02"), h.keys); assertTrue("${h["2026-12"]}", h["2026-12"]!!.ms in 119_800..120_200); assertEquals(360_000, h["2026-12"]!!.ms + h["2027-01"]!!.ms); assertEquals("counted once, when it was half", 1, h["2026-12"]!!.plays + h["2027-01"]!!.plays)
        val known = listOf(song(1), song(2)).associateBy { it.key }; assertEquals(listOf("2027", "2026"), Recap.years(db.heard())); assertEquals(2, Recap.of(db.heard(), "2027", known).plays); assertEquals("December 2026", Recap.name("2026-12"))
        val none = Recap.of(emptyList(), "2027", known); assertEquals(0, none.ms); assertTrue(none.songs.isEmpty() && Recap.months(emptyList()).isEmpty())
    }

    @Test fun nothingIsCountedTwiceAfterASync() {
        var clock = 1_700_000_000_000L; val hub = Hub(); val a = Db(memorySql()); val b = Db(memorySql())
        val ea = SyncEngine(a, A) { clock }.also { it.account("h") }; val eb = SyncEngine(b, B) { clock }.also { it.account("h") }
        fun meet() { clock += 1000; ea.sync(hub); eb.sync(hub); ea.sync(hub) }
        a.saveTracks(listOf(song(1), song(2))); b.saveTracks(listOf(song(1)))
        a.hear(song(1).key, "2026-11", 2, 400_000); a.countPlay(song(1).key); b.hear(song(1).key, "2026-11", 1, 200_000); b.hear(song(1).key, "2026-12", 1, 100_000); a.hear(song(2).key, "2026-12", 0, 30_000)
        repeat(4) { meet() }
        val want = setOf(Heard("2026-11", song(1).key, 3, 600_000), Heard("2026-12", song(1).key, 1, 100_000), Heard("2026-12", song(2).key, 0, 30_000)); assertEquals(want, a.heard().toSet()); assertEquals(want, b.heard().toSet()); assertEquals("only heard for a moment is no play", song(1).key, b.mostPlayed().first())
        a.hear(song(1).key, "2026-12", 1, 50_000); repeat(3) { meet() }; assertEquals(150_000, b.heard().first { it.month == "2026-12" && it.song == song(1).key }.ms); assertEquals(a.heard().toSet(), b.heard().toSet())
        assertEquals("no other kind of note, which older versions would refuse", emptySet<Char>(), hub.rows.keys.map { it[0] }.toSet() - "liokprscnteb".toSet())
    }

    // ---- 7. Mixes

    @Test fun onlyWholeNumbersFrom1To500() {
        for (t in listOf("0", "501", "abc", "", " ", "-5", "1.5", "1e2", "99999999999", "٣", "+7")) assertNull("“$t”", MixLink.number(t))
        for ((t, v) in listOf("1" to 1, "100" to 100, "500" to 500, " 42 " to 42, "007" to 7)) assertEquals(v, MixLink.number(t))
    }

    /** Fifty songs a page, half of them known already on the next, and an end after `all`. */
    private class Tube(val all: Int, val breaks: Int = 99, val error: Exception = IOException("x")) { var asked = 0
        fun page(token: String?): Sheet { if (asked++ >= breaks) throw error; val from = token?.toInt() ?: 0; val l = (maxOf(0, from - 10) until minOf(from + 50, all)).map { Song("yt:" + "tube%07d".format(it), "T$it", "A", "YouTube", 1000, null) }
            return Sheet(listOf(Shelf("", "rows", null, l.map(Music::tile))), after = "${from + 50}") } }

    @Test fun aMixHasExactlyTheWantedNumberWithoutRepeats() = runBlocking {
        for (n in listOf(1, 49, 100, 101, 500)) { val r = MixLink.read("RDabc tube0000000", n) { _, _, t -> Tube(2000).page(t) }; assertEquals(n, r.songs.size); assertEquals(n, r.songs.map { it.key }.toSet().size); assertNull(r.why); assertEquals("Mix – T0", r.name) }
        val t = Tube(130); val r = MixLink.read("RDabc tube0000000", 500) { _, _, x -> t.page(x) }; assertEquals("stops when nothing new comes", 130, r.songs.size); assertTrue("${t.asked}", t.asked < 12)
        assertEquals("My Mix", MixLink.read("RDMMabc ", 5) { _, _, x -> Tube(9).page(x) }.name)
    }

    @Test fun aPersonalMixGoesOnAsTheMixOfItsSong() = runBlocking {
        val t = Tube(300); val asked = ArrayList<String>(); val first = t.page(null).songs.first()
        val r = MixLink.read("RDMM ${first.id}", 100) { l, v, x -> asked += l; if (l == "RDMM") Sheet(listOf(Shelf("", "rows", null, listOf(Music.tile(first))))) else { assertEquals(first.id, v); t.page(x) } }
        assertEquals("My Mix", r.name); assertEquals(100, r.songs.size); assertEquals(100, r.songs.distinctBy { it.key }.size); assertEquals("RDMM", asked.first()); assertTrue(asked.drop(1).all { it == "RDAMVM${first.id}" })
    }
    @Test fun aMixThatBreaksOffIsStillAMix() = runBlocking {
        val t = Tube(900, 2); val r = MixLink.read("RDabc x", 500) { _, _, x -> t.page(x) }; assertEquals(100, r.songs.size); assertTrue(r.why != null)
        for (e in listOf(Tube(900, 2, UnknownHostException("x")), Tube(900, 0))) try { MixLink.read("RDabc x", 500) { _, _, x -> e.page(x) }; fail("no error") } catch (x: IOException) { assertEquals(e.error, x) }
    }

    // ---- 8. Saved playlists, and the step from 0.7.3

    @Test fun theLastKnownSongsAreKeptUntilThePageIsLetGo() {
        val db = Db(memorySql()); db.save(Saved(Ref("VLx"), "T", "", null, false)); db.setKnown("VLx", Db.Known("T", "s", null, 5, listOf(song(1), song(2)))); val got = db.known("VLx")!!; assertEquals(listOf(song(1), song(2)), got.songs); assertEquals(5, got.at)
        db.setKnown("VLx", Db.Known("T2", "s", null, 6, listOf(song(2)))); assertEquals("T2", db.known("VLx")!!.title); db.unsave("VLx"); assertNull(db.known("VLx"))
    }

    @Test fun anUpdateFrom073LosesNothing() {
        val (db, _) = full(); val a = db.playlists().first { it.name == "Gym" }.id; db.startBatch("p:$a", "Gym", k(1, 2, 3)); db.setDownload(song(1).key, Download.DONE, 100, "file:/1", size = 3); db.deletePlaylist(db.playlists().first { it.name == "Empty" }.id)
        listOf("heard", "origin", "known").forEach { db.sql.exec("DROP TABLE $it") }
        Db.prepare(db.sql, 7)
        assertEquals(k(1, 2, 3), db.keys(a)); assertEquals(k(2, 7).toSet(), db.liked().toSet()); assertEquals(Download.DONE, db.download(song(1).key)?.state); assertEquals(1, db.deleted().size); assertEquals("Theirs", db.saved()[0].title); assertTrue(db.heard().isEmpty()); assertEquals("ok", db.sql.rows("PRAGMA integrity_check") { it.str(0) }.first())
        db.restore(db.deleted()[0].id); assertEquals(3, db.playlists().size)
    }
}
