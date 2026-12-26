package app.guna.tracker.similar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.Occurred
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.humanise
import app.guna.tracker.entry.parseMedicines
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** The kinds of entry that have an "Earlier times like this" view (ADR-010 section 3). */
val SIMILAR_KINDS = setOf("substance", "food", "measure_log", "exercise")

/** True if [version] has an "Earlier times like this" view: a measure only once done. */
fun hasSimilarView(version: EntryVersion): Boolean =
    version.kind in SIMILAR_KINDS &&
        (version.kind != "measure_log" || version.payload.string("status") == "done")

const val UNKNOWN = "unknown"
const val SIMILAR_TITLE = "Earlier times like this"
const val THIS_TIME_HEADING = "This time"
const val NO_EARLIER = "No earlier times found."

/** Group headings, in the order the engine lists the rows (ADR-010 section 3). */
const val SIMILAR_AMOUNT_HEADING = "Similar amount"
const val UNKNOWN_AMOUNT_HEADING = "Amount unknown"
const val DIFFERENT_AMOUNT_HEADING = "Different amount"

private val GROUPS = listOf(
    "similar" to SIMILAR_AMOUNT_HEADING,
    "unknown" to UNKNOWN_AMOUNT_HEADING,
    "different" to DIFFERENT_AMOUNT_HEADING,
)

/** More than this share above or below his typical level reads as higher or lower (ours). */
const val LEVEL_TOLERANCE = 0.25

/** One medicine's level at an exposure, as the engine gives it; [level] is null when unknown. */
data class MedicineLevel(val medicineId: String, val level: Double?)

/** One earlier or current exposure, read from an `exposures.similar` row. */
data class SimilarExposure(
    val entryId: String,
    val occurred: Occurred,
    val amount: String,
    val stomach: String,
    val phase: String,
    val daysSincePrevious: String,
    val levels: List<MedicineLevel>,
    val effectChecks: List<String>,
    val signs: List<String>,
    val sleep: String,
    val amountMatch: String?,
)

/** The rows under one heading. */
data class SimilarGroup(val heading: String, val rows: List<SimilarExposure>)

sealed interface SimilarState {
    data object Loading : SimilarState
    data class Failed(val message: String) : SimilarState

    /** [total] counts every earlier time, [medicines] are the names by id. */
    data class Shown(
        val current: SimilarExposure,
        val groups: List<SimilarGroup>,
        val total: Int,
        val medicines: Map<String, String>,
        val note: String?,
    ) : SimilarState
}

private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

