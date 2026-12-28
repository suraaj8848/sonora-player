package app.sonora.player

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One result row. Column numbers start at 0. */
interface Row {
    fun str(i: Int): String
    fun strOrNull(i: Int): String?
    fun long(i: Int): Long
    fun int(i: Int): Int = long(i).toInt()
}

/** The small part of SQLite both apps need. Each platform supplies one. */
interface Sql {
    fun exec(sql: String, vararg args: Any?)
    fun <T> rows(sql: String, vararg args: String, read: (Row) -> T): List<T>
    /** All or nothing. May be nested. */
    fun <T> transaction(block: () -> T): T
    fun close()
}

/** Small stored values. Null removes one. */
interface Settings {
    operator fun get(k: String): String?
    operator fun set(k: String, v: String?)
    fun int(k: String, d: Int) = get(k)?.toIntOrNull() ?: d
    fun long(k: String, d: Long) = get(k)?.toLongOrNull() ?: d
    fun on(k: String, d: Boolean) = get(k)?.toBooleanStrictOrNull() ?: d
}

private val VIDEO_ID = Regex("yt:[A-Za-z0-9_-]{11}")

/** `key` is "yt:" plus a video id for online songs. Anything else is a file that belongs to this device only. */
data class Song(
    val key: String, val title: String, val artist: String, val album: String, val durationMs: Long,
    val art: String?, val downloaded: Boolean = false,
) {
    val online get() = key.startsWith("yt:")
    val id get() = key.removePrefix("yt:")
    val link get() = "https://music.youtube.com/watch?v=$id"
    companion object { fun valid(key: String) = VIDEO_ID.matches(key) }
}

/** `added` says when each song of `here` came to this device. */
class Catalog(val here: List<Song>, val byKey: Map<String, Song>, val added: Map<String, Long> = emptyMap())

object Library {
    /** Songs on this device plus every online song the user has kept. Downloads keep their online key. */
    fun load(): Catalog {
        val db = Db.get()
        val downloads = db.downloads().filter { it.state == Download.DONE }.associateBy { it.key }
        val tracks = db.tracks().map { it.copy(downloaded = it.key in downloads) }
        val files = downloads.values.mapNotNull { d -> d.uri?.let(Platform::fileKey) }.toSet()
        val local = Platform.scan().filter { it.key !in files }
        val all = (local + tracks.filter { it.downloaded }).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        val dates = db.downloadDates()
        return Catalog(all, (local + tracks).associateBy { it.key }, all.associate { it.key to (dates[it.key] ?: Platform.added(it.key)) })
    }
}

data class WantedRow(val id: Long, val playlist: Long, val pos: Int, val song: Wanted, val download: Boolean)

/** An artist, album, podcast or someone else's playlist that the user keeps in the library. */
data class Saved(val page: Ref, val title: String, val sub: String, val art: String?, val round: Boolean)

/** `art` is a picture the user chose: an address, or the picture itself as a data address. `source` is the page it was imported from. */
data class Playlist(val id: Long, val name: String, val keys: List<String>, val uid: String = "", val pinned: Boolean = false, val art: String? = null, val source: String? = null,
    /** The Spotify page or the mix it was made from. A mix is "<list> <song>". */
    val spotify: String? = null, val mix: String? = null)

/** How often a song was played in one month, and for how long. */
data class Heard(val month: String, val song: String, val plays: Int, val ms: Long)

/** Something the user asked to download: a playlist, liked songs, an online page or one song. Several may hold the same song. */
data class Batch(val id: String, val name: String, val paused: Boolean, val auto: Boolean, val at: Long, val keys: List<String>, val coming: Int = 0) {
    val single get() = id.startsWith("s:")
}

/** A deleted playlist that can still be brought back. */
data class Deleted(val id: Long, val name: String, val songs: Int, val at: Long)

data class Download(val key: String, val state: Int, val progress: Int, val uri: String?, val error: String?, val size: Long = 0) {
    companion object { const val QUEUED = 0; const val DONE = 1; const val FAILED = 2 }
}

/** What another device was last playing. */
data class Resume(val device: String, val name: String, val songs: List<Song>, val index: Int, val position: Long, val at: Long)

class Db(val sql: Sql) {
    private fun <T> rows(q: String, vararg args: String, read: (Row) -> T) = sql.rows(q, *args, read = read)
    private fun run(q: String, vararg args: Any?) = sql.exec(q, *args)

    /** Everything played on any paired device. */
    private val allPlays = "(SELECT song, count, last FROM plays UNION ALL SELECT song, count, last FROM plays_other)"

