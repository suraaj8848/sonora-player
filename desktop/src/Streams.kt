package app.sonora.player

import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * An online song being fetched into the cache while it plays. A finished file is kept and replayed without internet,
 * until the cache passes its size limit.
 */
class Fetch private constructor(val id: String, private val part: File) {
    private val lock = ReentrantLock()
    private val news = lock.newCondition()
    private var have = part.length()
    private var total = -1L
    private var error: IOException? = null
    @Volatile private var stopped = false

    private fun run() {
        try {
            var pick = Online.audio(id)
            var refused = 0
            var lost = 0
            RandomAccessFile(part, "rw").use { out ->
                while (!stopped && (total < 0 || have < total)) {
                    try {
                        // Small first piece, so the song starts quickly.
                        val p = Online.part(pick.url, have, if (have == 0L) 131_072 else 1_048_576)
                        out.seek(have)
                        out.write(p.bytes)
                        lost = 0
                        lock.withLock { have += p.bytes.size; total = p.total; news.signalAll() }
                    } catch (e: Online.Refused) {
                        if (e.code == 416 && have > 0) { lock.withLock { have = 0 }; out.setLength(0) }
                        // Stream addresses expire, so ask for a new one of the same kind.
                        Online.forget(id)
                        if (++refused > 3) throw e
                        pick = Online.audio(id)
                    } catch (e: IOException) {
                        if (++lost > 8) throw e
                        lock.withLock { news.await(minOf(500L shl lost, 8000L), java.util.concurrent.TimeUnit.MILLISECONDS) }
                    }
                }
            }
            if (!stopped) lock.withLock { java.nio.file.Files.move(part.toPath(), ready(id).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING); news.signalAll() }
        } catch (e: Exception) {
            lock.withLock { error = e as? IOException ?: IOException(e); news.signalAll() }
        } finally { synchronized(live) { live.remove(id, this) }; trim() }
    }

    fun stop() { stopped = true; lock.withLock { news.signalAll() } }

    /** Reads from the beginning and waits for bytes that have not arrived yet. */
    fun stream(): InputStream = object : InputStream() {
        // A channel, because Windows lets nobody rename a file that a RandomAccessFile has open.
        private val file = java.nio.channels.FileChannel.open(part.toPath(), java.nio.file.StandardOpenOption.READ)
        private var at = 0L
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            lock.withLock {
                while (at >= have) {
                    if (total in 0..at) return -1
                    error?.let { throw it }
                    if (stopped) throw IOException("Stopped")
                    news.await()
                }
            }
            val n = file.read(java.nio.ByteBuffer.wrap(b, off, minOf(len.toLong(), have - at).toInt()), at)
            if (n > 0) at += n
            return n
        }
        override fun close() = file.close()
    }

    companion object {
        private const val LIMIT = 1024L * 1024 * 1024
        private val dir by lazy { File(Platform.cache, "stream").apply { mkdirs() } }
        private val live = HashMap<String, Fetch>()
        private fun ready(id: String) = File(dir, "$id.${Prefs.quality()}.audio")

        /** The whole song if it is on this PC: a download, or something heard before. */
        fun file(id: String): File? = Downloads.file("yt:$id")?.let { File(it.removePrefix("file:")) }
            ?: (listOf(Prefs.quality()) + (0..2)).map { File(dir, "$id.$it.audio") }.firstOrNull { it.exists() }?.also { it.setLastModified(System.currentTimeMillis()) }

        fun start(id: String): Fetch = synchronized(live) {
            live.getOrPut(id) {
                // A half fetched file may hold another format, so each run starts clean.
                val part = File(dir, "$id.part").apply { delete(); createNewFile() }
                Fetch(id, part).also { Thread.ofVirtual().name("fetch-$id").start(it::run) }
            }
        }

        fun stopAllBut(ids: Set<String>) = synchronized(live) { live.values.filter { it.id !in ids }.forEach { it.stop() } }

        private fun trim() {
            val files = dir.listFiles().orEmpty().filter { it.name.endsWith(".audio") }.sortedBy { it.lastModified() }
            var size = files.sumOf { it.length() }
            for (f in files) { if (size <= LIMIT) break; size -= f.length(); f.delete() }
        }
    }
}

fun gone(e: Throwable) = generateSequence(e) { it.cause }.take(8).any { it is ContentNotAvailableException }
