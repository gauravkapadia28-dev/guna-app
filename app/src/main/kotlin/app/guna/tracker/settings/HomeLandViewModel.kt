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

data class LandOption(val value: String, val label: String)

data class HomeLandState(
    /** The saved land type, or null while it is unset: unset is unknown, never assumed. */
    val chosen: String? = null,
    val options: List<LandOption> = emptyList(),
    val help: String = "",
    val message: String? = null,
)

/** The state in a `settings.get` answer, or null if it doesn't have that shape. */
fun parseHomeLand(result: JsonElement): HomeLandState? {
    val answer = result as? JsonObject ?: return null
    val options = (answer["home_land_options"] as? JsonArray)?.mapNotNull {
        val option = it as? JsonObject ?: return@mapNotNull null
        val value = option.string("value") ?: return@mapNotNull null
        LandOption(value, option.string("label") ?: value)
    } ?: return null
    return HomeLandState(answer.string("home_land"), options, answer.string("home_land_help").orEmpty())
}

/** The kind of land he lives in (no place name or location). The engine keeps the choice. */
class HomeLandViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean,
) : ViewModel() {
    private val mutableState = MutableStateFlow(HomeLandState())
    val state: StateFlow<HomeLandState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            if (ready()) apply(engine.call("settings.get"))
        }
    }

    fun choose(value: String) {
        viewModelScope.launch {
            apply(engine.call("settings.set", buildJsonObject { put("home_land", value) }))
        }
    }

    private fun apply(answer: EngineResult) {
        mutableState.value = when (answer) {
            is EngineResult.Ok -> parseHomeLand(answer.result)
                ?: mutableState.value.copy(message = "The setting could not be read.")
            is EngineResult.Err -> mutableState.value.copy(message = answer.message)
        }
    }
}
