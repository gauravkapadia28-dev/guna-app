package app.guna.tracker.today

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.DEFAULT_ROLLOVER_HOUR
import app.guna.tracker.entry.DayPart
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.MemoryUnsavedDraftStore
import app.guna.tracker.entry.TodayDraft
import app.guna.tracker.entry.UnsavedDraftStore
import app.guna.tracker.entry.WhenChoice
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.logicalDate
import app.guna.tracker.entry.occurred
import app.guna.tracker.entry.parseEntries
import app.guna.tracker.habits.HabitItem
import app.guna.tracker.habits.parseHabits
import app.guna.tracker.habits.parseRolloverHour
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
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

const val MORNING_AUTO_COLLAPSE_DAYS = 14
const val MORNING_AUTO_COLLAPSE_MISSES = 10
const val FRESH_START_GAP_DAYS = 3L

val RACING_OBJECT_OPTIONS = listOf(
    "about_something" to "At something",
    "about_nothing" to "At nothing",
    "unsure" to "Unsure",
)

/** Summary of a watch/HC sleep draft kept hidden until morning rested rating is saved or revealed. */
data class SleepDraftPreview(
    val entryId: String,
    val summary: String,
    val payload: JsonObject,
)

/** How a saved piece was produced, so Undo performs the right atomic compensating action (de06204 #2). */
enum class SavedActionKind {
    CREATED,
    CONFIRMED_DRAFT,
    EDITED,
}

/** One saved entry version produced by Today, enabling safe Edit / Undo. */
data class SavedPiece(
    val entryId: String,
    val version: Int,
    val kind: String,
    val summary: String,
    val timeText: String,
    val actionKind: SavedActionKind = SavedActionKind.CREATED,
    val priorVersion: Int? = null,
)

data class TodayState(
    val loading: Boolean = true,
    val todayLogicalDay: LocalDate = LocalDate.now(),
    val rolloverHour: Int = DEFAULT_ROLLOVER_HOUR,
    val hasCheckInToday: Boolean = false,
    val daysSinceLastLog: Long? = null,
    val observedDays28: Int = 0,
    val todayHabitEntryIds: Map<String, String> = emptyMap(),
    val todayHabitEntryVersions: Map<String, Int> = emptyMap(),
    /** Original logical day of a resumed draft, so yesterday's draft is never relabelled today. */
    val draftLogicalDay: LocalDate? = null,
    // Morning card (optional, subjective first)
    val morningQuality: Int? = null,
    val morningSaved: Boolean = false,
    val morningCollapsed: Boolean = false,
    val morningSleepDraft: SleepDraftPreview? = null,
    val watchSleepRevealed: Boolean = false,
    val lastMorningSaved: SavedPiece? = null,
    // Evening anchor
    val checkInExpanded: Boolean = true,
    val phase: Int? = null,
    val mood: Int? = null,
    val energy: Int? = null,
    val wanting: Int? = null,
    val irritation: Int? = null,
    val inertia: Int? = null,
    val prefilledCalm: Boolean = false,
    // Expandable "More signs"
    val moreSignsExpanded: Boolean = false,
    val racing: Int? = null,
    val racingObject: String? = null,
    val fog: Int? = null,
    val slowStart: Int? = null,
    val thermal: Int? = null,
    val dryness: Int? = null,
    val thirst: Int? = null,
    val heaviness: Int? = null,
    // Optional note drawer
    val noteExpanded: Boolean = false,
    val noteText: String = "",
    // Habits (4-state pills)
    val habits: List<HabitItem> = emptyList(),
    // Save progress (per-piece clearing + exact version tracking makes retry/undo safe)
    val savingMorning: Boolean = false,
    val savingCheckIn: Boolean = false,
    val busyHabitIds: Set<String> = emptySet(),
    val busyUndoIds: Set<String> = emptySet(),
    val lastSavedPieces: List<SavedPiece> = emptyList(),
    /** Unresolved drafts from earlier sessions, kept separate from this session's edits (de06204 #3). */
    val pendingDrafts: List<TodayDraft> = emptyList(),
    val message: String? = null,
    val error: String? = null,
) {
    /** Most recent unresolved draft from an earlier session, or null when none exist. */
    val pendingDraft: TodayDraft? get() = pendingDrafts.firstOrNull()

    /** True when the active session holds any unsaved morning or check-in input. */
    val hasUnsavedDraftInput: Boolean get() = morningQuality != null || hasAnyCheckInInput

    /** True when only one of mood/energy is picked — pair must be complete or cleared. */
    val partialMoodPair: Boolean get() = (mood != null) != (energy != null)

    /** Number of entered optional "More signs" answers, shown even while collapsed. */
    val moreSignsCount: Int
        get() = listOf<Any?>(
            racing, racingObject, fog, slowStart, thermal, dryness, thirst, heaviness,
        ).count { it != null }

    /** Number of entered Mind triad answers. */
    val mindTriadCount: Int
        get() = listOf(wanting, irritation, inertia).count { it != null }

    val hasAnyCheckInInput: Boolean
        get() = phase != null ||
            (mood != null && energy != null) ||
            wanting != null || irritation != null || inertia != null ||
            racing != null || racingObject != null ||
            fog != null || slowStart != null ||
            thermal != null || dryness != null || thirst != null || heaviness != null ||
            noteText.isNotBlank()

    val canSaveCheckIn: Boolean get() = hasAnyCheckInInput && !partialMoodPair && !savingCheckIn
    val showFreshStart: Boolean get() = (daysSinceLastLog ?: 0L) >= FRESH_START_GAP_DAYS
}

