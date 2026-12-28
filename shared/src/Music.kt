package app.sonora.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** A page of YouTube Music: its id, and the extra value that came with the link to it. */
data class Ref(val id: String, val params: String? = null)

/** One cover or line on a page. Either `song` plays, or `page` opens. */
data class Tile(val title: String, val sub: String, val art: String?, val round: Boolean, val song: Song?, val page: Ref?, val avatar: String? = null)

/** `kind`: top (best match first), rows, loose (rows without a title), cards, grid or buttons. */
data class Shelf(val title: String, val kind: String, val more: Ref?, val tiles: List<Tile>) {
    val rows get() = kind == "rows" || kind == "loose"
}

data class Sheet(
    val shelves: List<Shelf>, val title: String = "", val sub: String = "", val about: String = "", val art: String? = null, val round: Boolean = false,
    val chips: List<Pair<String, Ref>> = emptyList(),
    /** Fetches more songs of the list, and more shelves. */
    val next: String? = null, val after: String? = null, val path: String = "browse",
    /** Why the rest could not be fetched. */
    val stuck: String? = null,
) {
    val songs by lazy { shelves.filter { it.rows }.flatMap { s -> s.tiles.mapNotNull { it.song } }.distinctBy { it.key } }
    val more get() = next != null || after != null
}

/** YouTube Music's own pages, read without an account. The Rust engine unpacks the answers. */
object Music {
    val HOME = Ref("FEmusic_home")
    val EXPLORE = Ref("FEmusic_explore")

    /** What can be searched for, in the order of the chips. The value narrows the search. */
    val KINDS = listOf(
        "all" to "All", "music_songs" to "Songs", "videos" to "Videos", "albums" to "Albums", "artists" to "Artists", "featured" to "Featured playlists",
        "playlists" to "Community playlists", "podcasts" to "Podcasts", "episodes" to "Episodes", "profiles" to "Profiles",
    )
    private const val TAIL = "AWoSEA4QAxAQEAoQBBAFEAkQFRAR"
    private val NARROW = mapOf(
        "music_songs" to "EgWKAQIIAWoSEA4QAxAQEAoQBBAFEAkQFRAR", "videos" to "EgWKAQIQ$TAIL", "albums" to "EgWKAQIY$TAIL", "artists" to "EgWKAQIg$TAIL",
        "podcasts" to "EgWKAQJQ$TAIL", "episodes" to "EgWKAQJI$TAIL", "profiles" to "EgWKAQJY$TAIL",
        "featured" to "EgeKAQQoADgBahIQDhADEBAQChAEEAUQCRAVEBE%3D", "playlists" to "EgeKAQQoAEABahIQDhADEBAQChAEEAUQCRAVEBE%3D",
    )

    @Volatile private var visitor: String? = null

    /** Mixes never end, so only their first part is read. */
    fun endless(r: Ref) = r.id.startsWith("VLRD") && !r.id.startsWith("VLRDCLAK")

    fun keepable(r: Ref) = listOf("UC", "MPREb_", "MPSP", "VL").any { r.id.startsWith(it) }

    private fun ask(path: String, vararg extra: Pair<String, Any?>, patient: Boolean = true): String {
        // Old versions are refused after some years, so the number follows the calendar.
        val version = "1.${LocalDate.now().minusDays(7).format(DateTimeFormatter.BASIC_ISO_DATE)}.01.00"
        val client = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", version).put("hl", "en").putOpt("visitorData", visitor)
        val body = JSONObject().put("context", JSONObject().put("client", client))
        extra.forEach { (k, v) -> body.putOpt(k, v) }
        val short = Native.readPage(Online.post("https://music.youtube.com/youtubei/v1/$path?prettyPrint=false", body.toString(), patient)) ?: throw IOException("Unreadable answer")
        return short
    }

    private fun JSONArray?.objects() = if (this == null) emptyList() else List(length()) { getJSONObject(it) }
    private fun JSONObject.str(k: String) = if (isNull(k)) null else getString(k)
    private fun ref(a: JSONArray?, from: Int = 0) = a?.let { Ref(it.getString(from), if (it.isNull(from + 1)) null else it.getString(from + 1)) }

    private fun tile(o: JSONObject): Tile {
        val song = o.str("v")?.let { Song("yt:$it", o.getString("t"), o.getString("by").ifEmpty { "Unknown artist" }, "YouTube", o.getLong("ms"), o.str("a")) }
        return Tile(o.getString("t"), o.getString("s"), o.str("a"), o.getBoolean("r"), song, ref(o.optJSONArray("p")))
    }

