package app.sonora.player

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Asks the real YouTube for mixes. Says how many songs it really gives. */
class MixLiveTest {
    init { Online.init() }
    private val song = "fJ9rUzIMcZQ"   // Bohemian Rhapsody

    private fun read(name: String, list: String, most: Int): MixLink.Read = runBlocking {
        var asked = 0
        val r = MixLink.read(list, most) { l, v, t -> asked++; Music.mix(l, v, t) }
        println("MIX $name, wanted $most: got ${r.songs.size} songs with $asked questions, called \"${r.name}\"${r.why?.let { ", stopped by $it" } ?: ""}")
        assertEquals("no repeats", r.songs.size, r.songs.distinctBy { it.key }.size)
        assertTrue("too many", r.songs.size <= most); assertTrue("nothing came", r.songs.isNotEmpty())
        r
    }

    @Test fun aSongMixWithOneSong() { assertEquals(1, read("song mix", "RDAMVM$song $song", 1).songs.size) }
    @Test fun aSongMixWith100() { val r = read("song mix", "RDAMVM$song $song", 100); println("MIX first songs: " + r.songs.take(5).joinToString { "${it.title} / ${it.artist}" }) }
    @Test fun aSongMixWith500() { read("song mix", "RDAMVM$song $song", 500) }
    @Test fun myMix() { listOf(1, 100, 500).forEach { read("My Mix", "RDMM $song", it) } }

    /** Every form of link that people copy. */
    @Test fun linksOfMixes() {
        for (l in listOf("https://www.youtube.com/watch?v=$song&list=RD$song&start_radio=1", "https://music.youtube.com/watch?v=$song&list=RDAMVM$song", "https://music.youtube.com/watch?v=$song&list=RDMM")) {
            val q = Native.parseLink(l)!!; println("MIX link $l -> $q"); assertTrue(l, q.startsWith("mix"))
        }
    }
}
