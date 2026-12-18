package app.guna.tracker.analysis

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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sqrt

/** Shown when the engine has no forecast to give yet. */
const val NO_FORECAST_LINE = "No forecast yet. It appears after the background analysis has run."

private const val DEFAULTS_SUFFIX = " · from defaults, not your data yet"

/** Range the spec gives each number target; phase is categorical and has none here. */
private class Known(val name: String, val low: Double?, val high: Double?)

/** Targets in the order the home screen shows them. */
private val KNOWN: LinkedHashMap<String, Known> = linkedMapOf(
    "mood.next_day" to Known("Mood tomorrow", -3.0, 3.0),
    "energy.next_day" to Known("Energy tomorrow", -3.0, 3.0),
    "phase.next_day" to Known("Phase tomorrow", null, null),
    "sleep_hours.night" to Known("Sleep tonight, hours", 0.0, 14.0),
    "sleep_quality.night" to Known("Sleep quality tonight", 1.0, 5.0),
    "signs.vata.next_day" to Known("Vāta signs tomorrow", 0.0, 3.0),
    "signs.pitta.next_day" to Known("Pitta signs tomorrow", 0.0, 3.0),
    "signs.kapha.next_day" to Known("Kapha signs tomorrow", 0.0, 3.0),
    "meal_after.heavy.next_day" to Known("Heavy after meals tomorrow, share", 0.0, 1.0),
    "bowel.next_day" to Known("Bowel (Bristol) tomorrow", 1.0, 7.0),
)

private class Component(val w: Double, val mu: Double, val sigma: Double)

private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

private fun oneDecimal(x: Double): String = String.format(Locale.ROOT, "%.1f", x)

/** Mixture or single Gaussian components; null if the shape is not one of those. */
private fun components(distribution: JsonObject): List<Component>? {
    return when (distribution.string("type")) {
        "gaussian" -> {
            val mu = distribution.number("mu") ?: return null
            val sigma = distribution.number("sigma") ?: return null
            listOf(Component(1.0, mu, sigma))
        }
        "mixture" -> {
            val parts = distribution["components"] as? JsonArray ?: return null
            val out = mutableListOf<Component>()
            for (part in parts) {
                val o = part as? JsonObject ?: return null
                out += Component(o.number("w") ?: return null, o.number("mu") ?: return null, o.number("sigma") ?: return null)
            }
            out
        }
        else -> null
    }
}

/** One line for a number target: mean and an 80% band, clipped to the target's range. */
private fun numberLine(name: String, parts: List<Component>, known: Known?): String {
    val mean = parts.sumOf { it.w * it.mu }
    val variance = parts.sumOf { it.w * (it.sigma * it.sigma + it.mu * it.mu) } - mean * mean
    val sd = sqrt(max(variance, 0.0))
    var low = mean - 1.28 * sd
    var high = mean + 1.28 * sd
    known?.low?.let { low = max(it, low) }
    known?.high?.let { high = min(it, high) }
    return "$name: about ${oneDecimal(mean)} (likely ${oneDecimal(low)} to ${oneDecimal(high)})"
}

/** One line for the phase target: its most likely label; ties go to the lower label. */
private fun phaseLine(name: String, probs: JsonObject): String? {
    val byLabel = probs.entries
        .mapNotNull { (k, v) -> k.toIntOrNull()?.let { label -> label to ((v as? JsonPrimitive)?.doubleOrNull ?: return null) } }
        .sortedBy { it.first }
    if (byLabel.isEmpty()) return null
    var best = byLabel.first()
    for (entry in byLabel) if (entry.second > best.second) best = entry
    val label = if (best.first > 0) "+${best.first}" else "${best.first}"
    val percent = round(best.second * 100).toInt()
    val ofTen = round(best.second * 10).toInt()
    return "$name: most likely $label (about $ofTen of 10, $percent%)"
}

/** The forecast lines for one `analysis.forecast_today` answer, in the screen's order. */
fun forecastLines(result: JsonElement): List<String> {
    val forecasts = (result as? JsonObject)?.get("forecasts") as? JsonArray ?: return listOf(NO_FORECAST_LINE)
    if (forecasts.isEmpty()) return listOf(NO_FORECAST_LINE)

    val byTarget = LinkedHashMap<String, JsonObject>()
    for (f in forecasts) {
        val o = f as? JsonObject ?: continue
        val target = o.string("target") ?: continue
        byTarget.putIfAbsent(target, o)
    }

    val lines = mutableListOf<String>()
    // Known targets first, in table order; unknown targets last, in the answer's order.
    val ordered = KNOWN.keys.filter { byTarget.containsKey(it) } + byTarget.keys.filter { it !in KNOWN }
    for (target in ordered) {
        val forecast = byTarget.getValue(target)
        val known = KNOWN[target]
        val name = known?.name ?: target
        val distribution = forecast["distribution"] as? JsonObject ?: continue
        val line = when (distribution.string("type")) {
            "categorical" -> (distribution["probs"] as? JsonObject)?.let { phaseLine(name, it) }
            else -> components(distribution)?.let { numberLine(name, it, known) }
        } ?: continue
        val basis = (forecast["input_report"] as? JsonObject)?.string("basis")
        lines += if (basis == "prior") line + DEFAULTS_SUFFIX else line
    }
    return lines.ifEmpty { listOf(NO_FORECAST_LINE) }
}

/**
 * Today's forecasts for the home screen. Read on each return to the app; shows nothing if the
 * engine answers with an error, as the warnings do. Never notifies (hard rule 3).
 */
class ForecastViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean,
) : ViewModel() {
    private val mutableState = MutableStateFlow<List<String>>(emptyList())
    val state: StateFlow<List<String>> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            mutableState.value = when (val answer = engine.call("analysis.forecast_today", JsonObject(emptyMap()))) {
                is EngineResult.Ok -> forecastLines(answer.result)
                is EngineResult.Err -> emptyList()
            }
        }
    }
}