    /** Reads the short form made by the Rust engine. */
    fun parse(short: String, path: String = "browse"): Sheet {
        val o = JSONObject(short)
        o.str("visitor")?.let { visitor = it }
        val shelves = o.getJSONArray("shelves").objects().map { s -> Shelf(s.getString("title"), s.getString("kind"), ref(s.optJSONArray("more")), s.getJSONArray("tiles").objects().map(::tile)) }
        val chips = o.getJSONArray("chips").let { c -> List(c.length()) { i -> c.getJSONArray(i).let { it.getString(0) to ref(it, 1)!! } } }
        return Sheet(shelves, o.getString("title"), o.getString("sub"), o.getString("about"), o.str("art"), o.getBoolean("round"), chips, o.str("next"), o.str("after"), path)
    }

    suspend fun search(text: String, kind: String): Sheet = withContext(Dispatchers.IO) { parse(ask("search", "query" to text, "params" to NARROW[kind]?.replace("%3D", "=")), "search") }

    /** The short form, so the caller can keep it for the next start. */
    suspend fun raw(r: Ref): String = withContext(Dispatchers.IO) { ask("browse", "browseId" to r.id, "params" to r.params?.replace("%3D", "=")) }

    suspend fun open(r: Ref): Sheet = try { Online.imitation?.let { i -> withContext(Dispatchers.IO) { i.page(r, null).copy(path = "browse ${r.id}") } } ?: parse(raw(r)) } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException || !r.id.startsWith("VL") || Online.offline(e) || Online.imitation != null) throw e
        // The older way of reading playlists, in case this one stops working.
        val (title, songs) = try { Online.playlist("https://www.youtube.com/playlist?list=${r.id.drop(2)}") } catch (second: Exception) {
            // The first answer says best why there is nothing: 404 is a playlist that does not exist any more.
            throw if (second is kotlinx.coroutines.CancellationException || e !is Online.Answered) second else e
        }
        Sheet(listOf(Shelf("", "rows", null, songs.map(::tile))), title, art = songs.firstOrNull()?.art)
    }

    fun tile(s: Song) = Tile(s.title, listOf(s.artist, if (s.durationMs > 0) time(s.durationMs) else "").filter { it.isNotEmpty() }.joinToString(" • "), s.art, false, s, null)

    /** The page with its next part added: more songs first, then more shelves. */
    suspend fun more(s: Sheet): Sheet = withContext(Dispatchers.IO) {
        val token = s.next ?: s.after ?: return@withContext s
        val got = Online.imitation?.page(Ref(s.path.substringAfter(' ')), token) ?: parse(ask(s.path, "continuation" to token), s.path)
        if (s.next == null) return@withContext s.copy(shelves = s.shelves + got.shelves, after = got.after.takeIf { it != token }, next = null)
        val at = s.shelves.indexOfLast { it.rows }
        val fresh = got.shelves.flatMap { it.tiles }
        // An answer without songs is the end, whatever it says about there being more.
        val next = got.next.takeIf { it != token && fresh.isNotEmpty() }
        if (at < 0) s.copy(shelves = s.shelves + got.shelves, next = next)
        else s.copy(shelves = s.shelves.mapIndexed { i, x -> if (i == at) x.copy(tiles = x.tiles + fresh) else x }, next = next)
    }

    /** Looks up songs by their ids. One deleted song makes the whole question fail, so such groups are asked in halves. */
    suspend fun queue(ids: List<String>): List<Song> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyList()
        try { parse(ask("music/get_queue", "videoIds" to JSONArray(ids), patient = false)).songs } catch (e: Online.Answered) {
            if (e.code != 400 && e.code != 404 && e.code < 500) throw e
            if (ids.size > 1) return@withContext ids.chunked((ids.size + 1) / 2).flatMap { queue(it) }
            // For a deleted song YouTube answers 404, 500 or 502, as it likes. A song that surely exists tells whether it is the server that is broken.
            if (e.code >= 500) ask("music/get_queue", "videoIds" to JSONArray(listOf("dQw4w9WgXcQ")))
            emptyList()
        }
    }

    /** One page of a mix. `list` is its name, `video` the song it goes on from. */
    suspend fun mix(list: String, video: String?, token: String?): Sheet = withContext(Dispatchers.IO) {
        Online.imitation?.let { return@withContext it.mix(list, video, token) }
        if (token != null) parse(ask("next", "continuation" to token, "playlistId" to list, "isAudioOnly" to true), "next")
        else parse(ask("next", "videoId" to video, "playlistId" to list, "isAudioOnly" to true), "next")
    }

    /** Songs that go well with this one. The song itself is not among them. */
    suspend fun radio(s: Song): List<Song> = withContext(Dispatchers.IO) {
        parse(ask("next", "videoId" to s.id, "playlistId" to "RDAMVM${s.id}", "isAudioOnly" to true)).songs.filter { it.key != s.key }
    }
}
