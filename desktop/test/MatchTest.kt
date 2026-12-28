package app.sonora.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Songs of a Spotify playlist must not be swapped for others. The cases are real answers of YouTube Music. */
class MatchTest {
    private var n = 0
    private fun s(title: String, artist: String, seconds: Int) = Song("yt:%011d".format(n++), title, artist, "YouTube", seconds * 1000L, null)
    private fun w(title: String, artist: String, seconds: Int) = Wanted(title, artist, seconds * 1000L)
    private fun best(w: Wanted, vararg found: Song, video: Boolean = false) = Match.best(w, found.toList(), video)?.song?.let { it.title to it.artist }

    @Test fun theSongWinsOverOneOfTheSameLength() {
        assertEquals("Dai Dai" to "Shakira & Burna Boy", best(w("Dai Dai", "Shakira, Burna Boy", 223), s("BbY WOW", "KAROL G, Judeline & rusowsky", 223), s("Dai Dai", "Shakira & Burna Boy", 224)))
        assertEquals("Somebody To Love" to "Queen", best(w("Somebody To Love - Remastered 2011", "Queen", 296), s("Mother Love", "Queen", 296), s("Somebody To Love", "Queen", 297)))
        assertEquals("(Don't Fear) The Reaper" to "Blue Oyster Cult", best(w("(Don't Fear) The Reaper", "Blue Öyster Cult", 308), s("Don't Fear The Reaper (Instrumental Version)", "Baltic House Orchestra", 308), s("(Don't Fear) The Reaper", "Blue Oyster Cult", 309)))
    }

    @Test fun copiesByOthersAreRefused() {
        assertNull(best(w("Someone You Loved", "Lewis Capaldi", 182), s("Someone You Loved", "Big S", 182)))
        assertNull(best(w("Basket Case", "Green Day", 181), s("American Idiot", "Green Day", 181)))
        assertNull(best(w("Demons", "Imagine Dragons", 177), s("Demons (Made Popular By Imagine Dragons) [Vocal Version]", "Party Tyme Karaoke", 177), s("Demons", "Imagine Dragons Tribute", 177)))
    }

    @Test fun theStudioVersionWinsOverTheConcert() =
        assertEquals("The Joker" to "Steve Miller Band", best(w("The Joker", "Steve Miller Band", 264), s("The Joker (Live)", "Steve Miller Band", 264), s("The Joker", "Steve Miller Band", 266)))

    @Test fun theOriginalWinsOverTheCensoredCopy() =
        assertEquals("7 rings" to "Ariana Grande", best(w("7 rings", "Ariana Grande", 178), s("7 rings (clean)", "Ariana Grande", 178), s("7 rings", "Ariana Grande", 180)))

    @Test fun namesAreWrittenInManyWays() {
        assertTrue(best(w("Iris", "The Goo Goo Dolls", 289), s("Iris", "Goo Goo Dolls", 290)) != null)
        assertTrue(best(w("Thunder", "Imagine Dragons", 187), s("Imagine Dragons - Thunder (Audio)", "ImagineDragons", 188), video = true) != null)
        assertTrue(best(w("Beggin'", "Måneskin", 211), s("Beggin", "Maneskin", 212)) != null)
        assertTrue("another alphabet, the same length", best(w("Kesariya", "Pritam, Arijit Singh", 268), s("केसरिया", "Pritam & Arijit Singh", 268)) != null)
        assertTrue("a file without artist or length", best(Wanted("Africa", "", 0), s("Africa", "TOTO", 295)) != null)
    }

    @Test fun aSingleSpotifySongIsRead() {
        val html = """<script id="__NEXT_DATA__" type="application/json">{"props":{"entity":{"type":"track","name":"Blinding Lights","title":"Blinding Lights","artists":[{"name":"The Weeknd"},{"name":"B"}],"duration":200040}}}</script>"""
        assertEquals("Blinding Lights" to listOf(Wanted("Blinding Lights", "The Weeknd, B", 200040)), Online.parseSpotify(html))
    }
}
