package app.guna.tracker.entry

import app.guna.tracker.sleep.Bout
import app.guna.tracker.sleep.WAKE_BOUTS_KEY
import app.guna.tracker.sleep.boutsProblem
import app.guna.tracker.sleep.describeBout
import app.guna.tracker.sleep.fromName
import app.guna.tracker.sleep.parseBouts
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * What has been filled in. [values] holds picked values by field name; [texts] holds typed text,
 * including the not-yet-added item of a string list.
 */
data class FormInput(
    val values: Map<String, JsonElement> = emptyMap(),
    val texts: Map<String, String> = emptyMap(),
) {
    fun withValue(name: String, value: JsonElement?): FormInput =
        copy(values = if (value == null) values - name else values + (name to value))

    fun withText(name: String, text: String): FormInput = copy(texts = texts + (name to text))

    /** The strings picked so far for a list field. */
    fun list(name: String): List<String> =
        (values[name] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
}

/** True when a yes-only flag is on. */
fun FormInput.flag(name: String): Boolean = (values[name] as? JsonPrimitive)?.booleanOrNull == true

/** Sets or clears a yes-only flag. An attempt with nothing passed has no stool form to keep. */
fun FormInput.withFlag(name: String, on: Boolean): FormInput {
    val next = withValue(name, if (on) JsonPrimitive(true) else null)
    return if (on && name == "attempt") next.withBristol(null) else next
}

/** Picks the first stool form, or clears it with the second one, which can't stand alone. */
fun FormInput.withBristol(type: Int?): FormInput {
    val next = withValue("bristol", type?.let { JsonPrimitive(it) })
    return if (type == null) next.withValue("bristol_2", null) else next
}

/** The forms that don't apply yet: none for an attempt, and the second only after a first. */
fun bowelFieldHidden(kind: String, field: String, input: FormInput): Boolean =
    kind == "bowel" && when (field) {
        "bristol" -> input.flag("attempt")
        "bristol_2" -> input.flag("attempt") || "bristol" !in input.values
        else -> false
    }

/** A payload and what still stops it from being saved. */
data class PayloadCheck(
    val payload: JsonObject,
    val invalid: Map<String, String>,
    val missing: Set<String>,
    val tooFew: Boolean,
) {
    val ok: Boolean get() = invalid.isEmpty() && missing.isEmpty() && !tooFew
}

/** Builds the payload for [kind]; empty fields are left out. The engine checks it again. */
fun checkPayload(
    kind: KindSpec,
    input: FormInput,
    allowSparseFood: Boolean = false,
): PayloadCheck {
    val payload = mutableMapOf<String, JsonElement>()
    val invalid = mutableMapOf<String, String>()
    val sparseFood = allowSparseFood && kind.id == FOOD_KIND
    val activeFields = if (kind.id == "substance") substanceFields(kind, input) else kind.fields
    for (field in activeFields) {
        val name = field.name
        if (kind.id == FOOD_KIND && name in FOOD_MANAGED_FIELDS) continue
        when {
            field.typed -> {
                val text = input.texts[name].orEmpty()
                if (text.isBlank()) continue
                if (field.type == FieldType.STRING) {
                    payload[name] = JsonPrimitive(text)
                } else {
                    val number = parseNumber(field, text.trim())
                    if (number == null) invalid[name] = numberProblem(field) else payload[name] = number
                }
            }
            field.type == FieldType.SET_LIST -> {
                val rows = input.setRows(name)
                val problem = setsProblem(rows)
                if (problem != null) invalid[name] = problem else setsPayload(rows)?.let { payload[name] = it }
            }
            field.type == FieldType.STRING_LIST -> {
                val existing = input.list(name)
                val rawPending = input.texts[name].orEmpty()
                val pendingItems = if (kind.id == FOOD_KIND && name == "items") {
                    parseFoodItems(rawPending, keepAsOne = false)
                } else {
                    listOfNotNull(rawPending.trim().takeIf { it.isNotEmpty() })
                }
                // Repeated identical servings are allowed; pending text is added exactly once.
                val items = if (pendingItems.isNotEmpty()) existing + pendingItems else existing
                if (items.isNotEmpty()) payload[name] = JsonArray(items.map { JsonPrimitive(it) })
            }
            else -> {
                val value = input.values[name] ?: continue
                // Keep explicit known-empty arrays for `interval_list` (e.g. `wake_bouts: []`).
                if (value is JsonArray && value.isEmpty() && field.type != FieldType.OTHER) continue
                payload[name] = value
            }
        }
    }
    if (kind.id == "substance") strengthProblems(payload, invalid)
    val missing = activeFields
        .filter {
            it.required &&
                !(sparseFood && (it.name == "items" || it.name == "portion")) &&
                it.name !in payload &&
                it.name !in invalid
        }
        .map { it.name }
        .toSet()
    if (kind.id == FOOD_KIND && "items" in payload) {
        val finalItems = (payload["items"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
        val pending = !input.texts["items"].isNullOrBlank()
        payload += foodManagedPayload(input, finalItems, pending)
    }
    val tooFew = if (sparseFood) false else payload.size < kind.minFields
    return PayloadCheck(JsonObject(payload), invalid, missing, tooFew)
}

/** The form as it stands for an entry that already has [payload]. */
fun inputFrom(kind: KindSpec, payload: JsonObject): FormInput {
    var input = FormInput()
    for (field in kind.fields) {
        val value = payload[field.name] ?: continue
        input = if (field.type == FieldType.SET_LIST && value is JsonArray) {
            // Kept as typed text, like a new set; see `setRows`.
            input.withSetRows(field.name, FormInput(values = mapOf(field.name to value)).setRows(field.name))
        } else if (field.typed && value is JsonPrimitive) {
            input.withText(field.name, value.content)
        } else {
            input.withValue(field.name, value)
        }
    }
    return input
}

private fun parseNumber(field: FieldSpec, text: String): JsonPrimitive? {
    val whole = text.toLongOrNull()
    val value = whole?.toDouble() ?: text.toDoubleOrNull() ?: return null
    if (field.type == FieldType.INT && whole == null) return null
    // Written this way round so that NaN is refused too.
    val inRange = value >= (field.min ?: -Double.MAX_VALUE) && value <= (field.max ?: Double.MAX_VALUE)
    if (!inRange) return null
    return if (whole != null) JsonPrimitive(whole) else JsonPrimitive(value)
}

private fun numberProblem(field: FieldSpec): String {
    val label = if (field.type == FieldType.INT) "a whole number" else "a number"
    val min = field.min?.let { plain(it) }
    val max = field.max?.let { plain(it) }
    return if (min != null && max != null) "Enter $label from $min to $max" else "Enter $label"
}

private fun plain(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

private val STRENGTH_FIELDS = setOf("strength", "strength_unit")

/**
 * The substance fields that apply to the picked substance; the others are hidden. Strength sits
 * right after the amount's unit, and alcohol has its own abv_percent instead.
 */
fun substanceFields(kind: KindSpec, input: FormInput): List<FieldSpec> {
    val picked = (input.values["substance"] as? JsonPrimitive)?.content
    val shown = kind.fields.filter { field ->
        when (field.name) {
            "volume_ml", "abv_percent" -> picked == "alcohol"
            "form", "share" -> picked == "cannabis"
            "strength", "strength_unit" -> picked != "alcohol"
            else -> true
        }
    }
    val rest = shown.filter { it.name !in STRENGTH_FIELDS }
    val at = rest.indexOfFirst { it.name == "unit" }.let { if (it < 0) rest.size else it + 1 }
    return rest.take(at) + shown.filter { it.name in STRENGTH_FIELDS } + rest.drop(at)
}

/** A strength needs its unit and the other way round; a percent is at most 100 (as the engine). */
private fun strengthProblems(payload: Map<String, JsonElement>, invalid: MutableMap<String, String>) {
    val hasStrength = "strength" in payload
    val hasUnit = "strength_unit" in payload
    if (hasStrength && !hasUnit && "strength_unit" !in invalid) {
        invalid["strength_unit"] = "Add the unit"
    }
    if (hasUnit && !hasStrength && "strength" !in invalid) invalid["strength"] = "Add the strength"
    val percent = (payload["strength_unit"] as? JsonPrimitive)?.content == "percent"
    val value = (payload["strength"] as? JsonPrimitive)?.content?.toDoubleOrNull()
    if (percent && value != null && value > 100) {
        invalid["strength"] = "Enter a percent from 0 to 100"
    }
}

/**
 * Duration breakdown for one sleep occurrence. Approximate reports leave every minute value null.
 * An explicit `awakenings` count alone never supplies awake minutes.
 */
data class SleepDurationSummary(
    val elapsedMinutes: Long?,
    val knownAwakeMinutes: Long?,
    val estimatedSleepMinutes: Long?,
    val estimatedSleepUnknownReason: String? = null,
    val approximate: Boolean = false,
)

/** Formats minutes as `45 min`, `6 h 45 min`, or `9 h 00 min`. */
fun formatDurationMinutes(minutes: Long): String {
    val safe = minutes.coerceAtLeast(0L)
    val hours = safe / 60L
    val mins = safe % 60L
    return if (hours > 0L) {
        "$hours h ${mins.toString().padStart(2, '0')} min"
    } else {
        "$mins min"
    }
}

/** Total merged, non-overlapping awake minutes across [bouts]. */
fun mergedAwakeMinutes(bouts: List<Bout>): Long {
    val valid = bouts.filter { it.end.isAfter(it.start) }.sortedBy { it.start }
    if (valid.isEmpty()) return 0L
    var total = Duration.ZERO
    var curStart = valid[0].start
    var curEnd = valid[0].end
    for (i in 1 until valid.size) {
        val bout = valid[i]
        if (!bout.start.isAfter(curEnd)) {
            if (bout.end.isAfter(curEnd)) curEnd = bout.end
        } else {
            total = total.plus(Duration.between(curStart, curEnd))
            curStart = bout.start
            curEnd = bout.end
        }
    }
    total = total.plus(Duration.between(curStart, curEnd))
    return total.toMinutes()
}

/** Returns every bout falling outside `[start, end]`, never trimming silently. */
fun excludedWakeBouts(start: Instant, end: Instant, bouts: List<Bout>): List<Bout> =
    bouts.filter { it.start < start || it.end > end }

/** Plain-language blocker naming each bout excluded by shortening a sleep interval, or null. */
fun excludedWakeBoutsMessage(excluded: List<Bout>, zone: ZoneId): String? {
    if (excluded.isEmpty()) return null
    val list = excluded.joinToString(", ") { bout ->
        "${describeBout(bout, zone)} (${fromName(bout.from)})"
    }
    val noun = if (excluded.size == 1) "awake period" else "awake periods"
    val pronoun = if (excluded.size == 1) "it" else "them"
    return "Shortening the sleep excludes $noun: $list. Move or remove $pronoun before saving."
}

/**
 * Explanation shown when an explicit `awakenings` count disagrees with listed `wake_bouts`,
 * or null when they agree or either is absent. Explicit counts are preserved unless edited.
 */
fun wakeBoutsCountDisagreement(explicitCount: Int?, bouts: List<Bout>?): String? {
    if (explicitCount == null || bouts == null || explicitCount == bouts.size) return null
    return "Reported count ($explicitCount) differs from listed awake periods (${bouts.size}). " +
        "Your explicit count is kept unless you change it."
}

/**
 * Computes elapsed vs estimated sleep for [occurred] and [payload].
 * Non-`exact` precisions (such as `within_30min` or `part_of_day`) never report minutes.
 */
fun sleepDurationSummary(occurred: Occurred, payload: JsonObject): SleepDurationSummary {
    if (occurred.precision != "exact") {
        return SleepDurationSummary(
            elapsedMinutes = null,
            knownAwakeMinutes = null,
            estimatedSleepMinutes = null,
            approximate = true,
        )
    }
    val elapsed = Duration.between(occurred.start, occurred.end)
    if (elapsed <= Duration.ZERO) {
        return SleepDurationSummary(
            elapsedMinutes = null,
            knownAwakeMinutes = null,
            estimatedSleepMinutes = null,
        )
    }
    val elapsedMinutes = elapsed.toMinutes()
    val rawBouts = payload[WAKE_BOUTS_KEY] as? JsonArray
    val explicitCount = (payload["awakenings"] as? JsonPrimitive)
        ?.takeIf { !it.isString }
        ?.intOrNull
    if (rawBouts != null) {
        val bouts = parseBouts(rawBouts)
        if (bouts.size != rawBouts.size) {
            return SleepDurationSummary(
                elapsedMinutes = elapsedMinutes,
                knownAwakeMinutes = null,
                estimatedSleepMinutes = null,
                estimatedSleepUnknownReason = "some awake periods could not be read",
            )
        }
        if (excludedWakeBouts(occurred.start, occurred.end, bouts).isNotEmpty()) {
            return SleepDurationSummary(
                elapsedMinutes = elapsedMinutes,
                knownAwakeMinutes = null,
                estimatedSleepMinutes = null,
                estimatedSleepUnknownReason = "awake period outside sleep range",
            )
        }
        val awakeMinutes = mergedAwakeMinutes(bouts)
        val estimatedMinutes = (elapsedMinutes - awakeMinutes).coerceAtLeast(0L)
        return SleepDurationSummary(
            elapsedMinutes = elapsedMinutes,
            knownAwakeMinutes = awakeMinutes,
            estimatedSleepMinutes = estimatedMinutes,
        )
    }
    return if (explicitCount != null) {
        SleepDurationSummary(
            elapsedMinutes = elapsedMinutes,
            knownAwakeMinutes = null,
            estimatedSleepMinutes = null,
            estimatedSleepUnknownReason = "count only",
        )
    } else {
        SleepDurationSummary(
            elapsedMinutes = elapsedMinutes,
            knownAwakeMinutes = null,
            estimatedSleepMinutes = null,
            estimatedSleepUnknownReason = "awake periods not recorded",
        )
    }
}

/** Human-readable preview lines for [summary]. */
fun formatSleepSummaryLines(summary: SleepDurationSummary): List<String> {
    if (summary.approximate) {
        return listOf("Approximate report — precise duration not calculated")
    }
    val elapsed = summary.elapsedMinutes ?: return emptyList()
    val lines = mutableListOf("Elapsed: ${formatDurationMinutes(elapsed)}")
    if (summary.knownAwakeMinutes != null && summary.estimatedSleepMinutes != null) {
        lines += "In bed awake: ${formatDurationMinutes(summary.knownAwakeMinutes)}"
        lines += "Estimated sleep: ${formatDurationMinutes(summary.estimatedSleepMinutes)}"
    } else {
        val reason = summary.estimatedSleepUnknownReason ?: "awake periods not recorded"
        lines += "Estimated sleep: unknown ($reason)"
    }
    return lines
}

/**
 * Current `wake_bouts` state from [input]:
 * - `null` means unknown / omitted
 * - empty list means confirmed none (`wake_bouts: []`)
 * - non-empty list means listed awake periods
 */
fun wakeBoutsOrNull(input: FormInput): List<Bout>? {
    if (WAKE_BOUTS_KEY !in input.values) return null
    val array = input.values[WAKE_BOUTS_KEY] as? JsonArray ?: return null
    return parseBouts(array)
}

/** Writes [bouts] as JSON with explicit non-null `from` (defaulting to `manual`). */
fun boutToJson(bout: Bout): JsonObject = buildJsonObject {
    put("start", bout.start.truncatedTo(ChronoUnit.SECONDS).toString())
    put("end", bout.end.truncatedTo(ChronoUnit.SECONDS).toString())
    put("from", bout.from ?: "manual")
}

/** Updates `wake_bouts` in [input], preserving explicit `[]` vs omitted `null`. */
fun withWakeBouts(input: FormInput, bouts: List<Bout>?): FormInput =
    if (bouts == null) {
        input.withValue(WAKE_BOUTS_KEY, null)
    } else {
        input.withValue(
            WAKE_BOUTS_KEY,
            JsonArray(bouts.sortedBy { it.start }.map { boutToJson(it) }),
        )
    }

/** Explicit integer `awakenings` typed in [input], or null if blank/invalid. */
fun explicitAwakeningsOrNull(input: FormInput): Int? =
    input.texts["awakenings"]?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()

/** Validates [bouts] against `[start, end]` and overlap/count rules without trimming. */
fun sleepBoutsValidationError(
    start: Instant,
    end: Instant,
    bouts: List<Bout>?,
    zone: ZoneId,
): String? {
    if (bouts.isNullOrEmpty()) return null
    val invalidSpan = bouts.firstOrNull { !it.end.isAfter(it.start) }
    if (invalidSpan != null) {
        return "Each awake period must end after it starts."
    }
    boutsProblem(bouts)?.let { return it }
    return excludedWakeBoutsMessage(excludedWakeBouts(start, end, bouts), zone)
}

private val boutClockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val boutDateTimeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/**
 * Parses a wake-bout boundary entered as `HH:mm` or `yyyy-MM-dd HH:mm` in [zone].
 * For `HH:mm` on an overnight sleep, picks the boundary date closest to the sleep midpoint
 * so slightly out-of-range times stay adjacent and are caught by [excludedWakeBouts].
 */
fun parseBoutTime(
    text: String,
    referenceStart: Instant,
    referenceEnd: Instant,
    zone: ZoneId,
): Instant? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    runCatching {
        return LocalDateTime.parse(trimmed, boutDateTimeFormat).atZone(zone).toInstant()
            .truncatedTo(ChronoUnit.SECONDS)
    }
    val clock = runCatching { LocalTime.parse(trimmed, boutClockFormat) }.getOrNull() ?: return null
    val startDate = referenceStart.atZone(zone).toLocalDate()
    val endDate = referenceEnd.atZone(zone).toLocalDate()
    val first = startDate.atTime(clock).atZone(zone).toInstant().truncatedTo(ChronoUnit.SECONDS)
    if (startDate == endDate) return first
    val second = endDate.atTime(clock).atZone(zone).toInstant().truncatedTo(ChronoUnit.SECONDS)
    val midpoint = referenceStart.plusMillis(
        Duration.between(referenceStart, referenceEnd).toMillis() / 2L,
    )
    val firstGap = kotlin.math.abs(Duration.between(midpoint, first).toMillis())
    val secondGap = kotlin.math.abs(Duration.between(midpoint, second).toMillis())
    return if (firstGap <= secondGap) first else second
}

/** Formats a wake-bout boundary in [zone] as `HH:mm` (or `yyyy-MM-dd HH:mm` for multi-day spans). */
fun formatBoutTime(at: Instant, sleepStart: Instant, sleepEnd: Instant, zone: ZoneId): String {
    val startDate = sleepStart.atZone(zone).toLocalDate()
    val endDate = sleepEnd.atZone(zone).toLocalDate()
    val formatter = if (Duration.between(sleepStart, sleepEnd) >= Duration.ofDays(1) ||
        (at.atZone(zone).toLocalDate() != startDate && at.atZone(zone).toLocalDate() != endDate)
    ) {
        boutDateTimeFormat
    } else {
        boutClockFormat
    }
    return formatter.format(at.atZone(zone))
}
