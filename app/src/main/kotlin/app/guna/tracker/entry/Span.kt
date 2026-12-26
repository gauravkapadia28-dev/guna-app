package app.guna.tracker.entry

import app.guna.tracker.engine.string
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The reserved payload key of a stretch or period summary (ADR-008 §2). */
const val SPAN_KEY = "span"

/** The precision of an entry over whole days (ADR-008 §1). */
const val DAY_SPAN = "day_span"

/** "This held over these days". */
const val SPAN_HOLDS = "holds"

/** "About X a day over these days". */
const val SPAN_TYPICAL = "typical"

/** The longest span, in days (ADR-008 §1). */
const val MAX_SPAN_DAYS = 92L

/** How far ahead a `holds` span may end, in days (ADR-008 §3). */
const val HOLDS_AHEAD_DAYS = 30L

/** The two answers to "How sure". */
val SPAN_CONFIDENCE = listOf("sure", "rough")

private const val EXCEPT_DAYS = "except_days"

/**
 * What he typed for a span besides its days. Blank text is unknown, never zero (ADR-003).
 * [confidence] is null until he picks one.
 */
data class SpanInput(
    val low: String = "",
    val high: String = "",
    val daysOff: String = "",
    val confidence: String? = null,
)

/** The kind's span mode, or null if it takes no spans. Each kind has one mode. */
val KindSpec.spanMode: String? get() = spanModes.firstOrNull()

/** The number of days of [range], both ends included. */
fun spanDays(range: WhenChoice.Span): Long = ChronoUnit.DAYS.between(range.from, range.to) + 1

private fun amount(text: String): Double? =
    text.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }

private fun amountJson(value: Double): JsonPrimitive =
    if (value == value.toLong().toDouble()) JsonPrimitive(value.toLong()) else JsonPrimitive(value)

/**
 * What stops a span of [kind] over [range] from being saved, by part: `dates`, `low`,
 * `high` and `days_off`. Empty when it can be saved. [today] is the local date now.
 * The engine checks the same rules again (ADR-008 §1–3).
 */
fun spanProblems(
    kind: KindSpec,
    range: WhenChoice.Span,
    input: SpanInput,
    today: LocalDate,
): Map<String, String> {
    val problems = linkedMapOf<String, String>()
    val mode = kind.spanMode
    val days = spanDays(range)
    when {
        range.to < range.from -> problems["dates"] = "To must be on or after From"
        days > MAX_SPAN_DAYS -> problems["dates"] = "A span can be at most $MAX_SPAN_DAYS days"
        mode == SPAN_TYPICAL && range.to > today ->
            problems["dates"] = "A summary can't end after today"
        mode == SPAN_HOLDS && range.to > today.plusDays(HOLDS_AHEAD_DAYS) ->
            problems["dates"] = "It can end at most $HOLDS_AHEAD_DAYS days ahead"
    }
    if (mode != SPAN_TYPICAL) return problems
    if (kind.spanAmountField != null) {
        val low = amount(input.low)
        val high = amount(input.high)
        if (input.low.isNotBlank() && low == null) problems["low"] = "Enter a number of at least 0"
        if (input.high.isNotBlank() && high == null) problems["high"] = "Enter a number of at least 0"
        when {
            input.low.isBlank() && input.high.isNotBlank() -> problems["low"] = "Enter both, or neither"
            input.high.isBlank() && input.low.isNotBlank() -> problems["high"] = "Enter both, or neither"
            low != null && high != null && low > high -> problems["high"] = "Low must not be above high"
        }
    }
    if (input.daysOff.isNotBlank()) {
        val off = input.daysOff.trim().toIntOrNull()
        when {
            off == null || off < 0 -> problems["days_off"] = "Enter a whole number"
            days in 1..MAX_SPAN_DAYS && off > days ->
                problems["days_off"] = "Days off can't be more than the $days days"
        }
    }
    return problems
}

/**
 * The payload's `span` object for [kind] (ADR-008 §2): the kind's mode, the amounts and days
 * off of a `typical` span when given, [exceptDays] sorted and unique, and the confidence.
 * Null if the kind takes no spans.
 */