private fun JsonObject.objectAt(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.list(key: String): List<JsonObject> =
    (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

/** A number without a trailing ".0". */
fun plainNumber(value: Double): String =
    if (value == Math.rint(value) && Math.abs(value) < 1e9) value.toLong().toString() else value.toString()

private fun unitWords(unit: String?): String = when (unit) {
    null -> ""
    "g_ethanol" -> " g ethanol"
    else -> " ${unit.replace('_', ' ')}"
}

private fun amountText(amount: JsonObject?): String {
    val value = amount?.number("value") ?: return UNKNOWN
    return plainNumber(value) + unitWords(amount.string("unit"))
}

private fun stomachText(row: JsonObject): String {
    val value = row.string("stomach")
    if (value == null || value == UNKNOWN) return UNKNOWN
    val word = humanise(value).lowercase()
    return if (row.string("stomach_source") == "inferred") "$word (read from food logged before)" else word
}

private fun phaseText(row: JsonObject): String {
    val phase = row.objectAt("phase") ?: return UNKNOWN
    val rating = (phase["phase"] as? JsonPrimitive)?.intOrNull ?: return UNKNOWN
    return rating.toString()
}

private fun daysText(row: JsonObject): String {
    val days = row.number("days_since_previous") ?: return UNKNOWN
    return plainNumber(days) + if (days == 1.0) " day" else " days"
}

private fun levels(row: JsonObject): List<MedicineLevel> = row.list("medicine_levels").mapNotNull {
    val id = it.string("medicine_id") ?: return@mapNotNull null
    val known = it.string("status") == "known" || it.string("status") == "zero"
    MedicineLevel(id, if (known) it.number("level") else null)
}

private fun intWord(obj: JsonObject, key: String): String {
    val value = (obj[key] as? JsonPrimitive)?.intOrNull
    return value?.toString() ?: UNKNOWN
}

private fun effectCheck(check: JsonObject, zone: ZoneId): String {
    val elapsed = check.number("elapsed_minutes")?.let { ", ${plainNumber(it)} min after" }.orEmpty()
    val at = occurredOf(check.objectAt("occurred"), zone)?.let { " (${describeOccurred(it)})" }.orEmpty()
    return "Mind ${intWord(check, "mind")}, body ${intWord(check, "body")}$elapsed$at"
}

private fun occurredOf(obj: JsonObject?, zone: ZoneId): Occurred? {
    obj ?: return null
    fun instant(key: String) = obj.string(key)?.let { runCatching { Instant.parse(it) }.getOrNull() }
    return Occurred(
        instant("start") ?: return null,
        instant("end") ?: return null,
        obj.string("precision") ?: return null,
        zone.id,
    )
}

private val SIGN_LABELS = listOf(
    "body_signs" to "Body signs",
    "mood_moment" to "Mood",
    "low_signs" to "Low signs",
)

/** Whole-number values of a sign entry such as "dryness 2, thirst 1"; null if it has none. */
private fun signValues(sign: JsonObject): String? {
    val values = sign.objectAt("values") ?: return null
    val parts = values.entries.mapNotNull { (name, value) ->
        val number = (value as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
        "${humanise(name).lowercase()} $number"
    }
    return parts.joinToString(", ").ifEmpty { null }
}

private fun signLines(after: JsonObject?, zone: ZoneId): List<String> {
    after ?: return emptyList()
    return SIGN_LABELS.flatMap { (kind, label) ->
        after.list(kind).mapNotNull { sign ->
            val values = signValues(sign) ?: return@mapNotNull null
            val at = occurredOf(sign.objectAt("occurred"), zone)?.let { " (${describeOccurred(it)})" }.orEmpty()
            "$label: $values$at"
        }
    }
}

private fun sleepText(after: JsonObject?, zone: ZoneId): String {
    val sleep = after?.objectAt("sleep") ?: return UNKNOWN
    val occurred = occurredOf(sleep.objectAt("occurred"), zone) ?: return UNKNOWN
    val values = sleep.objectAt("values")
    val quality = values?.let { (it["quality"] as? JsonPrimitive)?.intOrNull }?.let { ", quality $it" }.orEmpty()
    return describeOccurred(occurred) + quality
}

/** Reads one row (or the `current` object) of an `exposures.similar` answer, or null. */
fun parseExposure(element: JsonElement?, zone: ZoneId): SimilarExposure? {
    val row = element as? JsonObject ?: return null
    val occurred = occurredOf(row.objectAt("occurred"), zone) ?: return null
    val after = row.objectAt("after_48h")
    return SimilarExposure(
        entryId = row.string("entry_id") ?: return null,
        occurred = occurred,
        amount = amountText(row.objectAt("amount")),
        stomach = stomachText(row),
        phase = phaseText(row),
        daysSincePrevious = daysText(row),
        levels = levels(row),
        effectChecks = row.list("effect_checks").map { effectCheck(it, zone) },
        signs = signLines(after, zone),
        sleep = sleepText(after, zone),
        amountMatch = row.string("amount_match"),
    )
}

/** Rows under their amount heading, in the engine's order, skipping empty groups. */
fun groupRows(rows: List<SimilarExposure>): List<SimilarGroup> =
    GROUPS.map { (match, heading) -> SimilarGroup(heading, rows.filter { it.amountMatch == match }) }
        .filter { it.rows.isNotEmpty() }

private fun median(values: List<Double>): Double {
    val sorted = values.sorted()
    val middle = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
}

/**
 * How [level] compares with the same medicine's levels at the earlier times: higher, usual or
 * lower than his typical (their median), or unknown when either side is unknown (ADR-003).
 */
fun levelWords(level: Double?, earlier: List<Double>): String {
    if (level == null || earlier.isEmpty()) return UNKNOWN
    val typical = median(earlier)
    return when {
        level > typical * (1 + LEVEL_TOLERANCE) + 1e-9 -> "higher than your typical"
        level < typical * (1 - LEVEL_TOLERANCE) - 1e-9 -> "lower than your typical"
        else -> "usual"
    }
}

/** A line for each medicine at the current exposure, such as "Name: higher than your typical". */
fun levelLines(
    current: SimilarExposure,
    rows: List<SimilarExposure>,
    names: Map<String, String>,
): List<String> = current.levels.map { now ->
    val earlier = rows.mapNotNull { row -> row.levels.firstOrNull { it.medicineId == now.medicineId }?.level }
    "${names[now.medicineId] ?: now.medicineId}: ${levelWords(now.level, earlier)}"
}

/** The lines of the top card. */
fun currentLines(shown: SimilarState.Shown): List<String> = listOf(
    "Amount: ${shown.current.amount}",
    "Stomach: ${shown.current.stomach}",
    "Phase: ${shown.current.phase}",
    "Days since the previous use: ${shown.current.daysSincePrevious}",
) + levelsHeading(shown)

private fun levelsHeading(shown: SimilarState.Shown): List<String> {
    val lines = levelLines(shown.current, shown.groups.flatMap { it.rows }, shown.medicines)
    return if (lines.isEmpty()) listOf("Medicine levels: $UNKNOWN") else listOf("Medicine levels:") + lines
}

/** The lines of one row: what it was like and what followed. */
fun rowLines(row: SimilarExposure): List<String> = listOf(
    "Amount: ${row.amount}",
    "Stomach: ${row.stomach}",
    "Phase: ${row.phase}",
    "Days since the previous use: ${row.daysSincePrevious}",
) + effectLines(row) + afterLines(row)

private fun effectLines(row: SimilarExposure): List<String> =
    if (row.effectChecks.isEmpty()) {
        listOf("Effect checks: $UNKNOWN")
    } else {
        listOf("Effect checks:") + row.effectChecks
    }

private fun afterLines(row: SimilarExposure): List<String> {
    val signs = if (row.signs.isEmpty()) {
        listOf("Signs in the next 48 hours: $UNKNOWN")
    } else {
        listOf("Signs in the next 48 hours:") + row.signs
    }
    return signs + "That night's sleep: ${row.sleep}"
}

/** Every line the screen shows for [state], so a test can check the wording. */
fun allText(state: SimilarState): List<String> = when (state) {
    SimilarState.Loading -> listOf("Loading...")
    is SimilarState.Failed -> listOf(state.message)
    is SimilarState.Shown -> listOf(SIMILAR_TITLE, THIS_TIME_HEADING) + currentLines(state) +
        listOfNotNull(state.note) +
        (if (state.groups.isEmpty()) listOf(NO_EARLIER) else emptyList()) +
        state.groups.flatMap { group ->
            listOf(group.heading) + group.rows.flatMap { listOf(describeOccurred(it.occurred)) + rowLines(it) }
        }
}

/** The past-exposure view of one entry, read when he opens the screen (ADR-010 section 3). */
class SimilarViewModel(
    private val engine: Engine,
    private val entryId: String,
    private val ready: suspend () -> Boolean,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {
    private val mutableState = MutableStateFlow<SimilarState>(SimilarState.Loading)
    val state: StateFlow<SimilarState> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            val args = buildJsonObject { put("entry_id", entryId) }
            mutableState.value = when (val answer = engine.call("exposures.similar", args)) {
                is EngineResult.Err -> SimilarState.Failed("Earlier times aren't available: ${answer.message}")
                is EngineResult.Ok -> shown(answer.result) ?: SimilarState.Failed("Earlier times could not be read")
            }
        }
    }

    private suspend fun shown(result: JsonElement): SimilarState.Shown? {
        val obj = result as? JsonObject ?: return null
        val current = parseExposure(obj["current"], zone) ?: return null
        val rows = (obj["rows"] as? JsonArray).orEmpty().mapNotNull { parseExposure(it, zone) }
        val total = (obj["total"] as? JsonPrimitive)?.intOrNull ?: rows.size
        val note = if (total > rows.size) "Showing $total earlier times, the first ${rows.size}." else null
        return SimilarState.Shown(current, groupRows(rows), total, medicineNames(current), note)
    }

    private suspend fun medicineNames(current: SimilarExposure): Map<String, String> {
        if (current.levels.isEmpty()) return emptyMap()
        val answer = engine.call("pack.medicines") as? EngineResult.Ok ?: return emptyMap()
        return parseMedicines(answer.result).orEmpty().associate { it.id to it.name }
    }
}
