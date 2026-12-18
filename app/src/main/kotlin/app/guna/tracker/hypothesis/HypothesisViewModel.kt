package app.guna.tracker.hypothesis

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.habits.HabitItem
import app.guna.tracker.habits.parseHabits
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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

data class HypothesisOutcomeOption(val kind: String, val field: String, val label: String)

val HYPOTHESIS_OUTCOMES = listOf(
    HypothesisOutcomeOption("mood_moment", "mood", "Mood (−3..+3)"),
    HypothesisOutcomeOption("mood_moment", "energy", "Energy (−3..+3)"),
    HypothesisOutcomeOption("phase_rating", "phase", "Phase (−4..+4)"),
    HypothesisOutcomeOption("sleep", "quality", "Sleep quality (1..5)"),
    HypothesisOutcomeOption("low_signs", "fog", "Mental fog (0..3)"),
    HypothesisOutcomeOption("low_signs", "slow_start", "Slow start (0..3)"),
)

data class HypothesisPoint(
    val date: String,
    val outcomeDate: String,
    val trigger: Boolean,
    val value: Double,
    val lag1Delta: Double?,
)

data class HypothesisResult(
    val triggerMeasureId: String,
    val outcomeKind: String,
    val outcomeField: String,
    val lagDays: Int,
    val minPairedDays: Int,
    val nWith: Int,
    val nWithout: Int,
    val scaleMin: Double,
    val scaleMax: Double,
    val status: String, // "shown" | "insufficient_data" | "low_variance"
    val medianDiff: Double?,
    val higherOf10: Int?,
    val summary: String,
    val points: List<HypothesisPoint>,
)

data class HypothesisState(
    val loading: Boolean = true,
    val comparing: Boolean = false,
    val habits: List<HabitItem> = emptyList(),
    val selectedTrigger: String? = null,
    val selectedOutcome: HypothesisOutcomeOption = HYPOTHESIS_OUTCOMES.first(),
    val lagDays: Int = 0,
    val result: HypothesisResult? = null,
    val error: String? = null,
)

fun parseHypothesisResult(element: JsonElement): HypothesisResult? {
    val obj = element as? JsonObject ?: return null
    val points = (obj["points"] as? JsonArray)?.mapNotNull { el ->
        val p = el as? JsonObject ?: return@mapNotNull null
        val value = (p["value"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
        val trigger = (p["trigger"] as? JsonPrimitive)?.booleanOrNull ?: return@mapNotNull null
        HypothesisPoint(
            date = p.string("date") ?: return@mapNotNull null,
            outcomeDate = p.string("outcome_date") ?: return@mapNotNull null,
            trigger = trigger,
            value = value,
            lag1Delta = (p["lag1_delta"] as? JsonPrimitive)?.doubleOrNull,
        )
    }.orEmpty()
    return HypothesisResult(
        triggerMeasureId = obj.string("trigger_measure_id") ?: return null,
        outcomeKind = obj.string("outcome_kind") ?: return null,
        outcomeField = obj.string("outcome_field") ?: return null,
        lagDays = (obj["lag_days"] as? JsonPrimitive)?.intOrNull ?: 0,
        minPairedDays = (obj["min_paired_days"] as? JsonPrimitive)?.intOrNull ?: 15,
        nWith = (obj["n_with"] as? JsonPrimitive)?.intOrNull ?: 0,
        nWithout = (obj["n_without"] as? JsonPrimitive)?.intOrNull ?: 0,
        scaleMin = (obj["scale_min"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
        scaleMax = (obj["scale_max"] as? JsonPrimitive)?.doubleOrNull ?: 1.0,
        status = obj.string("status") ?: "insufficient_data",
        medianDiff = (obj["median_diff"] as? JsonPrimitive)?.doubleOrNull,
        higherOf10 = (obj["higher_of_10"] as? JsonPrimitive)?.intOrNull,
        summary = obj.string("summary") ?: "",
        points = points,
    )
}

/**
 * User-initiated manual hypothesis lab (`I17`). Never generates an automatic correlation feed.
 * Enforces n >= 15 paired days, flat-variance suppression, untruncated axes, and raw points.
 */
class HypothesisViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean = { true },
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : ViewModel() {
    private val mutableState = MutableStateFlow(HypothesisState())
    val state: StateFlow<HypothesisState> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            val args = buildJsonObject {
                put("include_archived", true)
                put("days", 90)
                put("tz", zone().id)
            }
            val habits = (engine.call("habits.list", args) as? EngineResult.Ok)
                ?.let { parseHabits(it.result).first }
                .orEmpty()
            mutableState.update {
                it.copy(
                    loading = false,
                    habits = habits,
                    selectedTrigger = it.selectedTrigger ?: habits.firstOrNull()?.logKey,
                )
            }
        }
    }

    fun selectTrigger(triggerKey: String) =
        mutableState.update { it.copy(selectedTrigger = triggerKey, result = null, error = null) }

    fun selectOutcome(option: HypothesisOutcomeOption) =
        mutableState.update { it.copy(selectedOutcome = option, result = null, error = null) }

    fun setLagDays(lag: Int) =
        mutableState.update { it.copy(lagDays = lag.coerceIn(0, 1), result = null, error = null) }

    fun compare() {
        val current = mutableState.value
        val trigger = current.selectedTrigger ?: return
        mutableState.update { it.copy(comparing = true, error = null) }
        viewModelScope.launch {
            val args = buildJsonObject {
                put("trigger_measure_id", trigger)
                put("outcome_kind", current.selectedOutcome.kind)
                put("outcome_field", current.selectedOutcome.field)
                put("lag_days", current.lagDays)
                put("tz", zone().id)
            }
            when (val res = engine.call("hypothesis.compare", args)) {
                is EngineResult.Ok -> {
                    val parsed = parseHypothesisResult(res.result)
                    mutableState.update {
                        it.copy(
                            comparing = false,
                            result = parsed,
                            error = if (parsed == null) "Could not read comparison." else null,
                        )
                    }
                }
                is EngineResult.Err -> mutableState.update {
                    it.copy(comparing = false, error = res.message)
                }
            }
        }
    }
}
