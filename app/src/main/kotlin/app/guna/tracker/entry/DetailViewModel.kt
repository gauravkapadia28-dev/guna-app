package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.hunch.HUNCH_KIND
import app.guna.tracker.hunch.HUNCH_OUTCOME_KIND
import app.guna.tracker.hunch.hunchAnswerDue
import app.guna.tracker.hunch.parseHunchResults
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One meal the user can relink a legacy or broken `food_after` entry to. */
data class MealChoice(val entryId: String, val description: String)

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
        /** True for an "other sign" hunch past its check-by date with no answer yet. */
        val answerDue: Boolean = false,
        /** What was recorded for the hunch, once he answered. */
        val answerNote: String? = null,
        /** What was rated, by exposure entry id, for an [EFFECT_CHECK_KIND] entry. */
        val exposureNames: Map<String, String> = emptyMap(),
        /** The effect checks on this entry, oldest first; empty unless it is an exposure. */
        val checks: List<EffectCheckRow> = emptyList(),
        /** Why a `food_after` meal link is unusable (legacy invalid row), or null if fine. */
        val mealProblem: String? = null,
        /** Recent confirmed meals to relink a `food_after` entry to. */
        val mealChoices: List<MealChoice> = emptyList(),
    ) : DetailState {
        val current: EntryVersion get() = versions.last()

        /** True if he can rate how strongly this entry is felt now. */
        val canCheck: Boolean get() = isExposure(current)
    }
}

