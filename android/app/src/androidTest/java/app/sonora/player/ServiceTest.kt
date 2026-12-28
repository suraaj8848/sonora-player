package app.sonora.player

import android.app.NotificationManager
import android.content.ComponentName
import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/** The real playback service, steered from outside like the notification, the widget and headphones do. */
@RunWith(AndroidJUnit4::class)
class ServiceTest {
    private val i = InstrumentationRegistry.getInstrumentation()
    private val c = i.targetContext
    private lateinit var p: MediaController
    private fun <T> main(f: () -> T): T { var r: T? = null; i.runOnMainSync { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun until(what: String, seconds: Int = 12, f: () -> Boolean) { repeat(seconds * 20) { if (main(f)) return; Thread.sleep(50) }; throw AssertionError("not reached: $what. at ${main { "${p.currentMediaItemIndex} ${p.currentPosition} playing=${p.isPlaying} wanted=${p.playWhenReady} held=${p.playbackSuppressionReason} state=${p.playbackState} ${p.playerError}" }}") }
    private val made = ArrayList<Song>()

    /** A tone as a WAV file inside the app. */
    private fun tone(name: String, seconds: Int): Song {
        val rate = 8000; val n = rate * seconds
        val b = java.nio.ByteBuffer.allocate(44 + n * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(n * 2)
        repeat(n) { b.putShort((3000 * kotlin.math.sin(it * 0.3)).toInt().toShort()) }
        val f = File(c.filesDir, "$name.wav").apply { writeBytes(b.array()) }
        // A finished download plays from its file, without internet.
        val s = Song("yt:" + name.padEnd(11, '0'), name, "Test", "YouTube", seconds * 1000L, null)
        val db = Db.get(); db.saveTracks(listOf(s)); db.startBatch("s:${s.key}", name, listOf(s.key)); db.setDownload(s.key, Download.DONE, 100, android.net.Uri.fromFile(f).toString(), size = f.length())
        made += s
        return s
    }
    private fun play(vararg s: Song) = main { p.setMediaItems(s.map { it.toMediaItem() }, 0, 0); p.repeatMode = Player.REPEAT_MODE_OFF; p.prepare(); p.play() }

    @Before fun connect() {
        // Android gives sound only to an app that is on the screen or already plays.
        i.startActivitySync(android.content.Intent(c, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        p = MediaController.Builder(c, SessionToken(c, ComponentName(c, PlaybackService::class.java))).buildAsync().get(10, TimeUnit.SECONDS)
    }
    @After fun clean() {
        Prefs.setFade(0); main { p.pause(); p.clearMediaItems(); p.release() }; Sleep.song.value = false
        val db = Db.get(); made.forEach { db.setExtra("t:${it.key}", null); db.setExtra("b:${it.key}", null); db.setLiked(it.key, false) }; Downloads.removeAll()
    }

    @Test fun songsFadeIntoEachOther() {
        val a = tone("FadeA", 12); val b = tone("FadeB", 12); Prefs.setFade(3)
        play(a, b); until("plays") { p.isPlaying && p.currentPosition > 200 }
        val t = System.nanoTime(); val from = main { p.currentPosition }
        until("second song") { p.currentMediaItemIndex == 1 }
        val left = 12_000 - (from + (System.nanoTime() - t) / 1_000_000); assertTrue("the next one starts $left ms before the end", left in 1800..3300)
        Thread.sleep(3600); assertTrue(main { p.isPlaying && p.currentPosition > 2500 }); assertEquals(1f, main { p.volume })
        // Pausing during a fade silences both.
        play(a, b); until("plays") { p.isPlaying }; until("fades") { p.currentMediaItemIndex == 1 }; main { p.pause() }; Thread.sleep(300)
        assertTrue("nothing goes on by itself", !(c.getSystemService(android.media.AudioManager::class.java).isMusicActive) || run { Thread.sleep(1500); !c.getSystemService(android.media.AudioManager::class.java).isMusicActive })
    }

    @Test fun trimsAreKeptAndTheTimerStopsAfterTheSong() {
        val a = tone("TrimA", 14); val b = tone("TrimB", 10); Skips.trim(a.key, 4000, 7000)
        play(a, b); until("starts behind the cut") { p.isPlaying && p.currentPosition in 3900..6000 }
        val t = System.nanoTime(); until("leaves at the cut") { p.currentMediaItemIndex == 1 }; assertTrue("after ${(System.nanoTime() - t) / 1_000_000} ms", (System.nanoTime() - t) / 1_000_000 < 4200)
        Sleep.song.value = true; main { p.seekTo(0, 5000) }; until("waits at the next song") { p.currentMediaItemIndex == 1 && !p.playWhenReady }; assertTrue(!Sleep.song.value)
        play(b, a); until("plays") { p.isPlaying }; main { p.seekTo(7000) }; Sleep.song.value = true; until("waits after a whole song too") { !p.playWhenReady }; until("timer is used up") { !Sleep.song.value }
    }

    @Test fun longRecordingsKeepTheirPlaceAndOfferJumps() {
        val l = tone("LongA", 1300); val s = tone("ShortA", 10)
        play(l); until("plays") { p.isPlaying }; main { p.seekTo(400_000) }; until("there") { p.currentPosition in 400_000..410_000 }; main { p.pause() }
        repeat(40) { if (Places.start(l.key) > 0) return@repeat; Thread.sleep(50) }; assertTrue("${Places.start(l.key)}", Places.start(l.key) in 399_000..411_000)
        until("jump buttons") { p.mediaButtonPreferences.any { it.icon == CommandButton.ICON_SKIP_FORWARD_30 } }
        main { p.seekForward() }; until("30 s on") { p.currentPosition in 429_000..445_000 }; main { p.seekBack() }; until("15 s back") { p.currentPosition in 414_000..430_000 }
        play(s); until("something else") { p.isPlaying }; until("no jump buttons for songs") { p.mediaButtonPreferences.none { it.icon == CommandButton.ICON_SKIP_FORWARD_30 } }
        play(l); until("goes on where it was") { p.isPlaying && p.currentPosition in 399_000..446_000 }
    }

    @Test fun theHeartInTheNotificationLikes() {
        val a = tone("LikeA", 10); play(a); until("plays") { p.isPlaying }
        until("a heart") { p.mediaButtonPreferences.any { it.icon == CommandButton.ICON_HEART_UNFILLED } }
        main { p.sendCustomCommand(LIKE, Bundle.EMPTY) }; until("filled") { p.mediaButtonPreferences.any { it.icon == CommandButton.ICON_HEART_FILLED } }; assertTrue(Db.get().isLiked(a.key))
        main { p.sendCustomCommand(LIKE, Bundle.EMPTY) }; until("empty again") { p.mediaButtonPreferences.any { it.icon == CommandButton.ICON_HEART_UNFILLED } }; assertTrue(!Db.get().isLiked(a.key))
    }

    @Test fun widgetButtonsWork() {
        val a = tone("WidgA", 10); val b = tone("WidgB", 10); play(a, b); until("plays") { p.isPlaying }
        fun press(w: String) = c.sendBroadcast(android.content.Intent(c, Widget::class.java).setAction("app.sonora.widget.$w"))
        // The app is not on the screen when the widget is.
        i.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME); Thread.sleep(1000)
        press("play"); until("paused") { !p.playWhenReady }; Thread.sleep(6000); press("play"); until("plays again") { p.isPlaying }; press("next"); until("next") { p.currentMediaItemIndex == 1 }; press("like"); until("liked") { Db.get().isLiked(b.key) }
    }

    /** Files move between the Music folder and the app's own storage, and nothing is left behind. */
    @Test fun downloadsMoveInsideTheAppAndBack() {
        val a = tone("MoveA", 3); val first = Downloads.file(a.key)!!
        fun uri() = Db.get().download(a.key)!!.uri!!
        kotlinx.coroutines.runBlocking {
            // Starts inside the app; the switch is off, so it moves out into Music/Sonora.
            Prefs.setInside(false); Downloads.moveAll().join(); val out = uri(); assertTrue(out, out.startsWith("content:")); assertTrue(Platform.exists(out)); assertTrue(!File(android.net.Uri.parse(first).path!!).exists())
            Prefs.setInside(true); Downloads.moveAll().join(); val inn = uri(); assertTrue(inn, inn.startsWith("file:") && "/downloads/" in inn); assertTrue(Platform.exists(inn)); assertTrue("not in Music any more", !Platform.exists(out))
            assertEquals(File(c.filesDir, "downloads").canonicalPath, File(android.net.Uri.parse(inn).path!!).parentFile!!.canonicalPath); Downloads.moveAll().join(); assertEquals("only once", inn, uri())
            Prefs.setInside(false); Downloads.moveAll().join(); val again = uri(); assertTrue(again.startsWith("content:") && !Platform.exists(inn)); assertEquals(again, Downloads.file(a.key))
            Downloads.removeAll().join(); repeat(60) { if (Platform.exists(again)) Thread.sleep(50) }; assertTrue("deleted for good", !Platform.exists(again))
        }
    }

    /** Needs the internet. Pausing keeps what is there, Resume goes on, and the notification follows. */
    @Test fun liveDownloadPausesResumesAndCancels() {
        val s = Song("yt:dQw4w9WgXcQ", "Never", "Rick", "YouTube", 213_000, null); val z = Song("yt:jNQXAC9IVRw", "Zoo", "jawed", "YouTube", 19_000, null); val db = Db.get()
        fun shown() = c.getSystemService(NotificationManager::class.java).activeNotifications.map { "${it.id} ${it.notification.extras.getCharSequence("android.title")}" }
        fun wait(what: String, seconds: Int = 40, f: () -> Boolean) { repeat(seconds * 20) { if (f()) return; Thread.sleep(50) }; throw AssertionError("not reached: $what. ${db.downloads()} ${shown()}") }
        kotlinx.coroutines.runBlocking {
            Downloads.start("o:test", "List", listOf(s, z)).join(); wait("something arrives") { db.downloads().any { it.progress > 0 || it.state == Download.DONE } }
            Downloads.pauseAll(true).join(); Thread.sleep(2500); val was = db.downloads().map { it.key to it.state }; wait("notification says paused") { shown().any { "Downloads paused" in it } || was.all { it.second == Download.DONE } }
            Thread.sleep(2000); assertEquals("nothing goes on while paused", was, db.downloads().map { it.key to it.state })
            Downloads.pauseAll(false).join(); wait("both are done", 90) { db.downloads().count { it.state == Download.DONE } == 2 }; wait("no notification is left") { shown().none { it.startsWith("8 ") } }
            val files = db.downloads().map { it.uri!! }; assertTrue(files.all(Platform::exists)); assertTrue(db.downloads().all { it.size > 100_000 })
            Downloads.cancel(listOf("o:test"), keep = false).join(); wait("files are deleted") { files.none(Platform::exists) }; assertTrue(db.downloads().isEmpty())
        }
    }
}
