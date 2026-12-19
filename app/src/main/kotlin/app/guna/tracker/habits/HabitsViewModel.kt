package app.guna.tracker.habits

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

const val HABIT_SOFT_CAP = 12
const val MAX_RESERVE_SKIPS = 2

data class HabitDayState(val date: String, val status: String)

data class HabitSummaryUi(
    val days: Int,
    val done: Int,
    val notDone: Int,
    val skipped: Int,
    val unknown: Int,
    val weekDone: Int,
    val weekTarget: Int,
    val reserveSkipsUsed: Int,
    val reserveSkipsTotal: Int,
    val todayStatus: String,
    val dailyStates: List<HabitDayState>,
)

data class HabitItem(
    val habitId: String,
    val label: String,
    val measureId: String?,
    val status: String,
    val cadence: String,
    val targetPerWeek: Int?,
    val skipReservesPerWeek: Int,
    val cue: String?,
    val firstAction: String?,
    val obstaclePlan: String?,
    val summary: HabitSummaryUi?,
) {
    val logKey: String get() = measureId ?: "habit:$habitId"
    val isArchived: Boolean get() = status == "archived"
}

data class SafeMeasureOption(val id: String, val label: String)

data class HabitDraft(
    val habitId: String? = null,
    val label: String = "",
    val measureId: String? = null,
    val cadence: String = "daily",
    val targetPerWeek: Int = 3,
    val skipReservesPerWeek: Int = 1,
    val cue: String = "",
    val firstAction: String = "",
    val obstaclePlan: String = "",
    val status: String = "active",
)

data class HabitsState(
    val loading: Boolean = true,
    val habits: List<HabitItem> = emptyList(),
    val safeMeasures: List<SafeMeasureOption> = emptyList(),
    val activeCount: Int = 0,
    val softCap: Int = HABIT_SOFT_CAP,
    val overSoftCap: Boolean = false,
    val showArchived: Boolean = false,
    val editing: HabitDraft? = null,
    val message: String? = null,
    val error: String? = null,
    val busy: Boolean = false,
)

fun parseHabits(result: JsonElement): Triple<List<HabitItem>, Int, Int> {
    val obj = result as? JsonObject ?: return Triple(emptyList(), 0, HABIT_SOFT_CAP)
    val list = (obj["habits"] as? JsonArray)?.mapNotNull { el ->
        val h = el as? JsonObject ?: return@mapNotNull null
        val id = h.string("habit_id") ?: return@mapNotNull null
        val label = h.string("label") ?: return@mapNotNull null
        val summaryObj = h["summary"] as? JsonObject
        val summary = summaryObj?.let { s ->
            val daysArr = (s["daily_states"] as? JsonArray)?.mapNotNull { dEl ->
                val d = dEl as? JsonObject ?: return@mapNotNull null
                val date = d.string("date") ?: return@mapNotNull null
                HabitDayState(date, d.string("status") ?: "unknown")
            }.orEmpty()
            HabitSummaryUi(
                days = (s["days"] as? JsonPrimitive)?.intOrNull ?: 28,
                done = (s["done"] as? JsonPrimitive)?.intOrNull ?: 0,
                notDone = (s["not_done"] as? JsonPrimitive)?.intOrNull ?: 0,
                skipped = (s["skipped"] as? JsonPrimitive)?.intOrNull ?: 0,
                unknown = (s["unknown"] as? JsonPrimitive)?.intOrNull ?: 0,
                weekDone = (s["week_done"] as? JsonPrimitive)?.intOrNull ?: 0,
                weekTarget = (s["week_target"] as? JsonPrimitive)?.intOrNull ?: 7,
                reserveSkipsUsed = (s["reserve_skips_used_this_week"] as? JsonPrimitive)?.intOrNull ?: 0,
                reserveSkipsTotal = (s["reserve_skips_total"] as? JsonPrimitive)?.intOrNull ?: 0,
                todayStatus = s.string("today_status") ?: "unknown",
                dailyStates = daysArr,
            )
        }
        HabitItem(
            habitId = id,
            label = label,
            measureId = h.string("measure_id"),
            status = h.string("status") ?: "active",
            cadence = h.string("cadence") ?: "daily",
            targetPerWeek = (h["target_per_week"] as? JsonPrimitive)?.intOrNull,
            skipReservesPerWeek = (h["skip_reserves_per_week"] as? JsonPrimitive)?.intOrNull ?: 0,
            cue = h.string("cue"),
            firstAction = h.string("first_action"),
            obstaclePlan = h.string("obstacle_plan"),
            summary = summary,
        )
    }.orEmpty()
    val activeCount = (obj["active_count"] as? JsonPrimitive)?.intOrNull
        ?: list.count { !it.isArchived }
    val softCap = (obj["soft_cap"] as? JsonPrimitive)?.intOrNull ?: HABIT_SOFT_CAP
    return Triple(list, activeCount, softCap)
}

