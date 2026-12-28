package app.sonora.player

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One synced fact, such as a playlist, a song in a playlist, or a like. `data` is null once deleted. */
data class Entry(val id: String, val data: String?, val at: Long, val seq: Long = 0)

private const val PAGE = 1000

interface Remote {
    /** Stores newer entries and returns what the server holds now for each of them. */
    fun push(entries: List<Entry>): List<Entry>
    /** Entries with a higher seq, lowest first. */
    fun pull(after: Long, limit: Int): List<Entry>
}

/**
 * Keeps a mirror of every synced fact beside the real tables. Local edits are found by comparing the two, so no
 * screen can forget to report one. The newest edit of each fact wins, on every device alike.
 *
 * Facts: `l:` playlist, `i:` song in a playlist, `o:` order of a playlist, `k:` liked song, `p:` play count of one
 * device and what was heard in which month, `r:` what one device was last playing, `s:` a saved artist, album, podcast or playlist. Notes from the
 * `extra` table: `c:` pin, cover and source of a playlist, `n:` songs seen in that source, `t:` trim, `e:` equalizer
 * and `b:` place of a song.
 */
class SyncEngine(private val db: Db, val device: String, private val now: () -> Long = System::currentTimeMillis) {
    private val sql get() = db.sql
    private fun text(q: String, vararg a: String): String? = sql.rows(q, *a) { it.strOrNull(0) }.firstOrNull()
    private fun meta(k: String) = text("SELECT v FROM syncmeta WHERE k=?", k)
    private fun meta(k: String, v: String) = sql.exec("INSERT OR REPLACE INTO syncmeta VALUES(?,?)", k, v)

    /** Starts over for a different account, so one person's deletions never reach another's. Playlists stay. */
    @Synchronized fun account(user: String) = sql.transaction {
        if (meta("user") == user) return@transaction
        forgetAccount()
        meta("user", user)
        meta("fresh", "1")
    }

    @Synchronized fun forgetAccount() = sql.transaction { sql.exec("DELETE FROM sync"); sql.exec("DELETE FROM syncmeta"); sql.exec("DELETE FROM seen") }

    val user get() = meta("user")

    /**
     * Turns to another PC of the same person, such as the same machine started with Windows instead of Linux. The facts
     * stay, with their times; only what this PC does not have yet counts as unsent. So the phone carries edits from one
     * PC to the other, and the newest edit wins there too.
     */
    @Synchronized fun visit(hub: String): Unit = sql.transaction {
        val old = meta("user")
        if (old == hub) return@transaction
        if (old == null) return@transaction account(hub)
        recordInside()
        sql.exec("DELETE FROM seen WHERE hub=?", old)
        sql.exec("INSERT INTO seen SELECT ?, id, at FROM sync WHERE dirty=0", old)
        meta("cursor:$old", "$cursor")
        meta("user", hub)
        meta("cursor", meta("cursor:$hub") ?: "0")
        unsent(hub)
    }
    private fun unsent(hub: String) = sql.exec("UPDATE sync SET dirty = CASE WHEN EXISTS(SELECT 1 FROM seen WHERE hub=? AND seen.id=sync.id AND seen.at=sync.at) THEN 0 ELSE 1 END", hub)

    /** The PC lost what it knew. Everything is offered to it again. */
    @Synchronized fun restart() = sql.transaction { val hub = meta("user") ?: return@transaction; recordInside(); sql.exec("DELETE FROM seen WHERE hub=?", hub); meta("cursor", "0"); unsent(hub) }

    /** Forgets one PC. `next` is another one that stays. */
    @Synchronized fun forget(hub: String, next: String?) = sql.transaction {
        if (next == null) return@transaction forgetAccount()
        if (meta("user") == hub) visit(next)
        sql.exec("DELETE FROM seen WHERE hub=?", hub)
        sql.exec("DELETE FROM syncmeta WHERE k=?", "cursor:$hub")
    }

    private fun songJson(s: Song) = JSONObject().put("title", s.title.take(300)).put("artist", s.artist.take(300)).put("ms", s.durationMs).put("art", s.art?.take(500) ?: "")

