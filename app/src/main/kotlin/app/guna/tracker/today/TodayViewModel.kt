package app.guna.tracker.today

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.DEFAULT_ROLLOVER_HOUR
import app.guna.tracker.entry.DayPart
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.MemoryPendingDiaryActionStore
import app.guna.tracker.entry.MemoryUnsavedDraftStore
import app.guna.tracker.entry.PendingDiaryAction
import app.guna.tracker.entry.PendingDiaryActionStore
import app.guna.tracker.entry.TodayDraft
import app.guna.tracker.entry.UnsavedDraftStore
import app.guna.tracker.entry.WhenChoice
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.logicalDate
import app.guna.tracker.entry.newDiaryActionId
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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

const val MORNING_AUTO_COLLAPSE_DAYS = 14
const val MORNING_AUTO_COLLAPSE_MISSES = 10
const val FRESH_START_GAP_DAYS = 3L
const val PENDING_ATE_NOW_KEY = "ate_now"
const val PENDING_UNDO_MEAL_KEY = "undo_meal"

val RACING_OBJECT_OPTIONS = listOf(
    "about_something" to "At something",
    "about_nothing" to "At nothing",
    "unsure" to "Unsure",
)

/** Summary of an unconfirmed watch/HC sleep draft kept hidden until morning rating is saved or revealed. */
data class SleepDraftPreview(
    val entryId: String,
    val version: Int = 1,
    val summary: String,
    val sourceOrigin: String? = null,
    val nap: Boolean? = null,
    val confirmed: Boolean = false,
    val payload: JsonObject = JsonObject(emptyMap()),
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

/** Sparse meal saved from Today's "I ate now" control, enabling Add details / Undo (ADR-014). */
data class SavedMeal(
    val entryId: String,
    val version: Int,
    val instance: String,
    val currentVersion: Int = version,
    val canUndo: Boolean = true,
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
    val morningSleepCandidates: List<SleepDraftPreview> = emptyList(),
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
    val savingMeal: Boolean = false,
    val undoingMeal: Boolean = false,
    val lastSavedMeal: SavedMeal? = null,
    val hasPendingAteNow: Boolean = false,
    val pendingAteNowAt: String? = null,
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
    private val pendingDiaryActions: PendingDiaryActionStore = MemoryPendingDiaryActionStore(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        TodayState(moreSignsExpanded = initialMoreSignsExpanded),
    )
    val state: StateFlow<TodayState> = mutableState.asStateFlow()

    private var morningToggledByUser = false
    private var activeDraftId: String = app.guna.tracker.entry.newDraftId()
    private var activeDraftRevision: Long? = null
    private var lastLoadedEntries: List<EntryVersion> = emptyList()
    private var lastLoadedDrafts: List<EntryVersion> = emptyList()
    private var lastMorningSavedDay: LocalDate? = null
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

        // Morning auto-collapse: count confirmed non-nap sleep.quality ratings (manual or confirmed draft).
        val windowStart = today.minusDays((MORNING_AUTO_COLLAPSE_DAYS - 1).toLong())
        val morningDaysLogged = entries
            .filter {
                it.confirmed &&
                    !it.retracted &&
                    it.kind == "sleep" &&
                    !isExplicitNap(it) &&
                    it.payload["quality"] != null
            }
            .map { logicalDate(it.occurred.end, tz, rollover) }
            .filter { !it.isBefore(windowStart) && !it.isAfter(today) }
            .toSet()
        val currentSavedPiece = mutableState.value.lastMorningSaved
        val morningSavedToday = isMorningSavedForDay(
            day = today,
            entries = entries,
            tz = tz,
            rollover = rollover,
            savedPiece = currentSavedPiece,
            savedPieceDay = lastMorningSavedDay,
        )
        val effectiveMorningDay = mutableState.value.draftLogicalDay ?: today
        val morningSavedForEffectiveDay = isMorningSavedForDay(
            day = effectiveMorningDay,
            entries = entries,
            tz = tz,
            rollover = rollover,
            savedPiece = currentSavedPiece,
            savedPieceDay = lastMorningSavedDay,
        )
        val morningSkippedTooOften = (MORNING_AUTO_COLLAPSE_DAYS - morningDaysLogged.size) >=
            MORNING_AUTO_COLLAPSE_MISSES
        val autoCollapse = !morningSavedToday && (
            (morningSkippedTooOften && manual.size >= 5) ||
                currentDayPart(now, tz) != DayPart.MORNING ||
                (gap ?: 0L) >= FRESH_START_GAP_DAYS
            )

        // Surface ALL unconfirmed sleep drafts ending on the target logical day (ordered stably).
        val drafts = (engine.call("store.drafts") as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }
            .orEmpty()
        lastLoadedEntries = entries
        lastLoadedDrafts = drafts
        val sleepCandidates = sleepCandidatesForDay(drafts, effectiveMorningDay, tz, rollover)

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
                // Strip morningQuality ONLY when it unambiguously matches a saved non-nap
                // morning rating for draft.logicalDay (or the saved action's own entryId).
                // Never strip because of an unrelated nap, another day's sleep, or ambiguous scratch.
                if (
                    shouldStripMorningQuality(
                        draft = draft,
                        entries = entries,
                        tz = tz,
                        rollover = rollover,
                        savedPiece = currentSavedPiece,
                        savedPieceDay = lastMorningSavedDay,
                    )
                ) {
                    draft.copy(morningQuality = null).takeUnless { it.isEmpty }
                } else {
                    draft
                }
            }
            .asReversed()
        val pendingAteNow = pendingDiaryActions.load(PENDING_ATE_NOW_KEY)
        val matchingPendingAteNow = if (
            pendingAteNow != null &&
            pendingAteNow.intent == "ate" &&
            !pendingAteNow.occurredStart.isNullOrBlank()
        ) {
            val dbId = ((engine.call("engine.info") as? EngineResult.Ok)?.result as? JsonObject)
                ?.string("db_id")
                ?.takeIf { it.isNotBlank() }
            if (dbId == null || pendingAteNow.instance == dbId) pendingAteNow else null
        } else {
            null
        }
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
                morningSaved = morningSavedForEffectiveDay,
                morningCollapsed = if (morningToggledByUser) it.morningCollapsed else autoCollapse,
                morningSleepCandidates = sleepCandidates,
                habits = habits,
                pendingDrafts = pending,
                hasPendingAteNow = matchingPendingAteNow != null,
                pendingAteNowAt = matchingPendingAteNow?.occurredStart,
                error = null,
            )
        }
    }

    private fun isExplicitNap(entry: EntryVersion): Boolean =
        (entry.payload["nap"] as? JsonPrimitive)?.booleanOrNull == true

    private fun isMorningRatingForDay(
        entry: EntryVersion,
        day: LocalDate,
        tz: ZoneId,
        rollover: Int,
    ): Boolean =
        entry.confirmed &&
            !entry.retracted &&
            entry.kind == "sleep" &&
            !isExplicitNap(entry) &&
            entry.payload["quality"] != null &&
            logicalDate(entry.occurred.end, tz, rollover) == day

    private fun isMorningSavedForDay(
        day: LocalDate,
        entries: List<EntryVersion>,
        tz: ZoneId,
        rollover: Int,
        savedPiece: SavedPiece?,
        savedPieceDay: LocalDate?,
    ): Boolean {
        if (savedPiece != null && savedPieceDay == day) {
            val byId = entries.firstOrNull { it.entryId == savedPiece.entryId }
            if (byId != null) {
                return byId.confirmed && !byId.retracted && !isExplicitNap(byId) && byId.payload["quality"] != null
            }
            return true
        }
        return entries.any { isMorningRatingForDay(it, day, tz, rollover) }
    }

    private fun shouldStripMorningQuality(
        draft: TodayDraft,
        entries: List<EntryVersion>,
        tz: ZoneId,
        rollover: Int,
        savedPiece: SavedPiece?,
        savedPieceDay: LocalDate?,
    ): Boolean {
        val draftQuality = draft.morningQuality ?: return false
        val draftDay = draft.logicalDay?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: return false // Ambiguous draft day: preserve for review.
        if (savedPiece != null && savedPieceDay == draftDay) {
            val byId = entries.firstOrNull { it.entryId == savedPiece.entryId }
            if (byId != null && byId.confirmed && !byId.retracted && !isExplicitNap(byId) && byId.payload["quality"] != null) {
                return true
            }
        }
        val dayMatches = entries.filter { isMorningRatingForDay(it, draftDay, tz, rollover) }
        if (dayMatches.isEmpty()) return false
        val matchingQuality = dayMatches.filter {
            (it.payload["quality"] as? JsonPrimitive)?.intOrNull == draftQuality
        }
        if (matchingQuality.any { it.source == "manual" && it.occurred.precision == "part_of_day" }) {
            return true
        }
        return dayMatches.size == 1 && matchingQuality.size == 1
    }

    private fun sleepCandidatesForDay(
        drafts: List<EntryVersion>,
        targetDay: LocalDate,
        tz: ZoneId,
        rollover: Int,
    ): List<SleepDraftPreview> = drafts
        .filter { it.kind == "sleep" && !it.confirmed && !it.retracted }
        .filter { logicalDate(it.occurred.end, tz, rollover) == targetDay }
        .sortedWith(compareBy({ it.occurred.start }, { it.entryId }))
        .map {
            SleepDraftPreview(
                entryId = it.entryId,
                version = it.version,
                summary = describeOccurred(it.occurred),
                sourceOrigin = it.sourceOrigin,
                nap = (it.payload["nap"] as? JsonPrimitive)?.booleanOrNull,
                confirmed = it.confirmed,
                payload = it.payload,
            )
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
        val targetDay = restoredDay ?: current.todayLogicalDay
        val tz = zone()
        val rollover = current.rolloverHour
        val targetMorningSaved = isMorningSavedForDay(
            day = targetDay,
            entries = lastLoadedEntries,
            tz = tz,
            rollover = rollover,
            savedPiece = current.lastMorningSaved,
            savedPieceDay = lastMorningSavedDay,
        )
        val targetCandidates = sleepCandidatesForDay(lastLoadedDrafts, targetDay, tz, rollover)
        val remaining = draftStore.loadTodayDrafts()
            .filter { it.draftId != activeDraftId }
            .asReversed()
        mutableState.update {
            it.copy(
                checkInExpanded = true,
                draftLogicalDay = targetDay,
                morningQuality = draft.morningQuality,
                morningSaved = targetMorningSaved,
                morningCollapsed = if (draft.morningQuality != null && !targetMorningSaved) false else it.morningCollapsed,
                morningSleepCandidates = targetCandidates,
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

    // -- quick timed sparse meal ("I ate now", ADR-014 M1/M2/M8) ---------------

    private fun isStaleInstance(err: EngineResult.Err): Boolean =
        err.code == "conflict" && err.detail?.string("reason") == "stale_instance"

    /** Explicitly discards a pending `"ate_now"` retry so the next tap records a fresh meal. */
    fun discardPendingAteNow() {
        val existing = pendingDiaryActions.load(PENDING_ATE_NOW_KEY)
        if (existing != null) {
            pendingDiaryActions.clear(PENDING_ATE_NOW_KEY, existing.actionId)
        }
        mutableState.update {
            it.copy(
                hasPendingAteNow = false,
                pendingAteNowAt = null,
                message = if (existing != null) {
                    "Pending meal retry discarded. Tap I ate now to log a new meal."
                } else {
                    it.message
                },
                error = null,
            )
        }
    }

    /**
     * Logs a sparse timed meal (`payload: {}`) via `diary.save_meal`.
     * Persists the pending action before dispatch so retries after failure reuse the exact same
     * `action_id` and timestamp. Never retags a pending command after a database restore, and
     * never touches [TodayDraft] scratch state.
     */
    fun ateNow() {
        if (mutableState.value.savingMeal) return
        mutableState.update { it.copy(savingMeal = true, error = null, message = null) }
        viewModelScope.launch {
            val dbId = when (val info = engine.call("engine.info")) {
                is EngineResult.Ok -> (info.result as? JsonObject)?.string("db_id")
                is EngineResult.Err -> {
                    mutableState.update {
                        it.copy(
                            savingMeal = false,
                            error = "Not saved: ${info.message}",
                        )
                    }
                    return@launch
                }
            }
            if (dbId.isNullOrBlank()) {
                mutableState.update {
                    it.copy(
                        savingMeal = false,
                        error = "Not saved: missing database instance id.",
                    )
                }
                return@launch
            }
            val existing = pendingDiaryActions.load(PENDING_ATE_NOW_KEY)
            if (existing != null && existing.instance != dbId) {
                pendingDiaryActions.clear(PENDING_ATE_NOW_KEY, existing.actionId)
                mutableState.update {
                    it.copy(
                        savingMeal = false,
                        hasPendingAteNow = false,
                        pendingAteNowAt = null,
                        error = "Database restored since last tap; tap again to log a new meal.",
                    )
                }
                return@launch
            }
            val action = if (
                existing != null &&
                existing.instance == dbId &&
                existing.intent == "ate" &&
                !existing.occurredStart.isNullOrBlank()
            ) {
                existing
            } else {
                val nowIso = clock().toString()
                val candidate = PendingDiaryAction(
                    actionKey = PENDING_ATE_NOW_KEY,
                    instance = dbId,
                    actionId = newDiaryActionId(),
                    intent = "ate",
                    occurredStart = nowIso,
                    occurredEnd = nowIso,
                    precision = "exact",
                    tz = zone().id,
                )
                if (!pendingDiaryActions.save(candidate)) {
                    mutableState.update {
                        it.copy(
                            savingMeal = false,
                            error = "Could not save pending action safely. Nothing was sent.",
                        )
                    }
                    return@launch
                }
                candidate
            }
            val start = action.occurredStart ?: clock().toString()
            val end = action.occurredEnd ?: start
            mutableState.update {
                it.copy(hasPendingAteNow = true, pendingAteNowAt = start)
            }
            val args = buildJsonObject {
                put("instance", action.instance)
                put("action_id", action.actionId)
                put("intent", "ate")
                put(
                    "occurred",
                    buildJsonObject {
                        put("start", start)
                        put("end", end)
                        put("precision", action.precision ?: "exact")
                        put("tz", action.tz ?: zone().id)
                    },
                )
                put("payload", JsonObject(emptyMap()))
            }
            when (val answer = engine.call("diary.save_meal", args)) {
                is EngineResult.Ok -> {
                    pendingDiaryActions.clear(PENDING_ATE_NOW_KEY, action.actionId)
                    val obj = answer.result as? JsonObject
                    val entryId = obj?.string("entry_id")
                    val originalVersion = (obj?.get("version") as? JsonPrimitive)?.intOrNull ?: 1
                    val currentVersion = (obj?.get("current_version") as? JsonPrimitive)?.intOrNull
                        ?: originalVersion
                    val retracted = (obj?.get("retracted") as? JsonPrimitive)?.booleanOrNull ?: false
                    @Suppress("UNUSED_VARIABLE")
                    val replayed = (obj?.get("replayed") as? JsonPrimitive)?.booleanOrNull ?: false
                    when {
                        retracted -> {
                            mutableState.update {
                                it.copy(
                                    savingMeal = false,
                                    lastSavedMeal = null,
                                    hasPendingAteNow = false,
                                    pendingAteNowAt = null,
                                    message = "That earlier meal was already removed.",
                                    error = null,
                                )
                            }
                        }
                        currentVersion != originalVersion -> {
                            val saved = entryId?.let {
                                SavedMeal(
                                    entryId = it,
                                    version = originalVersion,
                                    instance = action.instance,
                                    currentVersion = currentVersion,
                                    canUndo = false,
                                )
                            }
                            mutableState.update {
                                it.copy(
                                    savingMeal = false,
                                    lastSavedMeal = saved,
                                    hasPendingAteNow = false,
                                    pendingAteNowAt = null,
                                    message = "Earlier meal was already updated (v$currentVersion). Open it to review changes.",
                                    error = null,
                                )
                            }
                            onSavedCallback()
                        }
                        else -> {
                            val saved = entryId?.let {
                                SavedMeal(
                                    entryId = it,
                                    version = originalVersion,
                                    instance = action.instance,
                                    currentVersion = currentVersion,
                                    canUndo = true,
                                )
                            }
                            mutableState.update {
                                it.copy(
                                    savingMeal = false,
                                    lastSavedMeal = saved,
                                    hasPendingAteNow = false,
                                    pendingAteNowAt = null,
                                    message = "Meal saved",
                                    error = null,
                                )
                            }
                            onSavedCallback()
                        }
                    }
                }
                is EngineResult.Err -> {
                    if (isStaleInstance(answer)) {
                        pendingDiaryActions.clear(PENDING_ATE_NOW_KEY, action.actionId)
                        mutableState.update {
                            it.copy(
                                savingMeal = false,
                                hasPendingAteNow = false,
                                pendingAteNowAt = null,
                                error = "Database restored since last tap; tap again to log a new meal.",
                            )
                        }
                    } else {
                        // Keep pending action on non-conflict errors so retry reuses action_id + timestamp.
                        mutableState.update {
                            it.copy(
                                savingMeal = false,
                                hasPendingAteNow = true,
                                pendingAteNowAt = start,
                                error = "Not saved: ${answer.message}",
                            )
                        }
                    }
                }
            }
        }
    }

    /** Retracts the most recent meal saved via [ateNow] using `diary.retract_meal`. */
    fun undoSavedMeal() {
        val current = mutableState.value
        val saved = current.lastSavedMeal ?: return
        if (!saved.canUndo || current.undoingMeal) return
        mutableState.update { it.copy(undoingMeal = true, error = null, message = null) }
        viewModelScope.launch {
            val existing = pendingDiaryActions.load(PENDING_UNDO_MEAL_KEY)
            val action = if (
                existing != null &&
                existing.intent == "retract_meal" &&
                existing.instance == saved.instance &&
                existing.entryId == saved.entryId &&
                existing.expectedVersion == saved.version
            ) {
                existing
            } else {
                val candidate = PendingDiaryAction(
                    actionKey = PENDING_UNDO_MEAL_KEY,
                    instance = saved.instance,
                    actionId = newDiaryActionId(),
                    intent = "retract_meal",
                    entryId = saved.entryId,
                    expectedVersion = saved.version,
                )
                if (!pendingDiaryActions.save(candidate)) {
                    mutableState.update {
                        it.copy(
                            undoingMeal = false,
                            error = "Could not save pending action safely. Nothing was sent.",
                        )
                    }
                    return@launch
                }
                candidate
            }
            val args = buildJsonObject {
                put("instance", action.instance)
                put("action_id", action.actionId)
                put("entry_id", saved.entryId)
                put("expected_version", saved.version)
            }
            when (val answer = engine.call("diary.retract_meal", args)) {
                is EngineResult.Ok -> {
                    pendingDiaryActions.clear(PENDING_UNDO_MEAL_KEY, action.actionId)
                    mutableState.update {
                        it.copy(
                            undoingMeal = false,
                            lastSavedMeal = null,
                            message = "Meal undone",
                            error = null,
                        )
                    }
                    onSavedCallback()
                }
                is EngineResult.Err -> {
                    if (isStaleInstance(answer)) {
                        pendingDiaryActions.clear(PENDING_UNDO_MEAL_KEY, action.actionId)
                        mutableState.update {
                            it.copy(
                                undoingMeal = false,
                                error = "Cannot undo: database changed since this meal was saved.",
                            )
                        }
                    } else if (answer.code == "conflict") {
                        pendingDiaryActions.clear(PENDING_UNDO_MEAL_KEY, action.actionId)
                        mutableState.update {
                            it.copy(
                                undoingMeal = false,
                                error = "Cannot undo: this meal changed since it was saved.",
                            )
                        }
                    } else {
                        mutableState.update {
                            it.copy(
                                undoingMeal = false,
                                error = "Could not undo meal: ${answer.message}",
                            )
                        }
                    }
                }
            }
        }
    }

    // -- morning save (standalone manual NIGHT part_of_day sleep; never confirms drafts) -----

    fun saveMorning() {
        val current = mutableState.value
        val quality = current.morningQuality ?: return
        if (current.savingMorning || current.morningSaved) return
        val targetDay = current.draftLogicalDay ?: current.todayLogicalDay
        val manualTime = occurred(
            WhenChoice.Part(targetDay.minusDays(1), DayPart.NIGHT),
            zone(),
            clock(),
        ) ?: run {
            mutableState.update { it.copy(error = "Could not determine last night's time.") }
            return
        }
        val backfilled = targetDay.isBefore(current.todayLogicalDay)
        val timeLabel = describeOccurred(manualTime)
        mutableState.update { it.copy(savingMorning = true, error = null, message = null) }
        viewModelScope.launch {
            // Save standalone subjective rested rating without confirming or editing any watch draft.
            val answer = engine.call(
                "store.record",
                buildJsonObject {
                    put("kind", "sleep")
                    put("payload", buildJsonObject { put("quality", quality) })
                    put("occurred", manualTime.toJson())
                    put("source", "manual")
                    put("backfilled", backfilled)
                },
            )
            when (answer) {
                is EngineResult.Ok -> {
                    val obj = answer.result as? JsonObject
                    val savedId = obj?.string("entry_id")
                    val savedVer = (obj?.get("version") as? JsonPrimitive)?.content?.toIntOrNull() ?: 1
                    val saved = savedId?.let {
                        SavedPiece(
                            entryId = it,
                            version = savedVer,
                            kind = "sleep",
                            summary = "Sleep restedness $quality/5",
                            timeText = timeLabel,
                            actionKind = SavedActionKind.CREATED,
                            priorVersion = null,
                        )
                    }
                    lastMorningSavedDay = targetDay
                    mutableState.update {
                        val next = it.copy(
                            savingMorning = false,
                            morningSaved = true,
                            morningQuality = null,
                            draftLogicalDay = if (it.hasAnyCheckInInput) it.draftLogicalDay else null,
                            watchSleepRevealed = true,
                            lastMorningSaved = saved,
                            message = "Morning restedness saved ($quality/5). Separate from watch sleep records.",
                        )
                        persistActiveDraft(next)
                        next
                    }
                    onSavedCallback()
                }
                is EngineResult.Err -> mutableState.update {
                    it.copy(
                        savingMorning = false,
                        error = "Could not save morning check: ${answer.message}",
                    )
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
                    if (isMorning) {
                        lastMorningSavedDay = null
                    }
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
