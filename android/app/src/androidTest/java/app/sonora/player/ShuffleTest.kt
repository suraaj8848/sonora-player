package app.sonora.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/** Shuffle must play every song exactly once, starting with the one the user chose. */
@RunWith(AndroidJUnit4::class)
class ShuffleTest {
    private val i = InstrumentationRegistry.getInstrumentation()
    private fun items(range: IntRange) = range.map { MediaItem.Builder().setMediaId("$it").setUri("x:$it").build() }

    /** The songs in the order they will play from here on. */
    private fun Player.ahead(): List<String> {
        val t = currentTimeline
        return generateSequence(currentMediaItemIndex) { t.getNextWindowIndex(it, Player.REPEAT_MODE_OFF, shuffleModeEnabled).takeIf { n -> n != C.INDEX_UNSET } }.take(9999).map { getMediaItemAt(it).mediaId }.toList()
    }
    private fun with(test: (ExoPlayer) -> Unit) = i.runOnMainSync { ExoPlayer.Builder(i.targetContext).build().also(Shuffle::on).run { try { test(this) } finally { release() } } }

    @Test fun everySongPlaysOnce() = with { p ->
        for (start in listOf(0, 20, 39)) {
            p.shuffleModeEnabled = true
            p.setMediaItems(items(0..39), start, 0)
            assertEquals("starts with the chosen song", "$start", p.ahead().first())
            assertEquals("start $start", (0..39).map { "$it" }.toSet(), p.ahead().toSet()); assertEquals(40, p.ahead().size)
            // Switched on in the middle of a list.
            p.shuffleModeEnabled = false; p.seekToDefaultPosition(30); assertEquals(10, p.ahead().size)
            p.shuffleModeEnabled = true; assertEquals("30", p.ahead().first()); assertEquals(40, p.ahead().toSet().size)
        }
    }

    @Test fun addingSongs() = with { p ->
        p.shuffleModeEnabled = true
        p.setMediaItems(items(0..9), 4, 0)
        repeat(3) { p.seekToNextMediaItem() }
        val before = p.ahead()
        p.addMediaItem(p.currentMediaItemIndex + 1, items(50..50)[0])
        assertEquals("Play next plays next", listOf(before[0], "50") + before.drop(1), p.ahead())
        p.addMediaItem(items(60..60)[0])
        assertEquals("Add to queue plays last", "60", p.ahead().last())
        // The rest of a long playlist arrives while it is playing: nothing is lost behind the current song.
        p.addMediaItems(items(100..199)); val ahead = p.ahead()
        assertEquals((100..199).map { "$it" }.toSet(), ahead.filter { it.length == 3 }.toSet()); assertEquals(before.first(), ahead.first()); assertEquals(ahead.size, ahead.toSet().size)
        // Video on and off swaps the current item. That must not end the list.
        val size = ahead.size
        for (at in listOf(p.mediaItemCount - 1, 3)) { p.seekToDefaultPosition(at); val left = p.ahead(); p.replaceMediaItem(at, items(70 + at..70 + at)[0]); assertEquals("after a swap at $at of $size", left.drop(1), p.ahead().drop(1)) }
    }

    /** Random edits: the songs that stay keep playing in the same order. */
    @Test fun editsNeverLoseOrRepeatASong() = with { p ->
        val r = Random(3); var next = 1000
        p.shuffleModeEnabled = true
        p.setMediaItems(items(0..19), 7, 0)
        repeat(400) { step ->
            val n = p.mediaItemCount; val before = p.ahead(); val now = p.currentMediaItem!!.mediaId
            when (r.nextInt(5)) {
                0 -> { val k = r.nextInt(1, 4); p.addMediaItems(r.nextInt(n + 1), items(next until next + k)); next += k; assertEquals("add $step", before, p.ahead().filter { it in before }) }
                1 -> if (n > 5) { val at = (0 until n).filter { it != p.currentMediaItemIndex }.random(r); val gone = p.getMediaItemAt(at).mediaId; p.removeMediaItem(at); assertEquals("remove $step", before - gone, p.ahead()) }
                2 -> { p.moveMediaItem(r.nextInt(n), r.nextInt(n)); assertEquals("move $step", before, p.ahead()) }
                3 -> { val from = r.nextInt(n - 2); p.moveMediaItems(from, from + 2, r.nextInt(n - 1)); assertEquals("move two $step", before, p.ahead()) }
                else -> { p.seekToNextMediaItem(); return@repeat }
            }
            assertEquals("the song goes on", now, p.currentMediaItem!!.mediaId); assertEquals(p.ahead().size, p.ahead().toSet().size)
        }
    }
}
