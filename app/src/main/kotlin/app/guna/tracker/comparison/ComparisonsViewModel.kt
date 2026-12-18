package app.guna.tracker.comparison

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import kotlin.math.floor
import kotlin.math.round
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Shown when he has no comparisons yet. Setup is a separate issue. */
const val NO_COMPARISONS = "No comparisons yet. Setup comes next."

/** One comparison as the list screen shows it. */
data class ComparisonRow(
    val id: String,
    val status: String,
    val armsText: String,
    val unitText: String,
    val todayText: String?,
)

/** One unit's raw outcome and adherence, for plotting raw points in comparison detail. */
data class UnitPoint(
    val unitIndex: Int,
    val arm: String,
    val outcome: Double?,
    val adherence: String,
    val lowCoverage: Boolean = false,
)

/** Raw observations for one outcome. */
data class OutcomePoints(
    val label: String,
    val role: String,
    val points: List<UnitPoint>,
)

/** One comparison's detail: the spec in words, the schedule and the result. */
data class ComparisonDetail(
    val id: String,
    val status: String,
    val active: Boolean,
    val specText: String,
    val scheduleText: String,
    val plainWords: List<String>,
    val outcomeLines: List<String>,
    val unknownText: String?,
    val outcomePoints: List<OutcomePoints> = emptyList(),
)

sealed interface ComparisonsState {
    data object Loading : ComparisonsState
    data object Empty : ComparisonsState
    data class Shown(val rows: List<ComparisonRow>) : ComparisonsState
    data class Failed(val message: String) : ComparisonsState
}

sealed interface ComparisonDetailState {
    data object Loading : ComparisonDetailState
    data class Shown(val detail: ComparisonDetail) : ComparisonDetailState
    data class Failed(val message: String) : ComparisonDetailState
}

/** The measure id -> English name map from a `measures.list` answer. */
fun measureNames(result: JsonElement): Map<String, String> {
    val measures = (result as? JsonObject)?.get("measures") as? JsonArray ?: return emptyMap()
    return measures.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val id = obj.string("id") ?: return@mapNotNull null
        id to (obj.string("english") ?: id)
    }.toMap()
}

/** A measure's English name, or its id when the catalogue doesn't know it. */
fun armName(id: String, names: Map<String, String>): String = names[id] ?: id

/** The unit in words: "day", "half day" or "block of N days". */
fun unitWords(unit: JsonObject?): String {
    val type = unit?.string("type") ?: return "unit"
    return when (type) {
        "half_day" -> "half day"
        "day" -> "day"
        "block" -> {
            val days = (unit["days"] as? JsonPrimitive)?.contentOrNull
            if (days == null) "block" else "block of $days days"
        }
        else -> type
    }
}

/**
 * Today's arm line for a `comparison.today` answer. A withheld arm keeps the safety wording
 * (hard rule 5); a null unit means no unit today. Nothing here notifies (hard rule 3).
 */
fun todayWords(result: JsonElement, names: Map<String, String>): String {
    val unit = (result as? JsonObject)?.get("unit") as? JsonObject ?: return "No unit today"
    if (unit.string("withheld") == "gate") {
        return "Today: paused, this measure is no longer offered freely"
    }
    val arm = unit.string("arm") ?: return "No unit today"
    return "Today: ${armName(arm, names)}"
}

/** The comparison rows in a `comparison.list` answer, with today's arm for the active ones. */
fun comparisonRows(
    result: JsonElement,
    names: Map<String, String>,
    today: Map<String, JsonElement>,
): List<ComparisonRow> {
    val comparisons = (result as? JsonObject)?.get("comparisons") as? JsonArray ?: return emptyList()
    return comparisons.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val id = obj.string("comparison_id") ?: return@mapNotNull null
        val status = obj.string("status") ?: ""
        val spec = obj["spec"] as? JsonObject
        val arms = (spec?.get("arms") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?: emptyList()
        ComparisonRow(
            id = id,
            status = status,
            armsText = arms.joinToString(" vs ") { armName(it, names) },
            unitText = unitWords(spec?.get("unit") as? JsonObject),
            todayText = if (status == "active") today[id]?.let { todayWords(it, names) } else null,
        )
    }
}

/** The list state for an answer; empty when there are no comparisons. */
fun comparisonsState(
    result: JsonElement,
    names: Map<String, String>,
    today: Map<String, JsonElement>,
): ComparisonsState {
    val rows = comparisonRows(result, names, today)
    return if (rows.isEmpty()) ComparisonsState.Empty else ComparisonsState.Shown(rows)
}

/** The ids of the active comparisons in a `comparison.list` answer. */
fun activeIds(result: JsonElement): List<String> {
    val comparisons = (result as? JsonObject)?.get("comparisons") as? JsonArray ?: return emptyList()
    return comparisons.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        if (obj.string("status") != "active") null else obj.string("comparison_id")
    }
}

