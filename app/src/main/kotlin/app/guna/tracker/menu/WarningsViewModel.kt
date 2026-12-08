package app.guna.tracker.menu

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The warning lines in a `menu.warnings` answer; none if it doesn't have that shape. */
fun parseWarnings(result: JsonElement): List<String> {
    val warnings = (result as? JsonObject)?.get("warnings") as? JsonArray ?: return emptyList()
    return warnings.mapNotNull { (it as? JsonObject)?.string("text") }
}

/**
 * What logged measures leave pushing the wrong way. Read when he opens the app, and only
 * shown there: the app never notifies (hard rule 3).
 */
class WarningsViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean,
) : ViewModel() {
    private val mutableState = MutableStateFlow<List<String>>(emptyList())
    val state: StateFlow<List<String>> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            // A failed read shows nothing; the home screen reports engine trouble itself.
            mutableState.value = when (val answer = engine.call("menu.warnings")) {
                is EngineResult.Ok -> parseWarnings(answer.result)
                is EngineResult.Err -> emptyList()
            }
        }
    }
}
