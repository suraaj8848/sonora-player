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
    private fun words(s: String) = plain(s).split(GAP).filter { it.isNotEmpty() }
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
}
