package app.sonora.player

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException

/** YouTube refuses an address, or a song is gone. Needs the internet. */
@RunWith(AndroidJUnit4::class)
class RefusedTest {
    private val i = InstrumentationRegistry.getInstrumentation()
    private var error: PlaybackException? = null
    private var waits = 0
    private val player: ExoPlayer by lazy {
        ExoPlayer.Builder(i.targetContext).setMediaSourceFactory(Sources(i.targetContext)).build().also {
            it.addListener(object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) { error = e }
                override fun onPlaybackStateChanged(s: Int) { if (s == Player.STATE_BUFFERING) waits++ }
            })
        }
    }
    private fun <T> main(f: () -> T): T { var r: T? = null; i.runOnMainSync { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun until(what: String, ms: Long, test: () -> Boolean): Long {
        val from = System.currentTimeMillis()
        while (System.currentTimeMillis() < from + ms) { if (main(test)) return System.currentTimeMillis() - from; Thread.sleep(50) }
        throw AssertionError("$what: state=${main { player.playbackState }} at=${main { player.currentPosition }} error=$error")
    }
    private fun play(id: String) = main { player.setMediaItem(Song("yt:$id", "t", "a", "", 0, null).toMediaItem()); player.prepare(); player.play() }
    private fun shell(c: String) = i.uiAutomation.executeShellCommand(c).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
    private fun note(s: String) = i.sendStatus(0, android.os.Bundle().apply { putString("stream", "\nNOTE $s") })
    @After fun end() { main { player.release() }; shell("svc wifi enable") }

    @Test fun liveRefusedAtTheStart() {
        val id = "dQw4w9WgXcQ"
        Spoil.next(id)
        play(id)
        note("plays ${until("starts", 15_000) { player.currentPosition > 300 }} ms after a refused address")
        assertNull(error)
    }

    @Test fun liveRefusedInTheMiddleIsNotHeard() {
        val id = "fjbKM-VEs8Y"
        play(id)
        until("starts", 20_000) { player.currentPosition > 1500 }
        Spoil.next(id)
        val before = waits
        // The connection breaks, and the old address is refused when it comes back.
        shell("svc wifi disable"); Thread.sleep(3000); shell("svc wifi enable")
        until("plays on", 90_000) { player.currentPosition > 60_000 }
        note("waited ${waits - before} times in 60 seconds")
        assertNull(error)
        assertTrue("the listener heard a gap", waits == before)
    }

    /** Android quietly kills connections made over mobile data half a minute after Wi-Fi is back. */
    @Test fun liveQuestionsSurviveANetworkChange() {
        fun ask(when_: String): Long { val t = System.currentTimeMillis(); val e = runCatching { Online.post("https://www.youtube.com/generate_204", "{}") }.exceptionOrNull(); return (System.currentTimeMillis() - t).also { note("$when_: $it ms ${e ?: "answered"}"); assertNull(when_, e) } }
        ask("at home")
        shell("svc wifi disable"); Thread.sleep(3000); ask("on mobile data")
        shell("svc wifi enable"); Thread.sleep(4000); ask("Wi-Fi is back")
        Thread.sleep(34_000); assertTrue("too slow", ask("later") < 12_000)
    }

    @Test fun liveEnginesTakeTurns() {
        val id = "jNQXAC9IVRw"
        assertFalse(Online.backupsTurn(id))
        Online.forget(id); assertFalse(Online.backupsTurn(id))
        Online.forget(id); assertTrue(Online.backupsTurn(id))
        // The format this song had before does not exist in the other engine.
        @Suppress("UNCHECKED_CAST") (Online::class.java.getDeclaredField("pinned").apply { isAccessible = true }.get(null) as MutableMap<String, Int>)[id] = 774
        val t = System.currentTimeMillis()
        val a = Online.audio(id); val first = System.currentTimeMillis() - t
        val b = Online.audio(id); val second = System.currentTimeMillis() - t - first
        note("the backup engine needed $first ms, the second question $second ms")
        assertTrue("asked once only", a.url == b.url && second < 200)
        // YouTube refuses the backup engine at times. Then its turn is over at once.
        val worked = Online.backupsTurn(id); note(if (worked) "the backup engine answered" else "the backup engine was refused, the first one took over")
        Online.forget(id); assertTrue("they take turns", Online.backupsTurn(id) != worked)
    }

    @Test fun liveSongThatIsGoneFailsSoon() {
        play("AAAAAAAAAAA")
        note("gave up after ${until("gives up", 40_000) { error != null }} ms")
        assertTrue("$error", generateSequence<Throwable>(error) { it.cause }.any { it is ContentNotAvailableException })
    }
}