fun currentDayPart(now: Instant, zone: ZoneId): DayPart {
    val time = now.atZone(zone).toLocalTime()
    return when {
        time >= LocalTime.of(5, 0) && time < LocalTime.of(12, 0) -> DayPart.MORNING
        time >= LocalTime.of(12, 0) && time < LocalTime.of(16, 0) -> DayPart.MIDDAY
        time >= LocalTime.of(16, 0) && time < LocalTime.of(21, 0) -> DayPart.EVENING
        else -> DayPart.NIGHT
    }
}

/**
 * Check-in hub saving ordinary entries of existing kinds (`sleep`, `phase_rating`,
 * `mood_moment`, `mind`, `low_signs`, `body_signs`, `note`, `measure_log`).
 * Engine, hard rule 4, and ADR-003 need zero changes.
 */
class TodayViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean = { true },
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
    private val initialMoreSignsExpanded: Boolean = false,
    private val onMoreSignsChanged: (Boolean) -> Unit = {},
    private val onSavedCallback: () -> Unit = {},
    private val draftStore: UnsavedDraftStore = MemoryUnsavedDraftStore(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        TodayState(moreSignsExpanded = initialMoreSignsExpanded),
    )
    val state: StateFlow<TodayState> = mutableState.asStateFlow()

    private var morningToggledByUser = false
    private var activeDraftId: String = app.guna.tracker.entry.newDraftId()
    private var activeDraftRevision: Long? = null
    private val eveningCheckInKinds = setOf("mood_moment", "phase_rating", "mind", "low_signs", "body_signs")

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            load()
        }
    }

    private suspend fun load() {
        val now = clock()
        val tz = zone()
        val rollover = (engine.call("settings.get") as? EngineResult.Ok)
            ?.let { parseRolloverHour(it.result) }
            ?: DEFAULT_ROLLOVER_HOUR
        val today = logicalDate(now, tz, rollover)
        val since = now.minus(35, ChronoUnit.DAYS).toString()
        val entriesArgs = buildJsonObject {
            put("start", since)
            put("end", now.plus(1, ChronoUnit.DAYS).toString())
            put("exclude_passive", true)
        }
        val entries = (engine.call("store.current", entriesArgs) as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }
            .orEmpty()
        val manual = entries.filter { it.source == "manual" }
        // Evening check-in excludes morning sleep restedness, standalone notes, and habits.
        val hasToday = manual.any {
            it.kind in eveningCheckInKinds && logicalDate(it.occurred.start, tz, rollover) == today
        }
        val window28Start = today.minusDays(27)
        val observed28 = manual
            .filter { it.kind in eveningCheckInKinds }
            .map { logicalDate(it.occurred.start, tz, rollover) }
            .filter { !it.isBefore(window28Start) && !it.isAfter(today) }
            .toSet()
            .size
        val habitEntries = manual
            .filter { it.kind == "measure_log" && logicalDate(it.occurred.start, tz, rollover) == today }
            .sortedWith(compareBy({ it.occurred.start }, { it.loggedAt }))
            .mapNotNull { e ->
                val mid = (e.payload["measure_id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                mid to e
            }
            .toMap()
        val habitEntryIds = habitEntries.mapValues { it.value.entryId }
        val habitEntryVersions = habitEntries.mapValues { it.value.version }
        val lastDay = manual
            .map { logicalDate(it.occurred.start, tz, rollover) }
            .maxOrNull()
        val gap = lastDay?.let { ChronoUnit.DAYS.between(it, today) }?.coerceAtLeast(0L)

        // Morning auto-collapse: if morning sleep.quality logged on <=4 of the last 14 days (skipped >=10).
        val windowStart = today.minusDays((MORNING_AUTO_COLLAPSE_DAYS - 1).toLong())
        val morningDaysLogged = manual
            .filter { it.kind == "sleep" && it.payload["quality"] != null }
            .map { logicalDate(it.occurred.end, tz, rollover) }
            .filter { !it.isBefore(windowStart) && !it.isAfter(today) }
            .toSet()
        val morningSavedToday = manual.any {
            it.kind == "sleep" &&
                it.payload["quality"] != null &&
                logicalDate(it.occurred.end, tz, rollover) == today
        }
        val morningSkippedTooOften = (MORNING_AUTO_COLLAPSE_DAYS - morningDaysLogged.size) >=
            MORNING_AUTO_COLLAPSE_MISSES
        val autoCollapse = !morningSavedToday && (
            (morningSkippedTooOften && manual.size >= 5) ||
                currentDayPart(now, tz) != DayPart.MORNING ||
                (gap ?: 0L) >= FRESH_START_GAP_DAYS
            )

        // Find overlapping HC sleep draft for today's morning (kept hidden until revealed or rated).
        val drafts = (engine.call("store.drafts") as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }
            .orEmpty()
        val sleepDraft = drafts
            .filter { it.kind == "sleep" }
            .filter { logicalDate(it.occurred.end, tz, rollover) == today }
            .maxByOrNull { it.occurred.end }
            ?.let { SleepDraftPreview(it.entryId, describeOccurred(it.occurred), it.payload) }

        val habitsArgs = buildJsonObject {
            put("include_archived", false)
            put("days", 28)
            put("tz", tz.id)
        }
        val habits = (engine.call("habits.list", habitsArgs) as? EngineResult.Ok)
            ?.let { parseHabits(it.result).first }
            .orEmpty()

        val pending = draftStore.loadTodayDrafts()
            .filter { it.draftId != activeDraftId }
            .mapNotNull { draft ->
                // A crash after the watch sleep was confirmed with quality must never
                // offer that same day's quality again on reopen (B1-1).
                if (morningSavedToday && (draft.logicalDay == null || draft.logicalDay == today.toString())) {
                    draft.copy(morningQuality = null).takeUnless { it.isEmpty }
                } else {
                    draft
                }
            }
            .asReversed()
        mutableState.update {
            it.copy(
                loading = false,
                todayLogicalDay = today,
                rolloverHour = rollover,
                hasCheckInToday = hasToday,
                daysSinceLastLog = gap,
                observedDays28 = observed28,
                todayHabitEntryIds = habitEntryIds,
                todayHabitEntryVersions = habitEntryVersions,
                morningSaved = morningSavedToday,
                morningCollapsed = if (morningToggledByUser) it.morningCollapsed else autoCollapse,
                morningSleepDraft = sleepDraft,
                habits = habits,
                pendingDrafts = pending,
                error = null,
            )
        }
    }

    private fun currentDraft(state: TodayState): TodayDraft = TodayDraft(
        logicalDay = (state.draftLogicalDay ?: state.todayLogicalDay).toString(),
        morningQuality = state.morningQuality,
        phase = state.phase,
        mood = state.mood,
        energy = state.energy,
        wanting = state.wanting,
        irritation = state.irritation,
        inertia = state.inertia,
        prefilledCalm = state.prefilledCalm,
        racing = state.racing,
        racingObject = state.racingObject,
        fog = state.fog,
        slowStart = state.slowStart,
        thermal = state.thermal,
        dryness = state.dryness,
        thirst = state.thirst,
        heaviness = state.heaviness,
        noteText = state.noteText,
        draftId = activeDraftId,
        revision = activeDraftRevision ?: 0L,
    )

    private fun persistActiveDraft(state: TodayState) {
        val draft = currentDraft(state)
        if (draft.isEmpty) {
            if (activeDraftRevision != null) {
                draftStore.clearTodayDraft(activeDraftId, activeDraftRevision)
                activeDraftRevision = null
            }
            return
        }
        val saved = draftStore.saveTodayDraft(draft)
        activeDraftRevision = saved.revision
    }

    private fun clearActiveDraft() {
        if (activeDraftRevision != null) {
            draftStore.clearTodayDraft(activeDraftId, activeDraftRevision)
            activeDraftRevision = null
        }
    }

    private fun updateAndPersist(transform: (TodayState) -> TodayState) {
        mutableState.update { current ->
            val next = transform(current)
            // Writes only this session's draftId so unresolved pending drafts stay intact (de06204 #3).
            persistActiveDraft(next)
            next
        }
    }

    fun resumeDraft() {
        mutableState.value.pendingDraft?.let { resumeDraft(it) }
    }

    /**
     * Switches the active editor to [draft]. If the active session already has unsaved input,
     * it is persisted under its own draftId first so resuming A never replaces B (de06204 #3).
     */
    fun resumeDraft(draft: TodayDraft) {
        val current = mutableState.value
        val keptOther = if (current.hasUnsavedDraftInput) {
            persistActiveDraft(current)
            true
        } else {
            false
        }
        activeDraftId = draft.draftId
        activeDraftRevision = draft.revision
        val restoredDay = draft.logicalDay?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val remaining = draftStore.loadTodayDrafts()
            .filter { it.draftId != activeDraftId }
            .asReversed()
        mutableState.update {
            it.copy(
                checkInExpanded = true,
                draftLogicalDay = restoredDay ?: it.todayLogicalDay,
                morningQuality = draft.morningQuality,
                phase = draft.phase,
                mood = draft.mood,
                energy = draft.energy,
                wanting = draft.wanting,
                irritation = draft.irritation,
                inertia = draft.inertia,
                prefilledCalm = draft.prefilledCalm,
                racing = draft.racing,
                racingObject = draft.racingObject,
                fog = draft.fog,
                slowStart = draft.slowStart,
                thermal = draft.thermal,
                dryness = draft.dryness,
                thirst = draft.thirst,
                heaviness = draft.heaviness,
                noteText = draft.noteText,
                noteExpanded = draft.noteText.isNotBlank() || it.noteExpanded,
                pendingDrafts = remaining,
                message = when {
                    keptOther -> "Draft resumed. Your previous unsaved edits were kept as another draft."
                    restoredDay != null && restoredDay != it.todayLogicalDay -> "Draft resumed for $restoredDay."
                    else -> "Draft resumed."
                },
            )
        }
    }

    fun discardDraft() {
        mutableState.value.pendingDraft?.let { discardDraft(it) }
    }

    /** Compare-and-clear discard: leaves a concurrently changed draft untouched (de06204 #3). */
    fun discardDraft(draft: TodayDraft) {
        val cleared = draftStore.clearTodayDraft(draft.draftId, expectedRevision = draft.revision)
        val remaining = draftStore.loadTodayDrafts()
            .filter { it.draftId != activeDraftId }
            .asReversed()
        mutableState.update {
            it.copy(
                pendingDrafts = remaining,
                draftLogicalDay = if (cleared) it.draftLogicalDay else it.draftLogicalDay,
                message = if (cleared) "Draft discarded." else "That draft changed and was kept.",
            )
        }
    }

    // -- toggles (re-tap clears to null / unknown) --------------------------------

    private fun toggle(current: Int?, value: Int): Int? = if (current == value) null else value

    fun setMorningQuality(v: Int) = updateAndPersist {
        it.copy(morningQuality = toggle(it.morningQuality, v), error = null)
    }

    fun toggleMorningExpanded() {
        morningToggledByUser = true
        mutableState.update { it.copy(morningCollapsed = !it.morningCollapsed) }
    }

    fun revealWatchSleep() = mutableState.update { it.copy(watchSleepRevealed = true) }

    fun clearMoodPair() = updateAndPersist { it.copy(mood = null, energy = null, error = null) }

    fun clearPhase() = updateAndPersist { it.copy(phase = null, error = null) }

    fun clearMindTriad() = updateAndPersist {
        it.copy(wanting = null, irritation = null, inertia = null, prefilledCalm = false, error = null)
    }

    fun setCheckInExpanded(expanded: Boolean) = mutableState.update {
        it.copy(checkInExpanded = expanded)
    }

    fun setPhase(v: Int) = updateAndPersist { it.copy(phase = toggle(it.phase, v), error = null) }
    fun setMood(v: Int) = updateAndPersist { it.copy(mood = toggle(it.mood, v), error = null) }
    fun setEnergy(v: Int) = updateAndPersist { it.copy(energy = toggle(it.energy, v), error = null) }

    fun setWanting(v: Int) = updateAndPersist {
        it.copy(wanting = toggle(it.wanting, v), prefilledCalm = false, error = null)
    }

    fun setIrritation(v: Int) = updateAndPersist {
        it.copy(irritation = toggle(it.irritation, v), prefilledCalm = false, error = null)
    }

    fun setInertia(v: Int) = updateAndPersist {
        it.copy(inertia = toggle(it.inertia, v), prefilledCalm = false, error = null)
    }

    /** Explicit prefill chip: sets core triad to 0 and highlights them; does NOT auto-save. */
    fun prefillCalm() = updateAndPersist {
        it.copy(
            wanting = 0,
            irritation = 0,
            inertia = 0,
            prefilledCalm = true,
            message = "Prefilled 0 (calm/steady). Tap Save to record.",
            error = null,
        )
    }

    fun toggleMoreSigns() {
        val next = !mutableState.value.moreSignsExpanded
        mutableState.update { it.copy(moreSignsExpanded = next) }
        onMoreSignsChanged(next)
    }

    fun setRacing(v: Int) = updateAndPersist { it.copy(racing = toggle(it.racing, v), error = null) }
    fun setRacingObject(v: String) = updateAndPersist {
        it.copy(racingObject = if (it.racingObject == v) null else v, error = null)
    }

    fun setFog(v: Int) = updateAndPersist { it.copy(fog = toggle(it.fog, v), error = null) }
    fun setSlowStart(v: Int) = updateAndPersist { it.copy(slowStart = toggle(it.slowStart, v), error = null) }
    fun setThermal(v: Int) = updateAndPersist { it.copy(thermal = toggle(it.thermal, v), error = null) }
    fun setDryness(v: Int) = updateAndPersist { it.copy(dryness = toggle(it.dryness, v), error = null) }
    fun setThirst(v: Int) = updateAndPersist { it.copy(thirst = toggle(it.thirst, v), error = null) }
    fun setHeaviness(v: Int) = updateAndPersist { it.copy(heaviness = toggle(it.heaviness, v), error = null) }

    fun toggleNote() = mutableState.update { it.copy(noteExpanded = !it.noteExpanded) }
    fun setNoteText(text: String) = updateAndPersist { it.copy(noteText = text, error = null) }

    // -- morning save (merges into HC draft or writes NIGHT part_of_day sleep) -----

    fun saveMorning() {
        val current = mutableState.value
        val quality = current.morningQuality ?: return
        if (current.savingMorning || current.morningSaved) return
        val draft = current.morningSleepDraft
        val manualTime = if (draft == null) {
            occurred(
                WhenChoice.Part(current.todayLogicalDay.minusDays(1), DayPart.NIGHT),
                zone(),
                clock(),
            ) ?: run {
                mutableState.update { it.copy(error = "Could not determine last night's time.") }
                return
            }
        } else {
            null
        }
        mutableState.update { it.copy(savingMorning = true, error = null, message = null) }
        viewModelScope.launch {
            val timeLabel: String
            val actionKind: SavedActionKind
            val priorVersion: Int?
            val answer = if (draft != null) {
                timeLabel = draft.summary
                // Re-read the latest draft version and confirm/edit atomically with expected_version
                // so a concurrent change between read and write is refused (B1-1, de06204 #2).
                val latest = (
                    engine.call(
                        "store.history",
                        buildJsonObject { put("entry_id", draft.entryId) },
                    ) as? EngineResult.Ok
                    )?.let { parseEntries(it.result, "versions") }?.lastOrNull()
                if (latest == null || latest.retracted) {
                    actionKind = SavedActionKind.CREATED
                    priorVersion = null
                    EngineResult.Err("conflict", "That sleep draft is no longer available.")
                } else {
                    val merged = JsonObject(latest.payload + ("quality" to JsonPrimitive(quality)))
                    priorVersion = latest.version
                    if (latest.confirmed) {
                        actionKind = SavedActionKind.EDITED
                        engine.call(
                            "store.edit",
                            buildJsonObject {
                                put("entry_id", draft.entryId)
                                put("expected_version", latest.version)
                                put("changes", buildJsonObject { put("payload", merged) })
                            },
                        )
                    } else {
                        actionKind = SavedActionKind.CONFIRMED_DRAFT
                        engine.call(
                            "store.confirm_draft",
                            buildJsonObject {
                                put("entry_id", draft.entryId)
                                put("expected_version", latest.version)
                                put("payload", merged)
                            },
                        )
                    }
                }
            } else {
                // Save subjective rested rating for last night without fabricating bed/wake times.
                val time = manualTime!!
                timeLabel = describeOccurred(time)
                actionKind = SavedActionKind.CREATED
                priorVersion = null
                engine.call(
                    "store.record",
                    buildJsonObject {
                        put("kind", "sleep")
                        put("payload", buildJsonObject { put("quality", quality) })
                        put("occurred", time.toJson())
                        put("source", "manual")
                        put("backfilled", false)
                    },
                )
            }
            when (answer) {
                is EngineResult.Ok -> {
                    val obj = answer.result as? JsonObject
                    val savedId = obj?.string("entry_id") ?: draft?.entryId
                    val savedVer = (obj?.get("version") as? JsonPrimitive)?.content?.toIntOrNull() ?: 1
                    val saved = savedId?.let {
                        SavedPiece(
                            entryId = it,
                            version = savedVer,
                            kind = "sleep",
                            summary = "Sleep restedness $quality/5",
                            timeText = timeLabel,
                            actionKind = actionKind,
                            priorVersion = priorVersion,
                        )
                    }
                    mutableState.update {
                        val next = it.copy(
                            savingMorning = false,
                            morningSaved = true,
                            morningQuality = null,
                            morningSleepDraft = null,
                            watchSleepRevealed = true,
                            lastMorningSaved = saved,
                            message = "Morning restedness saved ($quality/5).",
                        )
                        persistActiveDraft(next)
                        next
                    }
                    onSavedCallback()
                }
                is EngineResult.Err -> mutableState.update {
                    val msg = if (answer.code == "conflict") {
                        "Could not save morning check: that sleep entry changed. Refresh and try again."
                    } else {
                        "Could not save morning check: ${answer.message}"
                    }
                    it.copy(savingMorning = false, error = msg)
                }
            }
        }
    }

    // -- evening anchor save (sequential retry-safe with exact version tracking) ---

    fun saveCheckIn() {
        val current = mutableState.value
        if (!current.canSaveCheckIn) return
        val now = clock()
        val tz = zone()
        val targetDay = current.draftLogicalDay ?: current.todayLogicalDay
        val part = currentDayPart(now, tz)
        val time = occurred(WhenChoice.Part(targetDay, part), tz, now) ?: run {
            mutableState.update { it.copy(error = "Could not determine the time to save.") }
            return
        }
        val backfilled = targetDay.isBefore(current.todayLogicalDay)
        val timeText = describeOccurred(time)
        val wasLoggedToday = current.hasCheckInToday
        mutableState.update { it.copy(savingCheckIn = true, error = null, message = null) }

        viewModelScope.launch {
            val savedPieces = mutableListOf<SavedPiece>()
            var savedEveningCount = 0

            suspend fun savePiece(
                kind: String,
                summary: String,
                payload: JsonObject,
                clear: (TodayState) -> TodayState,
            ): Boolean {
                val args = buildJsonObject {
                    put("kind", kind)
                    put("payload", payload)
                    put("occurred", time.toJson())
                    put("source", "manual")
                    put("backfilled", false)
                }
                return when (val answer = engine.call("store.record", args)) {
                    is EngineResult.Ok -> {
                        val obj = answer.result as? JsonObject
                        val id = obj?.string("entry_id")
                        val version = (obj?.get("version") as? JsonPrimitive)?.content?.toIntOrNull() ?: 1
                        if (id != null) savedPieces += SavedPiece(id, version, kind, summary, timeText)
                        val isEvening = kind in eveningCheckInKinds
                        if (isEvening) savedEveningCount += 1
                        mutableState.update {
                            val cleared = clear(it)
                            persistActiveDraft(cleared)
                            if (isEvening) cleared.copy(hasCheckInToday = true) else cleared
                        }
                        true
                    }
                    is EngineResult.Err -> {
                        mutableState.update {
                            it.copy(
                                savingCheckIn = false,
                                lastSavedPieces = if (savedPieces.isNotEmpty()) savedPieces.toList() else it.lastSavedPieces,
                                error = "Not saved ($kind): ${answer.message}",
                            )
                        }
                        false
                    }
                }
            }

            current.phase?.let { phase ->
                val text = if (phase > 0) "Phase +$phase" else "Phase $phase"
                if (!savePiece("phase_rating", text, buildJsonObject { put("phase", phase) }) { it.copy(phase = null) }) {
                    return@launch
                }
            }
            if (current.mood != null && current.energy != null) {
                val payload = buildJsonObject {
                    put("mood", current.mood)
                    put("energy", current.energy)
                }
                val m = if (current.mood > 0) "+${current.mood}" else "${current.mood}"
                val e = if (current.energy > 0) "+${current.energy}" else "${current.energy}"
                if (!savePiece("mood_moment", "Mood $m · Energy $e", payload) { it.copy(mood = null, energy = null) }) {
                    return@launch
                }
            }
            val mind = buildJsonObject {
                current.wanting?.let { put("wanting", it) }
                current.irritation?.let { put("irritation", it) }
                current.inertia?.let { put("inertia", it) }
                current.racing?.let { put("racing", it) }
                current.racingObject?.let { put("racing_object", it) }
            }
            if (mind.isNotEmpty()) {
                val ok = savePiece("mind", "Mind signs (${mind.size})", mind) {
                    it.copy(
                        wanting = null,
                        irritation = null,
                        inertia = null,
                        racing = null,
                        racingObject = null,
                        prefilledCalm = false,
                    )
                }
                if (!ok) return@launch
            }
            val lowSigns = buildJsonObject {
                current.fog?.let { put("fog", it) }
                current.slowStart?.let { put("slow_start", it) }
            }
            if (lowSigns.isNotEmpty()) {
                if (!savePiece("low_signs", "Low signs (${lowSigns.size})", lowSigns) { it.copy(fog = null, slowStart = null) }) {
                    return@launch
                }
            }
            val bodySigns = buildJsonObject {
                current.thermal?.let { put("thermal", it) }
                current.dryness?.let { put("dryness", it) }
                current.thirst?.let { put("thirst", it) }
                current.heaviness?.let { put("heaviness", it) }
            }
            if (bodySigns.isNotEmpty()) {
                val ok = savePiece("body_signs", "Body signs (${bodySigns.size})", bodySigns) {
                    it.copy(thermal = null, dryness = null, thirst = null, heaviness = null)
                }
                if (!ok) return@launch
            }
            if (current.noteText.isNotBlank()) {
                val text = current.noteText.trim()
                val ok = savePiece("note", "Note saved", buildJsonObject { put("text", text) }) {
                    it.copy(noteText = "", noteExpanded = false)
                }
                if (!ok) return@launch
            }

            mutableState.update {
                val obs = if (!wasLoggedToday && savedEveningCount > 0) it.observedDays28 + 1 else it.observedDays28
                it.copy(
                    savingCheckIn = false,
                    hasCheckInToday = savedEveningCount > 0 || it.hasCheckInToday,
                    draftLogicalDay = null,
                    checkInExpanded = savedPieces.isEmpty(),
                    lastSavedPieces = savedPieces.toList(),
                    observedDays28 = obs,
                    message = if (savedPieces.isNotEmpty()) {
                        "Saved ${savedPieces.size} item(s) · $timeText"
                    } else {
                        null
                    },
                )
            }
            if (savedPieces.isNotEmpty()) {
                clearActiveDraft()
                onSavedCallback()
            }
        }
    }

    /**
     * Applies the right version-checked atomic compensating operation for [piece]:
     * - `CREATED` -> `store.retract(expected_version)`
     * - `CONFIRMED_DRAFT` -> `store.restore_version(to_version, expected_version)` (restores the
     *   unconfirmed Watch draft with its wake info and source linkage intact)
     * - `EDITED` -> `store.restore_version(to_version, expected_version)` (restores prior answer)
     * Guarded against double-tap races so undo never overwrites a newer edit (B2-1, de06204 #2).
     */
    fun undoSavedPiece(piece: SavedPiece) {
        if (piece.entryId in mutableState.value.busyUndoIds) return
        mutableState.update { it.copy(busyUndoIds = it.busyUndoIds + piece.entryId, error = null) }
        viewModelScope.launch {
            val res = if (piece.actionKind == SavedActionKind.CREATED || piece.priorVersion == null) {
                engine.call(
                    "store.retract",
                    buildJsonObject {
                        put("entry_id", piece.entryId)
                        put("expected_version", piece.version)
                    },
                )
            } else {
                engine.call(
                    "store.restore_version",
                    buildJsonObject {
                        put("entry_id", piece.entryId)
                        put("to_version", piece.priorVersion)
                        put("expected_version", piece.version)
                    },
                )
            }
            when (res) {
                is EngineResult.Ok -> {
                    val isMorning = mutableState.value.lastMorningSaved?.entryId == piece.entryId
                    val feedback = when (piece.actionKind) {
                        SavedActionKind.CONFIRMED_DRAFT -> "Undid morning rating. Watch sleep draft restored."
                        SavedActionKind.EDITED -> "Undid morning rating. Previous sleep entry restored."
                        SavedActionKind.CREATED -> "Undid ${piece.summary}."
                    }
                    mutableState.update { st ->
                        st.copy(
                            busyUndoIds = st.busyUndoIds - piece.entryId,
                            lastSavedPieces = st.lastSavedPieces.filterNot { it.entryId == piece.entryId },
                            lastMorningSaved = if (isMorning) null else st.lastMorningSaved,
                            morningSaved = if (isMorning) false else st.morningSaved,
                            watchSleepRevealed = if (isMorning && piece.actionKind == SavedActionKind.CONFIRMED_DRAFT) {
                                false
                            } else {
                                st.watchSleepRevealed
                            },
                            message = feedback,
                            error = null,
                        )
                    }
                    load()
                    onSavedCallback()
                }
                is EngineResult.Err -> mutableState.update {
                    val msg = if (res.code == "conflict") {
                        "Cannot undo: this entry changed since it was saved."
                    } else {
                        "Could not undo: ${res.message}"
                    }
                    it.copy(busyUndoIds = it.busyUndoIds - piece.entryId, error = msg)
                }
            }
        }
    }

    // -- 4-state habit log ("done", "skipped", "not_done", re-tap retracts to unknown) --

    fun logHabit(habit: HabitItem, status: String) {
        if (status !in setOf("done", "skipped", "not_done")) return
        if (habit.habitId in mutableState.value.busyHabitIds) return
        val currentStatus = habit.summary?.todayStatus ?: "unknown"
        val retracting = currentStatus == status
        val now = clock()
        val tz = zone()
        val day = logicalDate(now, tz, mutableState.value.rolloverHour)
        val time = occurred(
            WhenChoice.Part(day, currentDayPart(now, tz)),
            tz,
            now,
        ) ?: return
        mutableState.update { it.copy(busyHabitIds = it.busyHabitIds + habit.habitId, error = null) }
        viewModelScope.launch {
            val answer = if (retracting) {
                val existingId = mutableState.value.todayHabitEntryIds[habit.logKey]
                val existingVersion = mutableState.value.todayHabitEntryVersions[habit.logKey]
                if (existingId != null) {
                    engine.call(
                        "store.retract",
                        buildJsonObject {
                            put("entry_id", existingId)
                            existingVersion?.let { put("expected_version", it) }
                        },
                    )
                } else {
                    EngineResult.Err("not_found", "No entry recorded today to undo")
                }
            } else {
                val args = buildJsonObject {
                    put("kind", "measure_log")
                    put(
                        "payload",
                        buildJsonObject {
                            put("measure_id", habit.logKey)
                            put("status", status)
                        },
                    )
                    put("occurred", time.toJson())
                    put("source", "manual")
                    put("backfilled", day.isBefore(mutableState.value.todayLogicalDay))
                }
                engine.call("store.record", args)
            }
            when (answer) {
                is EngineResult.Ok -> {
                    val habitsArgs = buildJsonObject {
                        put("include_archived", false)
                        put("days", 28)
                        put("tz", tz.id)
                    }
                    val updated = (engine.call("habits.list", habitsArgs) as? EngineResult.Ok)
                        ?.let { parseHabits(it.result).first }
                    val nextIds = mutableState.value.todayHabitEntryIds.toMutableMap()
                    val nextVersions = mutableState.value.todayHabitEntryVersions.toMutableMap()
                    if (retracting) {
                        nextIds.remove(habit.logKey)
                        nextVersions.remove(habit.logKey)
                    } else {
                        val obj = answer.result as? JsonObject
                        val newId = obj?.string("entry_id")
                        val newVer = (obj?.get("version") as? JsonPrimitive)?.content?.toIntOrNull() ?: 1
                        if (newId != null) {
                            nextIds[habit.logKey] = newId
                            nextVersions[habit.logKey] = newVer
                        }
                    }
                    mutableState.update {
                        it.copy(
                            busyHabitIds = it.busyHabitIds - habit.habitId,
                            habits = updated ?: it.habits,
                            todayHabitEntryIds = nextIds,
                            todayHabitEntryVersions = nextVersions,
                        )
                    }
                    onSavedCallback()
                }
                is EngineResult.Err -> mutableState.update {
                    it.copy(
                        busyHabitIds = it.busyHabitIds - habit.habitId,
                        error = "Could not log ${habit.label}: ${answer.message}",
                    )
                }
            }
        }
    }
}
