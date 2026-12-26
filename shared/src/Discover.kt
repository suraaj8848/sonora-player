package app.sonora.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.time.LocalDate
import java.util.zip.ZipInputStream

fun Song.toJson(): JSONObject = JSONObject().put("k", key).put("t", title).put("a", artist).put("b", album).put("ms", durationMs).putOpt("p", art)
fun songOf(o: JSONObject): Song? = Song(o.getString("k"), o.optString("t").take(300), o.optString("a").take(300), o.optString("b").take(300), o.optLong("ms"), o.optString("p").take(2000).ifEmpty { null }).takeIf { it.online && Song.valid(it.key) && it.title.isNotEmpty() }
fun songsOf(a: JSONArray) = List(a.length()) { a.optJSONObject(it) }.mapNotNull { o -> o?.let { runCatching { songOf(it) }.getOrNull() } }

/** Brings songs that were added to the original of an imported playlist. */
object Renew {
    suspend fun playlist(p: Playlist): Int = withContext(Dispatchers.IO) {
        val source = p.source ?: return@withContext 0
        var sheet = Music.open(Ref(source))
        while (sheet.next != null && !Music.endless(Ref(source)) && sheet.songs.size < 5000) sheet = Music.more(sheet)
        val db = Db.get()
        val seen = db.seen(p)
        val fresh = sheet.songs.filter { it.id !in seen && it.key !in p.keys }
        db.sql.transaction {
            db.saveTracks(fresh)
            fresh.forEach { db.addItem(p.id, it.key) }
            db.setSource(p.id, source, sheet.songs.map { it.key })
        }
        fresh.size
    }
}

/** Lists made fresh every day from what the user plays most. */
data class Mix(val name: String, val about: String, val songs: List<Song>)

object Mixes {
    private val saved by lazy { Platform.settings("mixes") }

    fun kept(): List<Mix> = runCatching {
        JSONArray(saved["list"] ?: return emptyList()).let { a -> List(a.length()) { a.getJSONObject(it) } }.map { Mix(it.getString("name"), it.getString("about"), songsOf(it.getJSONArray("songs"))) }
    }.getOrDefault(emptyList())

    fun old() = saved["day"] != "${LocalDate.now()}"

    /** `played` starts with the song heard most. Each mix grows around one artist, so they differ from each other. */
    suspend fun make(played: List<Song>): List<Mix> {
        val artists = played.filter { it.online }.groupBy { it.artist }.toList().take(4)
        if (played.size < 5 || artists.isEmpty()) return kept()
        val used = HashSet<String>()
        val out = artists.mapIndexedNotNull { i, (artist, own) ->
            // A different song every day leads to a different mix.
            val more = try { Music.radio(own.random()) } catch (e: Exception) { if (e is CancellationException) throw e; return@mapIndexedNotNull null }
            val fresh = more.filter { used.add(it.key) }
            val known = own.shuffled().take(12).filter { used.add(it.key) }
            val songs = ArrayList<Song>()
            // Two new ones after each one the user knows.
            val a = known.iterator(); val b = fresh.iterator()
            while (songs.size < 40 && (a.hasNext() || b.hasNext())) { if (a.hasNext()) songs += a.next(); repeat(2) { if (b.hasNext()) songs += b.next() } }
            val names = (listOf(artist) + fresh.map { it.artist }.distinct().filter { it != artist }.take(2)).joinToString(", ")
            if (songs.size < 5) null else Mix("Daily mix ${i + 1}", names, songs)
        }
        if (out.isEmpty()) return kept()
        saved["list"] = JSONArray(out.map { m -> JSONObject().put("name", m.name).put("about", m.about).put("songs", JSONArray(m.songs.map { it.toJson() })) }).toString()
        saved["day"] = "${LocalDate.now()}"
        return out
    }
}

/** New albums and singles of the artists the user saved. */
object Releases {
    data class New(val page: Ref, val artist: String, val title: String, val sub: String, val art: String?, val at: Long)
    private val saved by lazy { Platform.settings("releases") }
    private const val DAY = 86_400_000L

    fun recent(): List<New> = Db.get().sql.rows("SELECT id, artist, title, sub, art, params, at FROM news WHERE at>? ORDER BY at DESC LIMIT 30", "${System.currentTimeMillis() - 30 * DAY}") { New(Ref(it.str(0), it.strOrNull(5)), it.str(1), it.str(2), it.str(3), it.strOrNull(4), it.long(6)) }

    fun due() = System.currentTimeMillis() - saved.long("at", 0) > DAY * 9 / 10

