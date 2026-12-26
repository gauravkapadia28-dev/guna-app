package app.guna.tracker.calendar

import app.guna.tracker.engine.string
import app.guna.tracker.entry.Occurred
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.humanise
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** A stretch or period summary covering a day (ADR-008 §8). */
data class CalendarSpan(
    val entryId: String,
    val kind: String,
    val mode: String?,
    val first: LocalDate,
    val last: LocalDate,
    /** The day is in the span's `except_days`: the bar is broken there. */
    val excepted: Boolean,
    /** A single entry of the same kind starts that day. */
    val overridden: Boolean,
)

/** A stay covering any part of a day. */
data class CalendarStay(
    val entryId: String,
    val land: String?,
    val first: LocalDate,
    val last: LocalDate,
)

/**
 * An entry that started on an earlier logical day and has positive elapsed overlap into this day.
 * Kept separate from [CalendarDay.entries] so overnight entries are never double-counted.
 */
data class DayContinuation(
    val entryId: String,
    val kind: String,
    val source: String,
    /** Null when the engine didn't say or value was not a JSON boolean; never assumed confirmed. */
    val confirmed: Boolean?,
    /** Logical start date in ISO-8601 (`YYYY-MM-DD`), or null when absent or invalid. */
    val continuedFrom: String?,
    val occurred: Occurred? = null,
    val precision: String? = null,
)

/**
 * One day of `calendar.month`. [entries] counts single entries by kind and provenance;
 * [logged] is false when nothing is known for the day, which is never shown as "none" or 0.
 */
data class CalendarDay(
    val date: LocalDate,
    val entries: Map<String, Map<String, Int>>,
    /** Null when the engine didn't say: unknown, never 0 (ADR-003). */
    val passiveSignals: Int?,
    /** Unconfirmed drafts starting that day; null when the engine didn't say. */
    val drafts: Int?,
    val spans: List<CalendarSpan>,
    val stays: List<CalendarStay>,
    val logged: Boolean,
    val continuations: List<DayContinuation> = emptyList(),
)

/** One entry in the day sheet. */
data class DayEntry(
    val entryId: String,
    val kind: String,
    val source: String,
    /** Null when the engine didn't say; never assumed confirmed. */
    val confirmed: Boolean?,
    val precision: String?,
    val occurred: Occurred? = null,
    /** True for a meal saved for the day without a time (ADR-014 Phase 2). */
    val dateOnly: Boolean = false,
)

/** What `calendar.day` says about one day. */
data class DaySheet(
    val date: LocalDate,
    val entries: List<DayEntry>,
    val drafts: Int?,
    val spans: List<CalendarSpan>,
    val stays: List<CalendarStay>,
    val continuations: List<DayContinuation> = emptyList(),
)

private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

private fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

private fun JsonObject.date(key: String): LocalDate? =
    string(key)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun JsonObject.flag(key: String): Boolean = bool(key) ?: false

private fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

/** A count, or the length of a list, under [key]; null when absent (unknown, never 0). */
private fun JsonObject.count(key: String): Int? = when (val value = this[key]) {
    is JsonArray -> value.size
    is JsonPrimitive -> value.takeUnless { it.isString }?.intOrNull
    else -> null
}

private fun parseOccurred(obj: JsonObject, fallbackPrecision: String?): Occurred? {
    val start = obj.string("start")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
    val end = obj.string("end")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
    val precision = obj.string("precision") ?: fallbackPrecision ?: return null
    val tz = obj.string("tz") ?: return null
    return Occurred(start = start, end = end, precision = precision, tz = tz)
}

private fun parseContinuation(item: JsonObject): DayContinuation? {
    val entryId = item.string("entry_id")?.takeIf { it.isNotBlank() } ?: return null
    val kind = item.string("kind")?.takeIf { it.isNotBlank() } ?: return null
    val precision = item.string("precision")?.takeIf { it.isNotBlank() }
    val continuedFrom = item.string("continued_from")
        ?.trim()
        ?.takeIf { it.isNotEmpty() && runCatching { LocalDate.parse(it) }.isSuccess }
    val occurred = (item["occurred"] as? JsonObject)?.let { parseOccurred(it, precision) }
    return DayContinuation(
        entryId = entryId,
        kind = kind,
        source = item.string("source")?.takeIf { it.isNotBlank() } ?: "manual",
        confirmed = item.bool("confirmed"),
        continuedFrom = continuedFrom,
        occurred = occurred,
        precision = precision,
    )
}

private fun parseSpan(span: JsonObject): CalendarSpan? {
    val entryId = span.string("entry_id") ?: return null
    val kind = span.string("kind") ?: return null
    val mode = span.string("mode")
    val first = span.date("first") ?: return null
    val last = span.date("last") ?: return null
    return CalendarSpan(
        entryId = entryId,
        kind = kind,
        mode = mode,
        first = first,
        last = last,
        excepted = span.flag("excepted"),
        overridden = span.flag("overridden"),
    )
}

private fun parseStay(stay: JsonObject): CalendarStay? {
    val entryId = stay.string("entry_id") ?: return null
    val land = stay.string("land")
    val first = stay.date("first") ?: return null
    val last = stay.date("last") ?: return null
    return CalendarStay(
        entryId = entryId,
        land = land,
        first = first,
        last = last,
    )
}

