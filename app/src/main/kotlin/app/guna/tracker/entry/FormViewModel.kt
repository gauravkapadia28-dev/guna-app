package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.sleep.Bout
import app.guna.tracker.sleep.WAKE_BOUTS_KEY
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
    /** Unresolved new-entry drafts for this shortcut, kept separate from active edits (de06204 #3). */
    val pendingDrafts: List<FormDraft> = emptyList(),
    /** Optional notice after resuming a draft while preserving separate unsaved edits. */
    val draftMessage: String? = null,
    /** Set when the user explicitly clears all variations on an existing meal (A1-1). */
    val explicitClearVariations: Boolean = false,
    /** Inline undo payload after explicitly removing a food item (A2/A3-1). */
    val lastRemovedFood: Pair<Int, String>? = null,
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
    /** What was rated, by exposure entry id, for an [EFFECT_CHECK_KIND] entry. */
    val exposureNames: Map<String, String> = emptyMap(),
    /** The exposures of the last 24 hours, newest first; only loaded for a new effect check. */
    val exposures: List<ExposureChoice> = emptyList(),
    /** What the exposure being rated is, in words; null while it is unknown or not yet chosen. */
    val exposureName: String? = null,
    val exposuresError: String? = null,
    /** Earliest unconfirmed draft/watch version kept in history for comparison when editing sleep. */
    val retainedWatchVersion: EntryVersion? = null,
    /** Blocking sleep wake-bout error (excluded by shortening, overlap, or invalid span). */
    val sleepBoutError: String? = null,
    /** True when a sleep edit/confirm/retract hit a stale-version conflict; user input is kept. */
    val conflict: Boolean = false,
    /** Database instance (`db_id`) bound when opening a confirmed manual food edit (Review C §1). */
    val reviewedInstance: String? = null,
    /** Active zone id for live sleep previews and wake-bout editing. */
    val zoneId: String = ZoneId.systemDefault().id,
) {
    /** The kind with what may be left out of this entry: his own entries ask less than a draft. */
    val formKind: KindSpec?
        get() = if (original == null || original.source == "manual") kind?.forManual() else kind

    /** True when editing an existing confirmed manual `food` entry (routed via `diary.save_meal`). */
    val isConfirmedManualFoodEdit: Boolean
        get() = original != null &&
            original.kind == FOOD_KIND &&
            original.source == "manual" &&
            original.confirmed

    /** A new meal at one time or on one day, saved through `diary.save_meal`; not a span. */
    val isNewMeal: Boolean
        get() = original == null && kind?.id == FOOD_KIND && choice !is WhenChoice.Span

    /**
     * What is unknown may be left out of a confirmed manual meal (ADR-014): a new one, or an
     * edit of one that is not a span.
     */
    val allowSparseFood: Boolean
        get() = isNewMeal || (isConfirmedManualFoodEdit && original?.occurred?.precision != DAY_SPAN)

    /** True for a new meal with nothing filled in: the form saves only what he entered. */
    val emptyNewMeal: Boolean
        get() = isNewMeal && check?.payload?.isEmpty() == true

    /** True when "Date only" is offered: for meals, new or being edited. */
    val offersDateOnly: Boolean
        get() = kind?.id == FOOD_KIND &&
            (original == null || (isConfirmedManualFoodEdit && original.occurred.precision != DAY_SPAN))

    val check: PayloadCheck?
        get() {
            val found = formKind?.let { checkPayload(it, input, allowSparseFood = allowSparseFood) }
                ?: return null
            // Sets are one session, so a stretch of days can't keep them.
            return if (spanned != null && SETS_FIELD in found.payload) {
                found.copy(invalid = found.invalid + (SETS_FIELD to "Remove the sets to save several days"))
            } else {
                found
            }
        }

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
    /** Most recent unresolved draft for this shortcut, or null when none exist. */
    val pendingDraft: FormDraft? get() = pendingDrafts.firstOrNull()

    /** A stored meal using a newer variations format stays read-only, including on edit (A1-1). */
    val readOnlyUnsupported: Boolean
        get() = kind?.id == FOOD_KIND && original != null && hasUnsupportedVariations(input)

    /** True when editing an existing unconfirmed draft sleep (shows separate Save draft & Confirm). */
    val isUnconfirmedSleepDraft: Boolean
        get() = kind?.id == SLEEP_KIND && original != null && !original.confirmed && original.source == "draft"

    val canSave: Boolean
        get() = check?.ok == true && !emptyNewMeal && !needsRating && whenError == null && spanErrors.isEmpty() &&
            sleepBoutError == null && whenComplete && !saving && !saved && !readOnlyUnsupported

    val canConfirmSleepDraft: Boolean
        get() = isUnconfirmedSleepDraft && check?.ok == true && whenError == null &&
            sleepBoutError == null && whenComplete && !saving && !saved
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
    private val pendingActionStore: PendingDiaryActionStore = MemoryPendingDiaryActionStore(),
    /** The exact time a new entry starts at, from a kept time; he can change it. */
    private val markedAt: Instant? = null,
    /** Keeps this kept time's unsaved drafts apart from other new entries. */
    markId: String? = null,
) : ViewModel() {
    private val mutableState = MutableStateFlow(FormState())
    val state: StateFlow<FormState> = mutableState.asStateFlow()

    private var loadedRolloverHour: Int? = null
    private val presetKey: String = formPresetKey(preset) + markId?.let { "mark:$it" }.orEmpty()
    private val markedChoice: WhenChoice? =
        markedAt?.let { WhenChoice.Exact(LocalDateTime.ofInstant(it, zone()).truncatedTo(ChronoUnit.SECONDS)) }
    private val draftStorageKey: String = formDraftKey(kindId, date?.toString(), presetKey)
    private var activeDraftId: String = newDraftId()
    private var activeDraftRevision: Long? = null
    private var activeEditActionKey: String? = null
    private var activeEditActionId: String? = null
    private var activeEditSignature: String? = null
    private var recoveredPendingOccurred: Occurred? = null

    private fun buildActiveDraft(state: FormState): FormDraft = FormDraft(
        kindId = kindId,
        values = state.input.values,
        texts = state.input.texts,
        date = date?.toString(),
        presetKey = presetKey,
        whenEncoded = encodeDraftChoice(state),
        logicalDay = draftLogicalDay(state),
        draftId = activeDraftId,
        revision = activeDraftRevision ?: 0L,
    )

    private fun hasUnsavedActiveEdits(state: FormState): Boolean =
        state.input != preset || activeDraftRevision != null

    private fun saveNewEntryDraft(state: FormState) {
        if (state.original != null || entryId != null) return
        // Each editor session owns its own draftId so typing/saving B never overwrites or
        // clears an unresolved pending draft A (de06204 #3).
        val draft = buildActiveDraft(state)
        if (draft.isEmpty) {
            if (activeDraftRevision != null) {
                draftStore.clearFormDraft(draftStorageKey, activeDraftId, activeDraftRevision)
                activeDraftRevision = null
            }
            return
        }
        val saved = draftStore.saveFormDraft(draft)
        activeDraftRevision = saved.revision
    }

    /**
     * "Now" is resolved when the draft is written, so resuming later never silently
     * relabels the entry to a different day or moves its exact time (B1-1).
     */
    private fun encodeDraftChoice(state: FormState): String? =
        if (state.choice == WhenChoice.Now) {
            val at = LocalDateTime.ofInstant(clock(), zone()).truncatedTo(ChronoUnit.SECONDS)
            encodeWhenChoice(WhenChoice.Exact(at))
        } else {
            encodeWhenChoice(state.choice)
        }

    private fun draftLogicalDay(state: FormState): String =
        (date ?: logicalDate(clock(), zone(), state.rolloverHour)).toString()

    /** Item keys that currently carry an observation, for explicit-removal tracking. */
    private fun observedKeys(input: FormInput): Set<String?> =
        foodVariations(input).map { it.itemKey }.toSet()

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
        mutableState.update { current ->
            val next = current.copy(
                input = applyRecentMeal(meal),
                engineErrors = emptyMap(),
                error = null,
            )
            saveNewEntryDraft(next)
            next
        }
    }

    /** Adds an item to a food meal; its key is assigned only when variations are used. */
    fun addFoodItem(name: String) {
        change("items") { addFoodItem(it, name) }
    }

    /** Parses pasted/typed food text with the shared parser and consumes pending text once. */
    fun addFoodItems(raw: String, keepAsOne: Boolean = false) {
        change("items") { addFoodItems(it, raw, keepAsOne = keepAsOne) }
    }

    /** Moves a dish serving from [fromIndex] to [toIndex], preserving each serving's `item_key`. */
    fun moveFoodItem(fromIndex: Int, toIndex: Int) {
        change("items") { moveFoodItem(it, fromIndex, toIndex) }
    }

    /** Duplicates a dish serving with a fresh key and blank observation (A2/A3-1). */
    fun duplicateFoodItem(index: Int) {
        change("items") { duplicateFoodItem(it, index) }
    }

    /** Removes a food item, dropping only its own key and observations, keeping undo text. */
    fun removeFoodItem(index: Int) {
        val current = mutableState.value
        val items = current.input.list("items")
        val removed = items.getOrNull(index) ?: return
        mutableState.update { state ->
            val nextInput = removeFoodItem(state.input, index)
            val removedObservation = (observedKeys(state.input) - observedKeys(nextInput)).isNotEmpty()
            val next = state.copy(
                input = nextInput,
                explicitClearVariations = state.explicitClearVariations || removedObservation,
                lastRemovedFood = index to removed,
                engineErrors = state.engineErrors - "items",
                error = null,
            )
            saveNewEntryDraft(next)
            next
        }
    }

    /** Restores the most recently removed dish name. */
    fun undoRemoveFoodItem() {
        val (index, name) = mutableState.value.lastRemovedFood ?: return
        mutableState.update { state ->
            val next = state.copy(
                input = insertFoodItem(state.input, index, name),
                lastRemovedFood = null,
                error = null,
            )
            saveNewEntryDraft(next)
            next
        }
    }

    /** Sets or clears the pungency variation for an item key (null = whole meal). */
    fun setFoodVariation(key: String?, variation: FoodVariation?) {
        mutableState.update { state ->
            val nextInput = setFoodVariation(state.input, key, variation)
            val removedObservation = (observedKeys(state.input) - observedKeys(nextInput)).isNotEmpty()
            val next = state.copy(
                input = nextInput,
                explicitClearVariations = state.explicitClearVariations || removedObservation,
                engineErrors = state.engineErrors - "variations",
                error = null,
            )
            saveNewEntryDraft(next)
            next
        }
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
        mutableState.update { current ->
            val next = current.copy(
                input = current.input.withValue("exposure", JsonPrimitive(choice.entryId)),
                exposureName = choice.label,
                engineErrors = current.engineErrors - "exposure",
                error = null,
            )
            saveNewEntryDraft(next)
            next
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
        mutableState.update { current ->
            val next = current.copy(
                input = current.input.withMedicine(medicine),
                engineErrors = emptyMap(),
                error = null,
            )
            saveNewEntryDraft(next)
            next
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
            // A meal needs no time at all, so it keeps just the day he picked.
            val dateOnly = if (date != null && kindId == FOOD_KIND) WhenChoice.DateOnly(day) else null
            val onDay = if (date != null && dayRange == null && interval == null && dateOnly == null) {
                WhenChoice.Part(day, DayPart.MORNING)
            } else {
                null
            }
            // A stay is whole days, so a kept time can't be its start. An interval needs both
            // ends typed by him: a kept instant would stand in for one end and fake the other.
            val marked = markedChoice.takeIf { dayRange == null && interval == null }
            val initChoice = marked ?: dayRange ?: interval ?: dateOnly ?: onDay ?: WhenChoice.Now
            val pending = draftStore.loadFormDrafts(draftStorageKey)
                .filter { it.draftId != activeDraftId }
                .asReversed()
            return FormState(
                kind = kind,
                input = preset,
                choice = initChoice,
                reference = if (date != null) date.atTime(now.toLocalTime()) else now,
                interval = interval,
                dayRange = dayRange,
                span = if (kind.spanMode != null) WhenChoice.Span(day, day) else null,
                whenError = when {
                    marked != null -> null
                    onDay != null -> "Pick when on $day"
                    dateOnly != null && isInFuture(dateOnly, zone(), clock(), activeRollover()) ->
                        "That time is in the future"
                    else -> null
                },
                rolloverHour = loadedRolloverHour ?: rolloverHour(),
                defaultBackfilled = isBackfilled(initChoice, zone(), clock(), loadedRolloverHour ?: rolloverHour()),
                pendingDrafts = pending,
                zoneId = zone().id,
            )
        }

        val args = buildJsonObject { put("entry_id", entryId) }
        val versions = when (val answer = engine.call("store.history", args)) {
            is EngineResult.Err -> return FormState(loadError = answer.message)
            is EngineResult.Ok -> parseEntries(answer.result, "versions")
        }
        if (versions.isNullOrEmpty()) return FormState(loadError = "The entry could not be read")
        val latest = versions.last()
        val dayRange = if (kindId == STAY_KIND) dayRangeOf(latest.occurred, zone()) else null
        val isSpan = latest.occurred.precision == DAY_SPAN
        val storedSpan = latest.payload[SPAN_KEY] as? JsonObject
        val today = clock().atZone(zone()).toLocalDate()
        val isConfirmedManualFood =
            latest.kind == FOOD_KIND && latest.source == "manual" && latest.confirmed
        // Bind database instance at load time, never at save time (Review C §1).
        val reviewedInstance = if (isConfirmedManualFood) databaseId(engine) else null
        var initialInput = inputFrom(kind, latest.payload)
        var initialChoice: WhenChoice = WhenChoice.Unchanged
        var initialClearVariations = false
        var initialConflict = false
        var initialError: String? = null
        activeEditActionKey = null
        activeEditActionId = null
        activeEditSignature = null
        recoveredPendingOccurred = null
        val effectiveZone = if (kind.id == SLEEP_KIND) {
            runCatching { ZoneId.of(latest.occurred.tz) }.getOrDefault(zone())
        } else {
            zone()
        }
        if (isConfirmedManualFood) {
            val pendingKey = pendingEditActionKey(latest.entryId, latest.version)
            val existingPending = pendingActionStore.load(pendingKey)
            if (existingPending != null) {
                if (reviewedInstance != null && existingPending.instance != reviewedInstance) {
                    initialConflict = true
                    initialError = "The database changed since you opened this meal. Your edits are kept below."
                } else if (reviewedInstance != null && existingPending.instance == reviewedInstance) {
                    val restoredPayload = existingPending.payloadJson?.let { raw ->
                        runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                    }
                    if (restoredPayload != null) {
                        initialInput = inputFrom(kind, restoredPayload)
                        initialClearVariations = existingPending.clearVariations
                        val pendingOcc = pendingOccurred(existingPending)
                        if (pendingOcc != null) {
                            recoveredPendingOccurred = pendingOcc
                            val pendingZone = runCatching { ZoneId.of(pendingOcc.tz) }
                                .getOrDefault(effectiveZone)
                            restoreWhenChoice(pendingOcc, pendingZone)?.let { initialChoice = it }
                        }
                        activeEditActionKey = pendingKey
                        activeEditActionId = existingPending.actionId
                        activeEditSignature = pendingSignature(existingPending)
                    }
                }
            }
        }
        val retainedWatch = if (kind.id == SLEEP_KIND && latest.source == "draft") {
            versions.firstOrNull { it.source == "draft" && it.version < latest.version }
                ?: versions.firstOrNull { it.source == "draft" }
        } else {
            null
        }
        val loadedState = FormState(
            kind = kind,
            input = initialInput,
            choice = initialChoice,
            original = latest,
            // Without a recorded time the pickers start from the clock, never from the envelope.
            reference = latest.occurred.localDate?.atTime(now.toLocalTime())
                ?: LocalDateTime.ofInstant(latest.occurred.start, effectiveZone)
                    .truncatedTo(ChronoUnit.MINUTES),
            interval = if (kind.interval && dayRange == null) {
                storedInterval(latest.occurred, effectiveZone)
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
            explicitClearVariations = initialClearVariations,
            conflict = initialConflict,
            error = initialError,
            rolloverHour = loadedRolloverHour ?: rolloverHour(),
            retainedWatchVersion = retainedWatch,
            reviewedInstance = reviewedInstance,
            zoneId = effectiveZone.id,
        )
        return sleepChecked(loadedState)
    }

    /** The stored time as a from–to; the times stay empty unless it is under a day long. */
    private fun storedInterval(stored: Occurred, activeZone: ZoneId = zone()): WhenChoice.Interval {
        fun local(at: Instant) =
            LocalDateTime.ofInstant(at, activeZone).truncatedTo(ChronoUnit.MINUTES)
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
            val next = sleepChecked(
                current.copy(
                    input = nextInput,
                    engineErrors = current.engineErrors - field,
                    error = null,
                ),
            )
            saveNewEntryDraft(next)
            next
        }
    }

    /** Adds a user-entered awake period (`from = "manual"`), keeping list sorted. */
    fun addWakeBout(start: Instant, end: Instant) {
        change(WAKE_BOUTS_KEY) { input ->
            val current = wakeBoutsOrNull(input).orEmpty()
            withWakeBouts(input, current + Bout(start, end, "manual"))
        }
    }

    /** Replaces the awake period at [index] with new times (`from = "manual"`). */
    fun updateWakeBout(index: Int, start: Instant, end: Instant) {
        change(WAKE_BOUTS_KEY) { input ->
            val current = wakeBoutsOrNull(input).orEmpty()
            if (index !in current.indices) return@change input
            val updated = current.toMutableList().apply {
                this[index] = Bout(start, end, "manual")
            }
            withWakeBouts(input, updated)
        }
    }

    /** Removes the awake period at [index]; removing the last one keeps `[]` (confirmed empty). */
    fun removeWakeBout(index: Int) {
        change(WAKE_BOUTS_KEY) { input ->
            val current = wakeBoutsOrNull(input) ?: return@change input
            if (index !in current.indices) return@change input
            withWakeBouts(input, current.filterIndexed { i, _ -> i != index })
        }
    }

    /** Explicitly records confirmed empty awake periods (`wake_bouts: []`). */
    fun setWakeBoutsEmptyConfirmed() {
        change(WAKE_BOUTS_KEY) { input -> withWakeBouts(input, emptyList()) }
    }

    /** Clears `wake_bouts` back to unknown (omitted from payload). */
    fun clearWakeBoutsToUnknown() {
        change(WAKE_BOUTS_KEY) { input -> withWakeBouts(input, null) }
    }

    /** Reloads the entry after a conflict, replacing the stale copy with the latest version. */
    fun reviewUpdatedRecord() {
        val current = mutableState.value
        if (entryId == null) return
        val keyToClear = activeEditActionKey ?: current.original?.takeIf {
            current.isConfirmedManualFoodEdit
        }?.let { pendingEditActionKey(it.entryId, it.version) }
        keyToClear?.let { pendingActionStore.clear(it, activeEditActionId) }
        activeEditActionKey = null
        activeEditActionId = null
        activeEditSignature = null
        recoveredPendingOccurred = null
        viewModelScope.launch {
            val loaded = load()
            mutableState.value = loaded.copy(conflict = false, error = null)
        }
    }

    fun resumeDraft() {
        mutableState.value.pendingDraft?.let { resumeDraft(it) }
    }

    /**
     * Switches the active editor to [draft]. If the active session already has unsaved edits,
     * those edits are saved as their own separate draft first so resuming A never silently
     * replaces B's unsaved work (de06204 #3).
     */
    fun resumeDraft(draft: FormDraft) {
        val current = mutableState.value
        val keptPrevious = if (current.original == null && hasUnsavedActiveEdits(current)) {
            val savedCurrent = draftStore.saveFormDraft(buildActiveDraft(current))
            activeDraftRevision = savedCurrent.revision
            savedCurrent
        } else {
            null
        }
        activeDraftId = draft.draftId
        activeDraftRevision = draft.revision
        val restoredWhen = decodeWhenChoice(draft.whenEncoded)
        val remaining = draftStore.loadFormDrafts(draftStorageKey)
            .filter { it.draftId != activeDraftId }
            .asReversed()
        mutableState.update { state ->
            val next = state.copy(
                input = draft.toFormInput(),
                choice = restoredWhen ?: state.choice,
                pendingDrafts = remaining,
                draftMessage = if (keptPrevious != null) {
                    "Draft resumed. Your previous unsaved edits were kept as another draft."
                } else {
                    null
                },
                error = null,
            )
            if (restoredWhen != null) {
                spanChecked(
                    next.copy(
                        whenError = when {
                            restoredWhen is WhenChoice.DayRange -> dayRangeProblem(restoredWhen, today())
                            isInFuture(restoredWhen, zone(), clock(), activeRollover()) -> "That time is in the future"
                            else -> intervalProblem(restoredWhen, zone())
                        },
                        defaultBackfilled = isBackfilled(
                            restoredWhen, zone(), clock(), loadedRolloverHour ?: rolloverHour(),
                        ),
                    ),
                )
            } else {
                next
            }
        }
    }

    fun discardDraft() {
        mutableState.value.pendingDraft?.let { discardDraft(it) }
    }

    /** Compare-and-clear discard: refuses to remove a draft modified concurrently (de06204 #3). */
    fun discardDraft(draft: FormDraft) {
        val cleared = draftStore.clearFormDraft(
            draftStorageKey,
            draft.draftId,
            expectedRevision = draft.revision,
        )
        val remaining = draftStore.loadFormDrafts(draftStorageKey)
            .filter { it.draftId != activeDraftId }
            .asReversed()
        mutableState.update {
            it.copy(
                pendingDrafts = remaining,
                draftMessage = if (cleared) null else "That draft changed and was kept.",
            )
        }
    }

    fun setBackfilledOverride(value: Boolean?) {
        mutableState.update { it.copy(backfilledOverride = value) }
    }

    fun setWhen(choice: WhenChoice) {
        recoveredPendingOccurred = null
        val today = today()
        val now = clock()
        val problem = when {
            choice is WhenChoice.DayRange -> dayRangeProblem(choice, today)
            isInFuture(choice, zone(), now, activeRollover()) -> "That time is in the future"
            else -> intervalProblem(choice, zone())
        }
        val defBackfilled = isBackfilled(choice, zone(), now, loadedRolloverHour ?: rolloverHour())
        mutableState.update { current ->
            val next = sleepChecked(
                spanChecked(
                    current.copy(
                        choice = choice,
                        whenError = problem,
                        defaultBackfilled = defBackfilled,
                        backfilledOverride = if (defBackfilled) current.backfilledOverride else null,
                        engineErrors = current.engineErrors - SPAN_FIELDS,
                        error = null,
                    ),
                ),
            )
            saveNewEntryDraft(next)
            next
        }
    }

    /** Changes a span's amounts, days off or confidence. */
    fun changeSpan(change: (SpanInput) -> SpanInput) {
        mutableState.update { current ->
            val next = spanChecked(
                current.copy(
                    spanInput = change(current.spanInput),
                    engineErrors = current.engineErrors - SPAN_KEY,
                    error = null,
                ),
            )
            saveNewEntryDraft(next)
            next
        }
    }

    private fun activeRollover(): Int = loadedRolloverHour ?: rolloverHour()

    private fun today(): LocalDate = clock().atZone(zone()).toLocalDate()

    /** [state] with the span's problems; the dates' problem shows as the when-error. */
    private fun spanChecked(state: FormState): FormState {
        val kind = state.kind ?: return state
        val range = state.spanned ?: return state.copy(spanErrors = emptyMap())
        val problems = spanProblems(kind, range, state.spanInput, today())
        return state.copy(whenError = problems["dates"], spanErrors = problems - "dates")
    }

    /** Active zone for a sleep edit (keeps the entry's own tz), else the device zone. */
    private fun activeZone(state: FormState): ZoneId =
        if (state.kind?.id == SLEEP_KIND) {
            runCatching { ZoneId.of(state.zoneId) }.getOrDefault(zone())
        } else {
            zone()
        }

    /** Validates sleep `wake_bouts` against the candidate interval without silently trimming. */
    private fun sleepChecked(state: FormState): FormState {
        if (state.kind?.id != SLEEP_KIND) return state.copy(sleepBoutError = null)
        val bouts = wakeBoutsOrNull(state.input) ?: return state.copy(sleepBoutError = null)
        val activeZone = activeZone(state)
        val range = occurred(state.choice, activeZone, clock()) ?: state.original?.occurred
            ?: return state.copy(sleepBoutError = null)
        return state.copy(
            sleepBoutError = sleepBoutsValidationError(range.start, range.end, bouts, activeZone),
        )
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
        val checked = sleepChecked(mutableState.value)
        if (checked.sleepBoutError != null) {
            mutableState.value = checked.copy(error = "Cannot save yet: ${checked.sleepBoutError}")
            return
        }
        val current = checked
        val check = current.check ?: return
        if (!current.canSave) return
        val original = current.original
        val now = clock()
        val time = if (recoveredPendingOccurred != null && current.choice != WhenChoice.Unchanged) {
            recoveredPendingOccurred
        } else if (markedAt != null && current.choice == markedChoice && current.kind?.interval != true) {
            // The instant itself: a local time is ambiguous in the repeated hour.
            markedAt.truncatedTo(ChronoUnit.SECONDS).let { Occurred(it, it, "exact", zone().id) }
        } else {
            occurred(current.choice, activeZone(current), now, activeRollover())
        }
        val backfilled = current.backfilledOverride
            ?: isBackfilled(current.choice, zone(), now, loadedRolloverHour ?: rolloverHour())
        val payload = payloadOf(current, check.payload)
        if (original != null && time == null && payload == original.payload) {
            if (original.kind == SLEEP_KIND) {
                // Verify the record has not changed in the background before silently closing.
                mutableState.value = current.copy(saving = true, error = null)
                viewModelScope.launch {
                    val args = buildJsonObject { put("entry_id", original.entryId) }
                    val latest = (engine.call("store.history", args) as? EngineResult.Ok)
                        ?.let { parseEntries(it.result, "versions")?.lastOrNull() }
                    mutableState.value = when {
                        latest != null && latest.version != original.version -> current.copy(
                            saving = false,
                            conflict = true,
                            error = "This sleep changed since you opened it. Your edits are kept below.",
                        )
                        else -> current.copy(saving = false, saved = true)
                    }
                }
            } else {
                mutableState.value = current.copy(saved = true)
            }
            return
        }
        if (original == null && time == null) {
            mutableState.value = current.copy(whenError = "Pick a valid past time before saving.")
            return
        }
        if (current.isNewMeal) {
            saveMeal(current, payload, time!!, backfilled)
            return
        }
        mutableState.value = current.copy(saving = true, error = null, conflict = false, engineErrors = emptyMap())
        viewModelScope.launch {
            val isConfirmedManualFood = current.isConfirmedManualFoodEdit
            val boundInstance = current.reviewedInstance
            var dispatchedAction: Pair<String, String>? = null
            val answer = when {
                original == null -> engine.call("store.record", recordArgs(payload, time!!, backfilled))
                isConfirmedManualFood -> {
                    // Fail safely when load-time database instance binding is missing; never fall back to store.edit.
                    if (boundInstance.isNullOrBlank()) {
                        mutableState.update {
                            it.copy(
                                saving = false,
                                error = "Not saved: could not verify database instance.",
                            )
                        }
                        return@launch
                    }
                    val actionKey = pendingEditActionKey(original.entryId, original.version)
                    val existingPending = pendingActionStore.load(actionKey)
                    if (existingPending != null && existingPending.instance != boundInstance) {
                        mutableState.update {
                            it.copy(
                                saving = false,
                                conflict = true,
                                error = "The database changed since you opened this meal. Your edits are kept below.",
                            )
                        }
                        return@launch
                    }
                    val canonicalPayload = canonicalJson(payload)
                    val signature = editSignature(
                        instance = boundInstance,
                        entryId = original.entryId,
                        expectedVersion = original.version,
                        payloadJson = canonicalPayload,
                        time = time,
                        clearVariations = current.explicitClearVariations,
                    )
                    val actionId = when {
                        activeEditActionKey == actionKey &&
                            activeEditSignature == signature &&
                            activeEditActionId != null -> activeEditActionId!!
                        existingPending != null &&
                            existingPending.instance == boundInstance &&
                            pendingSignature(existingPending) == signature -> existingPending.actionId.also {
                            activeEditActionKey = actionKey
                            activeEditActionId = it
                            activeEditSignature = signature
                        }
                        else -> {
                            val minted = newDiaryActionId()
                            val pending = PendingDiaryAction(
                                actionKey = actionKey,
                                instance = boundInstance,
                                actionId = minted,
                                intent = "edit",
                                entryId = original.entryId,
                                expectedVersion = original.version,
                                payloadJson = canonicalPayload,
                                clearVariations = current.explicitClearVariations,
                                backfilled = false,
                            ).withTime(time)
                            if (!pendingActionStore.save(pending)) {
                                mutableState.update {
                                    it.copy(
                                        saving = false,
                                        error = "Could not save pending action safely. Nothing was sent.",
                                    )
                                }
                                return@launch
                            }
                            activeEditActionKey = actionKey
                            activeEditActionId = minted
                            activeEditSignature = signature
                            minted
                        }
                    }
                    dispatchedAction = actionKey to actionId
                    engine.call(
                        "diary.save_meal",
                        saveMealEditArgs(
                            instance = boundInstance,
                            actionId = actionId,
                            original = original,
                            payload = payload,
                            time = time,
                            clearVariations = current.explicitClearVariations,
                        ),
                    )
                }
                else -> engine.call(
                    "store.edit",
                    editArgs(original, payload, time, current.explicitClearVariations),
                )
            }
            mutableState.update {
                when (answer) {
                    is EngineResult.Ok -> {
                        if (original == null) {
                            draftStore.clearFormDraft(
                                draftStorageKey,
                                activeDraftId,
                                expectedRevision = activeDraftRevision,
                            )
                            activeDraftRevision = null
                        }
                        dispatchedAction?.let { (key, id) ->
                            pendingActionStore.clear(key, id)
                            clearActiveEditTracking(key, id)
                        }
                        it.copy(saving = false, saved = true)
                    }
                    is EngineResult.Err -> {
                        val isStaleInstance =
                            answer.code == "conflict" && answer.detail?.string("reason") == "stale_instance"
                        if (isStaleInstance) {
                            dispatchedAction?.let { (key, id) ->
                                pendingActionStore.clear(key, id)
                                clearActiveEditTracking(key, id)
                            }
                            it.copy(
                                saving = false,
                                conflict = true,
                                error = "The database changed since you opened this meal. Your edits are kept below.",
                            )
                        } else {
                            if (answer.code == "conflict" && answer.detail?.string("reason") != "action_id_reused") {
                                dispatchedAction?.let { (key, id) ->
                                    pendingActionStore.clear(key, id)
                                    clearActiveEditTracking(key, id)
                                }
                            }
                            failed(it, answer)
                        }
                    }
                }
            }
        }
    }

    /** Saves a new meal once, however often the save is tried (see [saveNewMeal]). */
    private fun saveMeal(current: FormState, payload: JsonObject, time: Occurred, backfilled: Boolean) {
        // "Now" is fixed at the first try, so trying again never moves the meal.
        val fixed = if (current.choice == WhenChoice.Now) {
            current.copy(choice = WhenChoice.Exact(LocalDateTime.ofInstant(time.start, zone())))
        } else {
            current
        }
        saveNewEntryDraft(fixed)
        mutableState.value = fixed.copy(saving = true, error = null, conflict = false, engineErrors = emptyMap())
        viewModelScope.launch {
            val key = NEW_MEAL_PREFIX + activeDraftId
            val answer = saveNewMeal(engine, pendingActionStore, key, payload, time, backfilled)
            if (answer is NewMealResult.Saved) {
                draftStore.clearFormDraft(draftStorageKey, activeDraftId, expectedRevision = activeDraftRevision)
                activeDraftRevision = null
            }
            mutableState.update {
                when (answer) {
                    is NewMealResult.Saved -> it.copy(saving = false, saved = true)
                    NewMealResult.DatabaseChanged -> it.copy(saving = false, error = MEAL_DB_CHANGED)
                    is NewMealResult.Failed -> answer.error?.let { error -> failed(it, error) }
                        ?: it.copy(saving = false, error = answer.message)
                }
            }
        }
    }

    /**
     * Confirms an unconfirmed sleep draft in a single atomic, version-guarded `store.confirm_draft`
     * transaction (never calls `store.edit` first).
     */
    fun confirmSleepDraft() {
        val checked = sleepChecked(mutableState.value)
        if (!checked.isUnconfirmedSleepDraft) return
        if (checked.sleepBoutError != null) {
            mutableState.value = checked.copy(error = "Cannot save yet: ${checked.sleepBoutError}")
            return
        }
        val check = checked.check ?: return
        if (!checked.canConfirmSleepDraft) return
        val original = checked.original ?: return
        val time = occurred(checked.choice, activeZone(checked), clock())
        val payload = payloadOf(checked, check.payload)
        val args = buildJsonObject {
            put("entry_id", original.entryId)
            put("expected_version", original.version)
            put("payload", payload)
            if (time != null) put("occurred", time.toJson())
        }
        mutableState.value = checked.copy(saving = true, error = null, conflict = false, engineErrors = emptyMap())
        viewModelScope.launch {
            val answer = engine.call("store.confirm_draft", args)
            mutableState.update {
                when (answer) {
                    is EngineResult.Ok -> it.copy(saving = false, saved = true)
                    is EngineResult.Err -> failed(it, answer)
                }
            }
        }
    }

    /** The logical day a new entry was saved for when that is before today, else null. */
    fun savedEarlierDay(): LocalDate? {
        val current = state.value
        if (!current.saved || current.original != null || current.choice is WhenChoice.Span) return null
        val now = clock()
        val time = occurred(current.choice, zone(), now, current.rolloverHour) ?: return null
        return time.day(zone(), current.rolloverHour)
            .takeIf { it < logicalDate(now, zone(), current.rolloverHour) }
    }

    private fun recordArgs(payload: JsonObject, time: Occurred, backfilled: Boolean) = buildJsonObject {
        put("kind", kindId)
        put("payload", payload)
        put("occurred", time.toJson())
        put("source", "manual")
        put("backfilled", backfilled)
    }

    private fun pendingEditActionKey(entryId: String, version: Int): String =
        "edit_${entryId}_v${version}"

    private fun clearActiveEditTracking(key: String, id: String) {
        if (activeEditActionKey == key && activeEditActionId == id) {
            activeEditActionKey = null
            activeEditActionId = null
            activeEditSignature = null
            recoveredPendingOccurred = null
        }
    }

    private fun editSignature(
        instance: String,
        entryId: String,
        expectedVersion: Int,
        payloadJson: String,
        time: Occurred?,
        clearVariations: Boolean,
    ): String = buildJsonObject {
        put("instance", instance)
        put("entry_id", entryId)
        put("expected_version", expectedVersion)
        put("payload_json", payloadJson)
        if (time != null) {
            put("occurred_start", time.start.toString())
            put("occurred_end", time.end.toString())
            put("precision", time.precision)
            put("tz", time.tz)
            time.localDate?.let { put("local_date", it.toString()) }
            time.rolloverHour?.let { put("rollover_hour", it) }
        }
        if (clearVariations) put("clear_variations", true)
    }.toString()

    private fun pendingSignature(action: PendingDiaryAction): String? {
        val payloadJson = action.payloadJson ?: return null
        val entryId = action.entryId ?: return null
        val expectedVersion = action.expectedVersion ?: return null
        val canonicalPayload = runCatching {
            canonicalJson(Json.parseToJsonElement(payloadJson))
        }.getOrElse { payloadJson }
        return editSignature(
            instance = action.instance,
            entryId = entryId,
            expectedVersion = expectedVersion,
            payloadJson = canonicalPayload,
            time = pendingOccurred(action),
            clearVariations = action.clearVariations,
        )
    }

    private fun restoreWhenChoice(occ: Occurred, zone: ZoneId): WhenChoice? =
        occ.localDate?.let { WhenChoice.DateOnly(it) } ?: restoreTimedChoice(occ, zone)

    private fun restoreTimedChoice(occ: Occurred, zone: ZoneId): WhenChoice? = when (occ.precision) {
        "exact" -> if (occ.start == occ.end) {
            WhenChoice.Exact(LocalDateTime.ofInstant(occ.start, zone))
        } else {
            null
        }
        "within_30min" -> if (Duration.between(occ.start, occ.end) == Duration.ofMinutes(30)) {
            val mid = occ.start.plusMillis(Duration.between(occ.start, occ.end).toMillis() / 2)
            WhenChoice.Around(LocalDateTime.ofInstant(mid, zone))
        } else {
            null
        }
        "part_of_day" -> partOfDayFor(occ, zone)?.let {
            WhenChoice.Part(occ.start.atZone(zone).toLocalDate(), it)
        }
        else -> null
    }

    private fun saveMealEditArgs(
        instance: String,
        actionId: String,
        original: EntryVersion,
        payload: JsonObject,
        time: Occurred?,
        clearVariations: Boolean,
    ) = buildJsonObject {
        put("instance", instance)
        put("action_id", actionId)
        put("intent", "edit")
        put("entry_id", original.entryId)
        put("expected_version", original.version)
        put("payload", payload)
        if (time != null) putMealTime(time)
        if (clearVariations) put("clear_variations", true)
    }

    private fun editArgs(
        original: EntryVersion,
        payload: JsonObject,
        time: Occurred?,
        clearVariations: Boolean,
    ) = buildJsonObject {
        put("entry_id", original.entryId)
        put("expected_version", original.version)
        put(
            "changes",
            buildJsonObject {
                put("payload", payload)
                if (time != null) put("occurred", time.toJson())
                if (clearVariations) put("clear_variations", true)
            },
        )
    }

    private fun failed(state: FormState, error: EngineResult.Err): FormState {
        if (error.code == "conflict") {
            if (state.original?.kind == SLEEP_KIND) {
                return state.copy(
                    saving = false,
                    conflict = true,
                    error = "This sleep changed since you opened it. Your edits are kept below.",
                )
            }
            if (state.original?.kind == FOOD_KIND) {
                return state.copy(
                    saving = false,
                    conflict = true,
                    error = "This meal changed since you opened it. Your edits are kept below.",
                )
            }
        }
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

/** Before the draft id, in the pending-action key of a new meal from the form. */
private const val NEW_MEAL_PREFIX = "form_meal_"

/** The fields the store names when it refuses a span: shown beside the span's controls. */
val SPAN_FIELDS = setOf(SPAN_KEY, "occurred", "precision")
