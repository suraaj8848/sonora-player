package app.sonora.player

import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * Runs one side of the link without a window, steered by lines on stdin. tests/wifi.py starts two of these on a
 * private network and then breaks things. The phone side is the same PhoneLink code the Android app runs.
 */
object Harness {
    private fun song(n: Int) = Song("yt:" + "wifi%07d".format(n), "Song $n " + "x".repeat(200), "Artist", "YouTube", 1000, "https://i.ytimg.com/" + "y".repeat(300))

    @JvmStatic fun main(a: Array<String>) {
        val phone = a[0] == "phone"
        val db = Db.get()
        if (phone) { PhoneLink.init(); PhoneLink.foreground(true) } else PcLink.init()
        fun touch() = if (phone) PhoneLink.touch() else PcLink.touch()
        fun list(name: String) = db.playlists().first { it.name == name }
        println("ready"); System.out.flush()
        for (line in generateSequence(::readLine)) {
            val w = line.split(' ', limit = 2)
            val x = w.getOrElse(1) { "" }
            val answer: Any? = try { when (w[0]) {
                "invite" -> { PcLink.invite(); PcLink.state.value.invite }
                "pair" -> PhoneLink.pair(x) ?: "ok"
                "unpair" -> runBlocking { if (phone) PhoneLink.unpair().join() else PcLink.unpair(PcLink.state.value.devices[0].print) }
                "fill" -> x.split(' ').let { (name, from, to) -> val r = (from.toInt()..to.toInt()).map(::song); db.saveTracks(r); val l = db.playlists().find { it.name == name }; if (l == null) db.setItems(db.createPlaylist(name), r.map { it.key }) else db.setItems(l.id, l.keys + r.map { it.key }); touch() }
                "rename" -> x.split(' ').let { (from, to) -> db.renamePlaylist(list(from).id, to); touch() }
                "order" -> x.split(' ').let { (name, how) -> val l = list(name); db.setItems(l.id, if (how == "reverse") l.keys.reversed() else l.keys.sorted()); touch() }
                "drop" -> x.split(' ').let { (name, n) -> val l = list(name); db.setItems(l.id, l.keys - song(n.toInt()).key); touch() }
                "like" -> { db.saveTracks(listOf(song(x.toInt()))); db.setLiked(song(x.toInt()).key, true); touch() }
                "unlike" -> { db.setLiked(song(x.toInt()).key, false); touch() }
                "delete" -> { db.deletePlaylist(list(x).id); touch() }
                "away" -> PhoneLink.foreground(false)
                "back" -> PhoneLink.foreground(true)
                "now" -> if (phone) PhoneLink.syncNow() else PcLink.syncNow()
                "state" -> if (phone) PhoneLink.state.value.let { JSONObject().put("paired", it.paired).put("online", it.online).put("last", it.lastSync).put("problem", it.problem ?: "") } else PcLink.state.value.devices.firstOrNull().let { JSONObject().put("paired", it != null).put("online", it?.online == true).put("last", it?.lastSync ?: 0) }
                "view" -> JSONObject().put("lists", JSONObject(db.playlists().associate { it.name to it.keys.joinToString(" ") { k -> k.takeLast(7).trimStart('0') } })).put("liked", db.liked().map { it.takeLast(7).trimStart('0') }.sorted().joinToString(" "))
                "check" -> db.sql.rows("PRAGMA integrity_check") { it.str(0) }.first()
                else -> "?"
            } } catch (e: Exception) { "error $e" }
            println("= " + if (answer is Unit || answer is kotlinx.coroutines.Job) "ok" else answer); System.out.flush()
        }
    }
}
