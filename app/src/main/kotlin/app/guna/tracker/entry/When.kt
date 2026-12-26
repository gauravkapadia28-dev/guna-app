package app.guna.tracker.entry

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The kind whose when-control is a range of days (ADR-008 §7). */
const val STAY_KIND = "stay"

/** The sleep entry kind, whose approximate time labels stay qualified (revised A2). */
const val SLEEP_KIND = "sleep"

/** Local hours of each part of a day; a part that ends before it starts runs into the next day. */
enum class DayPart(val from: LocalTime, val to: LocalTime) {
    MORNING(LocalTime.of(5, 0), LocalTime.of(12, 0)),
    MIDDAY(LocalTime.of(12, 0), LocalTime.of(16, 0)),
    EVENING(LocalTime.of(16, 0), LocalTime.of(21, 0)),
    NIGHT(LocalTime.of(21, 0), LocalTime.of(5, 0)),
}

/** What the "when" control holds (hard rule 4: when it happened, with a precision). */
sealed interface WhenChoice {
    /** Editing only: leave the stored time as it is. */
    data object Unchanged : WhenChoice
    data object Now : WhenChoice
    data class Exact(val at: LocalDateTime) : WhenChoice
    data class Around(val at: LocalDateTime) : WhenChoice
    data class Part(val date: LocalDate, val part: DayPart) : WhenChoice
    /**
     * From–to, for interval kinds. [endDate] is the day it ended; a [from] later than [to]
     * began the day before. Empty until he sets both times: nothing is assumed.
     */
    data class Interval(
        val endDate: LocalDate,
        val from: LocalTime? = null,
        val to: LocalTime? = null,
        val approximate: Boolean = false,
    ) : WhenChoice {
        /** Local start and end, or null while a time is missing. */
        fun ends(): Pair<LocalDateTime, LocalDateTime>? {
            if (from == null || to == null) return null
            val startDate = if (from > to) endDate.minusDays(1) else endDate
            return startDate.atTime(from) to endDate.atTime(to)
        }
    }
    /**
     * A stay of whole days (ADR-008 §7): from [startDate] to [endDate], with an optional part
     * of day for arriving and for leaving. A missing part means the whole day.
     */
    data class DayRange(
        val startDate: LocalDate,
        val endDate: LocalDate,
        val arrival: DayPart? = null,
        val departure: DayPart? = null,
    ) : WhenChoice {
        /** Local start and end of the stay. */
        fun ends(): Pair<LocalDateTime, LocalDateTime> {
            val start = arrival?.let { startDate.atTime(it.from) } ?: startDate.atStartOfDay()
            val end = when (val leaving = departure) {
                null -> endDate.plusDays(1).atStartOfDay()
                else -> if (leaving.to < leaving.from) {
                    endDate.plusDays(1).atTime(leaving.to)
                } else {
                    endDate.atTime(leaving.to)
                }
            }
            return start to end
        }
    }
    /**
     * A stretch or period summary over whole local days (ADR-008 §1): [from] to [to], both
     * included. Saved from local midnight of [from] to local midnight after [to].
     */
    data class Span(val from: LocalDate, val to: LocalDate) : WhenChoice {
        operator fun contains(day: LocalDate): Boolean = day >= from && day <= to
    }
    /** Meals only (ADR-014 Phase 2): the day is known, the time was not recorded. */
    data class DateOnly(val date: LocalDate) : WhenChoice
}

/**
 * The `occurred` object of ADR-001: UTC instants, a precision and the IANA zone.
 *
 * With [localDate] set the time was not recorded (ADR-014 Phase 2): only that date is known, and
 * [start] and [end] merely enclose it for lookups. They are never shown or read as a time.
 */
data class Occurred(
    val start: Instant,
    val end: Instant,
    val precision: String,
    val tz: String,
    val localDate: LocalDate? = null,
    /** The logical-day rollover [localDate] was chosen under; only on a time about to be saved. */
    val rolloverHour: Int? = null,
) {
    val isDateOnly: Boolean get() = localDate != null

    /** The day this belongs to: the chosen date, else the logical day of [start] in [zone]. */
    fun day(zone: ZoneId, rolloverHour: Int = DEFAULT_ROLLOVER_HOUR): LocalDate =
        localDate ?: logicalDate(start, zone, rolloverHour)

    /** The `time` object of `diary.save_meal`; only for a date-only time. */
    fun dateOnlyJson(): JsonObject = buildJsonObject {
        put("shape", "date_only")
        put("local_date", localDate.toString())
        put("basis", if (rolloverHour == null) "civil_day" else "logical_day")
        rolloverHour?.let { put("rollover_hour", it) }
        put("tz", tz)
    }

    fun toJson(): JsonObject = buildJsonObject {
        put("start", start.toString())
        put("end", end.toString())
        put("precision", precision)
        put("tz", tz)
    }
}

/**
 * What to say about an interval that can't be saved, or null. An approximate one needs more
 * than 30 minutes, or it would read as a single time known to within 30 minutes.
 */
fun intervalProblem(choice: WhenChoice, zone: ZoneId): String? {
    val interval = choice as? WhenChoice.Interval ?: return null
    val (from, to) = interval.ends() ?: return null
    val length = Duration.between(from.atZone(zone), to.atZone(zone))
    return when {
        length <= Duration.ZERO -> "The end must be after the start"
        interval.approximate && length <= Duration.ofMinutes(30) ->
            "For 30 minutes or less, enter exact times"
        else -> null
    }
}

