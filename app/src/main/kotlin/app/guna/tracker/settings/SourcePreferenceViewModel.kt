package app.guna.tracker.settings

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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class SourceOption(val value: String, val label: String)

data class SourcePreferenceState(
    val chosen: String = "",
    val options: List<SourceOption> = emptyList(),
    val help: String = "",
    val message: String? = null,
)

/** The state in a `settings.get` answer, or null if it doesn't have that shape. */
fun parseSourcePreference(result: JsonElement): SourcePreferenceState? {
    val answer = result as? JsonObject ?: return null
    val chosen = answer.string("source_preference") ?: return null
    val options = (answer["source_preference_options"] as? JsonArray)?.mapNotNull {
        val option = it as? JsonObject ?: return@mapNotNull null
        val value = option.string("value") ?: return@mapNotNull null
        SourceOption(value, option.string("label") ?: value)
    } ?: return null
    return SourcePreferenceState(chosen, options, answer.string("source_preference_help").orEmpty())
}

/** Which sources measures are drawn from. The engine keeps the choice. */
class SourcePreferenceViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean,
) : ViewModel() {
    private val mutableState = MutableStateFlow(SourcePreferenceState())
    val state: StateFlow<SourcePreferenceState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            if (ready()) apply(engine.call("settings.get"))
        }
    }

    fun choose(value: String) {
        viewModelScope.launch {
            apply(engine.call("settings.set", buildJsonObject { put("source_preference", value) }))
        }
    }

    private fun apply(answer: EngineResult) {
        mutableState.value = when (answer) {
            is EngineResult.Ok -> parseSourcePreference(answer.result)
                ?: mutableState.value.copy(message = "The setting could not be read.")
            is EngineResult.Err -> mutableState.value.copy(message = answer.message)
        }
    }
}
