package app.guna.tracker.comparison

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** How many measures a comparison may hold, and how long each part may run (ADR-004 §2). */
const val MIN_ARMS = 2
const val MAX_ARMS = 4
const val MIN_BLOCK_DAYS = 2
const val MAX_BLOCK_DAYS = 7
const val MIN_WASHOUT_HOURS = 0
const val MAX_WASHOUT_HOURS = 72
const val MIN_TARGET_BLOCKS = 6
const val MAX_TARGET_BLOCKS = 60
const val DEFAULT_TARGET_BLOCKS = 14
const val MAX_SECONDARY = 3

const val UNIT_DAY = "day"
const val UNIT_BLOCK = "block"
const val ROLE_PRIMARY = "primary"
const val ROLE_SECONDARY = "secondary"
const val BETTER_HIGHER = "higher"
const val BETTER_LOWER = "lower"

/** The plain words at the top of the form; three sentences at most. */
const val COMPARISON_SETUP_EXPLANATION =
    "The app draws which measure each day or block gets. " +
        "You decide each day whether to follow it. " +
        "Logging what you did keeps the comparison honest."

/** One G0 measure he can pick as an arm, as `measures.list` words it. */
data class MeasureOption(
    val id: String,
    val english: String,
    val mechanism: String,
    val inAnotherComparison: Boolean = false,
)

/** The measures of one mechanism, as they are shown. */
data class MeasureGroup(val mechanism: String, val measures: List<MeasureOption>)

/**
 * The fixed outcome rows the form offers (issue #266). Mood and energy have no preset
 * direction: for him a rise can be the start of a high, so the form has to ask.
 */
enum class OutcomeRow(val label: String, val kind: String, val field: String, val better: String?) {
    MOOD("Mood", "mood_moment", "mood", null),
    ENERGY("Energy", "mood_moment", "energy", null),
    SLEEP_QUALITY("Sleep quality", "sleep", "quality", BETTER_HIGHER),
    VATA_SIGNS("Vāta signs", "body_signs", "signs.vata", BETTER_LOWER),
    PITTA_SIGNS("Pitta signs", "body_signs", "signs.pitta", BETTER_LOWER),
    KAPHA_SIGNS("Kapha signs", "body_signs", "signs.kapha", BETTER_LOWER),
}

/** One row's role, and the direction he chose where the direction is his to choose. */
data class OutcomeChoice(
    val row: OutcomeRow,
    val role: String? = null,
    val better: String? = null,
)

/** The direction that counts as better for this row, or null if he has not said yet. */
fun OutcomeChoice.betterOf(): String? = row.better ?: better

/** Everything the setup form holds. */
data class ComparisonSetupState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val groups: List<MeasureGroup> = emptyList(),
    val arms: List<String> = emptyList(),
    val unitType: String = UNIT_DAY,
    val blockDays: Int = 3,
    val washoutHours: Int = 0,
    val washoutBasis: String? = null,
    val washoutN: Int = 0,
    val armsUnlearned: List<String> = emptyList(),
    val washoutError: String? = null,
    val outcomes: List<OutcomeChoice> = OutcomeRow.entries.map { OutcomeChoice(it) },
    val targetBlocks: Int = DEFAULT_TARGET_BLOCKS,
    val start: LocalDate? = null,
    val tz: String = ZoneId.systemDefault().id,
    val starting: Boolean = false,
    val fieldErrors: Map<String, String> = emptyMap(),
    val error: String? = null,
    val startedId: String? = null,
) {
    /** The unit as `comparison.register` and `comparison.propose_washout` take it. */
    val unit: JsonObject
        get() = if (unitType == UNIT_BLOCK) {
            buildJsonObject {
                put("type", UNIT_BLOCK)
                put("days", blockDays)
            }
        } else {
            buildJsonObject { put("type", UNIT_DAY) }
        }

    val primaryCount: Int get() = outcomes.count { it.role == ROLE_PRIMARY }
    val secondaryCount: Int get() = outcomes.count { it.role == ROLE_SECONDARY }
    val chosen: List<OutcomeChoice> get() = outcomes.filter { it.role != null }
    val missingBetter: List<OutcomeRow> get() = chosen.filter { it.betterOf() == null }.map { it.row }

    val canStart: Boolean
        get() = !loading && loadError == null &&
            arms.size in MIN_ARMS..MAX_ARMS &&
            primaryCount == 1 && secondaryCount <= MAX_SECONDARY && missingBetter.isEmpty() &&
            (unitType == UNIT_DAY || blockDays in MIN_BLOCK_DAYS..MAX_BLOCK_DAYS) &&
            washoutHours in MIN_WASHOUT_HOURS..MAX_WASHOUT_HOURS &&
            targetBlocks in MIN_TARGET_BLOCKS..MAX_TARGET_BLOCKS &&
            start != null && !starting && startedId == null
}

