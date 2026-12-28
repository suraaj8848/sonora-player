package app.sonora.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

object Downloads {
    /** Bumped whenever a download, import or sync changes stored data, so screens reload. */
    val changed = MutableStateFlow(0)
    val importing = MutableStateFlow<String?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun bump() { synchronized(this) { changed.value++ } }

    /** Edits are followed by this much time for Undo before files are deleted. */
    var patience = 12_000L

    /** `id` is explained at `Batch`. */
    fun start(id: String, name: String, songs: List<Song>, auto: Boolean? = null) = act {
        val online = songs.filter { it.online }
        it.saveTracks(online)
        it.startBatch(id, name, online.map { s -> s.key }, auto)
        // Asking again also tries the failed ones again.
        it.retryBatches(listOf(id))
        it.pauseBatches(listOf(id), false)
    }
    fun add(songs: List<Song>) = act { db -> db.saveTracks(songs); songs.filter { it.online }.forEach { db.startBatch("s:${it.key}", it.title, listOf(it.key)); db.retryBatches(listOf("s:${it.key}")); db.pauseBatches(listOf("s:${it.key}"), false) } }

    /** Pausing one download never stops another, even if both have the same song. */
    fun pause(ids: List<String>, on: Boolean) = act { it.pauseBatches(ids, on) }
    fun pauseAll(on: Boolean) = act { db -> db.pauseBatches(db.batches().map { it.id }, on) }
    fun retry(ids: List<String>) = act { it.retryBatches(ids) }
    fun automatic(id: String, name: String, songs: List<Song>, on: Boolean) = if (on) start(id, name, songs, true) else act { it.startBatch(id, name, emptyList(), false) }

    /** Ends downloads. Files that nothing else uses are deleted, unless the user wants to `keep` what is here. */
    fun cancel(ids: List<String>, keep: Boolean) = act { it.endBatches(ids, keep); clean(it) }
    fun removeAll() = act { db -> db.endBatches(db.batches().map { it.id }, false); clean(db) }
    /** Takes one song out of every download. Its file is deleted once there was time for Undo. */
    fun remove(key: String, done: (List<Batch>) -> Unit = {}) = scope.launch { val was = Db.get().detach(key); bump(); settle(); done(was) }
    fun putBack(key: String, was: List<Batch>) = act { db -> was.forEach { db.startBatch(it.id, it.name, listOf(key)) } }

    private fun act(block: (Db) -> Unit) = scope.launch { val db = Db.get(); db.sql.transaction { block(db) }; bump(); Platform.startDownloads() }

    private fun clean(db: Db) {
        val unused = db.shrinkBatches()
        // The files go last: a crash in between leaves a file too many, never a song without its file.
        scope.launch { unused.forEach { d -> d.uri?.let { runCatching { Platform.delete(it) } }; half(d.key).forEach { it.delete() } } }
    }
    /** For small jobs that must not hold up the screen. */
    fun background(block: () -> Unit) = scope.launch { block() }
    private fun half(key: String) = File(Platform.cache, "dl").listFiles { f -> f.name.startsWith(key.drop(3) + "-") }.orEmpty()

    private var settling: Job? = null
    /** After any edit of playlists or likes: automatic downloads fetch what is new, and later let go of what left. */
    @Synchronized fun settle(wait: Long = patience) {
        settling?.cancel()
        settling = scope.launch {
            val db = Db.get()
            if (db.growBatches()) { bump(); Platform.startDownloads() }
            db.downloads().filter { it.state == Download.DONE && it.size == 0L }.forEach { d -> d.uri?.let { u -> Platform.size(u).let { if (it > 0) db.setSize(d.key, it) } } }
            delay(wait)
            db.sql.transaction { clean(db) }
            db.emptyTrash(System.currentTimeMillis() - 30 * 86_400_000L)
            bump()
        }
    }

    /** The saved file for a song, or null if it was never downloaded or has since been deleted. */
    fun file(key: String): String? = Db.get().download(key)?.takeIf { it.state == Download.DONE }?.uri?.takeIf(Platform::exists)

