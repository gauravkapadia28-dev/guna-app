package app.guna.tracker.entry

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

const val DEFAULT_ROLLOVER_HOUR = 3
const val MIN_ROLLOVER_HOUR = 0
const val MAX_ROLLOVER_HOUR = 5

/**
 * Maps a local date-time to its logical day given [rolloverHour] (0..5).
 * Hours strictly before [rolloverHour] belong to the previous calendar day.
 * Mirrors `engine/src/guna_engine/logical_day.py`.
 */
fun logicalDate(at: LocalDateTime, rolloverHour: Int = DEFAULT_ROLLOVER_HOUR): LocalDate {
    val hour = rolloverHour.coerceIn(MIN_ROLLOVER_HOUR, MAX_ROLLOVER_HOUR)
    return if (at.hour < hour) at.toLocalDate().minusDays(1) else at.toLocalDate()
}

/** Maps an instant to its logical day in [zone] given [rolloverHour] (0..5). */
fun logicalDate(
    at: Instant,
    zone: ZoneId,
    rolloverHour: Int = DEFAULT_ROLLOVER_HOUR,
): LocalDate = logicalDate(LocalDateTime.ofInstant(at, zone), rolloverHour)

/**
 * Returns the representative logical day of [choice], or null when [choice] is
 * [WhenChoice.Unchanged] or incomplete.
 */
fun choiceLogicalDate(
    choice: WhenChoice,
    zone: ZoneId,
    now: Instant,
    rolloverHour: Int = DEFAULT_ROLLOVER_HOUR,
): LocalDate? = when (choice) {
    WhenChoice.Unchanged -> null
    WhenChoice.Now -> logicalDate(now, zone, rolloverHour)
    is WhenChoice.Exact -> logicalDate(choice.at, rolloverHour)
    is WhenChoice.Around -> logicalDate(choice.at, rolloverHour)
    is WhenChoice.Part -> {
        val start = choice.date.atTime(choice.part.from)
        if (choice.part == DayPart.NIGHT) logicalDate(choice.date.atTime(23, 59), rolloverHour)
        else logicalDate(start, rolloverHour)
    }
    is WhenChoice.Interval -> choice.ends()?.second?.let { logicalDate(it, rolloverHour) }
        ?: choice.endDate
    is WhenChoice.DayRange -> choice.departure?.let {
        logicalDate(choice.endDate.atTime(it.to), rolloverHour)
    } ?: choice.endDate
    is WhenChoice.Span -> choice.to
    is WhenChoice.DateOnly -> choice.date
}

/**
 * True when [choice] targets a logical day strictly before the logical day of [now].
 * Post-midnight entries before [rolloverHour] still count as the same logical day, not backfilled.
 */
fun isBackfilled(
    choice: WhenChoice,
    zone: ZoneId,
    now: Instant,
    rolloverHour: Int = DEFAULT_ROLLOVER_HOUR,
): Boolean {
    val target = choiceLogicalDate(choice, zone, now, rolloverHour) ?: return false
    return target < logicalDate(now, zone, rolloverHour)
}
