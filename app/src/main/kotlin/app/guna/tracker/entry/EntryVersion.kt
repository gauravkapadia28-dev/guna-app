package app.guna.tracker.entry

import app.guna.tracker.engine.string
import app.guna.tracker.practice.EXERCISE_ENTRY
import app.guna.tracker.practice.PRACTICE_LINK_TEXT
import app.guna.tracker.sleep.SLEEP_LINKS
import app.guna.tracker.ui.optionLabel
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** One version of an entry, as the bridge sends it. */
data class EntryVersion(
    val entryId: String,
    val version: Int,
    val kind: String,
    val payload: JsonObject,
    val occurred: Occurred,
    val loggedAt: Instant,
    val retracted: Boolean,
    val source: String,
    val backfilled: Boolean = false,
    val confirmed: Boolean = true,
    val sourceOrigin: String? = null,
    val draftIncomplete: Boolean = false,
)

/** Reads one entry object, or null if it isn't one. */
fun parseEntry(element: JsonElement): EntryVersion? {
    val entry = element as? JsonObject ?: return null
    val occurred = entry["occurred"] as? JsonObject ?: return null
    fun instant(text: String?) = text?.let { runCatching { Instant.parse(it) }.getOrNull() }
    return EntryVersion(
        entryId = entry.string("entry_id") ?: return null,
        version = (entry["version"] as? JsonPrimitive)?.intOrNull ?: return null,
        kind = entry.string("kind") ?: return null,
        payload = entry["payload"] as? JsonObject ?: return null,
        occurred = Occurred(
            start = instant(occurred.string("start")) ?: return null,
            end = instant(occurred.string("end")) ?: return null,
            precision = occurred.string("precision") ?: return null,
            tz = occurred.string("tz") ?: return null,
            localDate = parseLocalDate(entry.string("local_date")),
        ),
        loggedAt = instant(entry.string("logged_at")) ?: return null,
        retracted = (entry["retracted"] as? JsonPrimitive)?.booleanOrNull ?: false,
        source = entry.string("source") ?: return null,
        backfilled = (entry["backfilled"] as? JsonPrimitive)?.booleanOrNull ?: false,
        confirmed = (entry["confirmed"] as? JsonPrimitive)?.booleanOrNull ?: true,
        sourceOrigin = entry.string("source_origin"),
        draftIncomplete = (entry["draft_incomplete"] as? JsonPrimitive)?.booleanOrNull ?: false,
    )
}

/** The day of an entry whose time was not recorded, as `YYYY-MM-DD`; null for a timed entry. */
fun parseLocalDate(text: String?): LocalDate? =
    text?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

/** The entries under [key] of a bridge result, or null if there is no such list. */
fun parseEntries(result: JsonElement, key: String): List<EntryVersion>? {
    val list = (result as? JsonObject)?.get(key) as? JsonArray ?: return null
    return list.mapNotNull { parseEntry(it) }
}

private val dateTime: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val dateOnly: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
private val time: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/**
 * When it happened, in local time of the entry's own zone, showing the precision.
 * For [SLEEP_KIND], approximate times stay qualified so bounds are never read as continuous
 * or exact sleep (revised A2).
 */
fun describeOccurred(occurred: Occurred, kind: String? = null): String {
    occurred.localDate?.let { return "${dateOnly.format(it)} · time not recorded" }
    val zone = runCatching { ZoneId.of(occurred.tz) }.getOrDefault(ZoneId.of("UTC"))
    val start = occurred.start.atZone(zone)
    val end = occurred.end.atZone(zone)
    if (kind == SLEEP_KIND) return describeSleepOccurred(occurred, zone, start, end)
    return when (occurred.precision) {
        // Longer than the window of a single time: a from–to with approximate ends.
        "within_30min" -> if (Duration.between(occurred.start, occurred.end) > Duration.ofMinutes(30)) {
            val until = if (end.toLocalDate() == start.toLocalDate()) time else dateTime
            "around ${dateTime.format(start)} to ${until.format(end)}"
        } else {
            val middle = occurred.start.plusMillis((occurred.end.toEpochMilli() - occurred.start.toEpochMilli()) / 2)
            "around ${dateTime.format(middle.atZone(zone))}"
        }
        "part_of_day" -> "${dateTime.format(start)} to ${time.format(end)}"
        // Whole days: the end is the midnight after the last day.
        DAY_SPAN -> "${dateOnly.format(start)} to ${dateOnly.format(occurred.end.minusSeconds(1).atZone(zone))}"
        // A measured interval, such as a recorded sleep, has an exact start and end.
        else -> if (occurred.end == occurred.start) {
            dateTime.format(start)
        } else {
            val until = if (end.toLocalDate() == start.toLocalDate()) time else dateTime
            "${dateTime.format(start)} to ${until.format(end)}"
        }
    }
}