    fun liked() = rows("SELECT song FROM liked ORDER BY at DESC") { it.str(0) }
    fun mostPlayed() = rows("SELECT song FROM $allPlays GROUP BY song ORDER BY SUM(count) DESC, MAX(last) DESC LIMIT 100") { it.str(0) }
    fun recent() = rows("SELECT song FROM $allPlays GROUP BY song ORDER BY MAX(last) DESC LIMIT 100") { it.str(0) }
    private fun track(r: Row) = Song(r.str(0), r.str(1), r.str(2), r.str(3), r.long(4), r.strOrNull(5))
    fun tracks() = rows("SELECT song, title, artist, album, duration, art FROM track", read = ::track)
    fun track(key: String) = rows("SELECT song, title, artist, album, duration, art FROM track WHERE song=?", key, read = ::track).firstOrNull()

    fun saveTracks(songs: List<Song>) = sql.transaction {
        songs.filter { it.online }.forEach { run("INSERT OR REPLACE INTO track VALUES(?,?,?,?,?,?)", it.key, it.title, it.artist, it.album, it.durationMs, it.art) }
    }

    /** Forgets old online songs that nothing points to any more, such as the end of a radio from last week. */
    fun tidy(queue: Collection<String>) = sql.transaction {
        val unused = rows("SELECT song FROM track WHERE rowid < (SELECT MAX(rowid) FROM track) - $SPARE AND song NOT IN (SELECT song FROM item UNION SELECT song FROM liked UNION SELECT song FROM $allPlays UNION SELECT song FROM heard UNION SELECT song FROM download UNION SELECT song FROM jobsong)") { it.str(0) }
        (unused - queue.toSet()).forEach { run("DELETE FROM track WHERE song=?", it) }
    }

    fun playlists(): List<Playlist> {
        val items = rows("SELECT playlist_id, song FROM item ORDER BY pos, song") { it.long(0) to it.str(1) }.groupBy({ it.first }, { it.second })
        val notes = extras("c")
        return rows("SELECT id, name, uid FROM playlist ORDER BY name COLLATE NOCASE") { r ->
            val o = notes[r.strOrNull(2)]?.let { runCatching { JSONObject(it) }.getOrNull() }
            Playlist(r.long(0), r.str(1), items[r.long(0)].orEmpty(), r.strOrNull(2).orEmpty(), o?.optBoolean("pin") == true, o?.optString("art")?.ifEmpty { null }, o?.optString("src")?.ifEmpty { null }, o?.optString("sp")?.ifEmpty { null }, o?.optString("mix")?.ifEmpty { null })
        }.sortedBy { !it.pinned }
    }

    // ---- Small notes about a song or playlist, which sync like everything else. See SyncEngine.

    fun extra(id: String) = rows("SELECT data FROM extra WHERE id=?", id) { it.str(0) }.firstOrNull()
    /** Every note of one kind, by what it is about. */
    fun extras(kind: String) = rows("SELECT id, data FROM extra WHERE id LIKE ?", "$kind:%") { it.str(0).drop(2) to it.str(1) }.toMap()
    fun setExtra(id: String, data: String?) = if (data == null) run("DELETE FROM extra WHERE id=?", id) else run("INSERT OR REPLACE INTO extra VALUES(?,?)", id, data)

    /** Changes one thing about a playlist: `pin`, `art`, `src`, `sp` or `mix`. */
    fun note(playlist: Long, name: String, value: Any?) = sql.transaction {
        val uid = rows("SELECT uid FROM playlist WHERE id=?", playlist.toString()) { it.strOrNull(0) }.firstOrNull() ?: return@transaction
        val o = extra("c:$uid")?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        if (value == null || value == false) o.remove(name) else o.put(name, value)
        setExtra("c:$uid", if (o.length() == 0) null else o.toString())
    }

    fun setLiked(song: String, on: Boolean) =
        if (on) run("INSERT OR IGNORE INTO liked VALUES(?,?)", song, Clock.now()) else run("DELETE FROM liked WHERE song=?", song)

    fun countPlay(song: String) = sql.transaction {
        run("INSERT OR IGNORE INTO plays VALUES(?,0,0)", song)
        run("UPDATE plays SET count=count+1, last=? WHERE song=?", Clock.now(), song)
    }

    /** `song` was heard on this device for `ms`, and perhaps long enough to count as played. */
    fun hear(song: String, month: String, plays: Int, ms: Long) = sql.transaction {
        run("INSERT OR IGNORE INTO heard VALUES('',?,?,0,0)", month, song)
        run("UPDATE heard SET plays=plays+?, ms=ms+? WHERE dev='' AND month=? AND song=?", plays, ms, month, song)
    }
    /** What another device says about itself, or a backup about this one. The larger number is the newer one. */
    fun heardAtLeast(dev: String, l: List<Heard>) = l.forEach { h ->
        run("INSERT OR IGNORE INTO heard VALUES(?,?,?,0,0)", dev, h.month, h.song)
        run("UPDATE heard SET plays=MAX(plays,?), ms=MAX(ms,?) WHERE dev=? AND month=? AND song=?", h.plays, h.ms, dev, h.month, h.song)
    }
    /** What was heard on any paired device. */
    fun heard() = rows("SELECT month, song, SUM(plays), SUM(ms) FROM heard GROUP BY month, song") { Heard(it.str(0), it.str(1), it.int(2), it.long(3)) }

