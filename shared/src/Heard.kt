package app.sonora.player

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** Notices what is really heard. A song counts as played after half of it or four minutes, so skipped songs don't count. */
class Listener(private val now: () -> Long = Clock::now, private val zone: ZoneId = ZoneId.systemDefault(), private val save: (song: String, month: String, plays: Int, ms: Long) -> Unit) {
    private var turn: Any? = null
    private var song = ""
    private var month = ""
    private var heard = 0.0
    private var counted = false
    private var plays = 0
    private var waiting = 0.0

    /**
     * `passed` milliseconds went by with this song on, and `part` milliseconds of it were heard: with double speed that is
     * twice as much. `turn` is another object every time a song starts from the beginning. `length` is 0 while unknown.
     */
    @Synchronized fun tick(turn: Any, song: String, length: Long, passed: Double, part: Double) {
        val m = month(now(), zone)
        if (turn !== this.turn || song != this.song || m != month) save()
        if (turn !== this.turn || song != this.song) { this.turn = turn; this.song = song; heard = 0.0; counted = false }
        month = m
        waiting += passed
        heard += part
        if (!counted && heard >= need(length)) { counted = true; plays++; save() } else if (waiting >= 20_000) save()
    }

    /** Writes down what is known so far, on every pause and at the end. */
    @Synchronized fun save() {
        if (song.isEmpty() || waiting < 1 && plays == 0) return
        save(song, month, plays, waiting.toLong())
        plays = 0; waiting = 0.0
    }

    companion object {
        fun need(length: Long) = if (length <= 0) FOUR_MINUTES else minOf(length / 2.0, FOUR_MINUTES)
        private const val FOUR_MINUTES = 240_000.0
        fun month(at: Long, zone: ZoneId = ZoneId.systemDefault()): String = YearMonth.from(Instant.ofEpochMilli(at).atZone(zone)).toString()
    }
}

/** What was heard in a month or a year. */
class Recap(val ms: Long, val plays: Int, val songs: List<Pair<Song, Int>>, val artists: List<Artist>) {
    class Artist(val name: String, val plays: Int, val ms: Long, val art: String?)

    companion object {
        /** `period` is a month such as "2026-12" or a year such as "2026". */
        fun of(all: List<Heard>, period: String, known: Map<String, Song>): Recap {
            val here = all.filter { it.month == period || it.month.startsWith("$period-") }
            val songs = here.groupBy { it.song }.map { (key, l) -> Triple(key, l.sumOf { it.plays }, l.sumOf { it.ms }) }
                .sortedWith(compareByDescending<Triple<String, Int, Long>> { it.second }.thenByDescending { it.third }.thenBy { it.first })
            val named = songs.mapNotNull { (key, plays, ms) -> known[key]?.let { Triple(it, plays, ms) } }
            val artists = named.filter { it.first.artist.isNotBlank() && it.first.artist != "Unknown artist" }.groupBy { it.first.artist.trim() }
                .map { (name, l) -> Artist(name, l.sumOf { it.second }, l.sumOf { it.third }, l.firstNotNullOfOrNull { it.first.art }) }
                .sortedWith(compareByDescending<Artist> { it.plays }.thenByDescending { it.ms }.thenBy { it.name })
            return Recap(here.sumOf { it.ms }, songs.sumOf { it.second }, named.filter { it.second > 0 }.map { it.first to it.second }, artists.filter { it.plays > 0 })
        }

        /** Months and years with something in them, newest first. */
        fun months(all: List<Heard>) = all.filter { it.ms > 0 || it.plays > 0 }.map { it.month }.distinct().sortedDescending()
        fun years(all: List<Heard>) = months(all).map { it.take(4) }.distinct()
        fun name(period: String): String = if (period.length == 4) period else runCatching { YearMonth.parse(period).let { it.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + it.year } }.getOrDefault(period)

        fun hours(ms: Long): String { val m = ms / 60_000; return if (m < 60) (if (m == 1L) "1 minute" else "$m minutes") else "%d h %02d min".format(m / 60, m % 60) }

        // ---- How the months of one song travel with its play count: "2026-12:3:512000 2027-01:1:200000"

        private val PART = Regex("(\\d{4}-(?:0[1-9]|1[0-2])):(\\d{1,7}):(\\d{1,12})")
        fun pack(l: List<Heard>) = l.sortedBy { it.month }.joinToString(" ") { "${it.month}:${it.plays}:${it.ms}" }
        /** Whatever is malformed is left out. */
        fun unpack(song: String, s: String) = s.take(20_000).split(' ').mapNotNull { p -> PART.matchEntire(p)?.destructured?.let { (m, n, ms) -> Heard(m, song, n.toInt(), ms.toLong()) } }.distinctBy { it.month }
    }
}
