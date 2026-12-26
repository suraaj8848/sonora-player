package app.sonora.player

import android.graphics.SurfaceTexture
import android.view.Surface
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Needs the internet. Counts frames drawn, so it does not depend on what a screenshot can see. */
@RunWith(AndroidJUnit4::class)
class VideoTest {
    private val i = InstrumentationRegistry.getInstrumentation()

    @Test fun liveSwitchToVideoMidSongDrawsFrames() {
        val song = Song("yt:dQw4w9WgXcQ", "t", "a", "", 213_000, null)
        lateinit var p: ExoPlayer
        var error: PlaybackException? = null
        var firstFrame = false
        val texture = SurfaceTexture(false)
        fun <T> main(f: () -> T): T { var r: T? = null; i.runOnMainSync { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }
        fun until(what: String, ms: Long, test: () -> Boolean) {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) { if (main(test)) return; Thread.sleep(100) }
            throw AssertionError("$what: state=${main { p.playbackState }} at=${main { p.currentPosition }} error=$error")
        }
        main {
            p = ExoPlayer.Builder(i.targetContext).setMediaSourceFactory(Sources(i.targetContext)).build()
            p.addListener(object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) { error = e }
                override fun onRenderedFirstFrame() { firstFrame = true }
            })
            p.setMediaItem(song.toMediaItem())
            p.prepare()
            p.play()
        }
        until("audio starts", 15_000) { p.currentPosition > 1500 }
        val start = System.currentTimeMillis()
        main {
            p.setVideoSurface(Surface(texture))
            p.replaceMediaItem(0, song.toMediaItem(video = true) as MediaItem)
            p.seekTo(40_000)
        }
        until("first frame", 25_000) { firstFrame }
        val waited = System.currentTimeMillis() - start
        until("keeps playing", 40_000) { p.currentPosition > 46_000 }
        val drawn = main { p.videoDecoderCounters?.run { ensureUpdated(); renderedOutputBufferCount } ?: 0 }
        val dropped = main { p.videoDecoderCounters?.droppedBufferCount ?: 0 }
        i.sendStatus(0, android.os.Bundle().apply { putString("stream", "\nvideo: first frame ${waited}ms, drawn $drawn, dropped $dropped, size ${main { p.videoSize.height }}p, took ${System.currentTimeMillis() - start}ms\n") })
        main { p.release() }
        assertNull(error)
        assertTrue("only $drawn frames", drawn > 20)
    }
}
