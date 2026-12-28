package app.sonora.player

import java.text.Normalizer
import kotlin.math.abs

/** Finds the same song somewhere else. The title and the artist decide; the length only chooses between copies. */
object Match {
    class Scored(val points: Double, val song: Song)

    /** Words that make another recording out of a song. */
    private val KINDS = setOf("live", "remix", "cover", "karaoke", "instrumental", "acoustic", "slowed", "reverb", "sped", "nightcore", "demo", "unplugged", "edit", "mix", "lofi", "tribute", "orchestral", "piano", "8d", "reprise", "extended", "mashup", "clean", "censored")
    private val FAKE = Regex("tribute|karaoke|originally performed|in the style of|made (popular|famous) by|\\bcover(ed|s)?\\b")
    /** Words in the name of a channel that do not make it somebody else. */
    private val CHANNEL = setOf("the", "topic", "official", "vevo", "music", "band", "media", "tv")
    private val BRACKETS = Regex("[(\\[][^)\\]]*[)\\]]")
    private val TAIL = Regex("\\s[-–—|]\\s|\\b(?:feat|ft)\\.? ", RegexOption.IGNORE_CASE)
    private val NAMES = Regex(",|&| x ")
    private val LEAD = Regex("^\\s*(the|ms|mr)\\.?\\s")
    private val GAP = Regex("[^\\p{L}\\p{N}\\p{M}]+")

