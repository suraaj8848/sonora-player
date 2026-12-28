package app.sonora.player

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDate
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Everything the user made, in one file: playlists, likes, saved pages, notes about songs, listening history and settings.
 * The file carries a check sum, so a damaged one is noticed before anything is changed. Restoring only adds.
 */
object Vault {
    /** Only these settings go into the file. The API key and the pairing are kept elsewhere and are never read here. */
    private val UI = setOf("style", "accent", "mode", "autoplay", "q_wifi", "q_mobile", "dl_wifi", "fade", "sponsor", "dislikes", "disliked", "mix", "sort:downloads", "sort:downloaded", "sort:download groups", "sort:library")
    private val EQ = setOf("current", "custom")
    private const val MOST = 100_000_000
    private val DEVICE = Regex("[0-9a-f]{16}")
    private val UUID = Regex("[0-9a-f]{8}-[0-9a-f-]{27}")

    class Damaged : IOException("This file is damaged or is not a backup of Sonora. Nothing was changed.")

    fun name() = "Sonora-backup-${LocalDate.now()}.sonora"

    fun write(db: Db, ui: Settings, eq: Settings, device: String, version: String): ByteArray {
        val o = db.sql.transaction {
            val tracks = db.tracks().associateBy { it.key }
            fun song(k: String) = (tracks[k] ?: Song(k, "", "", "", 0, null)).toJson()
            JSONObject().put("sonora", 1).put("version", version).put("at", Clock.now())
                .put("playlists", JSONArray(db.playlists().map { p ->
                    val from = db.origins(p.uid)
                    JSONObject().put("uid", p.uid).put("name", p.name).put("note", db.extra("c:${p.uid}") ?: "").put("seen", db.extra("n:${p.uid}") ?: "")
                        .put("songs", JSONArray(p.keys.map(::song))).put("from", JSONArray(from.map { (k, w) -> JSONObject().put("k", k).put("t", w.title).put("a", w.artist).put("ms", w.durationMs) }))
                }))
                .put("liked", JSONArray(db.sql.rows("SELECT song, at FROM liked") { it.str(0) to it.long(1) }.map { (k, at) -> song(k).put("at", at) }))
                .put("saved", JSONArray(db.sql.rows("SELECT id, params, title, sub, art, round, at FROM saved") {
                    JSONObject().put("id", it.str(0)).put("params", it.strOrNull(1) ?: "").put("title", it.str(2)).put("sub", it.str(3)).put("art", it.strOrNull(4) ?: "").put("round", it.int(5)).put("at", it.long(6)) }))
                .put("notes", JSONObject().also { n -> for (k in listOf("t", "e", "b")) db.extras(k).forEach { (key, v) -> n.put("$k:$key", v) } })
                .put("plays", JSONArray((db.sql.rows("SELECT song, count, last FROM plays") { listOf(device, it.str(0), it.long(1), it.long(2)) } + db.sql.rows("SELECT dev, song, count, last FROM plays_other") { listOf(it.str(0), it.str(1), it.long(2), it.long(3)) })
                    .map { (d, k, n, last) -> song("$k").put("d", d).put("n", n).put("last", last) }))
                .put("heard", JSONArray(db.sql.rows("SELECT dev, song, month, plays, ms FROM heard") { listOf(it.str(0).ifEmpty { device }, it.str(1), it.str(2), it.long(3), it.long(4)) }.map { (d, k, m, n, ms) -> song("$k").put("d", d).put("m", m).put("n", n).put("t2", ms) }))
        }
        fun pick(s: Settings, names: Set<String>) = JSONObject().also { j -> names.forEach { k -> s[k]?.let { j.put(k, it) } } }
        o.put("ui", pick(ui, UI)).put("eq", pick(eq, EQ))
        return ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(o.toString().toByteArray()) } }.toByteArray()
    }

    /** What a file holds. Reading it changes nothing. */
    class Content(internal val o: JSONObject) {
        internal fun list(k: String) = o.optJSONArray(k)?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
        val at = o.optLong("at")
        val playlists = list("playlists").size
        val songs = list("playlists").sumOf { it.getJSONArray("songs").length() }
        val liked = list("liked").size
    }

    fun read(file: ByteArray): Content = try {
        val out = ByteArrayOutputStream(); val b = ByteArray(65536)
        // The end of the file holds the check sum of all of it, so it has to be read to the end.
        GZIPInputStream(ByteArrayInputStream(file)).use { z -> while (true) { val n = z.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > MOST) throw Damaged() } }
        val o = JSONObject(out.toString("UTF-8"))
        if (o.getInt("sonora") < 1) throw Damaged()
        // Everything is taken apart once now, so nothing can fail halfway.
        Content(o).also { c ->
            c.list("playlists").forEach { p -> p.getString("name"); p.getString("uid"); p.getJSONArray("songs").let { a -> repeat(a.length()) { a.getJSONObject(it).getString("k") } } }
            c.list("liked").forEach { it.getString("k"); it.getLong("at") }
            c.list("saved").forEach { it.getString("id"); it.getString("title"); it.getLong("at") }
            c.list("plays").forEach { it.getString("k"); it.getString("d"); it.getLong("n"); it.getLong("last") }
            c.list("heard").forEach { it.getString("k"); it.getString("d"); it.getString("m"); it.getLong("n"); it.getLong("t2") }
        }
    } catch (e: Exception) { throw e as? Damaged ?: Damaged() }

    class Done(val playlists: Int, val songs: Int, val liked: Int, val files: Int)

    /**
     * Adds what is missing. A playlist that is here already, by its id or its name, only gets the songs it lacks.
     * `exists` tells whether a music file that is no online song is on this device.
     */
    fun restore(db: Db, c: Content, device: String, exists: (String) -> Boolean): Done = db.sql.transaction {
        val sql = db.sql
        var made = 0; var added = 0; var liked = 0; var files = 0
        val known = db.tracks().map { it.key }.toHashSet()
        // Two lists of the same name in the file stay two. Only a list that was here before and is not in the file itself can be the same by its name.
        val before = db.playlists().toMutableList(); val inside = c.list("playlists").map { it.getString("uid") }.toSet()
        /** The key of a song that can be used here. */
        fun take(o: JSONObject): String? {
            val k = o.getString("k")
            if (!k.startsWith("yt:")) return if (exists(k)) k else { files++; null }
            val s = songOf(o)
            if (s != null && known.add(k)) db.saveTracks(listOf(s.copy(artist = s.artist.ifBlank { "Unknown artist" }, album = s.album.ifBlank { "YouTube" })))
            return k.takeIf { it in known }
        }
        for (p in c.list("playlists")) {
            val uid = p.getString("uid").takeIf { UUID.matches(it) }; val name = p.getString("name").take(300).ifBlank { "Playlist" }
            val keys = p.getJSONArray("songs").let { a -> List(a.length()) { a.getJSONObject(it) } }.mapNotNull(::take).distinct()
            val here = before.firstOrNull { it.uid == uid } ?: before.firstOrNull { it.name == name && it.uid !in inside }
            before.remove(here)
            val id = here?.id ?: db.createPlaylist(name).also { id -> made++; if (uid != null) sql.exec("UPDATE playlist SET uid=? WHERE id=?", uid, id) }
            val fresh = keys - here?.keys.orEmpty().toSet()
            if (fresh.isNotEmpty()) db.setItems(id, here?.keys.orEmpty() + fresh)
            added += fresh.size
            val own = db.uid(id) ?: continue
            if (here == null) for (n in listOf("note" to "c", "seen" to "n")) p.optString(n.first).takeIf { it.isNotEmpty() && it.length < 400_000 }?.let { db.setExtra("${n.second}:$own", it) }
            p.optJSONArray("from")?.let { a -> val was = db.origins(own); repeat(a.length()) { i -> a.getJSONObject(i).let { if (it.getString("k") !in was) db.origin(own, it.getString("k"), Wanted(it.optString("t"), it.optString("a"), it.optLong("ms"))) } } }
        }
        val likes = db.liked().toHashSet()
        for (l in c.list("liked")) { val k = take(l) ?: continue; if (likes.add(k)) { sql.exec("INSERT OR IGNORE INTO liked VALUES(?,?)", k, l.getLong("at")); liked++ } }
        for (s in c.list("saved")) if (Music.keepable(Ref(s.getString("id"))))
            sql.exec("INSERT OR IGNORE INTO saved VALUES(?,?,?,?,?,?,?)", s.getString("id"), s.optString("params").ifEmpty { null }, s.getString("title"), s.optString("sub"), s.optString("art").takeIf { it.startsWith("https://") }, if (s.optInt("round") == 1) 1 else 0, s.getLong("at"))
        c.o.optJSONObject("notes")?.let { n -> n.keys().forEach { k -> if (Regex("[teb]:yt:[A-Za-z0-9_-]{11}").matches(k) && db.extra(k) == null) db.setExtra(k, n.getString(k)) } }
        // Counts belong to the device they were made on. The larger one is the newer one, so nothing is counted twice.
        for (p in c.list("plays")) {
            val d = p.getString("d"); val k = p.getString("k"); if (!DEVICE.matches(d) || take(p) == null) continue
            if (d == device) { sql.exec("INSERT OR IGNORE INTO plays VALUES(?,0,0)", k); sql.exec("UPDATE plays SET count=MAX(count,?), last=MAX(last,?) WHERE song=?", p.getLong("n"), p.getLong("last"), k) }
            else { sql.exec("INSERT OR IGNORE INTO plays_other VALUES(?,?,0,0)", d, k); sql.exec("UPDATE plays_other SET count=MAX(count,?), last=MAX(last,?) WHERE dev=? AND song=?", p.getLong("n"), p.getLong("last"), d, k) }
        }
        for (h in c.list("heard")) {
            val d = h.getString("d"); val k = h.getString("k"); if (!DEVICE.matches(d) || take(h) == null) continue
            db.heardAtLeast(if (d == device) "" else d, Recap.unpack(k, "${h.getString("m")}:${h.getLong("n")}:${h.getLong("t2")}"))
        }
        Done(made, added, liked, files)
    }

    /** Settings of the file take the place of the ones here. */
    fun settings(c: Content, ui: Settings, eq: Settings) {
        for ((name, s, allowed) in listOf(Triple("ui", ui, UI), Triple("eq", eq, EQ))) c.o.optJSONObject(name)?.let { j -> allowed.forEach { k -> if (j.has(k)) s[k] = j.getString(k).take(200_000) } }
    }
}