    /** Remembers what is playing here, so another device can carry on with it. Only online songs can. */
    fun playing(name: String, songs: List<Song>, index: Int, position: Long) {
        val current = songs.getOrNull(index)?.takeIf { it.online } ?: return
        val near = songs.subList((index - 10).coerceAtLeast(0), (index + 40).coerceAtMost(songs.size)).filter { it.online }
        val o = JSONObject().put("name", name.take(60)).put("index", near.indexOf(current)).put("pos", position).put("at", now())
            .put("songs", JSONArray(near.map { songJson(it).put("key", it.key) }))
        sql.exec("INSERT OR REPLACE INTO resume VALUES(?,?)", device, o.toString())
    }

    /** What the other device was playing, if that is newer than anything played here. */
    fun resume(): Resume? {
        val all = sql.rows("SELECT dev, data FROM resume") { it.str(0) to it.str(1) }.mapNotNull { (dev, data) ->
            runCatching {
                val o = JSONObject(data)
                val a = o.getJSONArray("songs")
                val songs = List(a.length()) { i -> a.getJSONObject(i).let { Song(it.getString("key"), it.getString("title"), it.optString("artist"), "YouTube", it.optLong("ms"), https(it)) } }.filter { Song.valid(it.key) }
                Resume(dev, o.getString("name"), songs, o.getInt("index").coerceIn(songs.indices), o.getLong("pos"), o.getLong("at"))
            }.getOrNull()
        }
        return all.maxByOrNull { it.at }?.takeIf { it.device != device }
    }

    private fun https(o: JSONObject) = o.optString("art").takeIf { it.startsWith("https://") }

    /** Writes local edits into the mirror. Works offline. */
    fun record() = sql.transaction { recordInside() }