    /** Looks at each saved artist once a day. What was out before the artist was saved is not news. Returns what is new. */
    suspend fun check(open: suspend (Ref) -> Sheet = Music::open): List<New> = withContext(Dispatchers.IO) {
        val db = Db.get()
        val found = ArrayList<New>()
        val artists = db.saved().filter { it.page.id.startsWith("UC") }
        for (a in artists) {
            val sheet = try { open(a.page) } catch (e: Exception) { if (e is CancellationException) throw e; if (Online.offline(e) || Online.limited) return@withContext found; continue }
            val first = db.sql.rows("SELECT 1 FROM news WHERE id=?", "artist:${a.page.id}") { 1 }.isEmpty()
            val now = System.currentTimeMillis()
            val out = sheet.shelves.filter { !it.rows }.flatMap { it.tiles }.filter { it.page?.id?.startsWith("MPREb_") == true }.distinctBy { it.page!!.id }
            db.sql.transaction {
                for (t in out) {
                    if (db.sql.rows("SELECT 1 FROM news WHERE id=?", t.page!!.id) { 1 }.isNotEmpty()) continue
                    val n = New(t.page, a.title, t.title, t.sub, t.art, if (first) 0 else now)
                    db.sql.exec("INSERT INTO news(id,artist,title,sub,art,params,at) VALUES(?,?,?,?,?,?,?)", n.page.id, n.artist, n.title, n.sub, n.art, n.page.params, n.at)
                    if (!first) found += n
                }
                if (first && out.isNotEmpty()) db.sql.exec("INSERT INTO news(id,artist,title,sub,art,params,at) VALUES(?,?,'','',NULL,NULL,0)", "artist:${a.page.id}", a.title)
            }
            delay(1500)
        }
        saved["at"] = "${System.currentTimeMillis()}"
        found
    }

    fun say(l: List<New>) = if (l.size == 1) "${l[0].artist} released “${l[0].title}”." else "${l.size} new releases: " + l.map { it.artist }.distinct().take(3).joinToString(", ") + "."
}

/** Finds a song of the library by a line the user remembers. */
object Words {
    data class Line(val key: String, val line: String)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private const val AGAIN = 60 * 86_400_000L

    fun plain(s: String) = s.lowercase().replace(Regex("['’`´]"), "").replace(Regex("[^\\p{L}\\p{N}\\n]+"), " ").trim()

    fun keep(key: String, lines: List<LyricLine>) = Db.get().sql.exec("INSERT OR REPLACE INTO lyric VALUES(?,?,?)", key, lines.joinToString("\n") { it.text }.take(20_000), System.currentTimeMillis())

    /** Collects the lyrics of the library little by little, because lrclib.net is a free service run by volunteers. */
    @Synchronized fun collect() {
        if (job?.isActive == true || Platform.metered()) return
        job = scope.launch {
            delay(20_000)
            val sql = Db.get().sql
            val known = sql.rows("SELECT song, at, words='' FROM lyric") { Triple(it.str(0), it.long(1), it.int(2) == 1) }.filter { (_, at, none) -> !none || System.currentTimeMillis() - at < AGAIN }.map { it.first }.toSet()
            val db = Db.get()
            val mine = (db.liked() + db.playlists().flatMap { it.keys } + db.downloads().map { it.key } + db.mostPlayed()).distinct().filter { it !in known }
            val all = Library.load().byKey
            var bad = 0
            for (k in mine) {
                val s = all[k] ?: continue
                if (Places.long(s.durationMs)) continue
                try { keep(k, Online.lyrics(s.title, s.artist, s.durationMs)); bad = 0 } catch (e: CancellationException) { throw e } catch (_: Exception) { if (++bad >= 3 || Platform.metered()) return@launch }
                delay(2500)
            }
        }
    }

    /** Songs in whose lyrics most of these words stand close together, best first, each with the line that fits. */
    fun find(text: String, limit: Int = 5): List<Line> {
        val q = plain(text).split(' ').filter { it.isNotEmpty() }
        if (q.size < 2) return emptyList()
        val need = if (q.size <= 3) q.size else (q.size * 0.7).toInt().coerceAtLeast(3)
        return Db.get().sql.rows("SELECT song, words FROM lyric WHERE words<>''") { it.str(0) to it.str(1) }.mapNotNull { (key, words) ->
            val lines = words.lines().filter { it.isNotBlank() }
            var best = 0; var where = ""
            // A remembered sentence may run over two lines.
            for (i in lines.indices) {
                val here = plain(lines[i] + " " + lines.getOrElse(i + 1) { "" }).split(' ')
                var hits = q.count { it in here }
                if (hits >= need) { if (" ${here.joinToString(" ")} ".contains(" ${q.joinToString(" ")} ")) hits += 100; if (hits > best) { best = hits; where = listOf(lines[i], lines.getOrElse(i + 1) { "" }).maxBy { l -> plain(l).split(' ').let { w -> q.count { it in w } } } } }
            }
            if (best == 0) null else best to Line(key, where)
        }.sortedByDescending { it.first }.take(limit).map { it.second }
    }
}