fun spanObject(
    kind: KindSpec,
    input: SpanInput,
    exceptDays: List<LocalDate> = emptyList(),
): JsonObject? {
    val mode = kind.spanMode ?: return null
    return buildJsonObject {
        put("mode", mode)
        if (mode == SPAN_TYPICAL) {
            val low = amount(input.low)
            val high = amount(input.high)
            if (kind.spanAmountField != null && low != null && high != null) {
                put("low", amountJson(low))
                put("high", amountJson(high))
            }
            input.daysOff.trim().toIntOrNull()?.takeIf { it >= 0 }?.let { put("days_off", it) }
        }
        if (exceptDays.isNotEmpty()) put(EXCEPT_DAYS, daysJson(exceptDays))
        input.confidence?.let { put("confidence", it) }
    }
}

private fun daysJson(days: List<LocalDate>): JsonArray =
    JsonArray(days.distinct().sorted().map { JsonPrimitive(it.toString()) })

private fun zoneOf(tz: String): ZoneId = runCatching { ZoneId.of(tz) }.getOrDefault(ZoneId.of("UTC"))

/** The days a stored span covers: the start's local date to the day before its end. */
fun spanOf(stored: Occurred): WhenChoice.Span {
    val zone = zoneOf(stored.tz)
    return WhenChoice.Span(
        stored.start.atZone(zone).toLocalDate(),
        stored.end.minusSeconds(1).atZone(zone).toLocalDate(),
    )
}

/** The form's input for a stored `span` object. */
fun spanInputOf(span: JsonObject?): SpanInput {
    fun text(key: String) = (span?.get(key) as? JsonPrimitive)?.content.orEmpty()
    return SpanInput(
        low = text("low"),
        high = text("high"),
        daysOff = text("days_off"),
        confidence = span?.string("confidence")?.takeIf { it in SPAN_CONFIDENCE },
    )
}

/** The days a stored `span` object leaves out. */
fun exceptDaysOf(span: JsonObject?): List<LocalDate> =
    (span?.get(EXCEPT_DAYS) as? JsonArray).orEmpty().mapNotNull { day ->
        (day as? JsonPrimitive)?.content?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    }

private fun withExceptDays(span: JsonObject, days: List<LocalDate>): JsonObject {
    val rest: Map<String, JsonElement> = span - EXCEPT_DAYS
    return JsonObject(if (days.isEmpty()) rest else rest + (EXCEPT_DAYS to daysJson(days)))
}

private fun editArgs(entryId: String, changes: JsonObject): JsonObject = buildJsonObject {
    put("entry_id", entryId)
    put("changes", changes)
}

/**
 * The `store.edit` arguments that end the span of [version] on [to] instead (a new version;
 * hard rule 4). Days left out after [to] are dropped, and so is a `days_off` larger than the
 * days that remain. Null unless [version] is a span and [to] lies before its last day.
 */
fun endEarlierArgs(version: EntryVersion, to: LocalDate): JsonObject? {
    if (version.occurred.precision != DAY_SPAN) return null
    val span = version.payload[SPAN_KEY] as? JsonObject ?: return null
    val range = spanOf(version.occurred)
    if (to < range.from || to >= range.to) return null
    val days = spanDays(range.copy(to = to))
    var trimmed = withExceptDays(span, exceptDaysOf(span).filter { it <= to })
    val off = (trimmed["days_off"] as? JsonPrimitive)?.content?.toLongOrNull()
    if (off != null && off > days) trimmed = JsonObject(trimmed - "days_off")
    val end = to.plusDays(1).atStartOfDay(zoneOf(version.occurred.tz)).toInstant()
    return editArgs(
        version.entryId,
        buildJsonObject {
            put("payload", JsonObject(version.payload + (SPAN_KEY to trimmed)))
            put("occurred", version.occurred.copy(end = end).toJson())
        },
    )
}

/**
 * The `store.edit` arguments that leave [day] out of the span of [version]: it joins
 * `except_days`, kept sorted and unique. Null unless [version] is a span, [day] lies inside
 * it and is not left out already.
 */
fun notThisDayArgs(version: EntryVersion, day: LocalDate): JsonObject? {
    if (version.occurred.precision != DAY_SPAN) return null
    val span = version.payload[SPAN_KEY] as? JsonObject ?: return null
    if (day !in spanOf(version.occurred)) return null
    val listed = exceptDaysOf(span)
    if (day in listed) return null
    val payload = JsonObject(version.payload + (SPAN_KEY to withExceptDays(span, listed + day)))
    return editArgs(version.entryId, buildJsonObject { put("payload", payload) })
}
