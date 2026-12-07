package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
        )
    }
}
