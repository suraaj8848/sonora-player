package app.sonora.player

import kotlin.math.abs

/** Compares a playlist with the list it was once imported from. Nothing changes until the user has seen the plan. */
object Repair {
    /** `old` is null for a song that is missing here. It then goes behind the song `after`. */
    class Change(val wanted: Wanted, val old: Song?, val new: Song, val after: String? = null)
    class Plan(val total: Int, val right: Int, val changes: List<Change>, val lost: List<Wanted>)
    /** What one name of the original list belongs to here, and how sure that is. */
    class Pair(val wanted: Wanted, val song: Song?, val points: Double, val after: String?)

    /** From this on it is the wanted song without a doubt. */
    private const val SURE = 130.0

    private fun points(w: Wanted, s: Song) = Match.best(Match.Want(w), Match.Have(s))

    /** Finds the partner of every name. The songs somebody added later have none and are left alone. */
    fun pair(wanted: List<Wanted>, mine: List<Song>): List<Pair> {
        val free = mine.indices.toMutableSet()
        val at = arrayOfNulls<Int>(wanted.size); val score = DoubleArray(wanted.size)
        // Songs that carry the right name, the best ones first.
        val names = wanted.map { Match.words(it.title).toSet() }; val called = mine.map { Match.words(it.title).toSet() }
        // Looking closely at every pair would take long in a list of a thousand songs, above all on a phone.
        val wants = wanted.map(Match::Want); val haves = mine.map(Match::Have)
        fun worth(i: Int, j: Int) = names[i].any { it in called[j] } || wanted[i].durationMs > 0 && abs(wanted[i].durationMs - mine[j].durationMs) <= 2000
        wanted.indices.flatMap { i -> mine.indices.mapNotNull { j -> if (worth(i, j)) Match.best(wants[i], haves[j])?.let { Triple(it, i, j) } else null } }.sortedWith(compareByDescending<Triple<Double, Int, Int>> { it.first }.thenBy { abs(it.second - it.third) })
            .forEach { (p, i, j) -> if (at[i] == null && j in free) { at[i] = j; score[i] = p; free -= j } }
        // What is left came in for another song. The import kept the order, so it lies between the same neighbours.
        for (i in wanted.indices) if (at[i] == null) {
            val from = (i - 1 downTo 0).firstNotNullOfOrNull { at[it] } ?: -1
            val to = (i + 1 until wanted.size).firstNotNullOfOrNull { k -> at[k]?.takeIf { it > from } } ?: mine.size
            val length = wanted[i].durationMs
            fun gap(j: Int) = if (length > 0 && mine[j].durationMs > 0) abs(mine[j].durationMs - length) else 0
            // Where it would be if nothing else had moved. Songs that were added at the end are far from there.
            val due = from + 1 + (i - 1 - ((i - 1 downTo 0).firstOrNull { at[it] == from } ?: -1))
            // The old rule chose by the length, so a wrong song has nearly the right one.
            val j = free.filter { it in from + 1 until to && gap(it) <= 15_000 }.minByOrNull { gap(it) / 1000.0 + 3 * abs(it - due) } ?: free.filter { length > 0 && mine[it].durationMs > 0 && gap(it) <= 2000 }.minByOrNull { abs(it - i) } ?: continue
            at[i] = j; free -= j
        }
        return wanted.mapIndexed { i, w -> Pair(w, at[i]?.let { mine[it] }, score[i], (i - 1 downTo 0).firstNotNullOfOrNull { k -> at[k] }?.let { mine[it].key }) }
    }

    /** Asks only about doubtful songs. An error on the way ends all of it, and nothing has been changed. */
    suspend fun plan(wanted: List<Wanted>, mine: List<Song>, progress: (Int, Int) -> Unit = { _, _ -> }, ask: suspend (Wanted) -> Song? = Online::matchOne): Plan {
        val pairs = pair(wanted, mine)
        val doubtful = pairs.filter { it.points < SURE }
        val here = mine.map { it.key }.toMutableSet()
        var right = pairs.size - doubtful.size
        val changes = ArrayList<Change>(); val lost = ArrayList<Wanted>()
        for ((n, p) in doubtful.withIndex()) {
            progress(n, doubtful.size)
            val found = ask(p.wanted)
            when {
                // A name that fits is kept when there is nothing clearly better.
                found == null -> if (p.points > 0) right++ else lost += p.wanted
                found.key == p.song?.key -> right++
                p.points > 0 && (points(p.wanted, found) ?: 0.0) < p.points + 10 -> right++
                // It is in the list already, at another place.
                !here.add(found.key) -> right++
                else -> changes += Change(p.wanted, p.song, found, p.after)
            }
        }
        progress(doubtful.size, doubtful.size)
        return Plan(wanted.size, right, changes, lost)
    }

    /** Makes the changes in one step and returns the ones that worked. */
    fun apply(db: Db, playlist: Long, changes: List<Change>): List<Change> = db.sql.transaction {
        val uid = db.uid(playlist) ?: return@transaction emptyList()
        val put = HashMap<String, String>()
        changes.filter { c ->
            val done = if (c.old != null) db.swapItem(playlist, c.old.key, c.new).also { if (it) put[c.old.key] = c.new.key } else {
                val now = db.playlists().first { it.id == playlist }.keys
                if (c.new.key in now) false else {
                    db.saveTracks(listOf(c.new))
                    val after = c.after?.let { put[it] ?: it }
                    db.setItems(playlist, now.toMutableList().apply { add(indexOf(after) + 1, c.new.key) })
                    db.sql.exec("DELETE FROM wanted WHERE missing=1 AND playlist_id=? AND title=? AND artist=?", playlist, c.wanted.title, c.wanted.artist)
                    true
                }
            }
            if (done) db.origin(uid, c.new.key, c.wanted)
            done
        }
    }

    /** Takes the changes back. Songs that were added since stay. */
    fun undo(db: Db, playlist: Long, before: List<String>, done: List<Change>) = db.sql.transaction {
        done.forEach { c -> if (c.old != null) db.swapItem(playlist, c.new.key, c.old) }
        val came = done.filter { it.old == null }.map { it.new.key }.toSet()
        val now = db.playlists().firstOrNull { it.id == playlist }?.keys ?: return@transaction
        val left = now.filter { it !in came }.toSet()
        db.setItems(playlist, before.filter { it in left } + (left - before.toSet()))
    }
}