/** The spec in plain words. */
fun specWords(spec: JsonObject?, names: Map<String, String>): String {
    if (spec == null) return ""
    val arms = (spec["arms"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        ?: emptyList()
    val armText = arms.joinToString(" vs ") { armName(it, names) }
    return "Comparing $armText, one ${unitWords(spec["unit"] as? JsonObject)} at a time."
}

/** The schedule summary: units done of planned. */
fun scheduleWords(result: JsonObject?): String {
    if (result == null) return ""
    val done = (result["units_elapsed"] as? JsonPrimitive)?.contentOrNull ?: return ""
    val planned = (result["units_planned"] as? JsonPrimitive)?.contentOrNull ?: return ""
    return "$done of $planned units done"
}

/** A number with at most two decimals, no trailing zeros. */
private fun number(x: Double): String {
    val rounded = round(x * 100) / 100
    return if (rounded == floor(rounded)) rounded.toLong().toString() else rounded.toString()
}

/** A compact `n_by_arm` line, such as "measure-a=3, measure-b=3". */
fun nByArm(element: JsonElement?): String {
    val obj = element as? JsonObject ?: return (element as? JsonPrimitive)?.contentOrNull ?: "?"
    return obj.entries.joinToString(", ") { (key, value) ->
        "$key=${(value as? JsonPrimitive)?.contentOrNull ?: "?"}"
    }
}

/**
 * One compact outcome line: the arms, the difference, its 80% interval and the counts, with
 * "interim" appended while the comparison is still running. It never says an effect is proven
 * (hard rule 6).
 */
fun outcomeLine(effect: JsonObject, interim: Boolean): String {
    val parts = mutableListOf<String>()
    val arm = effect.string("arm")
    val reference = effect.string("reference")
    if (arm != null && reference != null) parts += "$arm vs $reference"
    val diff = (effect["diff"] as? JsonPrimitive)?.doubleOrNull
    val ci80 = effect["ci80"] as? JsonArray
    val low = (ci80?.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
    val high = (ci80?.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
    val effectParts = mutableListOf<String>()
    if (diff != null) effectParts += "diff ${number(diff)}"
    if (low != null && high != null) effectParts += "(80% ${number(low)} to ${number(high)})"
    if (effectParts.isNotEmpty()) parts += effectParts.joinToString(" ")
    parts += "n ${nByArm(effect["n_by_arm"])}"
    if (interim) parts += "interim"
    return parts.joinToString(", ")
}

private fun outcomeLabel(outcome: JsonObject?): String {
    val field = outcome?.string("field")
    if (!field.isNullOrBlank()) return field.replace('_', ' ')
    val kind = outcome?.string("kind")?.replace('_', ' ') ?: "outcome"
    val agg = outcome?.string("agg")
    return if (!agg.isNullOrBlank()) "$kind ($agg)" else kind
}

private fun outcomesArray(result: JsonObject): List<JsonObject> =
    (result["outcomes"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

/** The outcome lines for a comparison's result, reading `result.outcomes[i].itt`. */
fun outcomeLines(result: JsonObject, interim: Boolean): List<String> {
    val outcomes = outcomesArray(result)
    if (outcomes.isEmpty()) return emptyList()
    val includeLabel = outcomes.size > 1
    return outcomes.flatMap { outcome ->
        val label = outcomeLabel(outcome["outcome"] as? JsonObject)
        val itt = outcome["itt"] as? JsonArray ?: return@flatMap emptyList()
        itt.mapNotNull { item ->
            (item as? JsonObject)?.let { effect ->
                val line = outcomeLine(effect, interim)
                if (includeLabel) "$label: $line" else line
            }
        }
    }
}

/** The line for units with no outcome logged (from primary outcome, or first), or null when zero. */
fun unknownWords(result: JsonObject): String? {
    val outcomes = outcomesArray(result)
    val chosen = outcomes.firstOrNull { it.string("role") == "primary" } ?: outcomes.firstOrNull()
        ?: return null
    val n = (chosen["n_unknown"] as? JsonPrimitive)?.intOrNull ?: return null
    return if (n > 0) "$n units with no outcome logged" else null
}

/** Parses per-outcome raw unit observations when present in `result.outcomes`. */
fun outcomePoints(result: JsonObject): List<OutcomePoints> =
    outcomesArray(result).mapNotNull { outcome ->
        val raw = outcome["observations"] as? JsonArray ?: return@mapNotNull null
        val points = raw.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val index = (obj["unit_index"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            val arm = obj.string("arm") ?: return@mapNotNull null
            UnitPoint(
                unitIndex = index,
                arm = arm,
                outcome = (obj["outcome"] as? JsonPrimitive)?.doubleOrNull,
                adherence = obj.string("adherence") ?: "unknown",
                lowCoverage = (obj["low_coverage"] as? JsonPrimitive)?.booleanOrNull ?: false,
            )
        }
        OutcomePoints(
            label = outcomeLabel(outcome["outcome"] as? JsonObject),
            role = outcome.string("role") ?: "secondary",
            points = points,
        )
    }

/** The plain words the engine gives, one line per outcome. */
fun plainWords(answer: JsonElement): List<String> {
    val lines = (answer as? JsonObject)?.get("plain_words") as? JsonArray ?: return emptyList()
    return lines.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
}

/** Read a `comparison.result` answer into the detail the screen shows. */
fun parseDetail(
    id: String,
    status: String,
    spec: JsonObject?,
    names: Map<String, String>,
    answer: JsonElement,
): ComparisonDetail {
    val outer = answer as? JsonObject
    val result = outer?.get("result") as? JsonObject
    val interim = (result?.get("interim") as? JsonPrimitive)?.booleanOrNull ?: false
    return ComparisonDetail(
        id = id,
        status = status,
        active = status == "active",
        specText = specWords(spec, names),
        scheduleText = scheduleWords(result),
        plainWords = plainWords(answer),
        outcomeLines = result?.let { outcomeLines(it, interim) } ?: emptyList(),
        unknownText = result?.let(::unknownWords),
        outcomePoints = result?.let(::outcomePoints) ?: emptyList(),
    )
}

/** The comparisons he has, read when he opens the screen. Nothing is notified (hard rule 3). */
class ComparisonsViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean,
) : ViewModel() {
    private val mutableState = MutableStateFlow<ComparisonsState>(ComparisonsState.Loading)
    val state: StateFlow<ComparisonsState> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            val names = when (val answer = engine.call("measures.list", buildJsonObject { put("gate", "G0") })) {
                is EngineResult.Ok -> measureNames(answer.result)
                is EngineResult.Err -> emptyMap()
            }
            val listed = when (val answer = engine.call("comparison.list")) {
                is EngineResult.Ok -> answer.result
                is EngineResult.Err -> {
                    mutableState.value =
                        ComparisonsState.Failed("Comparisons aren't available: ${answer.message}")
                    return@launch
                }
            }
            val today = mutableMapOf<String, JsonElement>()
            for (id in activeIds(listed)) {
                val answer = engine.call("comparison.today", buildJsonObject { put("comparison_id", id) })
                if (answer is EngineResult.Ok) today[id] = answer.result
            }
            mutableState.value = comparisonsState(listed, names, today)
        }
    }
}

/** One comparison's spec, schedule and result, with the Stop and Add-blocks actions. */
class ComparisonDetailViewModel(
    private val engine: Engine,
    private val comparisonId: String,
    private val ready: suspend () -> Boolean,
) : ViewModel() {
    private val mutableState = MutableStateFlow<ComparisonDetailState>(ComparisonDetailState.Loading)
    val state: StateFlow<ComparisonDetailState> = mutableState.asStateFlow()

    private val mutableMessage = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = mutableMessage.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            val names = when (val answer = engine.call("measures.list", buildJsonObject { put("gate", "G0") })) {
                is EngineResult.Ok -> measureNames(answer.result)
                is EngineResult.Err -> emptyMap()
            }
            val key = buildJsonObject { put("comparison_id", comparisonId) }
            val got = engine.call("comparison.get", key)
            val gotObject = (got as? EngineResult.Ok)?.result as? JsonObject
            val spec = gotObject?.get("spec") as? JsonObject
            val status = gotObject?.string("status") ?: ""
            when (val answer = engine.call("comparison.result", key)) {
                is EngineResult.Ok -> mutableState.value = ComparisonDetailState.Shown(
                    parseDetail(comparisonId, status, spec, names, answer.result),
                )
                is EngineResult.Err -> mutableState.value =
                    ComparisonDetailState.Failed("The result isn't available: ${answer.message}")
            }
        }
    }

    fun stop() = act("comparison.stop", buildJsonObject { put("comparison_id", comparisonId) })

    fun extend(blocks: Int) = act(
        "comparison.extend",
        buildJsonObject {
            put("comparison_id", comparisonId)
            put("extra_blocks", blocks)
        },
    )

    private fun act(op: String, args: JsonObject) {
        viewModelScope.launch {
            when (val answer = engine.call(op, args)) {
                is EngineResult.Ok -> {
                    mutableMessage.value = null
                    refresh()
                }
                is EngineResult.Err -> mutableMessage.value = answer.message
            }
        }
    }
}