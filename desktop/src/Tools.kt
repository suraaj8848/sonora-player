package app.sonora.player

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

/** Runs a program to its end and returns what it printed. */
fun runTool(vararg command: String, seconds: Long = 60): String {
    val p = process(*command).redirectInput(File(if (windows) "NUL" else "/dev/null")).start()
    val errors = StringBuilder()
    val watch = Thread.startVirtualThread { runCatching { p.errorStream.bufferedReader().forEachLine { if (errors.length < 4000) errors.appendLine(it) } } }
    val timer = Thread.startVirtualThread { runCatching { if (!p.waitFor(seconds, TimeUnit.SECONDS)) p.destroyForcibly() } }
    try {
        val out = p.inputStream.readAllBytes().toString(Charsets.UTF_8)
        val code = p.waitFor()
        watch.join(1000)
        if (code != 0) throw IOException("${command[0]} failed ($code): ${errors.toString().trim()}")
        return out
    } finally { timer.interrupt(); p.destroyForcibly() }
}

/** A notification of the desktop. */
fun tell(title: String, line: String) { if (windows) WinMedia.say(title, line) else runTool("notify-send", "-a", "Sonora", title, line, seconds = 5) }

/** Runs yt-dlp with the Python of this PC. It keeps its own copy, so it can update without touching the system's. */
object YtDlp {
    val program: File get() = File(Platform.data, "yt-dlp")
    /** yt-dlp needs a JavaScript program for some YouTube formats. Sonora brings its own, because most PCs have none, or one that is too old. */
    private val js by lazy {
        val dirs = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).map(::File) + File(System.getProperty("user.home"), ".config/nvm/versions/node").listFiles().orEmpty().sortedDescending().map { File(it, "bin") }
        File(Platform.resources, if (windows) "tools/node.exe" else "tools/node").takeIf { it.canExecute() }?.let { "node:${it.path}" } ?: listOf("deno", "node").firstNotNullOfOrNull { n -> dirs.map { File(it, n) }.firstOrNull { it.canExecute() }?.let { "$n:${it.path}" } }
    }

    fun start() {}

    fun run(url: String, options: List<String>): String {
        if (!program.exists() && "--version" !in options) Backup.update()
        return runTool("python3", "-I", program.path, "--ignore-config", *(js?.let { arrayOf("--js-runtimes", it) } ?: emptyArray()), *options.toTypedArray(), "--", url, seconds = 120)
    }
}

/** Music files on this PC. What was read from a file is remembered until the file changes. */
object LocalMusic {
    private val types = setOf("mp3", "m4a", "flac", "ogg", "opus", "wav", "aac", "wma", "aiff", "alac", "mka")
    private val saved by lazy { Platform.settings("folders") }

    var folders: List<String>
        get() = saved["list"]?.split('\n')?.filter { it.isNotEmpty() } ?: listOf(Platform.music.path)
        set(v) { saved["list"] = v.distinct().joinToString("\n") }

    @Synchronized fun scan(): List<Song> {
        val sql = Db.get().sql
        val known = sql.rows("SELECT path, stamp, title, artist, album, duration, art FROM file") { it.str(0) to (it.long(1) to Song("file:" + it.str(0), it.str(2), it.str(3), it.str(4), it.long(5), it.strOrNull(6))) }.toMap()
        val files = folders.flatMap { root -> File(root).walkTopDown().onEnter { !it.name.startsWith(".") || it.path == root }.maxDepth(12).filter { it.extension.lowercase() in types && it.isFile && it.canRead() }.map { it.path }.toList() }.distinct().take(50_000)
        val fresh = files.filter { known[it]?.first != stamp(it) }
        val pool = Executors.newFixedThreadPool(8)
        val read = try { pool.invokeAll(fresh.map { f -> Callable { f to probe(File(f)) } }).map { it.get() } } finally { pool.shutdown() }
        sql.transaction {
            read.forEach { (f, s) -> sql.exec("INSERT OR REPLACE INTO file VALUES(?,?,?,?,?,?,?)", f, stamp(f), s.title, s.artist, s.album, s.durationMs, s.art) }
            (known.keys - files.toSet()).forEach { sql.exec("DELETE FROM file WHERE path=?", it) }
        }
        val now = read.toMap()
        // Unreadable files stay in the table with no length, so they are not tried again on every start.
        val leaving = Leftovers.waiting()
        return files.filter { it !in leaving }.mapNotNull { now[it] ?: known[it]?.second }.filter { it.durationMs > 0 }
    }

    private fun stamp(path: String) = File(path).let { it.lastModified() xor (it.length() shl 1) }