    /** Small letters without accents. Signs of other alphabets, which carry vowels, stay. */
    private fun plain(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFKD)
        .filterNot { it.code <= 0x370 && Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
        .replace("&", " and ").replace("'", "").replace("’", "")
    fun words(s: String) = plain(s).split(GAP).filter { it.isNotEmpty() }
    private fun tight(s: String) = words(s).joinToString("")
    private fun latin(s: String) = plain(s).any { it in 'a'..'z' }
    /** The title without additions such as "(feat. Sia)" or "- Remastered 2011". */
    private fun core(s: String) = words(s.replace(BRACKETS, " ").split(TAIL).first()).ifEmpty { words(s) }

    /** What to ask, and where. The next question is asked only if the answers so far are not good enough. */
    fun questions(w: Wanted): List<Pair<String, String>> {
        val first = w.artist.split(',', '&').first().trim()
        val short = w.title.split(Regex("\\s[-–—]\\s")).first().replace(BRACKETS, " ").replace(Regex("\\s+"), " ").trim().ifEmpty { w.title }
        return listOf("${w.title} ${w.artist}".trim() to "music_songs", "$short $first".trim() to "music_songs", "$first $short".trim() to "music_videos", "$first $short".trim() to "videos").distinct()
    }
    /** The right song a few seconds off is still worth another question: it is often the recording that was meant. */
    fun enough(kind: String) = if (kind == "music_songs") 148.0 else 127.0

    /** How much `s` is the wanted song: 160 is perfect, null is another song. */
    fun points(w: Wanted, s: Song, video: Boolean = false): Double? {
        if (FAKE.containsMatchIn(plain("${s.title} ${s.artist}")) && !FAKE.containsMatchIn(plain("${w.title} ${w.artist}"))) return null
        val names = w.artist.split(NAMES).filter { tight(it).isNotEmpty() }
        // Videos are often called "Artist - Title".
        val shown = if (!video) s.title else s.title.split(Regex("\\s[-–—|:]\\s")).firstOrNull { p -> names.none { tight(it) == tight(p) } } ?: s.title
        val a = core(w.title); val b = core(shown)
        val x = a.toSet(); val y = b.toSet()
        val title = if (a.joinToString("") == b.joinToString("") || tight(w.title) == tight(shown)) 1.0 else if (x.isEmpty() || y.isEmpty()) 0.0 else 2.0 * x.intersect(y).size / (x.size + y.size)

        val there = tight(s.artist); val thereWords = words(s.artist).toSet()
        val artist = if (names.isEmpty()) 1.0 else names.maxOf { n ->
            val own = words(plain(n).replace(LEAD, "")); val t = own.joinToString("")
            when {
                t.isEmpty() -> 0.0
                t == there || t == there.removePrefix("the") -> 1.0
                own.all { it in thereWords } -> if ((thereWords - own.toSet() - CHANNEL).isEmpty()) 0.9 else 0.6
                t.length > 4 && t in there -> 0.9
                else -> 0.0
            }
        }
        val gap = if (w.durationMs > 0 && s.durationMs > 0) abs(w.durationMs - s.durationMs) else 4000L
        // Names in different alphabets cannot be compared. Then the length has to be the same.
        val exact = gap <= 2000 && w.durationMs > 0
        if (artist == 0.0 && !(latin(w.artist) != latin(s.artist) && title >= 0.8 && exact)) return null
        if (title < 0.6 && !(latin(w.title) != latin(shown) && artist > 0 && exact)) return null

        val p = words(w.title).toSet().intersect(KINDS); val q = words(s.title).toSet().intersect(KINDS)
        return title * 100 + artist * 60 - 40 * ((p - q).size + (q - p).size) - (gap / 1000.0).coerceAtMost(60.0) * 1.5 - (if (video) 15 else 0)
    }

    /** The best of these, or null if none is the song. */
    fun best(w: Wanted, found: List<Song>, video: Boolean = false): Scored? = found.take(20).withIndex()
        .mapNotNull { (i, s) -> points(w, s, video)?.let { Scored(it - i * 0.5, s) } }.maxByOrNull { it.points }

    // ---- The same song more than once in a list

    /** `version` is empty for the plain song, otherwise "Live" or "Remix". */
    class Twin(val song: Song, val version: String)

    private val DASH = Regex("\\s[-–—|]\\s")
    private val PLAIN = setOf("remaster", "remastered", "version", "single", "album", "mono", "stereo", "from", "feat", "ft", "with", "bonus", "track", "original", "official", "video", "audio", "lyrics", "lyric", "hd", "4k", "radio", "deluxe", "anniversary", "edition", "soundtrack")
    private fun names(s: String) = s.split(NAMES).map { n -> words(plain(n).replace(LEAD, "")).filter { it !in CHANNEL }.joinToString("") }.filter { it.isNotEmpty() && it != "unknownartist" && it != "various" }.toSet()

    private class Card(val song: Song, val title: String, val names: Set<String>, val version: String)
    /** What a song is called and by whom, also when the title is "Artist - Title" or "Title - Live at Wembley". */
    private fun card(s: Song): Card {
        val by = names(s.artist)
        val parts = s.title.split(DASH, limit = 2).map { it.trim() }.filter { it.isNotEmpty() }
        val more = if (parts.size == 2) words(parts[1].replace(Regex("[()\\[\\]]"), " ")) else emptyList()
        var title = parts.firstOrNull() ?: s.title; var names = by
        if (parts.size == 2) {
            val note = more.any { it in KINDS || it in PLAIN } && core(parts[1]).any { it in KINDS || it in PLAIN || it.all(Char::isDigit) }
            when {
                names(parts[0]).let { it.isNotEmpty() && by.containsAll(it) } -> title = parts[1]
                note || names(parts[1]).let { it.isNotEmpty() && by.containsAll(it) } -> Unit
                // Somebody else's channel: the artist stands in front.
                else -> { title = parts[1]; names = by + names(parts[0]) }
            }
        }
        val own = core(title)
        val kinds = (words(s.title) - own.toSet()).filter { it in KINDS }.distinct()
        return Card(s, own.joinToString(""), names, kinds.joinToString(", ") { it.replaceFirstChar(Char::uppercase) })
    }

    /** Songs that are in the list more than once, other versions of them included. The same title by somebody else is another song. */
    fun twins(list: List<Song>): List<List<Twin>> = list.map(::card).filter { it.title.isNotEmpty() }.groupBy { it.title }.values.filter { it.size > 1 }.flatMap { same ->
        val groups = ArrayList<MutableList<Card>>()
        for (c in same) {
            fun fits(o: Card) = if (c.names.isEmpty() || o.names.isEmpty()) c.song.durationMs > 0 && abs(c.song.durationMs - o.song.durationMs) <= 2000
                else c.names.any { a -> o.names.any { b -> a == b || a.length > 4 && b.length > 4 && (a in b || b in a) } }
            val near = groups.filter { g -> g.any(::fits) }
            val home = near.firstOrNull() ?: ArrayList<Card>().also { groups += it }
            near.drop(1).forEach { home += it; groups.remove(it) }
            home += c
        }
        val place = same.withIndex().associate { (i, c) -> c to i }
        groups.filter { it.size > 1 }.map { g -> g.sortedBy { place[it] }.map { Twin(it.song, it.version) } }
    }

    /** The copies nobody needs: of songs that are the same recording, all but the first or the one that is downloaded. */
    fun extra(group: List<Twin>): List<Song> = group.groupBy { it.version }.values.flatMap { l ->
        val left = l.map { it.song }.toMutableList(); val out = ArrayList<Song>()
        while (left.isNotEmpty()) {
            val a = left.removeAt(0)
            val same = left.filter { a.durationMs == 0L || it.durationMs == 0L || abs(a.durationMs - it.durationMs) <= 3000 }
            left -= same.toSet()
            val all = listOf(a) + same
            out += all - (all.firstOrNull { it.downloaded || !it.online } ?: a)
        }
        out
    }
}
