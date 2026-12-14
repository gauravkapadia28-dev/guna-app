package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class FormState(
    val kind: KindSpec? = null,
    val loadError: String? = null,
    val input: FormInput = FormInput(),
    val choice: WhenChoice = WhenChoice.Now,
    /** The entry being edited, or null for a new one. */
    val original: EntryVersion? = null,
    /** Where the date and time pickers start. */
    val reference: LocalDateTime? = null,
    val whenError: String? = null,
    /** What choosing "From – to" starts with; null unless the kind takes intervals. */
    val interval: WhenChoice.Interval? = null,
    /**
     * What the day-range control of a stay shows until it is touched; null for other kinds.
     * An edit keeps [choice] `Unchanged`, so saving without touching it never moves the times.
     */
    val dayRange: WhenChoice.DayRange? = null,
    /** Errors the engine reported, by field name. */
    val engineErrors: Map<String, String> = emptyMap(),
    val error: String? = null,
    val saving: Boolean = false,
    val saved: Boolean = false,
    /** The pack's medicines; only loaded for a [MEDICINE_KIND] form. */
    val medicines: List<Medicine> = emptyList(),
    val medicinesError: String? = null,
    /** How much a [FOOD_KIND] form asks. */
    val level: FoodLevel = FoodLevel.MINIMAL,
    /** Dishes and earlier items; only loaded for a [FOOD_KIND] form. */
    val foodItems: List<String> = emptyList(),
) {
    val check: PayloadCheck? get() = kind?.let { checkPayload(it, input) }
    private val whenComplete: Boolean
        get() = (choice as? WhenChoice.Interval)?.let { it.ends() != null } ?: true
    val canSave: Boolean
        get() = check?.ok == true && whenError == null && whenComplete && !saving && !saved
}

/**
 * One entry form: a new entry of [kindId], or a new version of [entryId].
 * [preset] is what a new entry starts with, such as the meal a `food_after` is about.
 */