/** Reads the archive that Google Takeout makes of a YouTube Music account: every playlist, without signing in here. */
object Takeout {
    class Found(val name: String, val ids: List<String>)
    private val id = Regex("[A-Za-z0-9_-]{11}")

    fun isZip(head: ByteArray) = head.size > 3 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()

    /** One playlist file. Its name in the archive is "<name>-videos.csv", or in older ones "<name>.csv". */
    fun list(file: String, text: String): Found? {
        val rows = Imports.csv(text.removePrefix("\uFEFF"))
        // Google translates the headings, so the column is found by what is in it.
        val col = (0..2).firstOrNull { c -> rows.drop(1).let { r -> r.isNotEmpty() && r.count { it.getOrNull(c)?.trim()?.matches(id) == true } >= (r.size + 1) / 2 } } ?: return null
        val name = file.substringAfterLast('/').removeSuffix(".csv").removeSuffix("-videos").removeSuffix("-Videos").trim().ifBlank { "Imported playlist" }
        val ids = rows.drop(1).mapNotNull { r -> r.getOrNull(col)?.trim()?.takeIf { it.matches(id) } }.distinct().take(5000)
        return if (ids.isEmpty()) null else Found(name.take(100), ids)
    }

    /** Skips everything that is not a small table, such as the videos and photos an archive may hold as well. */
    fun read(zip: InputStream): List<Found> = ZipInputStream(zip.buffered()).use { z ->
        val out = ArrayList<Found>()
        while (out.size < 2000) {
            val e = z.nextEntry ?: break
            val n = e.name
            if (e.isDirectory || !n.endsWith(".csv", true) || Regex("subscription|abo|comment|history|channel|kommentar", RegexOption.IGNORE_CASE).containsMatchIn(n.substringAfterLast('/'))) continue
            val bytes = z.upTo(5_000_000) ?: continue
            list(n, bytes.toString(Charsets.UTF_8))?.let { out += it }
        }
        out
    }
    private fun InputStream.upTo(max: Int): ByteArray? {
        val o = java.io.ByteArrayOutputStream(); val b = ByteArray(65536)
        while (true) { val n = read(b); if (n < 0) return o.toByteArray(); o.write(b, 0, n); if (o.size() > max) return null }
    }

    /** Creates the playlists one by one. A second import of the same archive only adds what is missing. Returns a sentence for the user. */
    suspend fun add(all: List<Found>, download: Boolean, songs: suspend (List<String>) -> List<Song> = Music::queue): String {
        val db = Db.get()
        var made = 0; var count = 0; var lost = 0
        for ((n, l) in all.withIndex()) {
            Downloads.importing.value = "Playlist ${n + 1} of ${all.size}: ${l.name}"
            val old = db.playlists().firstOrNull { it.name == l.name }
            val known = db.tracks().associateBy { it.key }
            val missing = l.ids.filter { "yt:$it" !in known }
            val got = HashMap<String, Song>()
            for (group in missing.chunked(40)) { songs(group).forEach { got[it.id] = it }; delay(300) }
            val list = l.ids.mapNotNull { got[it] ?: known["yt:$it"] }
            lost += l.ids.size - list.size
            val fresh = list.filter { old == null || it.key !in old.keys }
            if (fresh.isEmpty()) continue
            db.sql.transaction {
                db.saveTracks(fresh)
                val p = old?.id ?: db.createPlaylist(l.name)
                fresh.forEach { db.addItem(p, it.key) }
                if (download) db.startBatch("p:$p", l.name, list.map { it.key })
            }
            made++; count += fresh.size
            Downloads.bump(); Link.touch()
            if (download) Platform.startDownloads()
        }
        return if (made == 0) "Everything in this archive is already in your library." else "Added ${app.sonora.player.songs(count)} in ${if (made == 1) "1 playlist" else "$made playlists"}." + if (lost > 0) " ${app.sonora.player.songs(lost)} no longer ${if (lost == 1) "exists" else "exist"} on YouTube." else ""
    }
}
