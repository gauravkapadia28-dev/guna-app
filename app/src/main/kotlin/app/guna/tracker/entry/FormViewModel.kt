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
    /**
     * What "Over several days" starts with; null unless the kind takes spans (ADR-008). When
     * editing a span, the stored days.
     */
    val span: WhenChoice.Span? = null,
    /** A span's amounts, days off and confidence. */
    val spanInput: SpanInput = SpanInput(),
    /** The days a stored span leaves out; kept when the span is saved again. */
    val exceptDays: List<LocalDate> = emptyList(),
    /** What stops the span's amounts from being saved, by part (`low`, `high`, `days_off`). */
    val spanErrors: Map<String, String> = emptyMap(),
    /** Errors the engine reported, by field name. */
    val engineErrors: Map<String, String> = emptyMap(),
    /** Non-null when an unsaved new-entry draft is available to resume or discard. */
    val pendingDraft: FormDraft? = null,
    val error: String? = null,
    val saving: Boolean = false,
    val saved: Boolean = false,
    /** Logical day rollover hour (0..5) loaded from settings or default. */
    val rolloverHour: Int = DEFAULT_ROLLOVER_HOUR,
    /** Whether the chosen time defaults to `backfilled = true` (earlier logical day). */
    val defaultBackfilled: Boolean = false,
    /** Optional manual override for `backfilled` on new past-day entries. */
    val backfilledOverride: Boolean? = null,
    /** The pack's medicines; only loaded for a [MEDICINE_KIND] form. */
    val medicines: List<Medicine> = emptyList(),
    val medicinesError: String? = null,
    /** How much a [FOOD_KIND] form asks. */
    val level: FoodLevel = FoodLevel.MINIMAL,
    /** Dishes and earlier items; only loaded for a [FOOD_KIND] form. */
    val foodItems: List<String> = emptyList(),
    /** Complete recent confirmed meals (items + portion only); only loaded for [FOOD_KIND]. */
    val recentMeals: List<RecentMeal> = emptyList(),
    /** Human-readable description of the linked meal on a [FOOD_AFTER_KIND] form. */
    val mealLabel: String? = null,
    /** The exposures of the last 24 hours, newest first; only loaded for a new effect check. */
    val exposures: List<ExposureChoice> = emptyList(),
    /** What the exposure being rated is, in words; null while it is unknown or not yet chosen. */
    val exposureName: String? = null,
    val exposuresError: String? = null,
) {
    val check: PayloadCheck? get() = kind?.let { checkPayload(it, input) }

    /**
     * The days the entry is saved over, or null if it is not a span: the chosen span, or the
     * stored one while an edit keeps its time.
     */
    val spanned: WhenChoice.Span?
        get() = when {
            choice is WhenChoice.Span -> choice
            choice == WhenChoice.Unchanged && original?.occurred?.precision == DAY_SPAN -> span
            else -> null
        }
    private val whenComplete: Boolean
        get() = (choice as? WhenChoice.Interval)?.let { it.ends() != null } ?: true

    /** True for an effect check that rates nothing yet: it needs Mind or Body (ADR-010 §1). */
    val needsRating: Boolean
        get() {
            if (kind?.id != EFFECT_CHECK_KIND) return false
            val payload = check?.payload ?: return true
            return "mind" !in payload && "body" !in payload
        }

    /** True for a new effect check that has no exposure yet: the picker comes first. */
    val picksExposure: Boolean
        get() = kind?.id == EFFECT_CHECK_KIND && original == null && "exposure" !in input.values
    val canSave: Boolean
        get() = check?.ok == true && !needsRating && whenError == null && spanErrors.isEmpty() &&
            whenComplete && !saving && !saved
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
    /** The day a new entry is for, as from the calendar; null for today. */
    private val date: LocalDate? = null,
    /** Logical day rollover hour (0..5); entries for an earlier logical day carry `backfilled = true`. */
    private val rolloverHour: () -> Int = { DEFAULT_ROLLOVER_HOUR },
    private val draftStore: UnsavedDraftStore = MemoryUnsavedDraftStore(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(FormState())
    val state: StateFlow<FormState> = mutableState.asStateFlow()

    private var loadedRolloverHour: Int? = null

    init {
        viewModelScope.launch {
            val loaded = load()
            mutableState.value = when {
                loaded.kind == null -> loaded
                kindId == MEDICINE_KIND -> withMedicines(loaded)
                kindId == FOOD_KIND ->
                    loaded.copy(
                        level = levels.load(),
                        foodItems = loadFoodItems(engine),
                        recentMeals = loadRecentMeals(engine),
                    )
                kindId == FOOD_AFTER_KIND -> withMealLabel(loaded)
                kindId == EFFECT_CHECK_KIND -> withExposure(loaded)
                else -> loaded
            }
        }
    }

    /** Changes how much the food form asks, and remembers it. */
    fun setLevel(level: FoodLevel) {
        levels.save(level)
        mutableState.update { it.copy(level = level) }
    }

    /** Repeats a recent meal using only its items and portion (all else stays blank). */
    fun applyMeal(meal: RecentMeal) {
        mutableState.update {
            it.copy(
                input = applyRecentMeal(meal),
                engineErrors = emptyMap(),
                error = null,
            )
        }
    }

    /** Adds an item to a food meal; its key is assigned only when variations are used. */
    fun addFoodItem(name: String) {
        change("items") { addFoodItem(it, name) }
    }

    /** Removes a food item, dropping only its own key and observations. */
    fun removeFoodItem(index: Int) {
        change("items") { removeFoodItem(it, index) }
    }

    /** Sets or clears the pungency variation for an item key (null = whole meal). */
    fun setFoodVariation(key: String?, variation: FoodVariation?) {
        change("variations") { setFoodVariation(it, key, variation) }
    }

    private suspend fun withMealLabel(state: FormState): FormState {
        val mealId = (state.input.values["meal"] as? JsonPrimitive)?.content ?: return state
        val args = buildJsonObject { put("entry_id", mealId) }
        val entry = (engine.call("store.history", args) as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "versions") }?.lastOrNull()
        return state.copy(mealLabel = entry?.let { describeMeal(it) })
    }

    private suspend fun withMedicines(state: FormState): FormState =
        when (val answer = engine.call("pack.medicines")) {
            is EngineResult.Ok -> parseMedicines(answer.result)?.let { state.copy(medicines = it) }
                ?: state.copy(medicinesError = "The medicine list could not be read")
            // An engine without pack import has no medicines yet.
            is EngineResult.Err ->
                if (answer.code == "unknown_op") state else state.copy(medicinesError = answer.message)
        }

    /** Names the exposure being rated, or lists the last 24 hours' exposures to pick from. */
    private suspend fun withExposure(state: FormState): FormState {
        val kind = state.kind ?: return state
        val allowed = kind.fields.firstOrNull { it.name == "exposure" }?.refKinds.orEmpty()
            .toSet().ifEmpty { EXPOSURE_KINDS }
        val kinds = (engine.call("kinds.list") as? EngineResult.Ok)?.let { parseKinds(it.result) }
        val labels = kinds.orEmpty().associate { it.id to it.label }
        val chosen = (state.input.values["exposure"] as? JsonPrimitive)?.content
        if (chosen != null) {
            val args = buildJsonObject { put("entry_id", chosen) }
            val entry = (engine.call("store.history", args) as? EngineResult.Ok)
                ?.let { parseEntries(it.result, "versions") }?.lastOrNull()
            return state.copy(exposureName = entry?.let { describeExposure(labels[it.kind], it) })
        }
        val now = clock()
        val args = buildJsonObject {
            put("start", now.minus(EXPOSURE_WINDOW).toString())
            put("end", now.toString())
            put("exclude_passive", true)
        }
        return when (val answer = engine.call("store.current", args)) {
            is EngineResult.Err -> state.copy(exposuresError = answer.message)
            is EngineResult.Ok -> {
                val entries = parseEntries(answer.result, "entries")
                    ?: return state.copy(exposuresError = "The entries could not be read")
                state.copy(exposures = recentExposures(entries, now, labels, allowed))
            }
        }
    }

    /** Rates [choice], picked from the last 24 hours' exposures. */
    fun pickExposure(choice: ExposureChoice) {
        mutableState.update {
            it.copy(
                input = it.input.withValue("exposure", JsonPrimitive(choice.entryId)),
                exposureName = choice.label,
                engineErrors = it.engineErrors - "exposure",
                error = null,
            )
        }
    }

    /** Goes back to the list of exposures; only for a new effect check. */
    fun changeExposure() {
        mutableState.update {
            if (it.original != null) {
                it
            } else {
                it.copy(input = it.input.withValue("exposure", null), exposureName = null)
            }
        }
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
        loadedRolloverHour = (engine.call("settings.get") as? EngineResult.Ok)
            ?.let { app.guna.tracker.habits.parseRolloverHour(it.result, rolloverHour()) }
        val now = LocalDateTime.ofInstant(clock(), zone()).truncatedTo(ChronoUnit.MINUTES)
        if (entryId == null) {
            val day = date ?: now.toLocalDate()
            // An interval kind starts empty: "now" would read as going to bed at wake time.
            val dayRange = if (kindId == STAY_KIND) WhenChoice.DayRange(day, day) else null
            val interval = if (kind.interval && dayRange == null) WhenChoice.Interval(day) else null
            // A day from the calendar has no time yet: he picks one before it can be saved.
            val onDay = if (date != null && dayRange == null && interval == null) {
                WhenChoice.Part(day, DayPart.MORNING)
            } else {
                null
            }
            val initChoice = dayRange ?: interval ?: onDay ?: WhenChoice.Now
            val pending = if (preset == FormInput() && date == null) {
                draftStore.loadForm(kindId)
            } else {
                null
            }
            return FormState(
                kind = kind,
                input = preset,
                choice = initChoice,
                reference = if (date != null) date.atTime(now.toLocalTime()) else now,
                interval = interval,
                dayRange = dayRange,
                span = if (kind.spanMode != null) WhenChoice.Span(day, day) else null,
                whenError = onDay?.let { "Pick when on $day" },
                rolloverHour = loadedRolloverHour ?: rolloverHour(),
                defaultBackfilled = isBackfilled(initChoice, zone(), clock(), loadedRolloverHour ?: rolloverHour()),
                pendingDraft = pending,
            )
        }

        val args = buildJsonObject { put("entry_id", entryId) }
        val latest = when (val answer = engine.call("store.history", args)) {
            is EngineResult.Err -> return FormState(loadError = answer.message)
            is EngineResult.Ok -> parseEntries(answer.result, "versions")?.lastOrNull()
        } ?: return FormState(loadError = "The entry could not be read")
        val dayRange = if (kindId == STAY_KIND) dayRangeOf(latest.occurred, zone()) else null
        val isSpan = latest.occurred.precision == DAY_SPAN
        val storedSpan = latest.payload[SPAN_KEY] as? JsonObject
        val today = LocalDate.ofInstant(clock(), zone())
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
            span = when {
                isSpan -> spanOf(latest.occurred)
                kind.spanMode != null -> WhenChoice.Span(today, today)
                else -> null
            },
            spanInput = if (isSpan) spanInputOf(storedSpan) else SpanInput(),
            exceptDays = if (isSpan) exceptDaysOf(storedSpan) else emptyList(),
            rolloverHour = loadedRolloverHour ?: rolloverHour(),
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
        mutableState.update { current ->
            val nextInput = input(current.input)
            if (current.original == null && entryId == null) {
                draftStore.saveForm(FormDraft(kindId, nextInput.values, nextInput.texts))
            }
            current.copy(
                input = nextInput,
                pendingDraft = null,
                engineErrors = current.engineErrors - field,
                error = null,
            )
        }
    }

    fun resumeDraft() {
        val draft = mutableState.value.pendingDraft ?: return
        mutableState.update {
            it.copy(input = draft.toFormInput(), pendingDraft = null, error = null)
        }
    }

    fun discardDraft() {
        draftStore.clearForm(kindId)
        mutableState.update { it.copy(pendingDraft = null) }
    }

    fun setBackfilledOverride(value: Boolean?) {
        mutableState.update { it.copy(backfilledOverride = value) }
    }

    fun setWhen(choice: WhenChoice) {
        val today = today()
        val now = clock()
        val problem = when {
            choice is WhenChoice.DayRange -> dayRangeProblem(choice, today)
            isInFuture(choice, zone(), now) -> "That time is in the future"
            else -> intervalProblem(choice, zone())
        }
        val defBackfilled = isBackfilled(choice, zone(), now, loadedRolloverHour ?: rolloverHour())
        mutableState.update {
            spanChecked(
                it.copy(
                    choice = choice,
                    whenError = problem,
                    defaultBackfilled = defBackfilled,
                    backfilledOverride = if (defBackfilled) it.backfilledOverride else null,
                    engineErrors = it.engineErrors - SPAN_FIELDS,
                    error = null,
                ),
            )
        }
    }

    /** Changes a span's amounts, days off or confidence. */
    fun changeSpan(change: (SpanInput) -> SpanInput) {
        mutableState.update {
            spanChecked(
                it.copy(
                    spanInput = change(it.spanInput),
                    engineErrors = it.engineErrors - SPAN_KEY,
                    error = null,
                ),
            )
        }
    }

    private fun today(): LocalDate = LocalDate.ofInstant(clock(), zone())

    /** [state] with the span's problems; the dates' problem shows as the when-error. */
    private fun spanChecked(state: FormState): FormState {
        val kind = state.kind ?: return state
        val range = state.spanned ?: return state.copy(spanErrors = emptyMap())
        val problems = spanProblems(kind, range, state.spanInput, today())
        return state.copy(whenError = problems["dates"], spanErrors = problems - "dates")
    }

    /** The payload to save: the fields, plus the `span` object when saved over days. */
    private fun payloadOf(state: FormState, fields: JsonObject): JsonObject {
        val kind = state.kind ?: return fields
        val range = state.spanned ?: return fields
        val span = spanObject(kind, state.spanInput, state.exceptDays.filter { it in range })
            ?: return fields
        return JsonObject(fields + (SPAN_KEY to span))
    }

    fun save() {
        val current = mutableState.value
        val check = current.check ?: return
        if (!current.canSave) return
        val original = current.original
        val now = clock()
        val time = occurred(current.choice, zone(), now)
        val backfilled = current.backfilledOverride
            ?: isBackfilled(current.choice, zone(), now, loadedRolloverHour ?: rolloverHour())
        val payload = payloadOf(current, check.payload)
        if (original != null && time == null && payload == original.payload) {
            mutableState.value = current.copy(saved = true)
            return
        }
        mutableState.value = current.copy(saving = true, error = null, engineErrors = emptyMap())
        viewModelScope.launch {
            val answer = if (original == null) {
                engine.call("store.record", recordArgs(payload, time ?: return@launch, backfilled))
            } else {
                engine.call("store.edit", editArgs(original.entryId, payload, time))
            }
            mutableState.update {
                when (answer) {
                    is EngineResult.Ok -> {
                        if (original == null) draftStore.clearForm(kindId)
                        it.copy(saving = false, saved = true)
                    }
                    is EngineResult.Err -> failed(it, answer)
                }
            }
        }
    }

    private fun recordArgs(payload: JsonObject, time: Occurred, backfilled: Boolean) = buildJsonObject {
        put("kind", kindId)
        put("payload", payload)
        put("occurred", time.toJson())
        put("source", "manual")
        put("backfilled", backfilled)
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
        // The store refuses a span's days or its `span` object as invalid_args (ADR-008).
        val onSpan = error.code == "invalid_args" && field in SPAN_FIELDS && state.spanned != null
        return if ((onField || onSpan) && field != null) {
            state.copy(saving = false, engineErrors = mapOf(field to error.message))
        } else {
            state.copy(saving = false, error = "Not saved: ${error.message}")
        }
    }
}

/** The fields the store names when it refuses a span: shown beside the span's controls. */
val SPAN_FIELDS = setOf(SPAN_KEY, "occurred", "precision")