    fun saved() = rows("SELECT id, params, title, sub, art, round FROM saved ORDER BY at DESC, id") { Saved(Ref(it.str(0), it.strOrNull(1)), it.str(2), it.str(3), it.strOrNull(4), it.int(5) == 1) }
    fun save(s: Saved) = run("INSERT OR IGNORE INTO saved VALUES(?,?,?,?,?,?,?)", s.page.id, s.page.params, s.title, s.sub, s.art, if (s.round) 1 else 0, Clock.now())
    fun unsave(id: String) = sql.transaction { run("DELETE FROM saved WHERE id=?", id); run("DELETE FROM known WHERE page=?", id) }

    fun createPlaylist(name: String): Long = sql.transaction {
        run("INSERT INTO playlist(name,uid) VALUES(?,?)", name, UUID.randomUUID().toString())
        rows("SELECT last_insert_rowid()") { it.long(0) }.first()
    }
    fun renamePlaylist(id: Long, name: String) = run("UPDATE playlist SET name=? WHERE id=?", name, id)

    /** Moves a playlist to "Recently deleted" and returns its number there. */
    fun deletePlaylist(id: Long): Long? = sql.transaction {
        val p = playlists().firstOrNull { it.id == id } ?: return@transaction null
        val tracks = tracks().associateBy { it.key }
        val batch = batches().firstOrNull { it.id == "p:$id" }
        val songs = JSONArray(p.keys.map { k -> tracks[k].let { t -> JSONObject().put("k", k).put("t", t?.title ?: "").put("a", t?.artist ?: "").put("b", t?.album ?: "").put("ms", t?.durationMs ?: 0).put("p", t?.art ?: "") } })
        val o = JSONObject().put("songs", songs).put("note", extra("c:${p.uid}") ?: "").put("seen", extra("n:${p.uid}") ?: "").put("download", batch != null).put("auto", batch?.auto == true)
            .put("from", JSONArray(origins(p.uid).map { (k, w) -> JSONObject().put("k", k).put("t", w.title).put("a", w.artist).put("ms", w.durationMs) }))
        run("INSERT INTO trash(name,data,at) VALUES(?,?,?)", p.name, o.toString(), System.currentTimeMillis())
        val number = rows("SELECT last_insert_rowid()") { it.long(0) }.first()
        run("DELETE FROM playlist WHERE id=?", id)
        run("DELETE FROM origin WHERE playlist=?", p.uid)
        setExtra("c:${p.uid}", null); setExtra("n:${p.uid}", null)
        number
    }

    /** Where a playlist came from, and which of the songs there were seen already. */
    fun setSource(playlist: Long, source: String, seen: List<String>) = sql.transaction { note(playlist, "src", source); see(playlist, seen) }
    fun see(playlist: Long, seen: List<String>) = sql.transaction {
        val uid = rows("SELECT uid FROM playlist WHERE id=?", playlist.toString()) { it.str(0) }.first()
        setExtra("n:$uid", (extra("n:$uid")?.split(' ').orEmpty() + seen.map { it.removePrefix("yt:") }).filter { it.isNotEmpty() }.distinct().takeLast(10_000).joinToString(" "))
    }
    fun seen(p: Playlist) = extra("n:${p.uid}")?.split(' ')?.toSet().orEmpty()

    fun isLiked(key: String) = rows("SELECT 1 FROM liked WHERE song=?", key) { 1 }.isNotEmpty()
    fun deleted() = rows("SELECT id, name, data, at FROM trash ORDER BY at DESC, id DESC") { Deleted(it.long(0), it.str(1), runCatching { JSONObject(it.str(2)).getJSONArray("songs").length() }.getOrDefault(0), it.long(3)) }
    fun forget(trash: Long) = run("DELETE FROM trash WHERE id=?", trash)
    fun emptyTrash(before: Long) = run("DELETE FROM trash WHERE at<?", before)

    /** Brings a deleted playlist back, with its songs, cover and download. Returns its new id. */
    fun restore(trash: Long): Long? = sql.transaction {
        val (name, o) = rows("SELECT name, data FROM trash WHERE id=?", trash.toString()) { it.str(0) to JSONObject(it.str(1)) }.firstOrNull() ?: return@transaction null
        val songs = o.getJSONArray("songs").let { a -> List(a.length()) { a.getJSONObject(it) } }
        val known = tracks().map { it.key }.toSet()
        saveTracks(songs.filter { it.getString("k") !in known }.map { Song(it.getString("k"), it.getString("t"), it.getString("a"), it.getString("b"), it.getLong("ms"), it.getString("p").ifEmpty { null }) })
        val id = createPlaylist(name)
        val uid = rows("SELECT uid FROM playlist WHERE id=?", id.toString()) { it.str(0) }.first()
        setItems(id, songs.map { it.getString("k") })
        o.getString("note").ifEmpty { null }?.let { setExtra("c:$uid", it) }
        o.getString("seen").ifEmpty { null }?.let { setExtra("n:$uid", it) }
        o.optJSONArray("from")?.let { a -> List(a.length()) { a.getJSONObject(it) } }?.forEach { origin(uid, it.getString("k"), Wanted(it.getString("t"), it.getString("a"), it.getLong("ms"))) }
        if (o.getBoolean("download")) startBatch("p:$id", name, songs.map { it.getString("k") }, o.getBoolean("auto"))
        forget(trash)
        id
    }

