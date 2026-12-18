package app.guna.tracker.hunch

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** One hunch as `hunches.results` scored it; every score may be unknown (null). */
data class HunchRow(
    val entryId: String,
    val target: String,
    val confidence: Int?,
    val checkBy: String?,
    /** `scored`, `pending`, `unknown`, `awaiting_outcome` or `logged_after_outcome`. */
    val status: String,
    /** `happened`, `did_not_happen` or null. */
    val outcome: String?,
    val brier: Double?,
)

/** A reference (base rate or engine): for how many hunches it exists, its Brier, and his on those. */
data class ReferenceScore(val n: Int, val brier: Double?, val himOnSame: Double?)

/** His mean Brier over a set of hunches, with the two references. */
data class ScoreSummary(
    val n: Int,
    val brier: Double?,
    val climatology: ReferenceScore,
    val ensemble: ReferenceScore,
)

data class CalibrationBand(
    val low: Int,
    val high: Int,
    val n: Int,
    val meanConfidence: Double?,
    val shareHappened: Double?,
)

data class HunchResultsData(
    val hunches: List<HunchRow>,
    val last10: ScoreSummary?,
    val all: ScoreSummary?,
    val calibration: List<CalibrationBand>,
)

private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

private fun parseRow(element: JsonElement): HunchRow? {
    val row = element as? JsonObject ?: return null
    return HunchRow(
        entryId = row.string("entry_id") ?: return null,
        target = row.string("target") ?: return null,
        confidence = row.int("confidence"),
        checkBy = row.string("check_by"),
        status = row.string("status") ?: return null,
        outcome = row.string("outcome"),
        brier = row.number("brier"),
    )
}

private fun parseReference(element: JsonElement?): ReferenceScore {
    val reference = element as? JsonObject
    return ReferenceScore(
        n = reference?.int("n") ?: 0,
        brier = reference?.number("brier"),
        himOnSame = reference?.number("him_on_same"),
    )
}

private fun parseSummary(element: JsonElement?): ScoreSummary? {
    val summary = element as? JsonObject ?: return null
    return ScoreSummary(
        n = summary.int("n") ?: 0,
        brier = summary.number("brier"),
        climatology = parseReference(summary["climatology"]),
        ensemble = parseReference(summary["ensemble"]),
    )
}

private fun parseBand(element: JsonElement): CalibrationBand? {
    val band = element as? JsonObject ?: return null
    return CalibrationBand(
        low = band.int("low") ?: return null,
        high = band.int("high") ?: return null,
        n = band.int("n") ?: 0,
        meanConfidence = band.number("mean_confidence"),
        shareHappened = band.number("share_happened"),
    )
}

/** Reads a `hunches.results` answer, or null if it has no hunch list. */
fun parseHunchResults(result: JsonElement): HunchResultsData? {
    val root = result as? JsonObject ?: return null
    val list = root["hunches"] as? JsonArray ?: return null
    return HunchResultsData(
        hunches = list.mapNotNull(::parseRow),
        last10 = parseSummary(root["last_10"]),
        all = parseSummary(root["all"]),
        calibration = (root["calibration"] as? JsonArray).orEmpty().mapNotNull(::parseBand),
    )
}

private fun hunchCount(n: Int): String = if (n == 1) "1 hunch" else "$n hunches"

/** What the hunch was about, in his words. */
fun targetLabel(target: String): String =
    HunchTarget.entries.firstOrNull { it.id == target }?.label ?: target

private fun score(value: Double?): String =
    if (value == null) "unknown" else String.format(Locale.ROOT, "%.2f", value)

private fun percent(value: Double?): String =
    if (value == null) "none" else String.format(Locale.ROOT, "%.0f%%", value * 100)

/** What a hunch's card says about its score; an unscored one says why, never a zero. */
fun scoreText(row: HunchRow): String = when (row.status) {
    "scored" -> {
        val said = if (row.outcome == "happened") "It happened" else "It did not happen"
        "$said · Brier ${score(row.brier)}"
    }
    "pending" -> "Not scored yet"
    "unknown" -> "Can't score: no phase ratings in the window"
    "awaiting_outcome" -> "Not scored yet: waiting for your answer"
    "logged_after_outcome" -> "Can't score: logged after the outcome"
    else -> "Not scored yet"
}

/** The card's first line: "A low starting · 70% · check by 2026-01-12". */
fun rowTitle(row: HunchRow): String = listOfNotNull(
    targetLabel(row.target),
    row.confidence?.let { "$it%" },
    row.checkBy?.let { "check by $it" },
).joinToString(" · ")

/** The three lines of a summary: his Brier, the base rate's and the engine's. */
fun summaryLines(summary: ScoreSummary): List<String> {
    fun reference(name: String, ref: ReferenceScore): String =
        if (ref.n == 0) {
            "$name: not available"
        } else {
            "$name: ${score(ref.brier)} (${hunchCount(ref.n)}; yours on those: ${score(ref.himOnSame)})"
        }
    return listOf(
        "Your Brier score (lower is better): ${score(summary.brier)} (${summary.n} scored)",
        reference("Base rate", summary.climatology),
        reference("Engine", summary.ensemble),
    )
}

/** One calibration row: the band, how many, how sure he was on average and how often it happened. */
fun bandLine(band: CalibrationBand): String {
    val range = "${band.low}–${band.high}%"
    if (band.n == 0) return "$range: none yet"
    val sure = band.meanConfidence?.let { String.format(Locale.ROOT, "%.0f%%", it) } ?: "unknown"
    val happened = band.shareHappened?.let {
        val ofTen = kotlin.math.round(it * 10).toInt()
        "${percent(it)} (about $ofTen of 10)"
    } ?: "none"
    return "$range: ${hunchCount(band.n)}, you said $sure, happened $happened"
}

sealed interface HunchResultsState {
    data object Loading : HunchResultsState
    data object Empty : HunchResultsState
    data class Shown(val data: HunchResultsData) : HunchResultsState
    data class Failed(val message: String) : HunchResultsState
}

/** "Your hunches": read-only, from `hunches.results`. It never notifies (hard rule 3). */
class HunchResultsViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean,
) : ViewModel() {
    private val mutableState = MutableStateFlow<HunchResultsState>(HunchResultsState.Loading)
    val state: StateFlow<HunchResultsState> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            mutableState.value = when (val answer = engine.call("hunches.results")) {
                is EngineResult.Err -> HunchResultsState.Failed("Hunches aren't available: ${answer.message}")
                is EngineResult.Ok -> {
                    val data = parseHunchResults(answer.result)
                    when {
                        data == null -> HunchResultsState.Failed("The hunch results could not be read")
                        data.hunches.isEmpty() -> HunchResultsState.Empty
                        else -> HunchResultsState.Shown(data)
                    }
                }
            }
        }
    }
}