/**
 * Turns [choice], read as local time in [zone], into an [Occurred]; null for Unchanged and
 * for an interval with a time still missing. [rolloverHour] is where a date-only day begins.
 */
fun occurred(
    choice: WhenChoice,
    zone: ZoneId,
    now: Instant,
    rolloverHour: Int = DEFAULT_ROLLOVER_HOUR,
): Occurred? {
    fun instant(at: LocalDateTime) = at.atZone(zone).toInstant()
    return when (choice) {
        WhenChoice.Unchanged -> null
        WhenChoice.Now -> now.truncatedTo(ChronoUnit.SECONDS)
            .let { Occurred(it, it, "exact", zone.id) }
        is WhenChoice.Exact -> instant(choice.at)
            .let { Occurred(it, it, "exact", zone.id) }
        is WhenChoice.Around -> instant(choice.at).let {
            Occurred(it.minusSeconds(15 * 60), it.plusSeconds(15 * 60), "within_30min", zone.id)
        }
        is WhenChoice.Part -> {
            val part = choice.part
            val endDate = if (part.to < part.from) choice.date.plusDays(1) else choice.date
            Occurred(
                instant(choice.date.atTime(part.from)),
                instant(endDate.atTime(part.to)),
                "part_of_day",
                zone.id,
            )
        }
        is WhenChoice.Interval -> choice.ends()?.let { (from, to) ->
            val precision = if (choice.approximate) "within_30min" else "exact"
            Occurred(instant(from), instant(to), precision, zone.id)
        }
        is WhenChoice.DayRange -> choice.ends().let { (from, to) ->
            Occurred(instant(from), instant(to), "part_of_day", zone.id)
        }
        is WhenChoice.Span -> Occurred(
            instant(choice.from.atStartOfDay()),
            instant(choice.to.plusDays(1).atStartOfDay()),
            DAY_SPAN,
            zone.id,
        )
        is WhenChoice.DateOnly -> Occurred(
            instant(choice.date.atTime(rolloverHour, 0)),
            instant(choice.date.plusDays(1).atTime(rolloverHour, 0)),
            "part_of_day",
            zone.id,
            localDate = choice.date,
            rolloverHour = rolloverHour,
        )
    }
}

/** True if [choice] names a moment that hasn't begun yet. */
fun isInFuture(
    choice: WhenChoice,
    zone: ZoneId,
    now: Instant,
    rolloverHour: Int = DEFAULT_ROLLOVER_HOUR,
): Boolean = when (choice) {
    WhenChoice.Unchanged, WhenChoice.Now -> false
    is WhenChoice.Exact -> choice.at.atZone(zone).toInstant() > now
    is WhenChoice.Around -> choice.at.atZone(zone).toInstant() > now
    is WhenChoice.Part -> choice.date.atTime(choice.part.from).atZone(zone).toInstant() > now
    is WhenChoice.Interval -> choice.ends()?.let { it.second.atZone(zone).toInstant() > now }
        ?: false
    is WhenChoice.DayRange -> choice.ends().first.atZone(zone).toInstant() > now
    // A span's dates have their own rules (spanProblems).
    is WhenChoice.Span -> false
    is WhenChoice.DateOnly -> choice.date > logicalDate(now, zone, rolloverHour)
}

/** What to say about a stay that can't be saved, or null. [today] is the local date now. */
fun dayRangeProblem(choice: WhenChoice, today: LocalDate): String? {
    val range = choice as? WhenChoice.DayRange ?: return null
    if (range.endDate < range.startDate) return "The end must be on or after the start"
    if (range.startDate > today) return "The start can't be in the future"
    if (range.endDate > today.plusDays(30)) return "The end can be at most 30 days ahead"
    val (start, end) = range.ends()
    if (!end.isAfter(start)) return "The end must be after the start"
    return null
}

/**
 * The [DayPart] whose local boundaries match [stored] exactly when `precision == "part_of_day"`,
 * or null if [stored] has a different precision or does not match a single known part.
 */
fun partOfDayFor(stored: Occurred, zone: ZoneId): DayPart? {
    if (stored.precision != "part_of_day" || stored.isDateOnly) return null
    val start = stored.start.atZone(zone)
    val end = stored.end.atZone(zone)
    val startDate = start.toLocalDate()
    val endDate = end.toLocalDate()
    val startTime = start.toLocalTime()
    val endTime = end.toLocalTime()
    return DayPart.entries.firstOrNull { part ->
        val expectedEndDate = if (part.to < part.from) startDate.plusDays(1) else startDate
        startTime == part.from && endTime == part.to && endDate == expectedEndDate
    }
}

/**
 * The stored range as a day-range: the start's local date, and the day the end falls on
 * (`end - 1 second`, so a stay ending at midnight ends the day before). A part is kept only
 * when the stored start or end lies exactly on its boundary.
 */
fun dayRangeOf(stored: Occurred, zone: ZoneId): WhenChoice.DayRange {
    fun local(at: Instant) = LocalDateTime.ofInstant(at, zone)
    val start = local(stored.start)
    val end = local(stored.end)
    return WhenChoice.DayRange(
        startDate = start.toLocalDate(),
        // A stay ending at midnight ends the day before.
        endDate = local(stored.end.minusSeconds(1)).toLocalDate(),
        arrival = DayPart.entries.firstOrNull { it.from == start.toLocalTime() },
        departure = DayPart.entries.firstOrNull { it.to == end.toLocalTime() },
    )
}
