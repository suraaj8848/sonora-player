package app.sonora.player

import kotlinx.coroutines.CancellationException

/** Mixes of YouTube: lists that are made up around a song while one listens, and never end. */
object MixLink {
    const val MOST = 500
    const val USUAL = 100
    const val ASK = "Enter a whole number from 1 to $MOST."
    /** Null when it is not a whole number that is allowed. */
    fun number(text: String): Int? = text.trim().takeIf { Regex("[0-9]{1,4}").matches(it) }?.toInt()?.takeIf { it in 1..MOST }

    /** "My Mix" and others that YouTube makes for one account only. */
    fun personal(link: String) = listOf("RDMM", "RDTMAK", "RDATP", "RDGMEM").any(link::startsWith)
    const val PERSONAL = "This is a personal mix. YouTube shows the exact one only to its own account, so without signing in you get a similar mix."

    /** `why` says what stopped it before the number was reached. */
    class Read(val name: String, val songs: List<Song>, val why: Throwable? = null)

    /** `link` is "<list> <song>", as the search box makes it. Stops at `most` songs, or when nothing new comes. */
    suspend fun read(link: String, most: Int, ask: suspend (list: String, video: String?, token: String?) -> Sheet = Music::mix): Read {
        var list = link.substringBefore(' ')
        val own = personal(list)
        var seed = link.substringAfter(' ', "").ifBlank { null }
        val first = seed
        val out = LinkedHashMap<String, Song>()
        val seeds = hashSetOf(seed)
        var token: String? = null; var dull = 0; var why: Throwable? = null
        while (out.size < most && dull < 3) {
            val page = try { ask(list, seed, token) } catch (e: Exception) {
                // Half a mix is still a mix when YouTube has had enough. Without internet nothing is imported.
                if (e is CancellationException || out.isEmpty() || Online.offline(e)) throw e
                why = e; break
            }
            val before = out.size
            page.songs.forEach { s -> if (Song.valid(s.key)) out.putIfAbsent(s.key, s) }
            dull = if (out.size == before) dull + 1 else 0
            token = (page.next ?: page.after).takeIf { it != token && out.size > before }
            // At the end of a page chain the mix goes on around the last song, as it does while one listens.
            if (token == null) seed = out.values.lastOrNull { it.id !in seeds }?.id?.also { seeds += it }
                // Of a personal mix a stranger only sees the song it begins with. The mix of that song is the nearest thing.
                ?: first?.takeIf { own && list != "RDAMVM$it" }?.also { list = "RDAMVM$it" } ?: break
        }
        val from = out["yt:$first"] ?: out.values.firstOrNull()
        val name = if (own) "My Mix" else "Mix" + (from?.let { " – ${it.title}" } ?: "")
        return Read(name.take(100), out.values.take(most), why)
    }
}
