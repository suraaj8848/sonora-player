package app.sonora.player

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

/** Crossfade, trims, episodes, the timer and sound memory, measured in the sound that comes out. Run inside tests/quiet-sound.sh. */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SoundTest {
    private fun until(what: String, seconds: Int = 10, f: () -> Boolean) { repeat(seconds * 50) { if (f()) return; Thread.sleep(20) }; throw AssertionError("not reached: $what. ${player.state.value.copy(queue = emptyList())} at ${player.position}") }
    private val now get() = player.state.value
    private fun song(name: String) = Library.load().here.first { it.title == name }
    private fun record(play: () -> Unit): ShortArray {
        player.pause(); Thread.sleep(300)
        val f = File.createTempFile("tape", ".raw"); val p = ProcessBuilder("parec", "-d", "silent.monitor", "--format=s16le", "--rate=48000", "--channels=2", "--latency-msec=20").redirectOutput(f).start(); Thread.sleep(400)
        play(); Thread.sleep(300); p.destroy(); p.waitFor(); val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer(); f.delete()
        val s = ShortArray(b.remaining() / 2) { b.get(it * 2) }; return s.copyOfRange(s.indexOfFirst { abs(it.toInt()) > 200 }.coerceAtLeast(0), s.indexOfLast { abs(it.toInt()) > 200 } + 1)
    }
    /** Level of one frequency between two moments, in decibels. */
    private fun level(all: ShortArray, hz: Double, from: Double, to: Double): Double { val s = all.copyOfRange((from * RATE).toInt(), minOf(all.size, (to * RATE).toInt())); var a = 0.0; var b = 0.0; s.forEachIndexed { i, v -> val w = 2 * PI * hz * i / RATE; a += v * cos(w); b += v * sin(w) }; return 20 * log10(sqrt(a * a + b * b) * 2 / s.size / 32768 + 1e-9) }
    private fun playOut(vararg n: String) = record { player.play(n.map(::song), 0, 0, false); until("starts") { now.playing }; until("ends", 40) { !now.playing && !now.loading } }

    @After fun clean() { Prefs.setFade(0); Sleep.song.value = false; listOf("One", "Two", "Long").forEach { Db.get().setExtra("t:${song(it).key}", null); Db.get().setExtra("b:${song(it).key}", null); Skips.prepare(song(it).key) }; player.pause() }

    @Test fun a_oneSongFadesIntoTheNext() {
        Prefs.setFade(4)
        val s = playOut("One", "Two")
        assertEquals("eight and eight seconds, four of them together", 12.0, s.size / RATE.toDouble(), 0.25)
        assertTrue("only the first at the start", level(s, 440.0, 1.0, 3.0) > -21 && level(s, 1320.0, 1.0, 3.0) < -50)
        val a = level(s, 440.0, 5.9, 6.1); val b = level(s, 1320.0, 5.9, 6.1); assertTrue("halfway both are heard: $a and $b", a in -24.0..-19.0 && b in -24.0..-19.0)
        assertTrue("the old one leaves", level(s, 440.0, 7.6, 7.8) < level(s, 440.0, 4.4, 4.6) - 12); assertTrue("only the second at the end", level(s, 1320.0, 9.0, 11.0) > -21 && level(s, 440.0, 9.0, 11.0) < -50)
        // Nothing jumps where the second song takes over.
        val quiet = s.toList().chunked(480).count { c -> c.maxOf { abs(it.toInt()) } < 800 }; assertTrue("$quiet quiet moments", quiet < 6)
    }

    @Test fun b_trimmedSongsPlayOnlyTheirPart() {
        Skips.trim(song("One").key, 2000, 5000)
        var first = -1L
        val s = record { player.play(listOf(song("One"), song("Two")), 0, 0, false); until("starts") { now.playing }; first = player.position; until("second") { now.index == 1 }; until("ends", 40) { !now.playing && !now.loading } }
        assertTrue("starts at $first", first in 1900..2600); assertEquals("three seconds and eight", 11.0, s.size / RATE.toDouble(), 0.35)
        player.play(listOf(song("One")), 0, 0, false); until("plays") { now.playing }; player.seek(100); until("the cut part is passed over") { player.position in 2000..4000 }
    }

    @Test fun c_stopsAfterThisSong() {
        player.play(listOf(song("One"), song("Two")), 0, 6000, false); until("plays") { now.playing }; Sleep.song.value = true
        until("the next song waits") { now.index == 1 && !now.playing }; Thread.sleep(1500); assertTrue(!now.playing && !Sleep.song.value && player.position == 0L)
        player.toggle(); until("goes on when asked") { now.playing && now.index == 1 }
    }

    @Test fun d_longRecordingsGoOnWhereTheyWere() {
        val l = song("Long"); assertTrue(Places.long(l.durationMs))
        player.play(listOf(l), 0, 600_000, false); until("plays") { now.playing }; player.pause(); until("noted") { Places.start(l.key) in 599_000..603_000 }
        player.play(listOf(song("Two")), 0, 0, false); until("something else") { now.key == song("Two").key && now.playing }
        player.play(listOf(l), 0, 0, false); until("back at the same place") { now.playing && player.position in 599_000..606_000 }
        player.previous(); until("Previous starts it over") { now.playing && player.position in 100..5000 }
        Thread.sleep(300); player.play(listOf(song("Two"), song("One")), 0, 0, false); until("other") { now.playing }; assertEquals("a short song has no place", 0, Places.start(song("Two").key))
    }

    @Test fun e_soundIsRememberedPerSongAndPerHeadphones() {
        fun bass() = Eq.state.value.bass
        Eq.set(EqSettings(bass = 1f)); Eq.playing(song("One").key, "One"); Eq.remember(true, true); Eq.set(Eq.state.value.copy(bass = 9f)); assertEquals(9f, bass())
        Eq.playing(song("Two").key, "Two"); assertEquals("other songs keep the general sound", 1f, bass())
        Eq.output("My headphones"); Eq.remember(false, true); Eq.set(Eq.state.value.copy(bass = 5f)); Eq.playing(song("One").key, "One"); assertEquals("the song comes before the headphones", 9f, bass())
        Eq.playing(song("Two").key, "Two"); assertEquals(5f, bass()); Thread.sleep(600); Eq.output(null); assertEquals("the speaker keeps the general sound", 1f, bass()); Eq.output("My headphones"); assertEquals("remembered", 5f, bass())
        Eq.remember(false, false); assertEquals(1f, bass()); Eq.output(null); Eq.playing(song("One").key, "One"); Eq.remember(true, false); assertEquals(1f, bass()); Thread.sleep(300); assertNull(Db.get().extra("e:${song("One").key}")); Eq.set(EqSettings())
        val list = "Sink #1\n\tName: alsa_output.pci-0000.analog-stereo\n\tDescription: Built-in Audio\n\tActive Port: analog-output-speaker\nSink #2\n\tName: bluez_output.AA\n\tDescription: WH-1000XM4\n\tActive Port: headset-output\n"
        assertEquals("WH-1000XM4", Outputs.describe(list, "bluez_output.AA")); assertNull(Outputs.describe(list, "alsa_output.pci-0000.analog-stereo")); assertEquals("Headphones", Outputs.describe(list.replace("analog-output-speaker", "analog-output-headphones"), "alsa_output.pci-0000.analog-stereo"))
    }

    // ---- Discovery, with invented answers

    private fun made(n: Int, artist: String = "Artist") = Song("yt:" + "made%07d".format(n), "Song $n", artist, "YouTube", 200_000, null)

    @Test fun f_findsASongByALineOfItsWords() {
        val a = made(1); val b = made(2)
        Words.keep(a.key, listOf("Hello darkness, my old friend", "I've come to talk with you again").map { LyricLine(null, it) }); Words.keep(b.key, listOf("Like the legend of the phoenix", "All ends with beginnings").map { LyricLine(null, it) })
        assertEquals(listOf(a.key to "I've come to talk with you again"), Words.find("ive come to talk with you").map { it.key to it.line }); assertEquals("over two lines, one word wrong", b.key, Words.find("legend of a phoenix all ends").first().key)
        assertTrue(Words.find("something else entirely here").isEmpty()); assertTrue("one word is not enough", Words.find("friend").isEmpty())
        listOf(a, b).forEach { Db.get().sql.exec("DELETE FROM lyric WHERE song=?", it.key) }
    }

    @Test fun g_newReleasesAreTold() = runBlocking {
        val db = Db.get(); val page = Ref("UCtestartist"); db.save(Saved(page, "Somebody", "Artist", null, true))
        fun sheet(vararg n: String) = Sheet(listOf(Shelf("Albums", "cards", null, n.map { Tile(it, "Album • 2026", null, false, null, Ref("MPREb_$it")) })))
        assertTrue("what is already out is no news", Releases.check { sheet("Old") }.isEmpty())
        assertEquals(listOf("New"), Releases.check { sheet("New", "Old") }.map { it.title }); assertTrue("told once", Releases.check { sheet("New", "Old") }.isEmpty())
        assertEquals(listOf("Somebody" to "New"), Releases.recent().map { it.artist to it.title }); assertEquals("Somebody released “New”.", Releases.say(Releases.recent())); assertTrue(!Releases.due()); db.unsave(page.id)
    }

    @Test fun h_takeoutAddsPlaylistsOnce() = runBlocking {
        val db = Db.get(); val lists = listOf(Takeout.Found("Trip T", (1..90).map { "made%07d".format(it) }), Takeout.Found("Gone T", listOf("zzzzzzzzzzz")))
        var asked = 0; val answer: suspend (List<String>) -> List<Song> = { ids -> asked++; assertTrue(ids.size <= 40); ids.filter { it.startsWith("made") }.map { Song("yt:$it", "T $it", "A", "YouTube", 1000, null) } }
        assertEquals("Added 90 songs in 1 playlist. 1 song no longer exist on YouTube.".replace("exist ", "exists "), Takeout.add(lists, false, answer)); assertEquals(4, asked)
        assertEquals("Everything in this archive is already in your library.", Takeout.add(lists.take(1), false, answer)); assertEquals("nothing is asked twice", 4, asked)
        assertEquals(1, db.playlists().count { it.name == "Trip T" }); db.playlists().filter { it.name == "Trip T" }.forEach { db.deletePlaylist(it.id) }
    }

    @Test fun i_realAnswersOfYouTubeSponsorBlockAndLyrics() = runBlocking {
        org.junit.Assume.assumeTrue("no internet", runCatching { java.net.InetAddress.getByName("www.youtube.com") }.isSuccess)
        // For the deleted song in the middle, YouTube answers something else every time.
        repeat(6) { assertEquals(1, Music.queue(listOf("aaaaaaaaaaa", "fJ9rUzIMcZQ")).size) }
        val got = Music.queue(listOf("dQw4w9WgXcQ", "aaaaaaaaaaa", "fJ9rUzIMcZQ")); assertEquals(listOf("dQw4w9WgXcQ", "fJ9rUzIMcZQ"), got.map { it.id }); assertTrue("${got[0]}", got[0].title.contains("Never Gonna") && got[0].durationMs > 200_000)
        val copy = Rescue.find(Song("yt:AAAAAAAAAAA", "Never Gonna Give You Up", "Rick Astley", "YouTube", 213_000, null), again = true); assertTrue("$copy", copy != null && copy.title.contains("Never Gonna"))
        val s = Online.sponsor("36d6"); assertTrue("$s", s != null && s.startsWith("[")); println("SponsorBlock: ${s!!.length} characters for four letters of a hash")
        val mix = Mixes.make((1..6).map { got[0] } + got); assertTrue("mixes: ${mix.map { it.about to it.songs.size }}", mix.isNotEmpty() && mix[0].songs.size >= 10 && Mixes.kept().size == mix.size && !Mixes.old())
    }

    companion object {
        private val player: PcEngine
        init {
            val m = Platform.music
            fun make(name: String, hz: Int, seconds: Int) = ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=$hz:r=48000:d=$seconds,pan=stereo|c0=c0|c1=c0", "-metadata", "title=$name", "$m/$name.flac").inheritIO().start().waitFor()
            make("One", 440, 8); make("Two", 1320, 8); make("Long", 300, 1500)
            Online.init()
            player = PcEngine()
        }
        @AfterClass @JvmStatic fun end() = player.close()
    }
}