    /** Replaces the whole order in one transaction, so a crash cannot leave it half written. */
    fun setItems(playlist: Long, songs: List<String>) = sql.transaction {
        run("DELETE FROM item WHERE playlist_id=?", playlist)
        songs.distinct().forEachIndexed { i, s -> run("INSERT INTO item VALUES(?,?,?)", playlist, s, i) }
    }

    fun addItem(playlist: Long, song: String) =
        run("INSERT OR IGNORE INTO item SELECT id, ?, (SELECT COALESCE(MAX(pos),-1)+1 FROM item WHERE playlist_id=id) FROM playlist WHERE id=?", song, playlist)

    /** What the songs of an import were called where they came from, by the song that was found for them. Known on this device only. */
    fun origins(uid: String) = rows("SELECT song, title, artist, ms FROM origin WHERE playlist=?", uid) { it.str(0) to Wanted(it.str(1), it.str(2), it.long(3)) }.toMap()
    fun origin(uid: String, song: String, w: Wanted) = run("INSERT OR REPLACE INTO origin VALUES(?,?,?,?,?)", uid, song, w.title, w.artist, w.durationMs)
    fun uid(playlist: Long) = rows("SELECT uid FROM playlist WHERE id=?", "$playlist") { it.strOrNull(0) }.firstOrNull()

    /** Puts another song in the place of one in a playlist, and only there. False when that cannot be done. */
    fun swapItem(playlist: Long, old: String, new: Song): Boolean = sql.transaction {
        fun has(k: String) = rows("SELECT 1 FROM item WHERE playlist_id=? AND song=?", "$playlist", k) { 1 }.isNotEmpty()
        if (old == new.key || !has(old) || has(new.key)) return@transaction false
        if (track(new.key) == null) saveTracks(listOf(new))
        run("UPDATE item SET song=? WHERE playlist_id=? AND song=?", new.key, playlist, old)
        uid(playlist)?.let { u -> run("UPDATE OR REPLACE origin SET song=? WHERE playlist=? AND song=?", new.key, u, old) }
        if (rows("SELECT 1 FROM jobsong WHERE job=? AND song=?", "p:$playlist", old) { 1 }.isNotEmpty()) {
            if (new.online) {
                run("UPDATE OR IGNORE jobsong SET song=? WHERE job=? AND song=?", new.key, "p:$playlist", old)
                run("INSERT OR IGNORE INTO download(song,state,at) VALUES(?,0,?)", new.key, System.currentTimeMillis())
            }
            run("DELETE FROM jobsong WHERE job=? AND song=?", "p:$playlist", old)
        }
        true
    }

    // ---- The last known songs of saved playlists, for the day their owner deletes them

    class Known(val title: String, val sub: String, val art: String?, val at: Long, val songs: List<Song>)
    fun known(page: String) = rows("SELECT title, sub, art, at, songs FROM known WHERE page=?", page) { r -> runCatching { Known(r.str(0), r.str(1), r.strOrNull(2), r.long(3), songsOf(JSONArray(r.str(4)))) }.getOrNull() }.firstOrNull()
    fun setKnown(page: String, k: Known) = run("INSERT OR REPLACE INTO known VALUES(?,?,?,?,?,?)", page, k.title, k.sub, k.art, k.at, JSONArray(k.songs.map { it.toJson() }).toString())

    fun addWanted(playlist: Long, songs: List<Wanted>, download: Boolean) = sql.transaction {
        songs.forEachIndexed { i, w -> run("INSERT INTO wanted(playlist_id,pos,title,artist,duration,download) VALUES(?,?,?,?,?,?)", playlist, i, w.title, w.artist, w.durationMs, if (download) 1 else 0) }
    }
    fun waiting() = rows("SELECT COUNT(*) FROM wanted WHERE missing=0") { it.int(0) }.first()
    fun missing(playlist: Long) = rows("SELECT artist || ' - ' || title FROM wanted WHERE missing=1 AND playlist_id=? ORDER BY pos", playlist.toString()) { it.str(0) }
    fun nextWanted(n: Int) = rows("SELECT id, playlist_id, pos, title, artist, duration, download FROM wanted WHERE missing=0 ORDER BY id LIMIT $n") {
        WantedRow(it.long(0), it.long(1), it.int(2), Wanted(it.str(3), it.str(4), it.long(5)), it.int(6) == 1)
    }