private fun parseDay(day: JsonObject): CalendarDay? {
    val entries = (day["entries"] as? JsonObject).orEmpty().mapNotNull { (kind, counts) ->
        val byProvenance = (counts as? JsonObject).orEmpty()
            .mapNotNull { (provenance, n) ->
                (n as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { provenance to it }
            }
            .filter { it.second > 0 }
            .toMap()
        if (byProvenance.isEmpty()) null else kind to byProvenance
    }.toMap()
    return CalendarDay(
        date = day.date("date") ?: return null,
        entries = entries,
        passiveSignals = day.int("passive_signals"),
        drafts = day.count("drafts"),
        spans = day.objects("spans").mapNotNull { parseSpan(it) },
        stays = day.objects("stays").mapNotNull { parseStay(it) },
        logged = day.string("state") == "logged",
        continuations = day.objects("continuations").mapNotNull { parseContinuation(it) },
    )
}

/** Reads a `calendar.month` result, or null if it isn't one. */
fun parseMonth(result: JsonElement): List<CalendarDay>? {
    val days = (result as? JsonObject)?.get("days") as? JsonArray ?: return null
    return days.mapNotNull { (it as? JsonObject)?.let(::parseDay) }
}

/** Reads a `calendar.day` result for [date], or null if it isn't one. */
fun parseDaySheet(result: JsonElement, date: LocalDate): DaySheet? {
    val day = result as? JsonObject ?: return null
    val entries = day["entries"] as? JsonArray ?: return null
    return DaySheet(
        date = date,
        entries = entries.mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            val precision = entry.string("precision")
            DayEntry(
                entryId = entry.string("entry_id") ?: return@mapNotNull null,
                kind = entry.string("kind") ?: return@mapNotNull null,
                source = entry.string("source") ?: "manual",
                confirmed = entry.bool("confirmed"),
                precision = precision,
                occurred = (entry["occurred"] as? JsonObject)?.let { parseOccurred(it, precision) },
                dateOnly = entry.string("time_shape") == "date_only",
            )
        },
        drafts = day.count("drafts"),
        spans = day.objects("spans").mapNotNull { parseSpan(it) },
        stays = day.objects("stays").mapNotNull { parseStay(it) },
        continuations = day.objects("continuations").mapNotNull { parseContinuation(it) },
    )
}

private fun provenanceLabel(source: String, confirmed: Boolean?): String = when {
    confirmed == null -> "$source, confirmation unknown"
    confirmed == false -> "draft, not confirmed"
    source == "manual" -> "you"
    source == "draft" -> "confirmed from Health Connect"
    source == "import" -> "imported"
    source == "passive" -> "phone"
    else -> source
}

/** Where an entry came from, in his words. */
fun provenance(entry: DayEntry): String = provenanceLabel(entry.source, entry.confirmed)

/** One entry's line in the day sheet. */
fun entryLabel(entry: DayEntry): String = buildString {
    append("${humanise(entry.kind)} · ${provenance(entry)}")
    if (entry.dateOnly) append(" · time not recorded")
}

/** Where a continued entry came from, in his words. */
fun provenance(continuation: DayContinuation): String =
    provenanceLabel(continuation.source, continuation.confirmed)

/** Accessible description for a continued entry. */
fun continuationDescription(continuation: DayContinuation): String = buildString {
    append(humanise(continuation.kind))
    append(" continued")
    continuation.continuedFrom?.let { append(" from $it") }
}

/** Day-sheet title line for a continued entry. */
fun continuationLabel(continuation: DayContinuation): String = buildString {
    append(humanise(continuation.kind))
    append(" · ")
    append(provenance(continuation))
    append(" · ")
    append(continuation.continuedFrom?.let { "Continued from $it" } ?: "Continued from earlier day")
}

/** The most marks a day cell shows before "+n". */
const val MAX_MARKS = 3

/**
 * The marks of a day cell: one per kind of single entry (up to [MAX_MARKS], then "+n").
 * A day with nothing known has no marks: never "0" or "none".
 */
fun cellMarks(day: CalendarDay): List<String> {
    val kinds = day.entries.keys.sorted().map { humanise(it) }
    return if (kinds.size <= MAX_MARKS) kinds else kinds.take(MAX_MARKS) + "+${kinds.size - MAX_MARKS}"
}

/**
 * Subtle continuation markers for a day cell, kept separate from [cellMarks] so overnight
 * entries are never counted as new occurrences on the continued day.
 */
fun continuationMarks(day: CalendarDay): List<String> =
    day.continuations.map { humanise(it.kind) }.distinct().map { "↳ $it" }

/** The label of a bar on [day]: the kind on its first day (or the first of the month), else null. */
fun barLabel(first: LocalDate, label: String, day: LocalDate): String? =
    if (day == first || day.dayOfMonth == 1) label else null

/** The span bars of [day], with breaks on excepted days. */
data class Bar(val entryId: String, val label: String?, val broken: Boolean)

fun cellBars(day: CalendarDay): List<Bar> =
    day.spans.map { Bar(it.entryId, barLabel(it.first, humanise(it.kind), day.date), it.excepted) } +
        day.stays.map { Bar(it.entryId, barLabel(it.first, "Stay", day.date), false) }

/** Every line of text a day's sheet shows. Nothing counts missing days (hard rule 3). */
fun sheetLines(sheet: DaySheet): List<String> = buildList {
    sheet.entries.forEach { add(entryLabel(it)) }
    sheet.continuations.forEach { cont ->
        val range = cont.occurred?.let { " (${describeOccurred(it, cont.kind)})" }.orEmpty()
        add("${continuationLabel(cont)}$range")
    }
    sheet.drafts?.takeIf { it > 0 }?.let { add("Drafts to confirm: $it") }
    sheet.spans.forEach { span ->
        val note = if (span.excepted) " (not this day)" else ""
        add("${humanise(span.kind)}: ${span.first} to ${span.last}$note")
    }
    sheet.stays.forEach { stay ->
        add("Stay${stay.land?.let { " (${humanise(it)})" }.orEmpty()}: ${stay.first} to ${stay.last}")
    }
    if (isEmpty()) add("Nothing logged for this day")
}