class DetailViewModel(
    private val engine: Engine,
    private val entryId: String,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
) : ViewModel() {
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

    /** Relinks a `food_after` entry to another live confirmed meal (new version, history kept). */
    fun fixMealRef(mealId: String) {
        val ready = mutableState.value as? DetailState.Ready ?: return
        val latest = ready.current
        if (latest.kind != FOOD_AFTER_KIND || latest.retracted) return
        val payload = JsonObject(latest.payload + ("meal" to JsonPrimitive(mealId)))
        viewModelScope.launch {
            val answer = engine.call(
                "store.edit",
                buildJsonObject {
                    put("entry_id", entryId)
                    put("changes", buildJsonObject { put("payload", payload) })
                },
            )
            val loaded = load()
            mutableState.value = if (answer is EngineResult.Err && loaded is DetailState.Ready) {
                loaded.copy(error = "Not saved: ${answer.message}")
            } else {
                loaded
            }
        }
    }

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

    /**
     * Records how a hunch turned out. Only offered after its check-by date, and only for an
     * "other sign" hunch, by [hunchAnswerDue]; nothing asks him to (hard rule 3).
     */
    fun answerHunch(happened: Boolean) {
        viewModelScope.launch {
            val shown = mutableState.value as? DetailState.Ready
            if (shown == null || !shown.answerDue) return@launch
            val time = occurred(WhenChoice.Now, zone(), clock()) ?: return@launch
            val args = buildJsonObject {
                put("kind", HUNCH_OUTCOME_KIND)
                put(
                    "payload",
                    buildJsonObject {
                        put("hunch", entryId)
                        put("happened", happened)
                    },
                )
                put("occurred", time.toJson())
                put("source", "manual")
            }
            val answer = engine.call("store.record", args)
            val loaded = load()
            mutableState.value = if (loaded is DetailState.Ready) {
                if (answer is EngineResult.Err) {
                    loaded.copy(error = "Not saved: ${answer.message}")
                } else {
                    loaded.copy(
                        answerDue = false,
                        answerNote = if (happened) "You said: it happened" else "You said: it did not happen",
                    )
                }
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
        val meal = mealInfo(versions.last())
        return DetailState.Ready(
            label = kind?.label ?: versions.last().kind,
            versions = versions,
            // The generic form can't edit a hunch's date or link, so those have no Edit.
            editable = kind != null && !versions.last().retracted &&
                versions.last().kind != HUNCH_KIND && versions.last().kind != HUNCH_OUTCOME_KIND,
            medicineNames = medicines.orEmpty().associate { it.id to it.name },
            mealNames = mealNames(versions),
            answerDue = answerDue(versions.last()),
            exposureNames = exposureNames(versions, kinds.orEmpty().associate { it.id to it.label }),
            checks = checks(versions.last()),
            mealProblem = meal.first,
            mealChoices = meal.second,
        )
    }

    /** Why a legacy `food_after` link is unusable and the live meals that can replace it. */
    private suspend fun mealInfo(latest: EntryVersion): Pair<String?, List<MealChoice>> {
        if (latest.kind != FOOD_AFTER_KIND) return null to emptyList()
        val ref = latest.payload.string("meal")
        val problem = if (ref == null) {
            "No meal is linked."
        } else {
            when (val answer = engine.call("store.history", buildJsonObject { put("entry_id", ref) })) {
                is EngineResult.Err ->
                    if (answer.code == "not_found") "The linked meal no longer exists."
                    else "The linked meal could not be read."
                is EngineResult.Ok -> {
                    val meal = parseEntries(answer.result, "versions")?.lastOrNull()
                    when {
                        meal == null -> "The linked meal could not be read."
                        meal.kind != FOOD_KIND -> "The link points to a ${meal.kind} entry, not a meal."
                        meal.retracted -> "The linked meal was retracted."
                        !meal.confirmed -> "The linked meal is still an unconfirmed draft."
                        meal.occurred.precision == DAY_SPAN ->
                            "The linked entry is a multi-day summary, not a single meal occurrence."
                        else -> null
                    }
                }
            }
        }
        if (problem == null) return null to emptyList()
        val args = buildJsonObject {
            put("kind", FOOD_KIND)
            put("exclude_passive", true)
        }
        val meals = (engine.call("store.current", args) as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }
            .orEmpty()
            .filter { it.occurred.precision != DAY_SPAN }
        val choices = meals.sortedByDescending { it.occurred.start }.take(12)
            .map { MealChoice(it.entryId, describeMeal(it)) }
        return problem to choices
    }

    /** True if the hunch can be answered now: see [hunchAnswerDue]; the engine says if it was. */
    private suspend fun answerDue(latest: EntryVersion): Boolean {
        if (latest.kind != HUNCH_KIND) return false
        val today = LocalDate.ofInstant(clock(), zone())
        if (!hunchAnswerDue(latest, today)) return false
        val answer = engine.call("hunches.results") as? EngineResult.Ok
        val row = answer?.let { parseHunchResults(it.result) }?.hunches
            ?.firstOrNull { it.entryId == entryId }
        // With no reading of the results, offer the question: asking twice does no harm.
        return row == null || row.status == "awaiting_outcome"
    }

    /** The effect checks that rate [exposure]; a failed read shows none. */
    private suspend fun checks(exposure: EntryVersion): List<EffectCheckRow> {
        if (!isExposure(exposure)) return emptyList()
        val args = buildJsonObject { put("kind", EFFECT_CHECK_KIND) }
        val answer = engine.call("store.current", args) as? EngineResult.Ok ?: return emptyList()
        return checksOf(exposure, parseEntries(answer.result, "entries").orEmpty())
    }

    private suspend fun exposureNames(
        versions: List<EntryVersion>,
        labels: Map<String, String>,
    ): Map<String, String> {
        if (versions.last().kind != EFFECT_CHECK_KIND) return emptyMap()
        val ids = versions.mapNotNull { it.payload.string("exposure") }.toSet()
        return ids.mapNotNull { id ->
            val args = buildJsonObject { put("entry_id", id) }
            val answer = engine.call("store.history", args) as? EngineResult.Ok
            val exposure = answer?.let { parseEntries(it.result, "versions") }?.lastOrNull()
            exposure?.let { id to describeExposure(labels[it.kind], it) }
        }.toMap()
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