    /** Records the match, or marks the song as not found, in one step. */
    fun settle(w: WantedRow, found: Song?) = sql.transaction {
        if (found == null) run("UPDATE wanted SET missing=1 WHERE id=?", w.id) else {
            saveTracks(listOf(found))
            run("INSERT OR IGNORE INTO item SELECT id, ?, ? FROM playlist WHERE id=?", found.key, w.pos, w.playlist)
            uid(w.playlist)?.let { origin(it, found.key, w.song) }
            run("DELETE FROM wanted WHERE id=?", w.id)
            if (w.download) startBatch("p:${w.playlist}", "", listOf(found.key))
        }
    }

    // ---- Downloads: `job` holds what was asked for, `download` one row and one file per song.

    private val fields = "song, state, progress, uri, error, size"
    private fun download(r: Row) = Download(r.str(0), r.int(1), r.int(2), r.strOrNull(3), r.strOrNull(4), r.long(5))
    fun downloads() = rows("SELECT $fields FROM download WHERE song IN (SELECT song FROM jobsong) ORDER BY at", read = ::download)
    fun downloadDates() = rows("SELECT song, at FROM download") { it.str(0) to it.long(1) }.toMap()
    fun download(key: String) = rows("SELECT $fields FROM download WHERE song=?", key, read = ::download).firstOrNull()
    /** Older versions did not note how big a file is. */
    fun setSize(key: String, size: Long) = run("UPDATE download SET size=? WHERE song=?", size, key)
    fun setDownload(key: String, state: Int, progress: Int = 0, uri: String? = null, error: String? = null, size: Long = 0) =
        run("UPDATE download SET state=?, progress=?, uri=?, error=?, size=? WHERE song=?", state, progress, uri, error, size, key)

    /** Everything asked for, oldest first. */
    fun batches(): List<Batch> {
        val songs = rows("SELECT job, song FROM jobsong ORDER BY pos, song") { it.str(0) to it.str(1) }.groupBy({ it.first }, { it.second })
        val coming = rows("SELECT playlist_id, COUNT(*) FROM wanted WHERE missing=0 AND download=1 GROUP BY playlist_id") { "p:${it.long(0)}" to it.int(1) }.toMap()
        return rows("SELECT j.id, COALESCE(p.name, j.name), j.paused, j.auto, j.at FROM job j LEFT JOIN playlist p ON j.id='p:'||p.id ORDER BY j.at, j.rowid") {
            Batch(it.str(0), it.str(1), it.int(2) == 1, it.int(3) == 1, it.long(4), songs[it.str(0)].orEmpty(), coming[it.str(0)] ?: 0)
        }
    }

    /** Adds songs to a download, or starts it. Songs that are already here are not fetched again. */
    fun startBatch(id: String, name: String, keys: List<String>, auto: Boolean? = null) = sql.transaction {
        run("INSERT OR IGNORE INTO job(id,name,at) VALUES(?,?,?)", id, name, System.currentTimeMillis())
        if (auto != null) run("UPDATE job SET auto=? WHERE id=?", if (auto) 1 else 0, id)
        val from = rows("SELECT COALESCE(MAX(pos),-1)+1 FROM jobsong WHERE job=?", id) { it.int(0) }.first()
        keys.filter { it.startsWith("yt:") }.forEachIndexed { i, k ->
            run("INSERT OR IGNORE INTO jobsong VALUES(?,?,?)", id, k, from + i)
            run("INSERT OR IGNORE INTO download(song,state,at) VALUES(?,0,?)", k, System.currentTimeMillis() + i)
        }
    }

    fun pauseBatches(ids: List<String>, on: Boolean) = sql.transaction { ids.forEach { run("UPDATE job SET paused=? WHERE id=?", if (on) 1 else 0, it) } }
    fun retryBatches(ids: List<String>) = sql.transaction { ids.forEach { run("UPDATE download SET state=0, progress=0, error=NULL WHERE state=2 AND song IN (SELECT song FROM jobsong WHERE job=?)", it) } }

    /** Takes a song out of every download and returns where it was, for Undo. Its file stays until `shrinkBatches`. */
    fun detach(key: String): List<Batch> = sql.transaction {
        batches().filter { key in it.keys }.onEach { b -> run("DELETE FROM jobsong WHERE job=? AND song=?", b.id, key); if (b.single) run("DELETE FROM job WHERE id=?", b.id) }
    }

    /** Ends downloads. With `keep`, what is already here stays under the same name. */
    fun endBatches(ids: List<String>, keep: Boolean) = sql.transaction {
        ids.forEach { id ->
            if (id.startsWith("p:")) run("UPDATE wanted SET download=0 WHERE playlist_id=?", id.drop(2).toLongOrNull() ?: -1L)
            if (keep) {
                run("DELETE FROM jobsong WHERE job=? AND song NOT IN (SELECT song FROM download WHERE state=1)", id)
                run("UPDATE job SET paused=0, auto=0 WHERE id=?", id)
                run("DELETE FROM job WHERE id=? AND id NOT IN (SELECT job FROM jobsong)", id)
            } else run("DELETE FROM job WHERE id=?", id)
        }
    }

