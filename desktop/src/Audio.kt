package app.sonora.player

import com.sun.jna.Library
import com.sun.jna.Native as Jna
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.IntByReference
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

const val RATE = 48_000
/** Two channels of 16 bits. */
const val FRAME = 4

/** The sound server of the desktop. PipeWire answers to this as well. */
private interface Pulse : Library {
    @Structure.FieldOrder("format", "rate", "channels")
    class Spec(@JvmField var format: Int = 3, @JvmField var rate: Int = RATE, @JvmField var channels: Byte = 2) : Structure()
    @Structure.FieldOrder("maxlength", "tlength", "prebuf", "minreq", "fragsize")
    class Buffer(@JvmField var maxlength: Int = -1, @JvmField var tlength: Int = RATE * FRAME * 12 / 100, @JvmField var prebuf: Int = -1, @JvmField var minreq: Int = -1, @JvmField var fragsize: Int = -1) : Structure()
    fun pa_simple_new(server: String?, name: String, dir: Int, dev: String?, stream: String, spec: Spec, map: Pointer?, buffer: Buffer, error: IntByReference): Pointer?
    fun pa_simple_write(s: Pointer, data: ByteBuffer, bytes: Long, error: IntByReference): Int
    fun pa_simple_get_latency(s: Pointer, error: IntByReference): Long
    fun pa_simple_flush(s: Pointer, error: IntByReference): Int
    fun pa_simple_drain(s: Pointer, error: IntByReference): Int
    fun pa_simple_free(s: Pointer)
}

/** Where sound goes. Used by one thread only. */
interface Speaker {
    class Lost : IOException()
    /** Blocks until there is room. */
    fun write(b: ByteBuffer, bytes: Int)
    /** Frames written but not heard yet. */
    fun behind(): Long
    fun flush()
    fun drain()
    fun close()
    companion object { fun open(): Speaker = if (windows) JavaSpeaker() else PulseSpeaker() }
}

const val SILENT = "No sound output was found on this PC."

/** Java's own sound output, which on Windows follows the speaker or headphones chosen there. */
private class JavaSpeaker : Speaker {
    private val line = try {
        val f = javax.sound.sampled.AudioFormat(RATE.toFloat(), 16, 2, true, false)
        javax.sound.sampled.AudioSystem.getSourceDataLine(f).apply { open(f, RATE * FRAME * 12 / 100); start() }
    } catch (e: Exception) { throw IOException(SILENT, e) }
    private var bytes = ByteArray(0)
    override fun write(b: ByteBuffer, bytes: Int) {
        if (this.bytes.size < bytes) this.bytes = ByteArray(bytes)
        b.duplicate().apply { clear() }.get(this.bytes, 0, bytes)
        // Without a device Java would wait here for ever. Closing the line ends that.
        val watch = guard.schedule({ line.close() }, 3L + bytes / (RATE * FRAME), java.util.concurrent.TimeUnit.SECONDS)
        val n = try { line.write(this.bytes, 0, bytes) } finally { watch.cancel(false) }
        if (n < bytes) throw Speaker.Lost()
    }
    override fun behind() = ((line.bufferSize - line.available()) / FRAME).toLong().coerceAtLeast(0)
    override fun flush() = line.flush()
    override fun drain() { val watch = guard.schedule({ line.close() }, 3, java.util.concurrent.TimeUnit.SECONDS); try { line.drain() } finally { watch.cancel(false) } }
    override fun close() = line.close()

    private companion object { val guard = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { Thread(it, "sound-guard").apply { isDaemon = true } } }
}

private class PulseSpeaker : Speaker {
    private val error = IntByReference()
    private val s = pulse.pa_simple_new(null, "Sonora", 1, null, "Music", Pulse.Spec(), null, Pulse.Buffer(), error) ?: throw IOException(SILENT)
    override fun write(b: ByteBuffer, bytes: Int) { if (pulse.pa_simple_write(s, b, bytes.toLong(), error) < 0) throw Speaker.Lost() }
    override fun behind() = pulse.pa_simple_get_latency(s, error).coerceIn(0, 2_000_000) * RATE / 1_000_000
    override fun flush() { pulse.pa_simple_flush(s, error) }
    override fun drain() { pulse.pa_simple_drain(s, error) }
    override fun close() = pulse.pa_simple_free(s)

    private companion object { val pulse: Pulse by lazy { Jna.load("libpulse-simple.so.0", Pulse::class.java) } }
}

/** One song being decoded by ffmpeg, from a given moment on. */
class Voice(val song: Song, val from: Long, val speed: Float, val pitch: Float) {
    private val process: Process
    private var feed: InputStream? = null
    private val out: InputStream
    private val errors = StringBuffer()
    @Volatile private var feedError: IOException? = null

    init {
        val file = if (song.online) Fetch.file(song.id) else File(song.key.removePrefix("file:"))
        if (file != null && !file.canRead()) throw IOException("Missing file")
        val seek = arrayOf("-ss", "%d.%03d".format(from / 1000, from % 1000))
        val input = if (file != null) arrayOf(*seek, "-i", "file:" + file.path) else {
            feed = Fetch.start(song.id).stream()
            // Bytes that arrive in order cannot be skipped, so ffmpeg decodes and drops them.
            arrayOf("-i", "pipe:0", *seek)
        }
        val filter = if (speed == 1f && pitch == 1f) "anull" else {
            var tempo = speed / pitch
            val steps = mutableListOf<Float>()
            while (tempo < 0.5f) { steps += 0.5f; tempo /= 0.5f }
            while (tempo > 2f) { steps += 2f; tempo /= 2f }
            "aresample=$RATE,asetrate=${(RATE * pitch).toInt()},aresample=$RATE," + (steps + tempo).joinToString(",") { "atempo=$it" }
        }
        process = app.sonora.player.process("ffmpeg", "-v", "error", *input, "-map", "0:a:0", "-vn", "-sn", "-dn", "-af", filter, "-f", "s16le", "-ar", "$RATE", "-ac", "2", "pipe:1").start()
        out = process.inputStream.buffered(65536)
        Thread.startVirtualThread { runCatching { process.errorStream.bufferedReader().forEachLine { if (errors.length < 1000) errors.append(it).append('\n') } } }
        val f = feed
        if (f == null) process.outputStream.close() else Thread.startVirtualThread {
            try { process.outputStream.use { o -> f.use { it.copyTo(o, 32768) } } } catch (e: IOException) { if (process.isAlive && e.message != "Broken pipe" && e.message != "Stream closed" && !windows) { feedError = e; process.destroy() } }
        }
    }

    /** Fills as much of `b` as possible. Returns 0 only at the end. */
    fun read(b: ByteArray): Int {
        var n = 0
        while (n < b.size) { val r = try { out.read(b, n, b.size - n) } catch (e: IOException) { feedError?.let { throw it }; throw e }; if (r < 0) break; n += r }
        n -= n % FRAME
        if (n == 0) {
            feedError?.let { throw it }
            if (process.waitFor() != 0 && errors.isNotEmpty()) throw IOException("Cannot play: " + errors.lines().first())
        }
        return n
    }

    fun close() { process.destroyForcibly(); runCatching { feed?.close() } }
}

fun soundBuffer(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN)
