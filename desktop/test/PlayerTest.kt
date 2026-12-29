package app.sonora.player

import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** Writes everything the silent output plays into `f`, until the process is ended. */
fun recorder(f: File): Process = if (windows) ProcessBuilder("python", System.getenv("SONORA_RECORDER") ?: "tests/record.py", f.path).inheritIO().start().also { p -> repeat(300) { if (f.length() < 40_000 && p.isAlive) Thread.sleep(50) } }
    else ProcessBuilder("parec", "-d", "silent.monitor", "--format=s16le", "--rate=48000", "--channels=2", "--latency-msec=20").redirectOutput(f).start().also { Thread.sleep(400) }

/** Plays real files and streams and measures the sound that comes out. Run inside tests/quiet-sound.sh. */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class PlayerTest {
    private fun until(what: String, seconds: Int = 10, f: () -> Boolean) { repeat(seconds * 50) { if (f()) return; Thread.sleep(20) }; throw AssertionError("not reached: $what. ${player.state.value.copy(queue = emptyList())} at ${player.position}") }
    private fun song(name: String) = Library.load().here.first { it.title == name }
    private val now get() = player.state.value

    private class Tape { init { player.pause(); Thread.sleep(300) };  val f = File.createTempFile("tape", ".raw"); val p: Process = recorder(f)
        fun stop(): ShortArray { Thread.sleep(300); p.destroy(); p.waitFor(); val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer(); f.delete(); return ShortArray(b.remaining() / 2) { b.get(it * 2) } } }
    /** Level of one frequency in decibels. */
    private fun level(s: ShortArray, hz: Double): Double { var a = 0.0; var b = 0.0; s.forEachIndexed { i, v -> val w = 2 * PI * hz * i / RATE; a += v * cos(w); b += v * sin(w) }; return 20 * log10(sqrt(a * a + b * b) * 2 / s.size / 32768 + 1e-9) }
    private fun loudSeconds(s: ShortArray) = s.toList().chunked(480).count { c -> c.maxOf { abs(it.toInt()) } > 300 } / 100.0
    private fun middle(s: ShortArray, seconds: Double = 1.0): ShortArray { val first = s.indexOfFirst { abs(it.toInt()) > 300 } + RATE / 5; return s.copyOfRange(first, minOf(s.size, first + (RATE * seconds).toInt())) }

    @Test fun a_readsMusicFolderWithTags() {
        val all = Library.load().here
        assertEquals(setOf("Low", "Middle", "High", "No tags here"), all.map { it.title }.toSet())
        assertEquals("Künstler", all.first { it.title == "Low" }.artist); assertEquals("Album", all.first { it.title == "Low" }.album)
        assertTrue(all.first { it.title == "Low" }.durationMs in 2950..3100)
        assertNotNull("picture inside the file", all.first { it.title == "Middle" }.art)
        val t = System.nanoTime(); Library.load(); assertTrue("second scan is quick", System.nanoTime() - t < 500_000_000)
    }

    @Test fun b_playsPausesSeeksAndLosesNothing() {
        val tape = Tape()
        player.play(listOf(song("Middle")), 0, 0, false)
        until("playing") { now.playing }
        Thread.sleep(1000); player.toggle(); until("paused") { !now.playing }
        Thread.sleep(400); val at = player.position; Thread.sleep(600); assertEquals("position stands still", at, player.position)
        assertTrue("position $at", at in 600..1400)
        player.toggle(); until("the end") { !now.playing && player.position >= 2900 }
        val s = tape.stop()
        assertEquals("every second is heard exactly once", 3.0, loudSeconds(s), 0.12)
        assertEquals(-18.0, level(middle(s, 0.5), 1000.0), 1.0)
        player.toggle(); until("plays again from the start") { now.playing && player.position in 1..1500 }
        player.seek(2000); until("seek") { player.position in 2000..2600 }
    }

    @Test fun c_goesThroughTheQueueWithoutAGap() {
        val tape = Tape()
        player.play(listOf(song("Low"), song("High")), 0, 0, false)
        until("second song") { now.index == 1 && now.playing }
        until("end") { !now.playing && !now.loading }
        val s = tape.stop(); val first = s.indexOfFirst { abs(it.toInt()) > 300 }; val last = s.indexOfLast { abs(it.toInt()) > 300 }
        val quiet = s.copyOfRange(first, last).toList().chunked(48).count { c -> c.maxOf { abs(it.toInt()) } < 100 }
        assertTrue("$quiet ms of silence between songs", quiet < 80)
        assertEquals(6.0, (last - first) / RATE.toDouble(), 0.15)
    }

    @Test fun d_equalizerVolumeSpeedAndPitchChangeTheSound() {
        fun play(name: String, change: () -> Unit): ShortArray { change(); val t = Tape(); player.play(listOf(song(name)), 0, 0, false); until("playing") { now.playing }; Thread.sleep(1500); player.pause(); return middle(t.stop(), 0.8) }
        fun steps(s: ShortArray) = s.toList().chunked(RATE / 10).filter { it.size == RATE / 10 }.joinToString(" ") { "%.1f".format(level(it.toShortArray(), 62.0)) }
        val plain = play("Low") {}; val flat = level(plain, 62.0); val low = play("Low") { Eq.set(EqSettings(bass = 12f)) }; val boosted = level(low, 62.0)
        println("LEVELS plain $flat: ${steps(plain)} | bass $boosted: ${steps(low)}")
        assertTrue("bass boost gives ${boosted - flat} dB", boosted - flat in 8.0..14.0)
        val cut = level(play("Low") { Eq.set(EqSettings(bands = EqSettings().bands.mapIndexed { i, b -> if (i == 1) b.copy(gain = -12f) else b })) }, 62.0)
        assertTrue("cut gives ${cut - flat} dB", cut - flat in -14.0..-10.0)
        val even = level(play("Middle") { Eq.set(EqSettings(level = true)) }, 1000.0)
        assertTrue("even volume brings -18 dB to $even dB", even in -15.5..-12.0)
        val room = play("Middle") { Eq.set(EqSettings(room = 1f, width = 0f, beats = 1f, treble = 5f, balance = -0.2f)) }
        assertTrue("effects play", level(room, 1000.0) > -24)
        Eq.set(EqSettings())
        val half = level(play("Middle") { player.volume(50) }, 1000.0); player.volume(100)
        assertEquals("half volume", -12.0, half - level(play("Middle") {}, 1000.0), 0.6)
        val high = play("Middle") { player.speed(1f, 1.5f) }
        assertTrue("pitch", level(high, 1500.0) > level(high, 1000.0) + 20)
        player.speed(2f, 1f); val t = Tape(); player.play(listOf(song("Middle")), 0, 0, false); until("end") { now.playing }; until("end") { !now.playing && !now.loading }
        val s = t.stop(); assertEquals("double speed", 1.5, loudSeconds(s), 0.15); assertTrue("pitch stays", level(middle(s, 0.8), 1000.0) > -24)
        player.speed(1f, 1f)
    }

    @Test fun e_queueControls() {
        val l = song("Low"); val m = song("Middle"); val h = song("High")
        player.play(listOf(l, m, h), 1, 0, false); until("playing") { now.playing }
        assertEquals(m.key, now.key)
        player.next(); until("next") { now.playing && now.key == h.key }
        player.previous(); until("previous") { now.playing && now.key == m.key }
        player.insert(2, listOf(l.copy())); assertEquals(listOf("Low", "Middle", "Low", "High"), now.queue.map { it.title })
        player.move(3, 0); assertEquals(listOf("High", "Low", "Middle", "Low"), now.queue.map { it.title }); assertEquals(2, now.index)
        player.remove(2); until("removing the current song goes on") { now.playing && now.queue.size == 3 && now.key == l.key }
        player.repeat(Repeat.ONE); player.seek(2700); until("repeats itself") { player.position < 1000 && now.playing }; assertEquals(l.key, now.key)
        player.repeat(Repeat.ALL); player.jump(2); player.seek(2700); until("starts over") { now.index == 0 && now.playing }
        player.repeat(Repeat.OFF)
        // Shuffled, every place in the queue plays once, also when more of the list arrives later.
        player.play(List(20) { l }, 7, 0, true); assertEquals(7, now.index); player.insert(20, List(30) { m }); player.insert(now.index + 1, listOf(h)); player.insert(51, listOf(song("No tags here")))
        val heard = mutableListOf(now.index); while (heard.size < 60) { val was = now.index; player.next(); if (now.index == was) break; heard += now.index }
        assertEquals((0..51).toList(), heard.sorted()); assertEquals("Play next", "High", now.queue[heard[1]].title); assertEquals("Add to queue", "No tags here", now.queue[heard.last()].title)
        assertTrue("mixed", heard.take(20).any { now.queue[it].title == "Middle" })
        player.shuffle(false)
        val many = List(30) { if (it % 2 == 0) l else m }
        player.play(many, 5, 0, true); assertEquals(5, now.index); assertEquals(30, now.queue.size)
        val seen = mutableSetOf(5); repeat(29) { player.next(); seen += now.index }; assertEquals("shuffle plays each once", 30, seen.size)
        repeat(40) { player.next(); player.toggle(); player.seek(it * 50L); player.toggle() }; player.jump(0); until("survives fast tapping") { now.playing && now.index == 0 }
        player.pause()
    }

    @Test fun f_badFilesAreSkippedAndABadQueueEnds() {
        val bad = File(Platform.music, "bad.mp3").apply { writeBytes(ByteArray(5000) { (it * 7).toByte() }) }.let { Song("file:$it", "Bad", "", "", 3000, null) }
        val lost = Song("file:${Platform.music}/lost.mp3", "Lost", "", "", 3000, null)
        player.play(listOf(bad, lost, song("High")), 0, 0, false); until("the good one plays") { now.playing && now.key == song("High").key }
        player.repeat(Repeat.ALL); player.play(listOf(bad, lost), 0, 0, false); until("gives up") { !now.playing && !now.loading }
        Thread.sleep(500); assertTrue(!now.playing && !now.loading); player.repeat(Repeat.OFF)
        assertTrue("a file that is not music is not listed", Library.load().here.none { it.title == "bad" })
    }

    @Test fun g_remembersTheQueue() {
        player.play(listOf(song("Low"), song("High")), 1, 0, false); until("playing") { now.playing && player.position > 700 }; player.pause(); Thread.sleep(600); player.close()
        val again = PcEngine(); until("restored") { again.state.value.queue.size == 2 }
        assertEquals(1, again.state.value.index); assertTrue("at ${again.position}", again.position in 500..2000); assertTrue(!again.state.value.playing)
        again.toggle(); repeat(100) { if (!again.state.value.playing) Thread.sleep(50) }; assertTrue(again.state.value.playing); again.close()
    }

    /** The new place shows at once and never goes back, the sound has no hole, and the song still counts once. */
    @Test fun g_aJumpInsideASongIsNoPause() {
        val file = File(Platform.music, "long.flac"); ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=440:r=48000:d=120,pan=stereo|c0=c0|c1=c0", "-metadata", "title=Long tone", file.path).inheritIO().start().waitFor()
        try {
            fun plays() = Db.get().sql.rows("SELECT count FROM plays WHERE song=?", song("Long tone").key) { it.long(0) }.firstOrNull() ?: 0L
            val was = plays(); val tape = Tape(); player.play(listOf(song("Long tone")), 0, 0, false); until("playing") { now.playing && player.position > 800 }
            val back = ArrayList<String>(); val silent = ArrayList<String>(); val took = ArrayList<Long>()
            for (to in listOf(60_000L, 10_000L, 90_000L, 30_000L, 100_000L, 5_000L)) {
                player.seek(to); val t = System.nanoTime(); var moves = 0L
                while (System.nanoTime() - t < 900_000_000) {
                    val p = player.position; val ms = (System.nanoTime() - t) / 1_000_000; if (p < to || p > to + ms + 200) back += "$p instead of $to after $ms ms"; if (!now.playing) silent += "$to after $ms ms"
                    if (moves == 0L && p > to) moves = ms; Thread.sleep(2)
                }
                took += moves
            }
            // Two quick ones, and a pause in the middle of a jump.
            player.seek(40_000); player.seek(70_000); assertTrue(player.position in 70_000..70_100); until("goes on") { now.playing && player.position > 70_200 }; assertTrue("at ${player.position}", player.position < 73_000)
            val s = tape.stop(); player.seek(20_000); player.toggle(); Thread.sleep(400); assertTrue("not playing", !now.playing); assertTrue("at ${player.position}", player.position in 20_000..20_400); player.toggle(); until("goes on") { now.playing && player.position > 20_300 }
            val loud = s.toList().chunked(48).map { c -> c.maxOf { abs(it.toInt()) } > 300 }; val holes = ArrayList<Int>(); var n = 0; for (l in loud.subList(loud.indexOf(true), loud.lastIndexOf(true) + 1)) if (l) { if (n > 2) holes += n; n = 0 } else n++
            println("JUMPS new place after $took ms; silent for $holes ms; not playing ${silent.size}; back ${back.size}")
            assertTrue("went back: ${back.take(4)}", back.isEmpty()); assertTrue("paused: ${silent.take(4)}", silent.isEmpty()); assertTrue("holes of $holes ms", holes.all { it < 60 })
            assertEquals("counts once", was + 1, plays())
        } finally { player.pause(); file.delete() }
    }

    // ---- With the internet

    private val clip = Song("yt:jNQXAC9IVRw", "Me at the zoo", "jawed", "YouTube", 19_000, null)
    private fun internet() = assumeTrue("no internet", runCatching { java.net.InetAddress.getByName("www.youtube.com") }.isSuccess)

    @Test fun h_streamsSeeksAndReplaysFromTheCache() {
        internet()
        val t = System.nanoTime(); val tape = Tape()
        player.play(listOf(clip), 0, 0, false); until("stream plays", 40) { now.playing && player.position > 300 }
        println("first sound after ${(System.nanoTime() - t) / 1_000_000 - 700} ms")
        Thread.sleep(2000); assertTrue("something is heard", tape.stop().any { abs(it.toInt()) > 300 })
        player.seek(12_000); until("seek", 20) { now.playing && player.position in 12_100..15_000 }
        until("whole song is kept", 20) { Fetch.file(clip.id) != null }
        player.play(listOf(clip), 0, 5000, false); until("from the cache") { now.playing && player.position > 5100 }; player.pause()
    }

    @Test fun i_searchDownloadLyricsAndBackup() {
        internet()
        val found = kotlinx.coroutines.runBlocking { Online.search("daft punk get lucky", "music_songs") }.songs; assertTrue(found.size > 5); println(found.first())
        assertTrue(kotlinx.coroutines.runBlocking { Online.lyrics("Get Lucky", "Daft Punk", 248_000) }.any { it.at != null })
        Downloads.add(listOf(clip)); until("download", 60) { Db.get().download(clip.key)?.state == Download.DONE }
        val f = File(Downloads.file(clip.key)!!.removePrefix("file:")); println(f); assertTrue(f.length() > 50_000)
        assertTrue(runTool("ffprobe", "-v", "error", "-show_entries", "format_tags=title,artist", "-of", "json", f.path).contains("Me at the zoo"))
        assertEquals("listed once, as the online song", listOf(clip.key), Library.load().here.filter { it.title == "Me at the zoo" }.map { it.key })
        val u = System.nanoTime(); Backup.update(); println("yt-dlp ${Backup.version()}"); assertTrue(YtDlp.program.exists() && Backup.version() != "built in")
        val p = Backup.pick(clip.id, "ba[protocol=https]"); println("backup engine answers in ${(System.nanoTime() - u) / 1_000_000} ms"); assertTrue(Online.part(p.url, 0, 1000).bytes.size == 1000)
        assertTrue(Backup.search("daft punk").isNotEmpty())
        Downloads.patience = 1000; Downloads.remove(clip.key); assertTrue("time for Undo", f.exists()); until("removed") { !f.exists() }; assertNull(Downloads.file(clip.key))
    }

    @Test fun j_refusedAddressesAndMissingSongs() {
        internet()
        val song = Song("yt:dQw4w9WgXcQ", "Never", "Rick", "YouTube", 213_000, null)
        Spoil.next(song.id); val t = System.nanoTime()
        player.play(listOf(song), 0, 0, false); until("plays with a new address", 20) { now.playing && player.position > 300 }
        println("plays ${(System.nanoTime() - t) / 1_000_000} ms after a refused address"); val u = System.nanoTime()
        player.play(listOf(Song("yt:AAAAAAAAAAA", "Gone", "x", "YouTube", 1000, null), clip), 0, 0, false); until("goes on with the next song", 40) { now.item?.key == clip.key && now.playing }
        println("passes over a missing song after ${(System.nanoTime() - u) / 1_000_000} ms"); player.pause()
    }

    @Test fun k_searchWorksWhileYouTubeMusicIsLimiting() {
        internet()
        val music = "music.youtube.com"; val main = "www.youtube.com"
        fun all() = kotlinx.coroutines.runBlocking { Music.search("rap", "all") }.shelves.flatMap { it.tiles }
        fun songs() = kotlinx.coroutines.runBlocking { Online.search("rap", "music_songs") }.songs
        Spoil.limited(music) { assertTrue(all().any { it.page?.id?.startsWith("VL") == true }); assertTrue(songs().size > 5) }
        assertTrue("goes easy for a while", Online.limited)
        val e = runCatching { Spoil.limited(music, main) { all() } }.exceptionOrNull(); assertTrue("$e", Online.explain(e).startsWith("YouTube is limiting"))
        Spoil.forgetLimit(); assertTrue(!Online.limited)
    }

    companion object {
        private val player: PcEngine
        init {
            val m = Platform.music
            fun make(name: String, hz: Int, vararg more: String) = ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=$hz:r=48000:d=3,pan=stereo|c0=c0|c1=c0", *more, "$m/$name").inheritIO().start().waitFor()
            make("low.flac", 62, "-metadata", "title=Low", "-metadata", "artist=Künstler", "-metadata", "album=Album")
            ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "color=red:s=300x300", "-frames:v", "1", "$m/.c.png").start().waitFor()
            ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=1000:r=48000:d=3,pan=stereo|c0=c0|c1=c0", "-i", "$m/.c.png", "-map", "0", "-map", "1", "-c:v", "mjpeg", "-disposition:v", "attached_pic", "-metadata", "title=Middle", "-b:a", "192k", "$m/middle.mp3").inheritIO().start().waitFor()
            make("high.ogg", 5000, "-metadata", "title=High"); File(m, "sub").mkdirs(); make("sub/No tags here.wav", 500, "-map_metadata", "-1")
            Online.init()
            player = PcEngine()
        }
        @AfterClass @JvmStatic fun end() = player.close()
    }
}
