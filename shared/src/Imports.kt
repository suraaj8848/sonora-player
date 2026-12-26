package app.sonora.player

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

object Imports {
    /** Reads quoted CSV, including commas, quotes and line breaks inside quotes. */
    fun csv(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        fun endRow() { row += cell.toString(); cell.clear(); if (row.any { it.isNotBlank() }) rows += row; row = mutableListOf() }
        while (i < text.length) {
            val ch = text[i]
            when {
                quoted && ch == '"' && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                quoted -> cell.append(ch)
                ch == ',' -> { row += cell.toString(); cell.clear() }
                ch == '\n' -> endRow()
                ch != '\r' -> cell.append(ch)
            }
            i++
        }
        endRow()
        return rows
    }

    /** Accepts exports with a title column, or plain lines of "Artist - Title". */
    fun parse(text: String): List<Wanted> {
        val rows = csv(text.removePrefix("\uFEFF"))
        val head = rows.firstOrNull()?.map { it.trim().lowercase() }.orEmpty()
        fun col(vararg names: String) = names.firstNotNullOfOrNull { n -> head.indexOf(n).takeIf { it >= 0 } }
        val title = col("track name", "title", "name", "song", "track")
        if (title == null || head.size < 2) return text.removePrefix("\uFEFF").lines().map { it.trim() }.filter { it.isNotEmpty() }.take(10_000).map { l ->
            l.split(" - ", limit = 2).let { if (it.size == 2) Wanted(it[1].trim(), it[0].trim(), 0) else Wanted(l, "", 0) }
        }
        val artist = col("artist name(s)", "artist name", "artist", "artists")
        val length = col("duration (ms)", "track duration (ms)", "duration_ms")
        return rows.drop(1).take(10_000).mapNotNull { r ->
            val t = r.getOrNull(title)?.trim().orEmpty()
            if (t.isEmpty()) null else Wanted(t, artist?.let { r.getOrNull(it) }.orEmpty().trim(), length?.let { r.getOrNull(it)?.trim()?.toLongOrNull() } ?: 0)
        }
    }

    /** Matches waiting songs one small group at a time. Progress lives in the database, so a kill loses nothing. */
    suspend fun work() {
        val db = Db.get()
        val total = db.waiting()
        try {
            while (true) {
                val group = db.nextWanted(3).ifEmpty { break }
                Downloads.importing.value = "Matching songs: ${total - db.waiting()} of $total"
                val found = coroutineScope { group.map { w -> async { w to Online.matchOne(w.song) } }.awaitAll() }
                found.forEach { (w, s) -> db.settle(w, s) }
                if (found.any { it.first.download && it.second != null }) Platform.startDownloads()
                Downloads.bump()
                Link.touch()
            }
            if (total > 0) Messages.show("Import finished.")
        } finally {
            Downloads.importing.value = null
        }
    }
}