    private fun recordInside() {
        if (meta("user") == null) return
        // After pairing, what the other side already holds beats what happened to be on this device.
        val fresh = meta("fresh") == "1"
        sql.rows("SELECT id FROM playlist WHERE uid IS NULL") { it.long(0) }.forEach { sql.exec("UPDATE playlist SET uid=? WHERE id=?", UUID.randomUUID().toString(), it) }

        class Seen(val data: String?, val at: Long)
        val mirror = HashMap<String, Seen>()
        sql.rows("SELECT id, data, at FROM sync") { mirror[it.str(0)] = Seen(it.strOrNull(1), it.long(2)) }
        fun write(id: String, data: String?) {
            val at = if (fresh) 1L else maxOf(now(), (mirror[id]?.at ?: 0) + 1)
            sql.exec("INSERT OR REPLACE INTO sync(id,data,at,dirty) VALUES(?,?,?,1)", id, data, at)
            mirror[id] = Seen(data, at)
        }
        val alive = HashSet<String>()
        fun put(id: String, field: String, value: Any, extra: () -> JSONObject) {
            alive += id
            val old = mirror[id]?.data
            if (old == null || JSONObject(old).opt(field)?.toString() != value.toString()) write(id, extra().put(field, value).toString())
        }
        val tracks = db.tracks().associateBy { it.key }
        val lists = sql.rows("SELECT uid, name FROM playlist") { it.str(0) to it.str(1).take(300) }
        lists.forEach { (uid, name) -> put("l:$uid", "name", name) { JSONObject() } }
        val order = HashMap<String, MutableList<String>>()
        sql.rows("SELECT p.uid, i.song, i.pos FROM item i JOIN playlist p ON p.id=i.playlist_id WHERE i.song LIKE 'yt:%' ORDER BY i.pos, i.song") { Triple(it.str(0), it.str(1), it.long(2)) }.forEach { (uid, key, pos) ->
            val s = tracks[key] ?: return@forEach
            val id = "i:$uid:$key"
            alive += id
            order.getOrPut(uid) { mutableListOf() } += key
            if (mirror[id]?.data == null) write(id, songJson(s).put("pos", pos).toString())
        }
        sql.rows("SELECT song, at FROM liked WHERE song LIKE 'yt:%'") { it.str(0) to it.long(1) }.forEach { (key, at) ->
            tracks[key]?.let { s -> put("k:$key", "at", at) { songJson(s) } }
        }
        class Kept(val id: String, val at: Long, val rest: JSONObject)
        sql.rows("SELECT id, at, params, title, sub, art, round FROM saved") {
            Kept(it.str(0), it.long(1), JSONObject().put("params", it.strOrNull(2) ?: "").put("title", it.str(3).take(300)).put("sub", it.str(4).take(300)).put("art", it.strOrNull(5)?.take(500) ?: "").put("round", it.long(6)))
        }.forEach { k -> put("s:${k.id}", "at", k.at) { k.rest } }
        sql.rows("SELECT id, data FROM extra") { it.str(0) to it.str(1) }.forEach { (id, data) -> if (note.matches(id) && data.length < 400_000) put(id, "v", data) { JSONObject() } }
        // A deleted playlist goes out before its songs, so the other side can still keep all of it under "Recently deleted".
        for ((id, e) in mirror.toList().sortedBy { if (it.first[0] == 'l') 0 else 1 }) {
            if (e.data == null || id in alive || id[0] !in "likscnteb") continue
            // The same for the notes of a playlist that has not arrived yet.
            if (id[0] in "cn" && "l:" + id.drop(2) !in mirror) continue
            // A song whose playlist has not arrived yet is not a deletion.
            if (id.startsWith("i:") && "l:" + id.split(':', limit = 3)[1] !in mirror) continue
            write(id, null)
        }
        // The order of a playlist is one fact, so two devices that both reorder it never end up with a mixture.
        val facts = HashMap<String, MutableList<Pair<String, Long>>>()
        for ((id, e) in mirror) if (id.startsWith("i:") && e.data != null) id.split(':', limit = 3).let { facts.getOrPut(it[1]) { mutableListOf() } += it[2] to JSONObject(e.data).getLong("pos") }
        for ((uid, keys) in order) if (sorted(facts[uid].orEmpty(), mirror["o:$uid"]?.data) != keys) write("o:$uid", JSONObject().put("keys", keys.joinToString(" ")).toString())

        val counts = sql.rows("SELECT song, count, last FROM plays WHERE song LIKE 'yt:%'") { it.str(0) to (it.long(1) to it.long(2)) }.toMap()
        val months = sql.rows("SELECT month, song, plays, ms FROM heard WHERE dev='' AND song LIKE 'yt:%'") { Heard(it.str(0), it.str(1), it.int(2), it.long(3)) }.groupBy { it.song }
        // The months go along with the count, so older versions on the other side simply pass them on.
        (counts.keys + months.keys).forEach { key ->
            val s = tracks[key] ?: return@forEach
            val (count, last) = counts[key] ?: (0L to 0L)
            val heard = months[key]?.let(Recap::pack).orEmpty()
            val old = mirror["p:$device:$key"]?.data?.let(::JSONObject)
            if (old == null || old.optLong("count") != count || old.optString("m") != heard) write("p:$device:$key", songJson(s).put("last", last).put("count", count).apply { if (heard.isNotEmpty()) put("m", heard) }.toString())
        }
        text("SELECT data FROM resume WHERE dev=?", device)?.let { if (mirror["r:$device"]?.data != it) write("r:$device", it) }
        if (fresh) meta("fresh", "0")
    }

    /** Songs named in the order fact come first, in that order; songs added since then follow. */
    private fun sorted(items: List<Pair<String, Long>>, order: String?): List<String> {
        val at = order?.let { JSONObject(it).getString("keys").split(' ').withIndex().associate { (i, k) -> k to i } }.orEmpty()
        return items.sortedWith(compareBy({ at[it.first] ?: Int.MAX_VALUE }, { it.second }, { it.first })).map { it.first }
    }

    /** Puts the online songs of a playlist in the agreed order. Files that exist only here keep their places. */
    private fun arrange(uid: String) {
        val list = text("SELECT id FROM playlist WHERE uid=?", uid) ?: return
        val facts = sql.rows("SELECT id, data FROM sync WHERE data IS NOT NULL AND id LIKE ?", "i:$uid:%") { it.str(0).split(':', limit = 3)[2] to JSONObject(it.str(1)).getLong("pos") }
        val now = sql.rows("SELECT song, pos FROM item WHERE playlist_id=? ORDER BY pos, song", list) { it.str(0) to it.long(1) }
        val here = now.map { it.first }.toSet()
        val wanted = sorted(facts, text("SELECT data FROM sync WHERE id=?", "o:$uid")).filter { it in here }
        val moved = wanted.toSet()
        val next = wanted.iterator()
        now.map { (song, _) -> if (song in moved) next.next() else song }.forEachIndexed { i, song -> sql.exec("UPDATE item SET pos=? WHERE playlist_id=? AND song=? AND pos<>?", i, list, song, i) }
    }