    /** The song to fetch next. On mobile data, automatic downloads wait. */
    fun nextDownload(metered: Boolean) = rows("SELECT d.song FROM download d JOIN jobsong s ON s.song=d.song JOIN job j ON j.id=s.job WHERE d.state=0 AND j.paused=0 ${if (metered) "AND j.auto=0" else ""} ORDER BY j.at, j.rowid, s.pos LIMIT 1") { it.str(0) }.firstOrNull()
    /** False once the user paused or cancelled everything that has this song. */
    fun wantedNow(key: String) = rows("SELECT 1 FROM jobsong s JOIN job j ON j.id=s.job WHERE s.song=? AND j.paused=0 LIMIT 1", key) { 1 }.isNotEmpty()

    /** What a download should hold now: the songs of its playlist. Null when the playlist is gone, and for downloads that stand alone. */
    private fun owner(id: String): List<String>? = when {
        id == "a:-1" -> liked()
        id.startsWith("p:") -> rows("SELECT song FROM item WHERE playlist_id=? ORDER BY pos", id.drop(2)) { it.str(0) }
        else -> null
    }

    /** Automatic downloads take in songs that were added since. Returns true when there is something new to fetch. */
    fun growBatches(): Boolean = sql.transaction {
        var grown = false
        batches().filter { it.auto }.forEach { b ->
            val fresh = owner(b.id).orEmpty().filter { it.startsWith("yt:") && it !in b.keys }
            if (fresh.isNotEmpty()) { startBatch(b.id, b.name, fresh); grown = true }
        }
        grown
    }

    /** Lets go of songs that left their playlist, and returns the downloads that nothing uses any more. */
    fun shrinkBatches(): List<Download> = sql.transaction {
        run("DELETE FROM job WHERE id LIKE 'p:%' AND id NOT IN (SELECT 'p:'||id FROM playlist)")
        batches().forEach { b -> owner(b.id)?.let { now -> (b.keys - now.toSet()).forEach { run("DELETE FROM jobsong WHERE job=? AND song=?", b.id, it) } } }
        run("DELETE FROM job WHERE auto=0 AND id NOT IN (SELECT job FROM jobsong) AND id NOT IN (SELECT 'p:'||playlist_id FROM wanted WHERE missing=0 AND download=1)")
        val unused = rows("SELECT $fields FROM download WHERE song NOT IN (SELECT song FROM jobsong)", read = ::download)
        unused.forEach { run("DELETE FROM download WHERE song=?", it.key) }
        unused
    }

    /** Puts another copy in the place of a song that is gone, everywhere at once. */
    fun replaceSong(old: String, new: Song) = sql.transaction {
        saveTracks(listOf(new))
        for (t in listOf("item", "liked", "jobsong", "origin")) { run("UPDATE OR IGNORE $t SET song=? WHERE song=?", new.key, old); run("DELETE FROM $t WHERE song=?", old) }
        rows("SELECT count, last FROM plays WHERE song=?", old) { it.long(0) to it.long(1) }.firstOrNull()?.let { (count, last) ->
            run("INSERT OR IGNORE INTO plays VALUES(?,0,0)", new.key)
            run("UPDATE plays SET count=count+?, last=MAX(last,?) WHERE song=?", count, last, new.key)
            run("DELETE FROM plays WHERE song=?", old)
        }
        for (k in listOf("t", "e")) extra("$k:$old")?.let { if (extra("$k:${new.key}") == null) setExtra("$k:${new.key}", it); setExtra("$k:$old", null) }
        if (rows("SELECT 1 FROM jobsong WHERE song=? LIMIT 1", new.key) { 1 }.isNotEmpty()) run("INSERT OR IGNORE INTO download(song,state,at) VALUES(?,0,?)", new.key, System.currentTimeMillis())
        run("DELETE FROM download WHERE song=? AND state<>1", old)
    }