/** [measures] under their mechanisms, each mechanism in first-seen order. */
fun groupByMechanism(measures: List<MeasureOption>): List<MeasureGroup> =
    measures.groupBy { it.mechanism }
        .map { (mechanism, list) -> MeasureGroup(mechanism, list.sortedBy { it.english }) }

/** The measures in a `measures.list` answer; null if it does not have that shape. */
fun parseMeasures(result: JsonElement): List<MeasureOption>? {
    val measures = (result as? JsonObject)?.get("measures") as? JsonArray ?: return null
    return measures.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val id = obj.string("id") ?: return@mapNotNull null
        val english = obj.string("english") ?: return@mapNotNull null
        MeasureOption(id, english, obj.string("mechanism").orEmpty())
    }
}

/** The arms named in a `comparison.get` or `comparison.list` answer; none if absent. */
fun armsOf(result: JsonElement): List<String> {
    val spec = (result as? JsonObject)?.get("spec") as? JsonObject ?: return emptyList()
    val arms = spec["arms"] as? JsonArray ?: return emptyList()
    return arms.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
}

/** What `comparison.propose_washout` answered. */
data class Washout(val hours: Int, val basis: String, val n: Int, val armsUnlearned: List<String>)

/** The washout in a `comparison.propose_washout` answer; null if it does not fit. */
fun parseWashout(result: JsonElement): Washout? {
    val obj = result as? JsonObject ?: return null
    val hours = (obj["hours"] as? JsonPrimitive)?.intOrNull ?: return null
    val basis = obj.string("basis") ?: return null
    val n = (obj["n"] as? JsonPrimitive)?.intOrNull ?: 0
    val unlearned = (obj["arms_unlearned"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    return Washout(hours, basis, n, unlearned)
}

/** The id in a `comparison.register` answer; null if it does not have one. */
fun registeredComparisonId(result: JsonElement): String? =
    (result as? JsonObject)?.string("comparison_id")

/** The line above the washout field. */
fun washoutSuggestion(state: ComparisonSetupState): String? =
    state.washoutBasis?.let { "Suggested washout: ${state.washoutHours} h" }

/** Where the suggested washout came from. */
fun washoutBasisText(state: ComparisonSetupState): String? = when (state.washoutBasis) {
    "learned" -> "from what the app has learned about how long these last (n = ${state.washoutN})"
    "default" -> "a default, nothing learned yet"
    else -> null
}

/** The English name of an arm id, or the id itself if it is not in the list. */
fun measureName(state: ComparisonSetupState, id: String): String =
    state.groups.flatMap { it.measures }.firstOrNull { it.id == id }?.english ?: id

/** The arms with no learned fade time yet, by name (ADR-003). */
fun unlearnedNames(state: ComparisonSetupState): List<String> =
    state.armsUnlearned.map { measureName(state, it) }

/** The spec `comparison.register` takes, built from the form exactly. */
fun specOf(state: ComparisonSetupState): JsonObject = buildJsonObject {
    put("arms", buildJsonArray { state.arms.forEach { add(JsonPrimitive(it)) } })
    put("unit", state.unit)
    put("start", state.start?.toString().orEmpty())
    put("tz", state.tz)
    put("washout_hours", state.washoutHours)
    put("outcomes", buildJsonArray { state.chosen.forEach { add(outcomeJson(it)) } })
    put("target_blocks", state.targetBlocks)
}

/** One outcome row as the engine takes it. */
fun outcomeJson(choice: OutcomeChoice): JsonObject = buildJsonObject {
    put("kind", choice.row.kind)
    put("field", choice.row.field)
    choice.betterOf()?.let { put("better", it) }
    choice.role?.let { put("role", it) }
}

/** Sets up a randomised comparison from engine answers only (ADR-004 §2, issue #266). */
class ComparisonSetupViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean = { true },
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val today: () -> LocalDate = { LocalDate.now(zone) },
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        ComparisonSetupState(start = today().plusDays(1), tz = zone.id),
    )
    val state: StateFlow<ComparisonSetupState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        if (!ready()) return
        val args = buildJsonObject { put("gate", "G0") }
        val measures = when (val answer = engine.call("measures.list", args)) {
            is EngineResult.Err -> {
                mutableState.update {
                    it.copy(loading = false, loadError = "Measures aren't available: ${answer.message}")
                }
                return
            }
            is EngineResult.Ok -> parseMeasures(answer.result)
        }
        if (measures == null) {
            mutableState.update {
                it.copy(loading = false, loadError = "The measure list could not be read")
            }
            return
        }
        val active = loadActiveArms()
        val options = measures.map { it.copy(inAnotherComparison = it.id in active) }
        mutableState.update { it.copy(loading = false, groups = groupByMechanism(options)) }
    }

    private suspend fun loadActiveArms(): Set<String> {
        val listed = engine.call("comparison.list", buildJsonObject { put("status", "active") })
        if (listed !is EngineResult.Ok) return emptySet()
        val items = (listed.result as? JsonObject)?.get("comparisons") as? JsonArray
            ?: return emptySet()
        val arms = mutableSetOf<String>()
        for (item in items) {
            val obj = item as? JsonObject ?: continue
            val fromList = armsOf(obj)
            if (fromList.isNotEmpty()) {
                arms += fromList
                continue
            }
            val id = obj.string("comparison_id") ?: continue
            val got = engine.call("comparison.get", buildJsonObject { put("comparison_id", id) })
            if (got is EngineResult.Ok) arms += armsOf(got.result)
        }
        return arms
    }

    /** Picks or unpicks an arm; an arm of an active comparison cannot be picked. */
    fun toggleArm(id: String) {
        val current = mutableState.value
        val option = current.groups.flatMap { it.measures }.firstOrNull { it.id == id } ?: return
        if (option.inAnotherComparison) return
        val arms = when {
            id in current.arms -> current.arms - id
            current.arms.size < MAX_ARMS -> current.arms + id
            else -> return
        }
        mutableState.update {
            it.copy(arms = arms, fieldErrors = it.fieldErrors - "arms", error = null)
        }
        proposeWashout()
    }

    fun setUnit(type: String) {
        if (type != UNIT_DAY && type != UNIT_BLOCK) return
        mutableState.update { it.copy(unitType = type, fieldErrors = it.fieldErrors - "unit") }
        proposeWashout()
    }

    fun setBlockDays(days: Int) {
        mutableState.update { it.copy(blockDays = days.coerceIn(MIN_BLOCK_DAYS, MAX_BLOCK_DAYS)) }
        proposeWashout()
    }

    fun setWashoutHours(hours: Int) {
        mutableState.update {
            it.copy(
                washoutHours = hours.coerceIn(MIN_WASHOUT_HOURS, MAX_WASHOUT_HOURS),
                fieldErrors = it.fieldErrors - "washout_hours",
            )
        }
    }

    fun setTargetBlocks(blocks: Int) {
        mutableState.update {
            it.copy(
                targetBlocks = blocks.coerceIn(MIN_TARGET_BLOCKS, MAX_TARGET_BLOCKS),
                fieldErrors = it.fieldErrors - "target_blocks",
            )
        }
    }

    fun setStart(date: LocalDate) {
        mutableState.update { it.copy(start = date, fieldErrors = it.fieldErrors - "start") }
    }

    /** Gives a row a role, or takes it out; only one row is primary at a time. */
    fun setOutcomeRole(row: OutcomeRow, role: String?) {
        if (role != null && role != ROLE_PRIMARY && role != ROLE_SECONDARY) return
        mutableState.update { current ->
            current.copy(
                outcomes = current.outcomes.map { choice ->
                    when {
                        choice.row == row -> choice.copy(role = role)
                        role == ROLE_PRIMARY && choice.role == ROLE_PRIMARY ->
                            choice.copy(role = null)
                        else -> choice
                    }
                },
                fieldErrors = current.fieldErrors.filterKeys { !it.startsWith("outcomes") },
            )
        }
    }

    /** Answers "which way is better" for a row that has no preset direction. */
    fun setOutcomeBetter(row: OutcomeRow, better: String) {
        if (better != BETTER_HIGHER && better != BETTER_LOWER) return
        mutableState.update { current ->
            current.copy(
                outcomes = current.outcomes.map {
                    if (it.row == row) it.copy(better = better) else it
                },
                fieldErrors = current.fieldErrors.filterKeys { !it.startsWith("outcomes") },
            )
        }
    }

    private fun proposeWashout() {
        val current = mutableState.value
        if (current.arms.size < MIN_ARMS) {
            mutableState.update { it.copy(washoutBasis = null, washoutError = null) }
            return
        }
        val arms = current.arms
        val unit = current.unit
        viewModelScope.launch {
            val args = buildJsonObject {
                put("arms", buildJsonArray { arms.forEach { add(JsonPrimitive(it)) } })
                put("unit", unit)
            }
            when (val answer = engine.call("comparison.propose_washout", args)) {
                is EngineResult.Ok -> parseWashout(answer.result)?.let { washout ->
                    mutableState.update {
                        it.copy(
                            washoutHours = washout.hours,
                            washoutBasis = washout.basis,
                            washoutN = washout.n,
                            armsUnlearned = washout.armsUnlearned,
                            washoutError = null,
                        )
                    }
                }
                is EngineResult.Err ->
                    mutableState.update { it.copy(washoutError = answer.message) }
            }
        }
    }

    /** Registers the comparison as the form stands, if it is complete. */
    fun start() {
        val current = mutableState.value
        if (!current.canStart) return
        val spec = specOf(current)
        mutableState.update { it.copy(starting = true, fieldErrors = emptyMap(), error = null) }
        viewModelScope.launch {
            if (!ready()) {
                mutableState.update { it.copy(starting = false) }
                return@launch
            }
            val args = buildJsonObject { put("spec", spec) }
            when (val answer = engine.call("comparison.register", args)) {
                is EngineResult.Ok -> {
                    val id = registeredComparisonId(answer.result)
                    mutableState.update {
                        if (id == null) {
                            it.copy(starting = false, error = "The comparison could not be read")
                        } else {
                            it.copy(starting = false, startedId = id)
                        }
                    }
                }
                is EngineResult.Err -> mutableState.update { failed(it, answer) }
            }
        }
    }

    private fun failed(state: ComparisonSetupState, error: EngineResult.Err): ComparisonSetupState {
        val field = error.detail?.string("field")
        return if (error.code == "invalid_args" && field != null) {
            state.copy(starting = false, fieldErrors = mapOf(field to error.message))
        } else {
            state.copy(starting = false, error = "Not started: ${error.message}")
        }
    }
}