    private val uuid = "[0-9a-f]{8}-[0-9a-f-]{27}"
    private val key = "yt:[A-Za-z0-9_-]{11}"
    private val page = "(UC|MPREb_|MPSP|VL)[A-Za-z0-9_-]{2,150}"
    private val note = Regex("[cn]:$uuid|[teb]:$key")
    private val shape = Regex("l:$uuid|i:$uuid:$key|o:$uuid|k:$key|p:[0-9a-f]{16}:$key|r:[0-9a-f]{16}|s:$page|${note.pattern}")
    private val keys = Regex("$key( $key)*")

    /** Anything malformed from the other side is ignored, so it can never damage the library. */
    private fun valid(e: Entry): Boolean {
        if (!shape.matches(e.id) || e.at <= 0) return false
        val o = runCatching { JSONObject(e.data ?: return true) }.getOrNull() ?: return false
        return when (e.id[0]) {
            'l' -> o.opt("name") is String
            'i' -> o.opt("pos") is Number && o.opt("title") is String
            'o' -> (o.opt("keys") as? String)?.let { it.length < 200_000 && keys.matches(it) } == true
            'p' -> o.opt("count") is Number && o.opt("last") is Number && o.opt("title") is String
            'r' -> o.opt("name") is String && o.opt("songs") is JSONArray
            'c', 'n', 't', 'e', 'b' -> (o.opt("v") as? String)?.let { it.length < 400_000 } == true
            else -> o.opt("at") is Number && o.opt("title") is String
        }
    }

    private fun store(e: Entry) = sql.exec("INSERT OR REPLACE INTO sync(id,data,at,dirty) VALUES(?,?,?,0)", e.id, e.data, e.at)

    private fun apply(changed: List<Entry>) {
        fun keepTrack(key: String, o: JSONObject) = sql.exec("INSERT OR IGNORE INTO track VALUES(?,?,?,?,?,?)", key, o.getString("title"), o.optString("artist"), "YouTube", o.optLong("ms"), https(o))
        val touched = LinkedHashSet<String>()
        fun item(id: String, data: String?) {
            val (_, uid, key) = id.split(':', limit = 3)
            val list = text("SELECT id FROM playlist WHERE uid=?", uid) ?: return
            touched += uid
            if (data == null) return sql.exec("DELETE FROM item WHERE playlist_id=? AND song=?", list, key)
            val o = JSONObject(data)
            keepTrack(key, o)
            sql.exec("INSERT OR IGNORE INTO item VALUES(?,?,?)", list, key, o.getLong("pos"))
        }
        for (e in changed.sortedBy { if (it.id[0] == 'l') 0 else 1 }) when (e.id[0]) {
            'l' -> {
                val uid = e.id.drop(2)
                if (e.data == null) text("SELECT id FROM playlist WHERE uid=?", uid)?.let { db.deletePlaylist(it.toLong()) } else {
                    val name = JSONObject(e.data).getString("name")
                    if (text("SELECT id FROM playlist WHERE uid=?", uid) != null) sql.exec("UPDATE playlist SET name=? WHERE uid=?", name, uid) else {
                        sql.exec("INSERT INTO playlist(name,uid) VALUES(?,?)", name, uid)
                        sql.rows("SELECT id, data FROM sync WHERE data IS NOT NULL AND id LIKE ?", "i:$uid:%") { it.str(0) to it.str(1) }.forEach { (id, data) -> item(id, data) }
                    }
                }
            }
            'i' -> item(e.id, e.data)
            'o' -> touched += e.id.drop(2)
            'k' -> {
                val key = e.id.drop(2)
                if (e.data == null) sql.exec("DELETE FROM liked WHERE song=?", key) else {
                    val o = JSONObject(e.data)
                    keepTrack(key, o)
                    sql.exec("INSERT OR REPLACE INTO liked VALUES(?,?)", key, o.getLong("at"))
                }
            }
            'p' -> if (e.data != null) {
                val (_, dev, key) = e.id.split(':', limit = 3)
                val o = JSONObject(e.data)
                keepTrack(key, o)
                db.heardAtLeast(if (dev == device) "" else dev, Recap.unpack(key, o.optString("m")))
                if (dev != device) sql.exec("INSERT OR REPLACE INTO plays_other VALUES(?,?,?,?)", dev, key, o.getLong("count"), o.getLong("last")) else {
                    // This device's own history, back after a reinstall.
                    sql.exec("INSERT OR IGNORE INTO plays VALUES(?,0,0)", key)
                    sql.exec("UPDATE plays SET count=MAX(count,?), last=MAX(last,?) WHERE song=?", o.getLong("count"), o.getLong("last"), key)
                }
            }
            's' -> {
                val id = e.id.drop(2)
                if (e.data == null) sql.exec("DELETE FROM saved WHERE id=?", id) else {
                    val o = JSONObject(e.data)
                    sql.exec("INSERT OR REPLACE INTO saved VALUES(?,?,?,?,?,?,?)", id, o.optString("params").ifEmpty { null }, o.getString("title"), o.optString("sub"), https(o), if (o.optLong("round") == 1L) 1 else 0, o.getLong("at"))
                }
            }
            'c', 'n', 't', 'e', 'b' -> db.setExtra(e.id, e.data?.let { JSONObject(it).getString("v") })
            'r' -> if (e.data != null && e.id.drop(2) != device) sql.exec("INSERT OR REPLACE INTO resume VALUES(?,?)", e.id.drop(2), e.data)
        }
        touched.forEach(::arrange)
    }