    /** Puts another song in the place of one everywhere, and returns what takes exactly that back. */
    fun swapAll(old: Song, new: Song): () -> Unit = sql.transaction {
        val both = listOf(old.key, new.key)
        val lists = playlists().filter { old.key in it.keys }.associate { it.id to it.keys }
        val likes = both.associateWith { k -> rows("SELECT at FROM liked WHERE song=?", k) { it.long(0) }.firstOrNull() }
        fun plays() = both.map { k -> rows("SELECT count, last FROM plays WHERE song=?", k) { it.long(0) to it.long(1) }.firstOrNull() ?: (0L to 0L) }
        val counts = plays()
        val jobs = both.map { k -> rows("SELECT job FROM jobsong WHERE song=?", k) { it.str(0) } }
        val notes = listOf("t", "e").flatMap { n -> both.map { "$n:$it" } }.associateWith(::extra)
        replaceSong(old.key, new)
        return@transaction {
            sql.transaction {
                if (track(old.key) == null) saveTracks(listOf(old))
                playlists().forEach { p ->
                    val was = lists[p.id] ?: return@forEach
                    if (new.key !in was) setItems(p.id, p.keys.map { if (it == new.key) old.key else it })
                    else if (old.key !in p.keys) setItems(p.id, p.keys.toMutableList().apply { add(was.take(was.indexOf(old.key)).lastOrNull { it in p.keys }?.let { indexOf(it) + 1 } ?: 0, old.key) })
                }
                likes.forEach { (k, at) -> run("DELETE FROM liked WHERE song=?", k); if (at != null) run("INSERT INTO liked VALUES(?,?)", k, at) }
                val since = (plays()[1].first - counts[0].first - counts[1].first).coerceAtLeast(0)
                both.forEachIndexed { i, k ->
                    run("DELETE FROM plays WHERE song=?", k)
                    val n = counts[i].first + if (i == 1) since else 0
                    if (n > 0) run("INSERT INTO plays VALUES(?,?,?)", k, n, counts[i].second)
                }
                (jobs[0] - jobs[1].toSet()).forEach { run("DELETE FROM jobsong WHERE job=? AND song=?", it, new.key) }
                jobs[0].forEach { startBatch(it, "", listOf(old.key)) }
                notes.forEach { (id, data) -> setExtra(id, data) }
            }
        }
    }

    /** Loved once, not heard for two months. */
    fun forgotten() = rows("SELECT song FROM (SELECT song, SUM(count) AS n, MAX(last) AS l FROM $allPlays GROUP BY song) WHERE l < ? AND (n >= 5 OR song IN (SELECT song FROM liked)) ORDER BY n DESC, l LIMIT 60", (System.currentTimeMillis() - 60 * 86_400_000L).toString()) { it.str(0) }

