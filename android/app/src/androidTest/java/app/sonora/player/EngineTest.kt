package app.sonora.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.random.Random

/** Runs the real Kotlin -> JNI -> Rust path on a device. */
@RunWith(AndroidJUnit4::class)
class EngineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After fun reset() { Eq.state.value = EqSettings() }

    private fun processor(rate: Int, channels: Int) = EqProcessor().apply {
        configure(AudioProcessor.AudioFormat(rate, channels, C.ENCODING_PCM_16BIT))
        flush()
    }

    private fun EqProcessor.run(samples: ShortArray): ShortArray {
        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        input.asShortBuffer().put(samples)
        queueInput(input)
        assertEquals(0, input.remaining())
        val out = output
        assertEquals(samples.size * 2, out.remaining())
        return ShortArray(samples.size).also { out.asShortBuffer().get(it) }
    }

    /** Gain in dB for a tone, measured after the filters settle. */
    private fun gain(freq: Int, s: EqSettings): Double {
        Eq.state.value = s
        val p = processor(48000, 2)
        val out = p.run(ShortArray(96000) { (1000 * sin(2 * PI * freq * (it / 2) / 48000)).toInt().toShort() })
        p.reset()
        return 20 * log10(out.drop(48000).maxOf { abs(it.toInt()) } / 1000.0)
    }

    @Test fun equalizerChangesTheRightSounds() {
        assertEquals(0.0, gain(60, EqSettings()), 0.2)
        assertTrue(gain(40, EqSettings(bass = 12f)) > 10)
        assertEquals(0.0, gain(5000, EqSettings(bass = 12f)), 0.3)
        val vocal = EqSettings().let { s -> s.copy(bands = s.bands.map { if (it.freq == 1000f) it.copy(gain = -12f) else it }) }
        assertEquals(-12.0, gain(1000, vocal), 0.5)
        assertEquals(0.0, gain(1000, vocal.copy(enabled = false)), 0.2)
        assertTrue(gain(15000, EqSettings(treble = 10f)) > 8)
        assertEquals(-15.0, gain(1000, EqSettings(level = true, preamp = -15f)).coerceAtLeast(-15.0), 6.5)
    }

    @Test fun effectsChangeTheSound() {
        fun run(s: EqSettings, sample: (Int) -> Double): ShortArray { Eq.state.value = s; val p = processor(48000, 2); return p.run(ShortArray(96000) { sample(it).toInt().toShort() }).also { p.reset() } }
        // The same tone, louder on the left.
        fun side(i: Int) = (if (i % 2 == 0) 8000 else 2000) * sin(2 * PI * 500 * (i / 2) / 48000)
        fun loud(a: ShortArray, ear: Int) = a.drop(48000).filterIndexed { i, _ -> i % 2 == ear }.maxOf { abs(it.toInt()) }
        run(EqSettings(width = 0f), ::side).let { assertEquals(5000, loud(it, 0)); assertEquals(5000, loud(it, 1)) }
        run(EqSettings(balance = 1f), ::side).let { assertEquals(0, loud(it, 0)); assertEquals(2000.0, loud(it, 1).toDouble(), 5.0) }
        // A drum hit gets louder, and a room still rings after it.
        fun drum(i: Int): Double { val t = (i / 2) / 48000.0; return if (t > 0.3) 0.0 else 6000 * kotlin.math.exp(-t * 25) * sin(2 * PI * 60 * t) }
        fun peak(a: List<Short>) = a.maxOf { abs(it.toInt()) }
        val plain = run(EqSettings(), ::drum).toList(); val beats = run(EqSettings(beats = 1f), ::drum).toList(); val room = run(EqSettings(room = 1f), ::drum).toList()
        assertTrue("beats ${peak(beats)} from ${peak(plain)}", peak(beats) > peak(plain) * 1.4)
        assertEquals(0, peak(plain.takeLast(9600))); assertTrue("room", peak(room.subList(33600, 43200)) > 10)
        // Two songs of very different loudness come out alike.
        fun tone(v: Int) = run(EqSettings(level = true)) { v * sin(2 * PI * 997 * (it / 2) / 48000) }.takeLast(9600).let(::peak)
        assertEquals(1.0, tone(3600).toDouble() / tone(20000), 0.2)
    }

    @Test fun survivesFormatChangesAndLiveEdits() {
        val r = Random(1)
        val p = EqProcessor()
        repeat(1500) {
            val channels = r.nextInt(1, 9)
            p.configure(AudioProcessor.AudioFormat(listOf(8000, 22050, 44100, 48000, 192000).random(r), channels, C.ENCODING_PCM_16BIT))
            p.flush()
            fun wild() = Float.fromBits(r.nextInt())
            Eq.state.value = EqSettings(r.nextBoolean(), r.nextFloat() * 200 - 100, Float.NaN, List(r.nextInt(12)) { Band(r.nextFloat() * 1e6f, r.nextFloat() * 99, r.nextFloat() - 0.5f) }, wild(), wild(), wild(), wild(), wild(), r.nextBoolean())
            repeat(3) { p.run(ShortArray(channels * r.nextInt(1, 400)) { r.nextInt().toShort() }) }
            if (r.nextInt(4) == 0) p.reset()
        }
        p.reset()
        p.reset()
    }

    @Test fun nativeCodeRejectsBadBuffers() {
        val h = Native.create(48000, 2)
        val small = ByteBuffer.allocateDirect(8)
        val big = ByteBuffer.allocateDirect(64)
        assertTrue(!Native.process(h, small, 0, big, 64))
        assertTrue(!Native.process(h, big, 0, small, 64))
        assertTrue(!Native.process(h, big, -4, big, 8))
        assertTrue(!Native.process(h, big, 0, small, 3))
        assertTrue(!Native.process(h, ByteBuffer.allocate(8), 0, small, 8))
        assertTrue(!Native.process(0, small, 0, big, 8))
        Native.apply(h, true, true, FloatArray(3))  // too short, so ignored
        Native.restart(h)
        Native.destroy(h)
        Native.destroy(0)
        Native.restart(0)
    }

    @Test fun damagedSettingsFallBackSafely() {
        for (bad in listOf(null, "", "{", "[]", "{\"enabled\":true}", "{\"enabled\":true,\"preamp\":1,\"bass\":1,\"bands\":[]}")) assertNull(EqSettings.parse(bad))
        val s = EqSettings(false, -3f, 4.5f, treble = 2f, beats = 0.5f, width = 1.5f, room = 0.25f, balance = -0.5f, level = true)
        assertEquals(s, EqSettings.parse(s.toJson().toString()))
        // Settings saved by version 0.4 have none of the effects.
        val old = s.toJson().apply { listOf("treble", "beats", "width", "room", "balance", "level").forEach(::remove) }
        assertEquals(EqSettings(false, -3f, 4.5f), EqSettings.parse(old.toString()))
    }

    @Test fun databaseHandlesHostileNamesAndParallelWrites() {
        val db = Db.get()
        val name = "x'); DROP TABLE playlist;-- 日本 🎵"
        val id = db.createPlaylist(name)
        db.setItems(id, listOf("5", "3", "5", "yt:dQw4w9WgXcQ", "3"))
        assertEquals(Playlist(id, name, listOf("5", "3", "yt:dQw4w9WgXcQ")), db.playlists().single { it.id == id }.copy(uid = ""))
        val before = db.playlists().size
        List(8) { t -> Thread { repeat(100) { db.countPlay("t$t"); db.setLiked("t$it", it % 2 == 0); db.liked() } }.apply { start() } }.forEach { it.join() }
        assertTrue(db.mostPlayed().containsAll((0..7).map { "t$it" }))
        assertEquals(before, db.playlists().size)
        db.deletePlaylist(id)
        assertTrue(db.playlists().none { it.id == id })
    }
}
