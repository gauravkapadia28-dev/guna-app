package app.guna.tracker.phone

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** A stretch of time. */
data class Span(val start: Instant, val end: Instant)

/** A local calendar day, midnight to midnight, as instants. */
data class Day(val date: LocalDate, val span: Span) {
    companion object {
        fun of(date: LocalDate, zone: ZoneId) = Day(
            date,
            Span(date.atStartOfDay(zone).toInstant(), date.plusDays(1).atStartOfDay(zone).toInstant()),
        )
    }

    val minutes: Long get() = Duration.between(span.start, span.end).toMinutes()
}

/** Joins overlapping and touching spans, so no minute counts twice. */
fun union(spans: List<Span>): List<Span> {
    val out = mutableListOf<Span>()
    for (span in spans.sortedBy { it.start }) {
        val last = out.lastOrNull()
        if (last != null && span.start <= last.end) {
            out[out.lastIndex] = Span(last.start, maxOf(last.end, span.end))
        } else {
            out += span
        }
    }
    return out
}

private fun clip(spans: List<Span>, to: Span): List<Span> = spans.mapNotNull {
    val start = maxOf(it.start, to.start)
    val end = minOf(it.end, to.end)
    if (end > start) Span(start, end) else null
}

private fun minutes(spans: List<Span>): Long =
    spans.sumOf { Duration.between(it.start, it.end).seconds } / 60

/** Screen-on stretches. [openSince] is a stretch still running at the end of the events. */
data class ScreenSessions(val closed: List<Span>, val openSince: Instant?)

fun screenSessions(events: List<UsageEvent>): ScreenSessions {
    val closed = mutableListOf<Span>()
    var since: Instant? = null
    for (event in events.sortedBy { it.at }) {
        when (event.type) {
            UsageType.SCREEN_ON -> if (since == null) since = event.at
            UsageType.SCREEN_OFF, UsageType.SHUTDOWN -> {
                since?.let { if (event.at > it) closed += Span(it, event.at) }
                since = null
            }
            // A start with no shutdown before it: when the screen went off is unknown.
            UsageType.STARTUP -> since = null
            else -> Unit
        }
    }
    return ScreenSessions(closed, since)
}

/** The times of unlock events, sorted and unique (ADR-009 section 1). */
fun unlocks(events: List<UsageEvent>): List<Instant> =
    events.filter { it.type == UsageType.UNLOCK }.map { it.at }.distinct().sorted()

/**
 * Each package's spans between a start and its matching stop, per component. A span still
 * open at the end runs to [end]; a stop with no start is ignored.
 */
private fun packageSpans(
    events: List<UsageEvent>,
    starts: UsageType,
    stops: UsageType,
    end: Instant,
): Map<String, List<Span>> {
    val open = mutableMapOf<Pair<String, String>, Instant>()
    val spans = mutableMapOf<String, MutableList<Span>>()
    fun close(key: Pair<String, String>, from: Instant, at: Instant) {
        if (at > from) spans.getOrPut(key.first) { mutableListOf() }.add(Span(from, at))
    }
    for (event in events.sortedBy { it.at }) {
        val key = event.pkg to event.component
        when (event.type) {
            starts -> open.putIfAbsent(key, event.at)
            stops -> open.remove(key)?.let { close(key, it, event.at) }
            UsageType.SHUTDOWN -> {
                open.forEach { (k, from) -> close(k, from, event.at) }
                open.clear()
            }
            UsageType.STARTUP -> open.clear()
            else -> Unit
        }
    }
    open.forEach { (k, from) -> close(k, from, end) }
    return spans
}

/**
 * Minutes of the day the phone was switched off, as far as its own events say. A start with no
 * shutdown before it (a flat battery) counts as off since the last event seen.
 */
fun offMinutes(events: List<UsageEvent>, day: Day): Long {
    val off = mutableListOf<Span>()
    var since: Instant? = null
    var seen = day.span.start
    for (event in events.sortedBy { it.at }) {
        if (event.type == UsageType.SHUTDOWN) {
            since = event.at
        } else if (event.type == UsageType.STARTUP) {
            val from = since ?: seen
            if (event.at > from) off += Span(from, event.at)
            since = null
        }
        seen = event.at
    }
    since?.let { off += Span(it, day.span.end) }
    return minutes(clip(union(off), day.span))
}

data class AppUse(
    val totalMinutes: Long,
    val byCategory: Map<String, Long>,
    val mediaMinutes: Long,
    val coveredMinutes: Long,
)

private val MEDIA_CATEGORIES = setOf("audio", "video")

/**
 * One day's app use. [events] should start some hours before the day, so an app already in
 * front at midnight is seen. Null when the day has no events at all: unknown, not zero
 * (ADR-003 section 3). Media is time in front, or running a foreground service (playback with
 * the screen off), of audio and video apps.
 */
fun appUse(events: List<UsageEvent>, day: Day, category: (String) -> String): AppUse? {
    if (events.none { it.at >= day.span.start && it.at < day.span.end }) return null
    val front = packageSpans(events, UsageType.RESUMED, UsageType.PAUSED, day.span.end)
        .mapValues { clip(it.value, day.span) }
        .filterValues { it.isNotEmpty() }
    val services = packageSpans(events, UsageType.SERVICE_START, UsageType.SERVICE_STOP, day.span.end)
    val categories = (front.keys + services.keys).associateWith(category)
    val byCategory = front.entries.groupBy { categories.getValue(it.key) }
        .mapValues { (_, apps) -> minutes(union(apps.flatMap { it.value })) }
        .filterValues { it > 0 }
        .toSortedMap()
    val media = (front.entries + services.entries)
        .filter { categories.getValue(it.key) in MEDIA_CATEGORIES }
        .flatMap { clip(it.value, day.span) }
    return AppUse(
        totalMinutes = minutes(union(front.values.flatten())),
        byCategory = byCategory,
        mediaMinutes = minutes(union(media)),
        coveredMinutes = day.minutes - offMinutes(events, day),
    )
}

data class CalendarTotal(val events: Int, val busyMinutes: Long)

/** An all-day instance is stored as UTC dates; a timed one counts if it overlaps the day. */
private fun falls(instance: CalendarInstance, day: Day): Boolean = if (instance.allDay) {
    val first = instance.begin.atZone(ZoneOffset.UTC).toLocalDate()
    val after = instance.end.atZone(ZoneOffset.UTC).toLocalDate()
    day.date >= first && day.date < after
} else {
    instance.begin < day.span.end &&
        (instance.end > day.span.start || instance.begin >= day.span.start)
}

/** Counts the day's instances. Busy time leaves out all-day and "free" ones. */
fun calendarTotal(instances: List<CalendarInstance>, day: Day): CalendarTotal {
    val today = instances.filter { falls(it, day) }
    val busy = today.filter { !it.allDay && !it.free }.map { Span(it.begin, it.end) }
    return CalendarTotal(today.size, minutes(union(clip(busy, day.span))))
}

data class CallTotal(val calls: Int, val minutes: Long)

/** Calls that started on the day, and their length to the nearest minute. */
fun callTotal(rows: List<CallRow>, day: Day): CallTotal {
    val today = rows.filter { it.at >= day.span.start && it.at < day.span.end }
    return CallTotal(today.size, (today.sumOf { it.seconds } + 30) / 60)
}