class FormViewModel(
    private val engine: Engine,
    private val kindId: String,
    private val entryId: String? = null,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
    private val preset: FormInput = FormInput(),
    private val levels: LevelStore = MemoryLevelStore(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(FormState())
    val state: StateFlow<FormState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            val loaded = load()
            mutableState.value = when {
                loaded.kind == null -> loaded
                kindId == MEDICINE_KIND -> withMedicines(loaded)
                kindId == FOOD_KIND ->
                    loaded.copy(level = levels.load(), foodItems = loadFoodItems(engine))
                else -> loaded
            }
        }
    }

    /** Changes how much the food form asks, and remembers it. */
    fun setLevel(level: FoodLevel) {
        levels.save(level)
        mutableState.update { it.copy(level = level) }
    }

    private suspend fun withMedicines(state: FormState): FormState =
        when (val answer = engine.call("pack.medicines")) {
            is EngineResult.Ok -> parseMedicines(answer.result)?.let { state.copy(medicines = it) }
                ?: state.copy(medicinesError = "The medicine list could not be read")
            // An engine without pack import has no medicines yet.
            is EngineResult.Err ->
                if (answer.code == "unknown_op") state else state.copy(medicinesError = answer.message)
        }

    fun pickMedicine(medicine: Medicine) {
        mutableState.update {
            it.copy(
                input = it.input.withMedicine(medicine),
                engineErrors = emptyMap(),
                error = null,
            )
        }
    }

    /** Marks the dose as not taken (or taken again); either way the skip reason is cleared. */
    fun setNotTaken(notTaken: Boolean) {
        change("taken") { input ->
            val marked = input
                .withValue("taken", if (notTaken) JsonPrimitive(false) else null)
                .withValue("skip_reason", null)
            // A skip records no amount, so the pre-filled dose does not tag along.
            if (notTaken) marked.withText("amount", "").withText("unit", "") else marked
        }
    }

    private suspend fun load(): FormState {
        val kinds = when (val answer = engine.call("kinds.list")) {
            is EngineResult.Err -> return FormState(loadError = answer.message)
            is EngineResult.Ok -> parseKinds(answer.result)
        }
        val kind = kinds?.firstOrNull { it.id == kindId }
            ?: return FormState(loadError = "No form for $kindId")
        val now = LocalDateTime.ofInstant(clock(), zone()).truncatedTo(ChronoUnit.MINUTES)
        if (entryId == null) {
            // An interval kind starts empty: "now" would read as going to bed at wake time.
            val dayRange = if (kindId == STAY_KIND) {
                WhenChoice.DayRange(now.toLocalDate(), now.toLocalDate())
            } else {
                null
            }
            val interval = if (kind.interval && dayRange == null) {
                WhenChoice.Interval(now.toLocalDate())
            } else {
                null
            }
            return FormState(
                kind = kind,
                input = preset,
                choice = dayRange ?: interval ?: WhenChoice.Now,
                reference = now,
                interval = interval,
                dayRange = dayRange,
            )
        }

        val args = buildJsonObject { put("entry_id", entryId) }
        val latest = when (val answer = engine.call("store.history", args)) {
            is EngineResult.Err -> return FormState(loadError = answer.message)
            is EngineResult.Ok -> parseEntries(answer.result, "versions")?.lastOrNull()
        } ?: return FormState(loadError = "The entry could not be read")
        val dayRange = if (kindId == STAY_KIND) dayRangeOf(latest.occurred, zone()) else null
        return FormState(
            kind = kind,
            input = inputFrom(kind, latest.payload),
            choice = WhenChoice.Unchanged,
            original = latest,
            reference = LocalDateTime.ofInstant(latest.occurred.start, zone())
                .truncatedTo(ChronoUnit.MINUTES),
            interval = if (kind.interval && dayRange == null) {
                storedInterval(latest.occurred)
            } else {
                null
            },
            dayRange = dayRange,
        )
    }

    /** The stored time as a from–to; the times stay empty unless it is under a day long. */
    private fun storedInterval(stored: Occurred): WhenChoice.Interval {
        fun local(at: Instant) =
            LocalDateTime.ofInstant(at, zone()).truncatedTo(ChronoUnit.MINUTES)
        val end = local(stored.end)
        val length = Duration.between(stored.start, stored.end)
        val isInterval = length < Duration.ofDays(1) && when (stored.precision) {
            "exact" -> length > Duration.ZERO
            "within_30min" -> length > Duration.ofMinutes(30)
            else -> false
        }
        return if (isInterval) {
            WhenChoice.Interval(
                end.toLocalDate(),
                local(stored.start).toLocalTime(),
                end.toLocalTime(),
                stored.precision == "within_30min",
            )
        } else {
            WhenChoice.Interval(end.toLocalDate())
        }
    }

    /** Changes the input of [field], clearing any error the engine gave for it. */
    fun change(field: String, input: (FormInput) -> FormInput) {
        mutableState.update {
            it.copy(input = input(it.input), engineErrors = it.engineErrors - field, error = null)
        }
    }

    fun setWhen(choice: WhenChoice) {
        val today = LocalDate.ofInstant(clock(), zone())
        val problem = when {
            choice is WhenChoice.DayRange -> dayRangeProblem(choice, today)
            isInFuture(choice, zone(), clock()) -> "That time is in the future"
            else -> intervalProblem(choice, zone())
        }
        mutableState.update {
            it.copy(
                choice = choice,
                whenError = problem,
                error = null,
            )
        }
    }

    fun save() {
        val current = mutableState.value
        val check = current.check ?: return
        if (!current.canSave) return
        val original = current.original
        val time = occurred(current.choice, zone(), clock())
        if (original != null && time == null && check.payload == original.payload) {
            mutableState.value = current.copy(saved = true)
            return
        }
        mutableState.value = current.copy(saving = true, error = null, engineErrors = emptyMap())
        viewModelScope.launch {
            val answer = if (original == null) {
                engine.call("store.record", recordArgs(check.payload, time ?: return@launch))
            } else {
                engine.call("store.edit", editArgs(original.entryId, check.payload, time))
            }
            mutableState.update {
                when (answer) {
                    is EngineResult.Ok -> it.copy(saving = false, saved = true)
                    is EngineResult.Err -> failed(it, answer)
                }
            }
        }
    }

    private fun recordArgs(payload: JsonObject, time: Occurred) = buildJsonObject {
        put("kind", kindId)
        put("payload", payload)
        put("occurred", time.toJson())
        put("source", "manual")
    }

    private fun editArgs(id: String, payload: JsonObject, time: Occurred?) = buildJsonObject {
        put("entry_id", id)
        put(
            "changes",
            buildJsonObject {
                put("payload", payload)
                if (time != null) put("occurred", time.toJson())
            },
        )
    }

    private fun failed(state: FormState, error: EngineResult.Err): FormState {
        val field = error.detail?.string("field")
        val onField = error.code == "invalid_payload" &&
            state.kind?.fields.orEmpty().any { it.name == field }
        return if (onField && field != null) {
            state.copy(saving = false, engineErrors = mapOf(field to error.message))
        } else {
            state.copy(saving = false, error = "Not saved: ${error.message}")
        }
    }
}