private fun describeSleepOccurred(
    occurred: Occurred,
    zone: ZoneId,
    start: ZonedDateTime,
    end: ZonedDateTime,
): String {
    val until = if (end.toLocalDate() == start.toLocalDate()) time else dateTime
    return when (occurred.precision) {
        "exact" -> if (occurred.end == occurred.start) {
            dateTime.format(start)
        } else {
            "${dateTime.format(start)} to ${until.format(end)}"
        }
        "within_30min" -> if (Duration.between(occurred.start, occurred.end) > Duration.ofMinutes(30)) {
            // Revised A2: v13 carries no writer-intent flag, so never add an elapsed estimate.
            "around ${dateTime.format(start)} to ${until.format(end)} (approximate)"
        } else {
            val middle = occurred.start.plusMillis(Duration.between(occurred.start, occurred.end).toMillis() / 2)
            "around ${dateTime.format(middle.atZone(zone))}"
        }
        "part_of_day" -> {
            val part = partOfDayFor(occurred, zone)
            if (part != null) {
                "${dateOnly.format(start)} · ${humanise(part.name.lowercase())} (approximate time)"
            } else {
                val dates = if (end.toLocalDate() == start.toLocalDate()) {
                    dateOnly.format(start)
                } else {
                    "${dateOnly.format(start)} to ${dateOnly.format(end)}"
                }
                "$dates · approximate window"
            }
        }
        DAY_SPAN -> "${dateOnly.format(start)} to ${dateOnly.format(occurred.end.minusSeconds(1).atZone(zone))}"
        else -> if (occurred.end == occurred.start) {
            "${dateTime.format(start)} (${occurred.precision})"
        } else {
            "${dateTime.format(start)} to ${until.format(end)} (${occurred.precision})"
        }
    }
}

/** When it was logged, in [zone]. */
fun describeLogged(loggedAt: Instant, zone: ZoneId): String = dateTime.format(loggedAt.atZone(zone))

/** One line such as `Strength: 12 mg per ml`, or `Strength: 12%` for a percent. */
private fun describeStrength(payload: JsonObject): String {
    val strength = (payload["strength"] as JsonPrimitive).content
    val unit = (payload["strength_unit"] as JsonPrimitive).content
    val label = optionLabel("substance", "strength_unit", unit)
    return if (unit == "percent") "Strength: $strength%" else "Strength: $strength $label"
}

/** The payload as short lines such as `Mood: 2`; known medicines, meals and exposures are shown by name. */
fun describePayload(
    payload: JsonObject,
    medicineNames: Map<String, String> = emptyMap(),
    mealNames: Map<String, String> = emptyMap(),
    exposureNames: Map<String, String> = emptyMap(),
): List<String> {
    val lines = mutableListOf<String>()
    for ((name, value) in payload.entries) {
        // Managed food fields are described in plain words below, never as raw keys/JSON.
        if (name == "item_keys" || name == "variations") continue
        if (name == "strength_unit" && "strength" in payload) continue
        if (name == "strength" && "strength_unit" in payload) {
            lines += describeStrength(payload)
            continue
        }
        val link = SLEEP_LINKS[name] ?: PRACTICE_LINK_TEXT.takeIf { name == EXERCISE_ENTRY }
        if (link != null) {
            lines += link
            continue
        }
        val medicine = if (name == "medicine_id") {
            medicineNames[(value as? JsonPrimitive)?.content]
        } else {
            null
        }
        if (medicine != null) {
            lines += "Medicine: $medicine"
            continue
        }
        val meal = if (name == "meal") mealNames[(value as? JsonPrimitive)?.content] else null
        if (meal != null) {
            lines += "Meal: $meal"
            continue
        }
        val exposure = if (name == "exposure") exposureNames[(value as? JsonPrimitive)?.content] else null
        if (exposure != null) {
            lines += "Rated: $exposure"
            continue
        }
        if (name == SETS_FIELD && value is JsonArray) {
            lines += describeSets(value)
            continue
        }
        val text = when (value) {
            is JsonArray -> value.joinToString(", ") { (it as? JsonPrimitive)?.content ?: it.toString() }
            is JsonPrimitive -> value.content
            else -> value.toString()
        }
        lines += "${humanise(name)}: $text"
    }
    val variations = variationLines(payload)
    if (variations.isNotEmpty()) {
        lines += variations
    } else if (payload["variations"] != null) {
        lines += "Variations: ${payload["variations"]}"
    }
    return lines
}
