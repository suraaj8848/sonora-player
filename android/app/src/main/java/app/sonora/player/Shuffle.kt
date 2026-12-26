package app.sonora.player

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder

/**
 * Shuffles the way people expect: the chosen song first, then every other song once, and "Play next" really plays next.
 * The order that comes with Media3 starts somewhere in the middle, so a large part of a playlist would never play.
 * `order` lists places in the queue; `now` tells which one is playing.
 */
class Shuffle(private val order: List<Int>, private val now: () -> Int) : ShuffleOrder {
    private val rank = IntArray(order.size).also { order.forEachIndexed { i, place -> it[place] = i } }

    override fun getLength() = order.size
    override fun getNextIndex(index: Int) = order.getOrElse(rank[index] + 1) { C.INDEX_UNSET }
    override fun getPreviousIndex(index: Int) = order.getOrElse(rank[index] - 1) { C.INDEX_UNSET }
    override fun getFirstIndex() = order.firstOrNull() ?: C.INDEX_UNSET
    override fun getLastIndex() = order.lastOrNull() ?: C.INDEX_UNSET

    override fun cloneAndInsert(insertionIndex: Int, insertionCount: Int): ShuffleOrder {
        val added = List(insertionCount) { insertionIndex + it }
        val next = order.mapTo(ArrayList(order.size + insertionCount)) { if (it >= insertionIndex) it + insertionCount else it }
        val before = insertionIndex - 1
        when {
            before < 0 -> next.addAll(0, added)
            // Behind the song it was put behind.
            insertionIndex < order.size || insertionCount == 1 && before == now() -> next.addAll(rank[before] + 1, added)
            // One song at the end waits for its turn. More of the same list is mixed into what has not played yet.
            insertionCount == 1 -> next += added
            else -> { val from = (rank.getOrNull(now()) ?: -1) + 1; added.forEach { next.add((from..next.size).random(), it) } }
        }
        return Shuffle(next, now)
    }

    override fun cloneAndRemove(indexFrom: Int, indexToExclusive: Int): ShuffleOrder =
        Shuffle(order.filter { it !in indexFrom until indexToExclusive }.map { if (it >= indexToExclusive) it - (indexToExclusive - indexFrom) else it }, now)

    override fun cloneAndMove(indexFrom: Int, indexToExclusive: Int, newIndexFrom: Int): ShuffleOrder {
        val size = indexToExclusive - indexFrom
        return Shuffle(order.map {
            if (it in indexFrom until indexToExclusive) return@map it - indexFrom + newIndexFrom
            val rest = if (it >= indexToExclusive) it - size else it
            if (rest >= newIndexFrom) rest + size else rest
        }, now)
    }

    override fun cloneAndSet(insertionCount: Int, startIndex: Int): ShuffleOrder = fresh(insertionCount, startIndex, now)
    override fun cloneAndClear(): ShuffleOrder = Shuffle(emptyList(), now)

    companion object {
        private fun fresh(count: Int, first: Int, now: () -> Int): Shuffle {
            val all = (0 until count).shuffled()
            return Shuffle(if (first in 0 until count) listOf(first) + all.filter { it != first } else all, now)
        }

        fun on(p: ExoPlayer) {
            fun renew() = p.setShuffleOrder(fresh(p.mediaItemCount, p.currentMediaItemIndex) { p.currentMediaItemIndex })
            renew()
            p.addListener(object : Player.Listener { override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) { if (shuffleModeEnabled) renew() } })
        }
    }
}