    /** Moves every finished download to where new ones go, after the user changed that place. */
    fun moveAll() = scope.launch {
        val db = Db.get()
        val all = db.downloads().filter { it.state == Download.DONE && it.uri != null }
        var moved = 0
        for (d in all) {
            val song = db.track(d.key) ?: continue
            try {
                val to = Platform.move(song, d.uri!!) ?: continue
                db.setDownload(d.key, Download.DONE, 100, to, size = d.size)
                Platform.delete(d.uri)
                moved++
            } catch (_: Exception) {}
        }
        bump()
        if (moved > 0) Messages.show("Moved ${songs(moved)}.")
    }

    /** How far a group of downloads is. `total` counts songs that still have to be found online as well. */
    class Progress(val done: Int, val failed: Int, val total: Int, val bytes: Long) {
        val left get() = total - done - failed
        val part get() = if (total == 0) 0f else done.toFloat() / total
        override fun toString() = if (done == total) songs(total) else "$done of ${songs(total)}"
    }
    fun progress(batches: List<Batch>, all: Map<String, Download>): Progress {
        val mine = batches.flatMap { it.keys }.toSet().map { all[it] }
        return Progress(mine.count { it?.state == Download.DONE }, mine.count { it?.state == Download.FAILED }, mine.size + batches.sumOf { it.coming }, mine.sumOf { it?.size ?: 0 })
    }

    /** What the downloads of these songs will take, before anything is asked from the server: 128 kilobits per second. */
    fun estimate(songs: List<Song>) = songs.sumOf { (if (it.durationMs > 0) it.durationMs else 210_000L) * 16_300 / 1000 }

    /** Creates the playlist now and lets the background worker find its songs. */
    private fun queue(name: String, wanted: List<Wanted>, download: Boolean, from: String? = null): String {
        if (wanted.isEmpty()) return "No songs found in that playlist."
        val db = Db.get()
        val title = name.ifBlank { "Imported playlist" }.take(100)
        db.sql.transaction {
            val id = db.createPlaylist(title)
            db.addWanted(id, wanted, download)
            // Kept for a later comparison with the original.
            if (from != null) db.note(id, "sp", from)
            if (download) db.startBatch("p:$id", title, emptyList())
        }
        Platform.startImports()
        return "Adding ${wanted.size} songs to “$name”. This continues in the background."
    }

    /** Reads a Google Takeout archive, one of its files, or an exported playlist: CSV, or one "Artist - Title" per line. */
    fun importFile(name: String?, open: () -> InputStream, download: Boolean, done: (String) -> Unit) = scope.launch {
        val head = ByteArray(4)
        val archive = runCatching { open().use { it.read(head) }; Takeout.isZip(head) }.getOrDefault(false)
        val lists = runCatching { if (archive) open().use(Takeout::read) else listOfNotNull(Takeout.list(name.orEmpty(), open().use { it.readAtMost(8_000_000) }.toString(Charsets.UTF_8))) }.getOrDefault(emptyList())
        if (archive || lists.isNotEmpty()) {
            if (importing.value != null) return@launch done("Another import is still running.")
            done(try { if (lists.isEmpty()) "No playlists were found in that archive." else Takeout.add(lists, download) } catch (e: Exception) { if (e is CancellationException) throw e; Online.explain(e) + " Import the same file again to go on." } finally { importing.value = null; bump() })
            return@launch
        }
        done(runCatching {
            val bytes = open().use { it.readAtMost(8_000_000) }
            queue(name?.substringBeforeLast('.')?.replace('_', ' ') ?: "Imported playlist", Imports.parse(bytes.toString(Charsets.UTF_8)), download)
        }.getOrElse { "That file could not be read." })
        bump()
    }

