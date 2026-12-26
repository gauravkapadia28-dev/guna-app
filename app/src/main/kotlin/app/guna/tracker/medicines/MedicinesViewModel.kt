package app.guna.tracker.medicines

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

// The values the pack schema allows (ADR-001 section 6). They are the schema's words, not
// medicine names or suggestions; the medicines themselves are typed in by him.
val MEDICINE_CLASSES = listOf(
    "stimulant",
    "beta_blocker",
    "antidepressant",
    "antipsychotic",
    "mood_stabiliser",
    "dopamine_agonist",
    "hypnotic",
    "anxiolytic",
    "supplement",
    "other",
)
val MEDICINE_FORMS = listOf("tablet", "capsule", "liquid", "spray", "injection", "patch", "other")
val EFFECT_SIGNALS = listOf(
    "sleepiness",
    "sleep_duration",
    "sleep_latency",
    "appetite",
    "heart_rate",
    "hrv",
    "energy",
    "anxiety",
    "mood",
    "thirst",
    "dryness",
    "heaviness",
    "thermal",
    "bowel",
)
val EFFECT_DIRECTIONS = listOf("up", "down")
val EFFECT_SIZES = listOf("small", "medium", "large")

/** One known effect as the form shows it. A field he hasn't chosen is null, never guessed. */
data class EffectRow(val signal: String? = null, val direction: String? = null, val size: String? = null)

/**
 * The medicine form. Every text is what he typed; a blank optional field becomes an absent
 * field in the record (ADR-003). [doseDetails] and [moreDoses] hold what the form does not
 * show, so an edit keeps them as stored.
 */
data class MedicineForm(
    val id: String? = null,
    val name: String = "",
    val classes: Set<String> = emptySet(),
    val form: String? = null,
    val amount: String = "",
    val unit: String = "",
    val onset: String = "",
    val peak: String = "",
    val duration: String = "",
    val effects: List<EffectRow> = emptyList(),
    val started: String = "",
    val ended: String = "",
    val doseDetails: JsonObject = JsonObject(emptyMap()),
    val moreDoses: List<JsonObject> = emptyList(),
)

data class MedicinesState(
    /** The latest stored version of each medicine, as `pack.medicines` gives them. */
    val medicines: List<JsonObject> = emptyList(),
    val form: MedicineForm? = null,
    val stoppingId: String? = null,
    val lastDay: String = "",
    val message: String? = null,
    val busy: Boolean = false,
)

/**
 * Lists, adds, edits and stops the medicines of the profile (ADR-001 section 6). Nothing is
 * deleted: each save is a new version the engine keeps. The app never suggests a change to a
 * medicine (gate G3).
 */
