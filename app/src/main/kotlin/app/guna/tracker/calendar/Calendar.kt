package app.guna.tracker.calendar

import app.guna.tracker.engine.string
import app.guna.tracker.entry.humanise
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
)

/** One entry in the day sheet. */
data class DayEntry(
    val entryId: String,
    val kind: String,
    val source: String,
    /** Null when the engine didn't say; never assumed confirmed. */
    val confirmed: Boolean?,
    val precision: String?,
)

/** What `calendar.day` says about one day. */
data class DaySheet(
    val date: LocalDate,
    val entries: List<DayEntry>,
    val drafts: Int?,
    val spans: List<CalendarSpan>,
    val stays: List<CalendarStay>,
)

private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.date(key: String): LocalDate? =
    string(key)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false

private fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

/** A count, or the length of a list, under [key]; null when absent (unknown, never 0). */
private fun JsonObject.count(key: String): Int? = when (val value = this[key]) {
    is JsonArray -> value.size
    is JsonPrimitive -> value.intOrNull
    else -> null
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
            .mapNotNull { (provenance, n) -> (n as? JsonPrimitive)?.intOrNull?.let { provenance to it } }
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
            DayEntry(
                entryId = entry.string("entry_id") ?: return@mapNotNull null,
                kind = entry.string("kind") ?: return@mapNotNull null,
                source = entry.string("source") ?: "manual",
                confirmed = (entry["confirmed"] as? JsonPrimitive)?.booleanOrNull,
                precision = entry.string("precision"),
            )
        },
        drafts = day.count("drafts"),
        spans = day.objects("spans").mapNotNull { parseSpan(it) },
        stays = day.objects("stays").mapNotNull { parseStay(it) },
    )
}

/** Where an entry came from, in his words. */
fun provenance(entry: DayEntry): String = when {
    entry.confirmed == null -> "${entry.source}, confirmation unknown"
    entry.confirmed == false -> "draft, not confirmed"
    entry.source == "manual" -> "you"
    entry.source == "draft" -> "confirmed from Health Connect"
    entry.source == "import" -> "imported"
    entry.source == "passive" -> "phone"
    else -> entry.source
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
    sheet.entries.forEach { add("${humanise(it.kind)} · ${provenance(it)}") }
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