    /** Saves a linked list as a playlist, and optionally downloads it. */
    fun import(kind: String, value: String, download: Boolean, done: (String) -> Unit) = scope.launch {
        if (importing.value != null) return@launch done("Another import is still running.")
        importing.value = "Reading playlist…"
        val message = try {
            val (name, wanted) = Online.spotify(kind.removePrefix("spotify-"), value)
            queue(name, wanted, download, kind.removePrefix("spotify-") + "/" + value)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Online.explain(e)
        } finally {
            importing.value = null
            bump()
        }
        done(message)
    }

    /** What is being fetched, for the notification: the song and how far everything is. */
    class Report(val title: String, val percent: Int, val all: Progress)
    private class Unwanted : Exception()
    private val one = Mutex()

    /** Everything that is not finished and not paused. */
    fun active(db: Db): List<Batch> { val all = db.downloads().associateBy { it.key }; return db.batches().filter { b -> !b.paused && (b.coming > 0 || b.keys.any { all[it]?.state == Download.QUEUED }) } }

    /**
     * Works through the queue in the database, so it continues after a kill or reboot. Returns false when the
     * connection failed and the rest should be tried again later.
     */
    suspend fun work(mayRetry: Boolean, show: suspend (Report) -> Unit): Boolean = one.withLock {
        val db = Db.get()
        while (true) {
            val key = db.nextDownload(Platform.metered()) ?: return true
            val song = db.track(key)
            if (song == null) { db.sql.exec("DELETE FROM jobsong WHERE song=?", key); db.shrinkBatches(); continue }
            suspend fun tell(percent: Int) = show(Report(song.title, percent, progress(active(db), db.downloads().associateBy { it.key })))
            try {
                tell(0)
                val (uri, size) = fetch(song, 3, ::tell)
                if (db.download(key) == null) Platform.delete(uri) else db.setDownload(key, Download.DONE, 100, uri, size = size)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Unwanted) {
                // Paused or cancelled. What was fetched so far waits for Resume.
                if (db.download(key) == null) half(key).forEach { it.delete() }
            } catch (e: Exception) {
                // Connection trouble keeps the song queued; anything else is this song's own problem.
                val network = generateSequence<Throwable>(e) { it.cause }.any { it is IOException } && e !is org.schabi.newpipe.extractor.exceptions.ExtractionException
                if (network && mayRetry) return false
                db.setDownload(song.key, Download.FAILED, error = Online.explain(e))
            }
            bump()
        }
        @Suppress("UNREACHABLE_CODE") true
    }

    private suspend fun fetch(song: Song, again: Int, tell: suspend (Int) -> Unit): Pair<String, Long> {
        val db = Db.get()
        val pick = Online.audio(song.id, forFile = true)
        val temp = File(Platform.cache, "dl").apply { mkdirs() }.resolve("${song.id}-${pick.itag}.part")
        var total = Long.MAX_VALUE
        RandomAccessFile(temp, "rw").use { out ->
            while (out.length() < total) {
                currentCoroutineContext().ensureActive()
                if (!db.wantedNow(song.key)) throw Unwanted()
                val from = out.length()
                val part = try { Online.part(pick.url, from, 2_097_152) } catch (e: Online.Refused) {
                    if (e.code == 416) out.setLength(0) else Online.forget(song.id)
                    // A new address usually works at once.
                    if (again > 0) return fetch(song, again - 1, tell) else throw e
                }
                total = part.total
                out.seek(from)
                out.write(part.bytes)
                val percent = (out.length() * 100 / total).toInt()
                db.setDownload(song.key, Download.QUEUED, percent)
                bump()
                tell(percent)
            }
        }
        if (!db.wantedNow(song.key)) throw Unwanted()
        val size = temp.length()
        return (Platform.publish(song, temp) to size).also { temp.delete() }
    }

    fun fileName(song: Song) = "${song.artist} - ${song.title}".replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim('.', ' ').take(80).ifEmpty { song.id } + ".m4a"
}

/** Works on every Android version, unlike the built-in readNBytes. */
fun InputStream.readAtMost(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val b = ByteArray(65536)
    while (true) { val n = read(b); if (n < 0) return out.toByteArray(); out.write(b, 0, n); if (out.size() > max) throw IOException("Too large") }
}
