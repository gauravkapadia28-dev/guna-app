package app.guna.wear

import java.util.Locale
import java.util.TreeMap

/** Samsung reports a separate status for each interval, including batched samples. */
internal fun goodIntervals(values: List<Int>, statuses: List<Int>): Int =
    values.indices.count { statuses.getOrNull(it) == 0 && values[it] > 0 }

/** Trial-relative minutes are half open. Samples can arrive after a screen transition. */
internal class TrialCounter(private val startMs: Long, screenOn: Boolean) {
    private class Minute {
        var intervals = 0
        var good = 0
        var temperatures = 0
    }

    private val minutes = mutableMapOf<Long, Minute>()
    private val display = TreeMap<Long, Boolean>().apply { put(startMs, screenOn) }

    fun screen(atMs: Long, on: Boolean) {
        if (atMs >= startMs) display[atMs] = on
    }

    fun ibi(atMs: Long, total: Int, good: Int) {
        if (atMs < startMs) return
        require(good in 0..total)
        val minute = minutes.getOrPut((atMs - startMs) / MINUTE_MS) { Minute() }
        minute.intervals += total
        minute.good += good
    }

    fun skin(atMs: Long) {
        if (atMs < startMs) return
        minutes.getOrPut((atMs - startMs) / MINUTE_MS) { Minute() }.temperatures++
    }

    fun summary(endMs: Long, heart: Boolean, temperature: Boolean): String {
        val elapsed = (endMs - startMs).coerceAtLeast(0L)
        val full = elapsed / MINUTE_MS
        var empty = 0
        var off = 0
        var withIntervals = 0
        var withTemperature = 0
        var anyGood = false
        for (index in 0L until full) {
            val minute = minutes[index]
            val hasIntervals = (minute?.intervals ?: 0) > 0
            if (!hasIntervals) empty++

            val from = startMs + index * MINUTE_MS
            if (display.floorEntry(from)?.value != false ||
                display.subMap(from, false, from + MINUTE_MS, false).containsValue(true)
            ) continue

            off++
            if (hasIntervals) withIntervals++
            if ((minute?.good ?: 0) > 0) anyGood = true
            if ((minute?.temperatures ?: 0) > 0) withTemperature++
        }

        fun share(enabled: Boolean, count: Int) =
            if (enabled && off > 0) String.format(Locale.ROOT, "%.1f%%", 100.0 * count / off)
            else "unavailable"

        return buildString {
            appendLine(String.format(Locale.ROOT, "%.2f hours", elapsed / 3_600_000.0))
            val zeroMinutes = if (heart && full > 0) empty.toString() else "unavailable"
            appendLine("Minutes without IBI · $zeroMinutes")
            appendLine("Screen off")
            appendLine("IBI · ${share(heart, withIntervals)}")
            append("Skin temperature · ${share(temperature, withTemperature)}")
            if (heart && off > 0 && !anyGood) append("\nNo valid screen-off IBI.")
        }
    }

    private companion object {
        const val MINUTE_MS = 60_000L
    }
}
