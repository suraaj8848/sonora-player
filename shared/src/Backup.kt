package app.sonora.player

import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Second YouTube engine (yt-dlp). Slower than the first, but it can replace itself without an app update. */
object Backup {
    private const val RELEASE = "https://github.com/yt-dlp/yt-dlp/releases"
    private class Entry(val pick: Picked, val at: Long)
    private val picks = ConcurrentHashMap<String, Entry>()
    @Volatile private var restUntil = 0L
    private val prefs by lazy { Platform.settings("engine") }

    private fun run(url: String, vararg options: String) = YtDlp.run(url, listOf("--no-warnings", "--socket-timeout", "15") + options).lines().filter { it.isNotBlank() }

    fun forget(id: String) { picks.keys.removeAll { it.startsWith(id) } }

    /** `first` is the format this song had before. It is preferred, but it is not part of the question. */
    fun pick(id: String, what: String, first: String = ""): Picked {
        val cacheKey = "$id/$what"
        picks[cacheKey]?.let { if (System.currentTimeMillis() - it.at < 3_600_000) return it.pick }
        if (System.currentTimeMillis() < restUntil) throw IOException("Resting")
        val line = try { run("https://www.youtube.com/watch?v=$id", "-f", first + what, "--no-playlist", "--print", "%(.{format_id,ext,url})j").last() } catch (e: Exception) {
            // YouTube distrusts this engine now and then. Asking again soon only costs time.
            if ("not a bot" in e.message.orEmpty()) restUntil = System.currentTimeMillis() + 5 * 60_000
            throw e
        }
        val o = JSONObject(line)
        val url = o.getString("url")
        if (!url.startsWith("https://")) throw IOException("Unexpected address")
        val pick = Picked(url, o.getString("format_id").takeWhile { it.isDigit() }.toIntOrNull() ?: 0, if (o.optString("ext") == "webm") "audio/webm" else "audio/mp4")
        picks[cacheKey] = Entry(pick, System.currentTimeMillis())
        return pick
    }

    private const val FIELDS = "%(.{id,title,channel,uploader,duration,view_count,playlist_title})j"

    private fun hits(lines: List<String>) = lines.mapNotNull { l ->
        val o = runCatching { JSONObject(l) }.getOrNull() ?: return@mapNotNull null
        fun s(k: String) = if (o.isNull(k)) null else o.optString(k).ifBlank { null }
        val id = s("id") ?: return@mapNotNull null
        val song = Song("yt:$id", s("title") ?: return@mapNotNull null, (s("channel") ?: s("uploader") ?: "Unknown artist").removeSuffix(" - Topic"), "YouTube",
            (o.optDouble("duration", 0.0) * 1000).toLong(), "https://i.ytimg.com/vi/$id/mqdefault.jpg")
        if (!Song.valid(song.key)) null else Hit(song, if (o.isNull("view_count")) -1 else o.optLong("view_count", -1))
    }

    fun search(text: String): List<Hit> = hits(run("ytsearch20:$text", "--flat-playlist", "--print", FIELDS))

    fun playlist(url: String): Pair<String, List<Song>> {
        val lines = run(url, "--flat-playlist", "--print", FIELDS)
        val name = lines.firstOrNull()?.let { JSONObject(it).optString("playlist_title") }.orEmpty()
        return name.ifBlank { "Playlist" } to hits(lines).map { it.song }
    }

    fun version(): String = prefs["version"] ?: "built in"

    private fun fetch(url: String): ByteArray = Online.http.newCall(Request.Builder().url(url).build()).execute().use {
        if (!it.isSuccessful) throw IOException("Server answered ${it.code}")
        it.body.bytes().also { b -> if (b.size > 30_000_000) throw IOException("Too large") }
    }

    fun checksum(sums: String, name: String): String? =
        sums.lines().map { it.trim().split(Regex("\\s+")) }.firstOrNull { it.size == 2 && it[1].removePrefix("*") == name }?.get(0)?.lowercase()?.takeIf { Regex("[0-9a-f]{64}").matches(it) }

    /**
     * Installs the newest official yt-dlp after checking its published SHA-256, then proves it starts.
     * If anything fails, the version that worked before is put back. Returns true when it changed.
     */
    @Synchronized fun update(): Boolean {
        YtDlp.start()
        val latest = Online.http.newCall(Request.Builder().url("$RELEASE/latest").head().build()).execute().use { it.request.url.pathSegments.last() }
        if (!Regex("[0-9.]{8,20}").matches(latest)) throw IOException("Unexpected release name")
        if (latest == prefs["version"]) return false
        val want = checksum(fetch("$RELEASE/download/$latest/SHA2-256SUMS").toString(Charsets.UTF_8), "yt-dlp") ?: throw IOException("No checksum")
        val bytes = fetch("$RELEASE/download/$latest/yt-dlp")
        if (MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } != want) throw IOException("Checksum mismatch")
        val live = YtDlp.program
        val old = live.takeIf { it.exists() }?.readBytes()
        try {
            val fresh = live.resolveSibling("yt-dlp.new").also { it.writeBytes(bytes) }
            java.nio.file.Files.move(fresh.toPath(), live.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            if (run("https://www.youtube.com/", "--version").firstOrNull()?.startsWith(latest) != true) throw IOException("New engine did not start")
        } catch (e: Exception) {
            if (old != null) live.writeBytes(old) else live.delete()
            throw e
        }
        prefs["version"] = latest
        picks.clear()
        return true
    }
}
