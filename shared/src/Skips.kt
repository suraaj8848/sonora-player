package app.sonora.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** A stretch of a song that is not played, in milliseconds. */
data class Skip(val from: Long, val to: Long)

/** Decides which parts of a song are left out: what the user trimmed, and what SponsorBlock knows if it is switched on. */
object Skips {
    private const val END = Long.MAX_VALUE
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val trims = ConcurrentHashMap<String, List<Skip>>()
    private val marked = ConcurrentHashMap<String, List<Skip>>()

    /** Reads what is known about a song, before it plays. */
    fun prepare(key: String) {
        val o = Db.get().extra("t:$key")?.let { runCatching { JSONObject(it) }.getOrNull() }
        trims[key] = o?.let { listOfNotNull(it.optLong("a").takeIf { a -> a > 0 }?.let { a -> Skip(0, a) }, it.optLong("z").takeIf { z -> z > 0 }?.let { z -> Skip(z, END) }) }.orEmpty()
        if (Prefs.sponsor() && key.startsWith("yt:") && !marked.containsKey(key)) scope.launch { runCatching { marked[key] = ask(key.drop(3)) } }
    }

    fun of(key: String): List<Skip> = trims[key].orEmpty() + if (Prefs.sponsor()) marked[key].orEmpty() else emptyList()
    fun at(key: String, position: Long): Skip? = of(key).firstOrNull { position >= it.from && position < it.to - 400 }
    /** Where the song starts when it is played from the beginning. */
    fun start(key: String): Long = of(key).firstOrNull { it.from == 0L }?.to ?: 0
    /** Where the song ends for this listener. */
    fun end(key: String, length: Long): Long = of(key).filter { it.to >= length - 1000 && it.from > 0 }.minOfOrNull { it.from } ?: length

    fun trim(key: String): Pair<Long, Long> = Db.get().extra("t:$key")?.let { runCatching { JSONObject(it).let { o -> o.optLong("a") to o.optLong("z") } }.getOrNull() } ?: (0L to 0L)
    /** 0 stands for the song's own start or end. */
    fun trim(key: String, start: Long, end: Long) {
        Db.get().setExtra("t:$key", if (start <= 0 && end <= 0) null else JSONObject().put("a", start).put("z", end).toString())
        prepare(key)
        Link.touch()
    }

    /**
     * SponsorBlock gets the first four characters of a hash, which fit thousands of videos. It answers with all of
     * them and never learns which one is playing.
     */
    private fun ask(id: String): List<Skip> {
        val hash = Wire.hex(MessageDigest.getInstance("SHA-256").digest(id.toByteArray()))
        val text = Online.sponsor(hash.take(4)) ?: return emptyList()
        return parse(text, id)
    }
    fun parse(text: String, id: String): List<Skip> {
        val all = JSONArray(text).let { a -> List(a.length()) { a.getJSONObject(it) } }.filter { it.getString("videoID") == id }.flatMap { v -> v.getJSONArray("segments").let { s -> List(s.length()) { s.getJSONObject(it) } } }
            .filter { it.optString("actionType", "skip") == "skip" }.map { it.getJSONArray("segment").let { s -> Skip((s.getDouble(0) * 1000).toLong().let { f -> if (f < 500) 0 else f }, (s.getDouble(1) * 1000).toLong()) } }.filter { it.to - it.from > 500 }.sortedBy { it.from }
        // Overlapping marks become one.
        return all.fold(emptyList()) { l, s -> val last = l.lastOrNull(); if (last != null && s.from <= last.to + 300) l.dropLast(1) + Skip(last.from, maxOf(last.to, s.to)) else l + s }
    }
}

/** Remembers the place in episodes and other long recordings. */
object Places {
    const val LONG = 20 * 60_000L
    fun long(length: Long) = length >= LONG

    fun start(key: String): Long = Db.get().extra("b:$key")?.toLongOrNull() ?: 0
    fun keep(key: String, position: Long, length: Long) {
        // The first seconds say nothing: the player may just be on its way to the old place.
        if (!long(length) || position < 15_000) return
        // In the last minute there is nothing left to come back to.
        val at = if (position > length - 60_000) null else "$position"
        if (at == null && Db.get().extra("b:$key") == null || at != null && abs(position - start(key)) < 1000) return
        Db.get().setExtra("b:$key", at)
    }
    fun forget(key: String) = Db.get().setExtra("b:$key", null)
}

/** Finds another copy of a song that disappeared, and puts it in its place everywhere. */
object Rescue {
    private val tried = ConcurrentHashMap.newKeySet<String>()

    private fun words(s: String) = s.lowercase().replace(Regex("[(\\[][^)\\]]*[)\\]]"), " ").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }.toSet()
    /** The same song: most words of the title are there, and the length is about the same. */
    fun same(a: Song, b: Song): Boolean {
        val x = words(a.title); val y = words(b.title + " " + b.artist)
        val length = a.durationMs == 0L || b.durationMs == 0L || abs(a.durationMs - b.durationMs) <= 15_000
        return x.isNotEmpty() && x.count { it in y } >= (x.size * 0.6).coerceAtLeast(1.0) && length
    }

    suspend fun find(old: Song, again: Boolean = false): Song? {
        if (!old.online || !again && !tried.add(old.key)) return null
        return Online.others(Wanted(old.title, old.artist, old.durationMs)).firstOrNull { it.key != old.key && same(old, it) }
    }

    fun swap(old: Song, new: Song) {
        Db.get().replaceSong(old.key, new)
        Downloads.bump(); Platform.startDownloads(); Downloads.settle(); Link.touch()
    }
}