    private fun at(id: String) = text("SELECT at FROM sync WHERE id=?", id)?.toLong()

    /** True while an edit made here has not reached the other side. */
    fun waiting() = text("SELECT COUNT(*) FROM sync WHERE dirty=1") != "0"
    val cursor get() = meta("cursor")?.toLong() ?: 0

    /** Sends local edits, then takes in everyone else's. Returns true when something here changed. */
    @Synchronized fun sync(remote: Remote, hub: String? = null): Boolean {
        // Never send one PC what was counted for another.
        if (hub != null && meta("user") != hub) throw java.io.IOException("Now with another PC")
        record()
        var touched = false
        while (true) {
            val out = sql.rows("SELECT id, data, at FROM sync WHERE dirty=1 LIMIT 200") { Entry(it.str(0), it.strOrNull(1), it.long(2)) }
            if (out.isEmpty()) break
            val sent = out.associateBy { it.id }
            val stored = remote.push(out).filter { it.id in sent && valid(it) }
            if (stored.size < out.size) throw java.io.IOException("Server did not confirm every change")
            sql.transaction {
                recordInside()
                // Skip facts edited again while the request was on its way; they go out in the next round.
                val settled = stored.filter { at(it.id) == sent.getValue(it.id).at }
                settled.forEach(::store)
                val lost = settled.filter { r -> val mine = sent.getValue(r.id); r.at != mine.at && r.at > minOf(mine.at, now()) || (r.data == null) != (mine.data == null) || r.data != null && !JSONObject(r.data).similarTo(JSONObject(mine.data!!)) }
                if (lost.isNotEmpty()) { apply(lost); touched = true }
            }
        }
        while (true) {
            // Ask the server before opening the transaction, so a slow network never blocks the app.
            val page = remote.pull(cursor, PAGE)
            sql.transaction {
                recordInside()
                val news = page.filter { valid(it) && it.at >= (at(it.id) ?: 0) }
                // Our own edits come back too; only real news may touch the screens.
                val changed = news.filter { e -> text("SELECT data FROM sync WHERE id=?", e.id) != e.data || at(e.id) == null }
                news.forEach(::store)
                if (changed.isNotEmpty()) { apply(changed); touched = true }
                if (page.isNotEmpty()) meta("cursor", page.last().seq.toString())
            }
            if (page.size < PAGE) return touched
        }
    }

    private fun JSONObject.similarTo(o: JSONObject) = keys().asSequence().toSet() == o.keys().asSequence().toSet() && keys().asSequence().all { opt(it).toString() == o.opt(it).toString() }
}
