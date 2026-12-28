package app.sonora.player

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Asks the real Spotify and the real YouTube. Not part of tests/pc.sh, because both can be busy. */
class SpotifyLiveTest {
    init { Online.init() }

    @Test fun aSingleSong() = runBlocking {
        val (name, wanted) = Online.spotify("track", "0VjIjW4GlUZAMYd2vXMi3b")
        assertEquals("Blinding Lights", name)
        val song = Online.matchOne(wanted.single())
        println("$wanted -> $song")
        assertTrue("Weeknd" in song!!.artist)
    }

    @Test fun aWholePlaylist() = runBlocking {
        val (name, wanted) = Online.spotify("playlist", System.getenv("SPOTIFY_LIST") ?: "37i9dQZF1DWWMOmoXKqHTD")
        val found = wanted.chunked(3).flatMap { g -> g.map { w -> async { w to Online.matchOne(w) } }.awaitAll() }
        found.forEach { (w, s) -> println("LIVE ${w.title} / ${w.artist} ${w.durationMs / 1000} -> ${s?.let { "${it.title} / ${it.artist} ${it.durationMs / 1000}" }}") }
        val missing = found.count { it.second == null }
        println("LIST $name: ${wanted.size} songs, $missing not found")
        assertTrue(missing <= wanted.size / 20)
    }
}