/** Excludes G2 and G3 measures (hard rule 5: never offered or tracked as daily habits). */
fun parseSafeMeasures(result: JsonElement): List<SafeMeasureOption> {
    val arr = (result as? JsonObject)?.get("measures") as? JsonArray ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val gate = obj.string("gate") ?: ""
        if (gate == "G2" || gate == "G3") return@mapNotNull null
        val id = obj.string("id") ?: return@mapNotNull null
        val label = obj.string("english") ?: id
        SafeMeasureOption(id, label)
    }
}

/** One-line calm rolling summary label with zero reset-to-zero streaks. */
fun habitCountText(habit: HabitItem): String {
    val s = habit.summary ?: return "No entries yet"
    return if (habit.cadence == "per_week") {
        "${s.weekDone} of ${s.weekTarget} this week · ${s.done} of ${s.days} days"
    } else {
        "${s.done} of ${s.days} days"
    }
}

class HabitsViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean = { true },
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val onChanged: () -> Unit = {},
) : ViewModel() {
    private val mutableState = MutableStateFlow(HabitsState())
    val state: StateFlow<HabitsState> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            loadInternal(mutableState.value.showArchived)
        }
    }

    fun setShowArchived(show: Boolean) {
        mutableState.update { it.copy(showArchived = show) }
        viewModelScope.launch {
            if (!ready()) return@launch
            loadInternal(show)
        }
    }

    fun startNew() {
        mutableState.update { it.copy(editing = HabitDraft(), error = null, message = null) }
    }

    fun startEdit(item: HabitItem) {
        mutableState.update {
            it.copy(
                editing = HabitDraft(
                    habitId = item.habitId,
                    label = item.label,
                    measureId = item.measureId,
                    cadence = item.cadence,
                    targetPerWeek = item.targetPerWeek ?: 3,
                    skipReservesPerWeek = item.skipReservesPerWeek,
                    cue = item.cue.orEmpty(),
                    firstAction = item.firstAction.orEmpty(),
                    obstaclePlan = item.obstaclePlan.orEmpty(),
                    status = item.status,
                ),
                error = null,
                message = null,
            )
        }
    }

    fun updateDraft(edit: (HabitDraft) -> HabitDraft) {
        mutableState.update { state ->
            state.editing?.let { state.copy(editing = edit(it), error = null) } ?: state
        }
    }

    fun cancelEdit() {
        mutableState.update { it.copy(editing = null, error = null) }
    }

    fun saveDraft() {
        val draft = mutableState.value.editing ?: return
        val label = draft.label.trim()
        if (label.isEmpty()) {
            mutableState.update { it.copy(error = "Give this habit a short name.") }
            return
        }
        mutableState.update { it.copy(busy = true, error = null, message = null) }
        viewModelScope.launch {
            val args = buildJsonObject {
                draft.habitId?.let { put("habit_id", it) }
                put("label", label)
                draft.measureId?.let { put("measure_id", it) }
                put("status", draft.status)
                put("cadence", draft.cadence)
                if (draft.cadence == "per_week") {
                    put("target_per_week", draft.targetPerWeek.coerceIn(1, 7))
                }
                put("skip_reserves_per_week", draft.skipReservesPerWeek.coerceIn(0, MAX_RESERVE_SKIPS))
                if (draft.cue.isNotBlank()) put("cue", draft.cue.trim())
                if (draft.firstAction.isNotBlank()) put("first_action", draft.firstAction.trim())
                if (draft.obstaclePlan.isNotBlank()) put("obstacle_plan", draft.obstaclePlan.trim())
            }
            when (val answer = engine.call("habits.save", args)) {
                is EngineResult.Ok -> {
                    mutableState.update { it.copy(busy = false, editing = null, message = "Saved.") }
                    loadInternal(mutableState.value.showArchived)
                    onChanged()
                }
                is EngineResult.Err -> mutableState.update { it.copy(busy = false, error = answer.message) }
            }
        }
    }

    /** Archives a habit via append-only version update (never deletes history). */
    fun archive(habitId: String) {
        mutableState.update { it.copy(busy = true, error = null, message = null) }
        viewModelScope.launch {
            val args = buildJsonObject { put("habit_id", habitId) }
            when (val answer = engine.call("habits.archive", args)) {
                is EngineResult.Ok -> {
                    mutableState.update { it.copy(busy = false, message = "Archived. History is kept.") }
                    loadInternal(mutableState.value.showArchived)
                    onChanged()
                }
                is EngineResult.Err -> mutableState.update { it.copy(busy = false, error = answer.message) }
            }
        }
    }

    /** Restores an archived habit as active via `habits.save`. */
    fun restore(item: HabitItem) {
        mutableState.update { it.copy(busy = true, error = null, message = null) }
        viewModelScope.launch {
            val args = buildJsonObject {
                put("habit_id", item.habitId)
                put("label", item.label)
                item.measureId?.let { put("measure_id", it) }
                put("status", "active")
                put("cadence", item.cadence)
                item.targetPerWeek?.let { put("target_per_week", it) }
                put("skip_reserves_per_week", item.skipReservesPerWeek)
                item.cue?.let { put("cue", it) }
                item.firstAction?.let { put("first_action", it) }
                item.obstaclePlan?.let { put("obstacle_plan", it) }
            }
            when (val answer = engine.call("habits.save", args)) {
                is EngineResult.Ok -> {
                    mutableState.update { it.copy(busy = false, message = "Restored.") }
                    loadInternal(mutableState.value.showArchived)
                    onChanged()
                }
                is EngineResult.Err -> mutableState.update { it.copy(busy = false, error = answer.message) }
            }
        }
    }

    private suspend fun loadInternal(includeArchived: Boolean) {
        val args = buildJsonObject {
            put("include_archived", includeArchived)
            put("days", 28)
            put("tz", zone().id)
        }
        val measures = (engine.call("measures.list") as? EngineResult.Ok)
            ?.let { parseSafeMeasures(it.result) }
            .orEmpty()
        when (val answer = engine.call("habits.list", args)) {
            is EngineResult.Ok -> {
                val (list, activeCount, softCap) = parseHabits(answer.result)
                val overCap = ((answer.result as? JsonObject)?.get("over_soft_cap") as? JsonPrimitive)
                    ?.booleanOrNull ?: (activeCount > softCap)
                mutableState.update {
                    it.copy(
                        loading = false,
                        habits = list,
                        safeMeasures = measures,
                        activeCount = activeCount,
                        softCap = softCap,
                        overSoftCap = overCap,
                        error = null,
                    )
                }
            }
            is EngineResult.Err -> mutableState.update {
                it.copy(loading = false, safeMeasures = measures, error = answer.message)
            }
        }
    }
}

/** Parses `rollover_hour` from `settings.get`, falling back to [default]. */
fun parseRolloverHour(result: JsonElement, default: Int = 3): Int =
    ((result as? JsonObject)?.get("rollover_hour") as? JsonPrimitive)?.intOrNull ?: default

/** Parses `home_tiles` `{pinned, hidden}` from `settings.get`. */
fun parseHomeTiles(result: JsonElement): Pair<List<String>, List<String>> {
    val obj = (result as? JsonObject)?.get("home_tiles") as? JsonObject
        ?: return emptyList<String>() to emptyList()
    val pinned = (obj["pinned"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    val hidden = (obj["hidden"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    return pinned to hidden
}

/** Parses optional `home_tiles.order` from `settings.get` (empty when absent on legacy stores). */
fun parseHomeTileOrder(result: JsonElement): List<String> {
    val obj = (result as? JsonObject)?.get("home_tiles") as? JsonObject ?: return emptyList()
    return (obj["order"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
}