    companion object {
        const val VERSION = 8
        /** The newest songs always stay, so one that was tapped a moment ago is safe. */
        const val SPARE = 2000

        /** Creates or upgrades the tables. `from` is 0 for a new file. The caller runs this in one transaction. */
        fun prepare(s: Sql, from: Int) {
            if (from == 0) s.exec("CREATE TABLE playlist(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL)")
            if (from == 0) createV2(s) else if (from < 2) toV2(s)
            // Songs from an import that still have to be found online.
            if (from < 3) s.exec("CREATE TABLE wanted(id INTEGER PRIMARY KEY AUTOINCREMENT, playlist_id INTEGER NOT NULL REFERENCES playlist(id) ON DELETE CASCADE, pos INTEGER NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL, duration INTEGER NOT NULL, download INTEGER NOT NULL, missing INTEGER NOT NULL DEFAULT 0)")
            // See SyncEngine.
            if (from < 4) {
                s.exec("ALTER TABLE playlist ADD COLUMN uid TEXT")
                s.exec("CREATE UNIQUE INDEX playlist_uid ON playlist(uid)")
                s.exec("CREATE TABLE sync(id TEXT PRIMARY KEY, data TEXT, at INTEGER NOT NULL, dirty INTEGER NOT NULL)")
                s.exec("CREATE TABLE syncmeta(k TEXT PRIMARY KEY, v TEXT NOT NULL)")
            }
            // Listening history of the other paired device, what each device was last playing, and saved artists, albums and podcasts.
            if (from < 5) {
                s.exec("CREATE TABLE plays_other(dev TEXT NOT NULL, song TEXT NOT NULL, count INTEGER NOT NULL, last INTEGER NOT NULL, PRIMARY KEY(dev, song))")
                s.exec("CREATE TABLE saved(id TEXT PRIMARY KEY, params TEXT, title TEXT NOT NULL, sub TEXT NOT NULL, art TEXT, round INTEGER NOT NULL, at INTEGER NOT NULL)")
                s.exec("CREATE TABLE resume(dev TEXT PRIMARY KEY, data TEXT NOT NULL)")
            }
            if (from < 6) toV6(s)
            // What every other paired PC already has, see SyncEngine.visit.
            if (from < 7) s.exec("CREATE TABLE seen(hub TEXT NOT NULL, id TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(hub, id))")
            if (from < 8) toV8(s)
        }

        private fun toV8(s: Sql) {
            // What was heard in which month. `dev` is empty for this device.
            s.exec("CREATE TABLE heard(dev TEXT NOT NULL, month TEXT NOT NULL, song TEXT NOT NULL, plays INTEGER NOT NULL, ms INTEGER NOT NULL, PRIMARY KEY(dev, month, song))")
            s.exec("CREATE TABLE origin(playlist TEXT NOT NULL, song TEXT NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL, ms INTEGER NOT NULL, PRIMARY KEY(playlist, song))")
            s.exec("CREATE TABLE known(page TEXT PRIMARY KEY, title TEXT NOT NULL, sub TEXT NOT NULL, art TEXT, at INTEGER NOT NULL, songs TEXT NOT NULL)")
        }

        private fun toV6(s: Sql) {
            s.exec("CREATE TABLE extra(id TEXT PRIMARY KEY, data TEXT NOT NULL)")
            s.exec("CREATE TABLE trash(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, data TEXT NOT NULL, at INTEGER NOT NULL)")
            s.exec("CREATE TABLE lyric(song TEXT PRIMARY KEY, words TEXT NOT NULL, at INTEGER NOT NULL)")
            s.exec("CREATE TABLE news(id TEXT PRIMARY KEY, artist TEXT NOT NULL, title TEXT NOT NULL, sub TEXT NOT NULL, art TEXT, params TEXT, at INTEGER NOT NULL)")
            s.exec("ALTER TABLE download ADD COLUMN size INTEGER NOT NULL DEFAULT 0")
            s.exec("CREATE TABLE job(id TEXT PRIMARY KEY, name TEXT NOT NULL, paused INTEGER NOT NULL DEFAULT 0, auto INTEGER NOT NULL DEFAULT 0, at INTEGER NOT NULL)")
            s.exec("CREATE TABLE jobsong(job TEXT NOT NULL REFERENCES job(id) ON DELETE CASCADE, song TEXT NOT NULL, pos INTEGER NOT NULL, PRIMARY KEY(job, song))")
            s.exec("CREATE INDEX jobsong_song ON jobsong(song)")
            // Playlists that were downloaded completely become one download. Every other download stands alone.
            s.exec("INSERT INTO job(id,name,at) SELECT 'p:'||p.id, p.name, MIN(d.at) FROM playlist p JOIN item i ON i.playlist_id=p.id AND i.song LIKE 'yt:%' LEFT JOIN download d ON d.song=i.song AND d.state=1 GROUP BY p.id HAVING COUNT(*)=COUNT(d.song)")
            s.exec("INSERT INTO jobsong SELECT 'p:'||playlist_id, song, pos FROM item WHERE song LIKE 'yt:%' AND 'p:'||playlist_id IN (SELECT id FROM job)")
            s.exec("INSERT INTO job(id,name,at) SELECT 's:'||d.song, COALESCE(t.title,''), d.at FROM download d LEFT JOIN track t ON t.song=d.song WHERE d.song NOT IN (SELECT song FROM jobsong)")
            s.exec("INSERT INTO jobsong SELECT id, substr(id,3), 0 FROM job WHERE id LIKE 's:%'")
            s.rows("SELECT id FROM playlist WHERE uid IS NULL") { it.long(0) }.forEach { s.exec("UPDATE playlist SET uid=? WHERE id=?", UUID.randomUUID().toString(), it) }
            // Versions before this one skipped the notes in `extra`, so everything is read once more.
            s.exec("DELETE FROM syncmeta WHERE k='cursor'")
        }

        private fun createV2(s: Sql) {
            s.exec("CREATE TABLE item(playlist_id INTEGER NOT NULL REFERENCES playlist(id) ON DELETE CASCADE, song TEXT NOT NULL, pos INTEGER NOT NULL, PRIMARY KEY(playlist_id, song))")
            s.exec("CREATE TABLE liked(song TEXT PRIMARY KEY, at INTEGER NOT NULL)")
            s.exec("CREATE TABLE plays(song TEXT PRIMARY KEY, count INTEGER NOT NULL, last INTEGER NOT NULL)")
            s.exec("CREATE TABLE track(song TEXT PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL, album TEXT NOT NULL, duration INTEGER NOT NULL, art TEXT)")
            s.exec("CREATE TABLE download(song TEXT PRIMARY KEY, state INTEGER NOT NULL, progress INTEGER NOT NULL DEFAULT 0, uri TEXT, error TEXT, at INTEGER NOT NULL)")
        }

        /** Version 1 stored numeric song ids. */
        private fun toV2(s: Sql) {
            for (t in listOf("item", "liked", "plays")) s.exec("ALTER TABLE $t RENAME TO old_$t")
            createV2(s)
            s.exec("INSERT INTO item SELECT playlist_id, CAST(song_id AS TEXT), pos FROM old_item")
            s.exec("INSERT INTO liked SELECT CAST(song_id AS TEXT), at FROM old_liked")
            s.exec("INSERT INTO plays SELECT CAST(song_id AS TEXT), count, last FROM old_plays")
            for (t in listOf("item", "liked", "plays")) s.exec("DROP TABLE old_$t")
        }

        @Volatile private var instance: Db? = null
        fun get(): Db = instance ?: synchronized(this) { instance ?: Db(Platform.openDb()).also { instance = it } }
    }
}