class MedicinesViewModel(
    private val engine: Engine,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {
    private val mutableState = MutableStateFlow(MedicinesState())
    val state: StateFlow<MedicinesState> = mutableState.asStateFlow()

    init {
        refresh()
    }

    fun startAdd() {
        mutableState.update { it.copy(form = MedicineForm(), stoppingId = null, message = null) }
    }

    fun startEdit(id: String) {
        val record = mutableState.value.medicines.firstOrNull { it.string("id") == id } ?: return
        mutableState.update { it.copy(form = formFor(record), stoppingId = null, message = null) }
    }

    fun editForm(change: (MedicineForm) -> MedicineForm) {
        mutableState.update { state -> state.form?.let { state.copy(form = change(it)) } ?: state }
    }

    fun addEffect() = editForm { it.copy(effects = it.effects + EffectRow()) }

    fun changeEffect(index: Int, change: (EffectRow) -> EffectRow) = editForm { form ->
        form.copy(effects = form.effects.mapIndexed { i, row -> if (i == index) change(row) else row })
    }

    fun removeEffect(index: Int) = editForm { form ->
        form.copy(effects = form.effects.filterIndexed { i, _ -> i != index })
    }

    fun cancelForm() {
        mutableState.update { it.copy(form = null, message = null) }
    }

    /** Checks the form, then writes it as a new version through `medicine.save`. */
    fun saveForm() {
        val state = mutableState.value
        val form = state.form ?: return
        if (state.busy) return
        formProblem(form)?.let { problem ->
            mutableState.update { it.copy(message = problem) }
            return
        }
        val record = buildRecord(form)
        mutableState.update { it.copy(busy = true, message = "Saving...") }
        viewModelScope.launch {
            val answer = engine.call("medicine.save", buildJsonObject { put("medicine", record) })
            mutableState.update {
                when (answer) {
                    is EngineResult.Ok -> it.copy(form = null, busy = false, message = "Saved.")
                    is EngineResult.Err -> it.copy(busy = false, message = "Not saved: ${answer.message}")
                }
            }
            if (answer is EngineResult.Ok) refresh()
        }
    }

    fun startStop(id: String) {
        mutableState.update {
            it.copy(stoppingId = id, lastDay = today().toString(), form = null, message = null)
        }
    }

    fun changeLastDay(text: String) {
        mutableState.update { it.copy(lastDay = text) }
    }

    fun cancelStop() {
        mutableState.update { it.copy(stoppingId = null) }
    }

    /** Sets the last day he typed on the stopped medicine. The engine checks it against the start. */
    fun confirmStop() {
        val state = mutableState.value
        val id = state.stoppingId ?: return
        if (state.busy) return
        val day = state.lastDay.trim()
        if (!isDate(day)) {
            mutableState.update { it.copy(message = "The last day must be YYYY-MM-DD.") }
            return
        }
        mutableState.update { it.copy(busy = true, message = "Stopping...") }
        viewModelScope.launch {
            val answer = engine.call(
                "medicine.stop",
                buildJsonObject {
                    put("id", JsonPrimitive(id))
                    put("ended", JsonPrimitive(day))
                },
            )
            mutableState.update {
                when (answer) {
                    is EngineResult.Ok -> it.copy(stoppingId = null, busy = false, message = "Stopped.")
                    is EngineResult.Err -> it.copy(busy = false, message = "Not stopped: ${answer.message}")
                }
            }
            if (answer is EngineResult.Ok) refresh()
        }
    }

    private fun refresh() {
        viewModelScope.launch {
            val answer = engine.call("pack.medicines")
            mutableState.update {
                when (answer) {
                    is EngineResult.Ok -> it.copy(medicines = medicinesOf(answer.result))
                    is EngineResult.Err -> it.copy(message = "Medicines not loaded: ${answer.message}")
                }
            }
        }
    }
}

/** The next choice after [current] in [options], then none (null), then the first again. */
fun nextOf(options: List<String>, current: String?): String? =
    if (current == null) options.firstOrNull() else options.getOrNull(options.indexOf(current) + 1)

/** The first problem with the form, in words for him, or null if it may be saved. */
internal fun formProblem(form: MedicineForm): String? {
    val curveFields = listOf(form.onset, form.peak, form.duration).count { it.isNotBlank() }
    val start = form.started.trim()
    val end = form.ended.trim()
    return when {
        form.name.isBlank() -> "Give the medicine a name."
        form.classes.isEmpty() -> "Choose at least one class."
        form.amount.isNotBlank() && form.amount.trim().toDoubleOrNull()?.let { it > 0 } != true ->
            "The usual dose must be a number above 0."
        form.amount.isNotBlank() && form.unit.isBlank() -> "Give the unit of the usual dose."
        form.amount.isBlank() && form.unit.isNotBlank() -> "Give the usual dose, or clear the unit."
        curveFields in 1..2 || (curveFields == 3 && curveOf(form) == null) ->
            "Give onset, peak and duration in whole minutes, or leave all three empty."
        form.effects.any { it.signal == null || it.direction == null } ->
            "Choose a signal and a direction for each effect, or remove it."
        start.isNotEmpty() && !isDate(start) -> "The start date must be YYYY-MM-DD."
        end.isNotEmpty() && !isDate(end) -> "The last day must be YYYY-MM-DD."
        start.isNotEmpty() && end.isNotEmpty() && end < start -> "The last day is before the start."
        else -> null
    }
}

/** The record the form describes: only what he typed, with the dose details kept as stored. */
internal fun buildRecord(form: MedicineForm): JsonObject = buildJsonObject {
    form.id?.let { put("id", JsonPrimitive(it)) }
    put("name", JsonPrimitive(form.name.trim()))
    put("classes", JsonArray(MEDICINE_CLASSES.filter { it in form.classes }.map { JsonPrimitive(it) }))
    form.form?.let { put("form", JsonPrimitive(it)) }
    val amount = form.amount.trim().toDoubleOrNull()
    if (amount != null) {
        val first = JsonObject(
            form.doseDetails + mapOf<String, JsonElement>(
                "amount" to JsonPrimitive(amount),
                "unit" to JsonPrimitive(form.unit.trim()),
            ),
        )
        put("doses", JsonArray(listOf(first) + form.moreDoses))
    } else if (form.moreDoses.isNotEmpty()) {
        put("doses", JsonArray(form.moreDoses))
    }
    curveOf(form)?.let { (onset, peak, duration) ->
        put(
            "curve",
            buildJsonObject {
                put("onset_min", JsonPrimitive(onset))
                put("peak_min", JsonPrimitive(peak))
                put("duration_min", JsonPrimitive(duration))
            },
        )
    }
    val effects = form.effects.mapNotNull { row ->
        val signal = row.signal ?: return@mapNotNull null
        val direction = row.direction ?: return@mapNotNull null
        buildJsonObject {
            put("signal", JsonPrimitive(signal))
            put("direction", JsonPrimitive(direction))
            row.size?.let { put("size", JsonPrimitive(it)) }
        }
    }
    if (effects.isNotEmpty()) put("effects", JsonArray(effects))
    form.started.trim().takeIf { it.isNotEmpty() }?.let { put("started", JsonPrimitive(it)) }
    form.ended.trim().takeIf { it.isNotEmpty() }?.let { put("ended", JsonPrimitive(it)) }
}

/** The form for an existing record, with the dose details the form does not show kept aside. */
internal fun formFor(record: JsonObject): MedicineForm {
    val doses = record.objects("doses")
    val first = doses.firstOrNull()
    val curve = record["curve"] as? JsonObject
    return MedicineForm(
        id = record.string("id"),
        name = record.string("name").orEmpty(),
        classes = record.strings("classes").toSet(),
        form = record.string("form"),
        amount = first?.primitive("amount").orEmpty(),
        unit = first?.string("unit").orEmpty(),
        onset = curve?.primitive("onset_min").orEmpty(),
        peak = curve?.primitive("peak_min").orEmpty(),
        duration = curve?.primitive("duration_min").orEmpty(),
        effects = record.objects("effects").map {
            EffectRow(it.string("signal"), it.string("direction"), it.string("size"))
        },
        started = record.string("started").orEmpty(),
        ended = record.string("ended").orEmpty(),
        doseDetails = first?.let { JsonObject(it - "amount" - "unit") } ?: JsonObject(emptyMap()),
        moreDoses = doses.drop(1),
    )
}

private fun curveOf(form: MedicineForm): Triple<Int, Int, Int>? {
    val values = listOf(form.onset, form.peak, form.duration).map { it.trim().toIntOrNull() }
    if (values.any { it == null }) return null
    return Triple(values[0]!!, values[1]!!, values[2]!!)
}

private fun isDate(text: String): Boolean = runCatching { LocalDate.parse(text) }.isSuccess

private fun medicinesOf(result: JsonElement): List<JsonObject> =
    (result as? JsonObject)?.objects("items").orEmpty()

private fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

private fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

private fun JsonObject.primitive(key: String): String? = (this[key] as? JsonPrimitive)?.content
