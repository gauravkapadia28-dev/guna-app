package app.guna.tracker.pulse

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
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

val BASELINE_WINDOWS = listOf(7, 14, 28)
val ARTIFACT_REASONS = listOf(
    "loose_strap" to "Loose strap",
    "illness" to "Illness",
    "travel" to "Travel",
    "other" to "Other",
)

data class BaselinePoint(
    val date: String,
    val value: Double?,
    val excluded: Boolean,
    val excludeReason: String?,
    val median: Double?,
    val q25: Double?,
    val q75: Double?,
    val baselineN: Int,
)

data class OtherSleepReport(
    val entryId: String,
    val start: String,
    val end: String,
    val precision: String,
    val tz: String,
    val quality: Double?,
    val awakenings: Int?,
    val nap: Boolean?,
)

data class FeltDayPoint(
    val date: String,
    val sleepQuality: Double?,
    val awakenings: Double?,
    val mood: Double?,
    val energy: Double?,
    val sleepEntryId: String? = null,
    val otherSleepReports: List<OtherSleepReport> = emptyList(),
)

data class PulseData(
    val windowDays: Int,
    val spanDays: Int,
    val dates: List<String>,
    val sleepHours: List<BaselinePoint>,
    val nightHrLow: List<BaselinePoint>,
    val spo2Percent: List<BaselinePoint>,
    val hrvRmssd: List<BaselinePoint>,
    val skinTempDelta: List<BaselinePoint>,
    val felt: List<FeltDayPoint>,
    val skinTempNote: String,
    val spo2Note: String,
    val mappingNote: String,
)

data class PulseState(
    val loading: Boolean = true,
    val windowDays: Int = 14,
    val data: PulseData? = null,
    val selectedDate: String? = null,
    val error: String? = null,
    val busy: Boolean = false,
)

private fun parsePoints(element: JsonElement?): List<BaselinePoint> =
    (element as? JsonArray)?.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val date = obj.string("date") ?: return@mapNotNull null
        BaselinePoint(
            date = date,
            value = (obj["value"] as? JsonPrimitive)?.doubleOrNull,
            excluded = (obj["excluded"] as? JsonPrimitive)?.booleanOrNull ?: false,
            excludeReason = obj.string("exclude_reason"),
            median = (obj["median"] as? JsonPrimitive)?.doubleOrNull,
            q25 = (obj["q25"] as? JsonPrimitive)?.doubleOrNull,
            q75 = (obj["q75"] as? JsonPrimitive)?.doubleOrNull,
            baselineN = (obj["baseline_n"] as? JsonPrimitive)?.intOrNull ?: 0,
        )
    }.orEmpty()

private fun parseOtherSleepReports(element: JsonElement?): List<OtherSleepReport> =
    (element as? JsonArray)?.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val entryId = obj.string("entry_id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        OtherSleepReport(
            entryId = entryId,
            start = obj.string("start").orEmpty(),
            end = obj.string("end").orEmpty(),
            precision = obj.string("precision").orEmpty(),
            tz = obj.string("tz").orEmpty(),
            quality = (obj["quality"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull,
            awakenings = (obj["awakenings"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull,
            nap = (obj["nap"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull,
        )
    }.orEmpty()

fun parsePulseData(result: JsonElement): PulseData? {
    val obj = result as? JsonObject ?: return null
    val series = obj["series"] as? JsonObject ?: return null
    val notes = obj["notes"] as? JsonObject
    val dates = (obj["dates"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.content }
        .orEmpty()
    val felt = (obj["felt"] as? JsonArray)?.mapNotNull { el ->
        val f = el as? JsonObject ?: return@mapNotNull null
        val date = f.string("date") ?: return@mapNotNull null
        FeltDayPoint(
            date = date,
            sleepQuality = (f["sleep_quality"] as? JsonPrimitive)?.doubleOrNull,
            awakenings = (f["awakenings"] as? JsonPrimitive)?.doubleOrNull,
            mood = (f["mood"] as? JsonPrimitive)?.doubleOrNull,
            energy = (f["energy"] as? JsonPrimitive)?.doubleOrNull,
            sleepEntryId = f.string("sleep_entry_id")?.takeIf { it.isNotBlank() },
            otherSleepReports = parseOtherSleepReports(f["other_sleep_reports"]),
        )
    }.orEmpty()
    return PulseData(
        windowDays = (obj["window_days"] as? JsonPrimitive)?.intOrNull ?: 14,
        spanDays = (obj["span_days"] as? JsonPrimitive)?.intOrNull ?: 28,
        dates = dates,
        sleepHours = parsePoints(series["sleep_hours"]),
        nightHrLow = parsePoints(series["night_hr_low"]),
        spo2Percent = parsePoints(series["spo2_percent"]),
        hrvRmssd = parsePoints(series["hrv_rmssd"]),
        skinTempDelta = parsePoints(series["skin_temp_delta"]),
        felt = felt,
        skinTempNote = notes?.string("skin_temp") ?: "Shown relative to your 14-day median (delta °C).",
        spo2Note = notes?.string("spo2") ?: "Coarse overnight trend only — no single-night cutoffs or medical alerts.",
        mappingNote = notes?.string("mapping") ?: "Felt state and watch signals stay side by side; nothing maps HR/HRV to guṇas.",
    )
}

class PulseViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean = { true },
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : ViewModel() {
    private val mutableState = MutableStateFlow(PulseState())
    val state: StateFlow<PulseState> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            load(mutableState.value.windowDays)
        }
    }

    fun setWindow(days: Int) {
        if (days !in BASELINE_WINDOWS) return
        mutableState.update { it.copy(windowDays = days, loading = true) }
        viewModelScope.launch {
            if (!ready()) return@launch
            load(days)
        }
    }

    fun selectDate(date: String?) {
        mutableState.update { it.copy(selectedDate = date) }
    }

    fun setFlag(date: String, excluded: Boolean, reason: String = "other") {
        mutableState.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val args = buildJsonObject {
                put("date", date)
                put("excluded", excluded)
                put("reason", reason)
            }
            when (val res = engine.call("biometric_flags.set", args)) {
                is EngineResult.Ok -> {
                    mutableState.update { it.copy(busy = false, selectedDate = null) }
                    load(mutableState.value.windowDays)
                }
                is EngineResult.Err -> mutableState.update { it.copy(busy = false, error = res.message) }
            }
        }
    }

    private suspend fun load(windowDays: Int) {
        val args = buildJsonObject {
            put("window_days", windowDays)
            put("span_days", 28)
            put("tz", zone().id)
        }
        when (val res = engine.call("baselines.series", args)) {
            is EngineResult.Ok -> {
                val data = parsePulseData(res.result)
                mutableState.update {
                    it.copy(
                        loading = false,
                        data = data,
                        error = if (data == null) "Could not read baseline series." else null,
                    )
                }
            }
            is EngineResult.Err -> mutableState.update {
                it.copy(loading = false, error = res.message)
            }
        }
    }
}
