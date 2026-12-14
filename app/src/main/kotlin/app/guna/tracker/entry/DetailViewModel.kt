package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

sealed interface DetailState {
    data object Loading : DetailState
    data class Failed(val message: String) : DetailState

    /** [versions] is oldest first and never empty; [editable] is false for kinds with no form. */
    data class Ready(
        val label: String,
        val versions: List<EntryVersion>,
        val editable: Boolean,
        val error: String? = null,
        /** Medicine names by id, for a [MEDICINE_KIND] entry. */
        val medicineNames: Map<String, String> = emptyMap(),
        /** What was eaten, by meal entry id, for a [FOOD_AFTER_KIND] entry. */
        val mealNames: Map<String, String> = emptyMap(),
    ) : DetailState {
        val current: EntryVersion get() = versions.last()
    }
}

class DetailViewModel(private val engine: Engine, private val entryId: String) : ViewModel() {
    private val mutableState = MutableStateFlow<DetailState>(DetailState.Loading)
    val state: StateFlow<DetailState> = mutableState.asStateFlow()

    private val idArgs = buildJsonObject { put("entry_id", entryId) }

    fun refresh() {
        viewModelScope.launch { mutableState.value = load() }
    }

    /** Writes a retraction version; the history stays (hard rule 4). */
    fun retract() {
        viewModelScope.launch {
            val answer = engine.call("store.retract", idArgs)
            val loaded = load()
            mutableState.value = if (answer is EngineResult.Err && loaded is DetailState.Ready) {
                loaded.copy(error = "Not retracted: ${answer.message}")
            } else {
                loaded
            }
        }
    }

    /** Ends the span earlier, on [to], as a new version (ADR-008 §4). */
    fun endEarlier(to: LocalDate) {
        val version = current() ?: return
        editSpan(endEarlierArgs(version, to)) { "Pick a day before the span's last day" }
    }

    /** Leaves [day] out of the span, as a new version (ADR-008 §4). */
    fun notThisDay(day: LocalDate) {
        val version = current() ?: return
        editSpan(notThisDayArgs(version, day)) {
            "Pick a day inside the span that isn't left out already"
        }
    }

    private fun current(): EntryVersion? = (mutableState.value as? DetailState.Ready)?.current

    private fun editSpan(args: JsonObject?, refused: () -> String) {
        val ready = mutableState.value as? DetailState.Ready ?: return
        if (args == null) {
            mutableState.value = ready.copy(error = refused())
            return
        }
        viewModelScope.launch {
            val answer = engine.call("store.edit", args)
            val loaded = load()
            mutableState.value = if (answer is EngineResult.Err && loaded is DetailState.Ready) {
                loaded.copy(error = "Not saved: ${answer.message}")
            } else {
                loaded
            }
        }
    }

    private suspend fun load(): DetailState {
        val versions = when (val answer = engine.call("store.history", idArgs)) {
            is EngineResult.Err -> return DetailState.Failed(answer.message)
            is EngineResult.Ok -> parseEntries(answer.result, "versions")
        }
        if (versions.isNullOrEmpty()) return DetailState.Failed("The entry could not be read")
        val kinds = (engine.call("kinds.list") as? EngineResult.Ok)?.let { parseKinds(it.result) }
        val kind = kinds?.firstOrNull { it.id == versions.last().kind }
        val medicines = if (versions.last().kind == MEDICINE_KIND) {
            (engine.call("pack.medicines") as? EngineResult.Ok)?.let { parseMedicines(it.result) }
        } else {
            null
        }
        return DetailState.Ready(
            label = kind?.label ?: versions.last().kind,
            versions = versions,
            editable = kind != null && !versions.last().retracted,
            medicineNames = medicines.orEmpty().associate { it.id to it.name },
            mealNames = mealNames(versions),
        )
    }

    private suspend fun mealNames(versions: List<EntryVersion>): Map<String, String> {
        if (versions.last().kind != FOOD_AFTER_KIND) return emptyMap()
        val meals = versions.mapNotNull { it.payload.string("meal") }.toSet()
        return meals.mapNotNull { id ->
            val args = buildJsonObject { put("entry_id", id) }
            val answer = engine.call("store.history", args) as? EngineResult.Ok
            val meal = answer?.let { parseEntries(it.result, "versions") }?.lastOrNull()
            meal?.let { id to describeMeal(it) }
        }.toMap()
    }
}