    private fun probe(f: File): Song {
        val key = "file:" + f.path
        return try {
            val o = JSONObject(runTool("ffprobe", "-v", "error", "-of", "json", "-show_entries", "format=duration:format_tags:stream=codec_type:stream_tags:stream_disposition=attached_pic", "file:" + f.path, seconds = 20))
            val streams = o.optJSONArray("streams")?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
            val sound = streams.firstOrNull { it.optString("codec_type") == "audio" } ?: throw IOException("No sound")
            // Ogg files keep their tags on the stream, the others on the file.
            val tags = listOfNotNull(o.optJSONObject("format")?.optJSONObject("tags"), sound.optJSONObject("tags"))
            fun tag(n: String) = tags.firstNotNullOfOrNull { t -> t.keys().asSequence().firstOrNull { it.equals(n, true) }?.let { t.optString(it).trim().ifEmpty { null } } }
            val picture = if (streams.any { it.optJSONObject("disposition")?.optInt("attached_pic") == 1 }) cover(f) else null
            Song(key, tag("title") ?: f.nameWithoutExtension, tag("artist") ?: tag("album_artist") ?: "Unknown artist", tag("album") ?: "Unknown album",
                ((o.optJSONObject("format")?.optString("duration")?.toDoubleOrNull() ?: 0.0) * 1000).toLong(), picture ?: beside(f))
        } catch (_: IOException) { Song(key, f.nameWithoutExtension, "", "", 0, null) }
    }

    private fun cover(f: File): String? = runCatching {
        val name = Wire.hex(MessageDigest.getInstance("SHA-1").digest("${f.path}|${stamp(f.path)}".toByteArray()))
        val out = File(Platform.data, "art").apply { mkdirs() }.resolve("$name.jpg")
        if (!out.exists()) runTool("ffmpeg", "-v", "error", "-y", "-i", "file:" + f.path, "-an", "-map", "0:v:0", "-frames:v", "1", "-vf", "scale='min(600,iw)':-2", "file:" + out.path, seconds = 20)
        out.path
    }.getOrNull()

    private fun beside(f: File) = listOf("cover.jpg", "folder.jpg", "cover.png", "front.jpg").map { File(f.parentFile, it) }.firstOrNull { it.canRead() }?.path

    /** Puts a finished download into the Music folder, with its title and artist written into the file. */
    fun publish(song: Song, temp: File): String {
        val dir = File(Platform.music, "Sonora").apply { mkdirs() }
        val name = Downloads.fileName(song)
        val out = generateSequence(0) { it + 1 }.map { File(dir, if (it == 0) name else "${name.removeSuffix(".m4a")} ($it).m4a") }.first { !it.exists() }
        val work = File(dir, ".${song.id}.m4a")
        try {
            runTool("ffmpeg", "-v", "error", "-y", "-i", "file:" + temp.path, "-c", "copy", "-metadata", "title=" + song.title, "-metadata", "artist=" + song.artist, "-movflags", "+faststart", "file:" + work.path)
            if (!work.renameTo(out)) throw IOException("Could not save the file")
        } finally { work.delete() }
        return "file:" + out.path
    }
}

/** Long jobs. Their queues live in the database, so they carry on when the app is opened again. */
object Jobs {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = HashSet<String>()

    private fun once(name: String, again: () -> Boolean, work: suspend () -> Unit) {
        synchronized(running) { if (!running.add(name)) return }
        scope.launch {
            var pause = 15_000L
            while (true) {
                try { work(); pause = 15_000L } catch (e: CancellationException) { throw e } catch (_: Exception) { delay(pause); pause = (pause * 2).coerceAtMost(300_000) }
                synchronized(running) { if (!again()) { running -= name; return@launch } }
            }
        }
    }

    private var tries = 0
    fun downloads() = once("downloads", { Db.get().nextDownload(false) != null }) {
        if (Downloads.work(tries < 5) {}) tries = 0 else { tries++; throw IOException("Later") }
    }
    fun imports() = once("imports", { Db.get().waiting() > 0 }) { Imports.work() }
    /** Looks for new releases while the window is closed or left open for days. */
    private fun watch() = scope.launch {
        delay(120_000)
        val engine = Platform.settings("engine")
        while (true) {
            // Once a day, as on the phone: the online engine that can be replaced without a new app.
            if (System.currentTimeMillis() - (engine["checked"]?.toLongOrNull() ?: 0) > 86_400_000) runCatching { Backup.update(); engine["checked"] = "${System.currentTimeMillis()}" }
            try { if (Releases.due() && !Online.limited) Releases.check().let { if (it.isNotEmpty()) { Downloads.bump(); runCatching { tell("New from your artists", Releases.say(it)) } } } } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            delay(3 * 3_600_000)
        }
    }
    fun resume() { watch(); Leftovers.resume(); Downloads.settle(); if (Db.get().nextDownload(false) != null) downloads(); if (Db.get().waiting() > 0) imports() }
}
