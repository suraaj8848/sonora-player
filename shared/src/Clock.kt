package app.sonora.player

import kotlin.math.abs

/**
 * The real time, also when the clock of this device is wrong. Linux and Windows on one PC often read its clock
 * differently, so one of them is hours off, and "the newest edit wins" would then drop the wrong edit.
 * The time comes with every answer from the internet, or from a paired device that has it from there.
 */
open class TrueTime(private val wall: () -> Long, private val nano: () -> Long) {
    private class Fix(val offset: Long, val wall: Long, val nano: Long)
    @Volatile private var fix: Fix? = null
    /** Whether anyone has told the real time since the start. */
    val sure get() = fix != null

    /** Someone says it is `time`. A few seconds more or less don't matter and stay as they are. */
    fun heard(time: Long) {
        val w = wall()
        fix = Fix((time - w).takeIf { abs(it) > 10_000 } ?: 0, w, nano())
    }

    fun now(): Long {
        val w = wall()
        val f = fix ?: return w
        if (f.offset == 0L) return w
        // The system may put its clock right at any moment. Then it jumps by just what was missing.
        val jump = (w - f.wall) - (nano() - f.nano) / 1_000_000
        if (abs(jump - f.offset) < 60_000) { heard(w); return w }
        return w + f.offset
    }
}

object Clock : TrueTime(System::currentTimeMillis, System::nanoTime)
