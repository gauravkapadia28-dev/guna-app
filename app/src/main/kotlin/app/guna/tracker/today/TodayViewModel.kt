package app.guna.tracker.today

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.DEFAULT_ROLLOVER_HOUR
import app.guna.tracker.entry.DayPart
import app.guna.tracker.entry.EntryVersion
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

data class TodayState(
    val loading: Boolean = true,
    val todayLogicalDay: LocalDate = LocalDate.now(),
    val rolloverHour: Int = DEFAULT_ROLLOVER_HOUR,
    val hasCheckInToday: Boolean = false,
    val daysSinceLastLog: Long? = null,
    val observedDays28: Int = 0,
    val todayHabitEntryIds: Map<String, String> = emptyMap(),
    // Morning card (optional, subjective first)
    val morningQuality: Int? = null,
    val morningSaved: Boolean = false,
    val morningCollapsed: Boolean = false,
    val morningSleepDraft: SleepDraftPreview? = null,
    val watchSleepRevealed: Boolean = false,
    // Evening anchor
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
    // Save progress (per-piece clearing makes retries idempotent)
    val savingMorning: Boolean = false,
    val savingCheckIn: Boolean = false,
    val busyHabitId: String? = null,
    val message: String? = null,
    val error: String? = null,
) {
    /** True when only one of mood/energy is picked — pair must be complete or cleared. */
    val partialMoodPair: Boolean get() = (mood != null) != (energy != null)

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
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        TodayState(moreSignsExpanded = initialMoreSignsExpanded),
    )
    val state: StateFlow<TodayState> = mutableState.asStateFlow()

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
        val checkInKinds = setOf("mood_moment", "phase_rating", "mind", "low_signs", "body_signs", "sleep")
        val hasToday = manual.any {
            it.kind in checkInKinds && logicalDate(it.occurred.start, tz, rollover) == today
        }
        val window28Start = today.minusDays(27)
        val observed28 = manual
            .filter { it.kind in checkInKinds }
            .map { logicalDate(it.occurred.start, tz, rollover) }
            .filter { !it.isBefore(window28Start) && !it.isAfter(today) }
            .toSet()
            .size
        val habitEntryIds = manual
            .filter { it.kind == "measure_log" && logicalDate(it.occurred.start, tz, rollover) == today }
            .sortedWith(compareBy({ it.occurred.start }, { it.loggedAt }))
            .mapNotNull { e ->
                val mid = (e.payload["measure_id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                mid to e.entryId
            }
            .toMap()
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
        val autoCollapse = !morningSavedToday && morningSkippedTooOften && manual.size >= 5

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

        mutableState.update {
            it.copy(
                loading = false,
                todayLogicalDay = today,
                rolloverHour = rollover,
                hasCheckInToday = hasToday,
                daysSinceLastLog = gap,
                observedDays28 = observed28,
                todayHabitEntryIds = habitEntryIds,
                morningSaved = morningSavedToday,
                morningCollapsed = autoCollapse,
                morningSleepDraft = sleepDraft,
                habits = habits,
                error = null,
            )
        }
    }

    // -- toggles (re-tap clears to null / unknown) --------------------------------

    private fun toggle(current: Int?, value: Int): Int? = if (current == value) null else value

    fun setMorningQuality(v: Int) = mutableState.update {
        it.copy(morningQuality = toggle(it.morningQuality, v), error = null)
    }

    fun toggleMorningExpanded() = mutableState.update {
        it.copy(morningCollapsed = !it.morningCollapsed)
    }

    fun revealWatchSleep() = mutableState.update { it.copy(watchSleepRevealed = true) }

    fun setPhase(v: Int) = mutableState.update { it.copy(phase = toggle(it.phase, v), error = null) }
    fun setMood(v: Int) = mutableState.update { it.copy(mood = toggle(it.mood, v), error = null) }
    fun setEnergy(v: Int) = mutableState.update { it.copy(energy = toggle(it.energy, v), error = null) }

    fun setWanting(v: Int) = mutableState.update {
        it.copy(wanting = toggle(it.wanting, v), prefilledCalm = false, error = null)
    }

    fun setIrritation(v: Int) = mutableState.update {
        it.copy(irritation = toggle(it.irritation, v), prefilledCalm = false, error = null)
    }

    fun setInertia(v: Int) = mutableState.update {
        it.copy(inertia = toggle(it.inertia, v), prefilledCalm = false, error = null)
    }

    /** Explicit prefill chip: sets core triad to 0 and highlights them; does NOT auto-save. */
    fun prefillCalm() = mutableState.update {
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

    fun setRacing(v: Int) = mutableState.update { it.copy(racing = toggle(it.racing, v), error = null) }
    fun setRacingObject(v: String) = mutableState.update {
        it.copy(racingObject = if (it.racingObject == v) null else v, error = null)
    }

    fun setFog(v: Int) = mutableState.update { it.copy(fog = toggle(it.fog, v), error = null) }
    fun setSlowStart(v: Int) = mutableState.update { it.copy(slowStart = toggle(it.slowStart, v), error = null) }
    fun setThermal(v: Int) = mutableState.update { it.copy(thermal = toggle(it.thermal, v), error = null) }
    fun setDryness(v: Int) = mutableState.update { it.copy(dryness = toggle(it.dryness, v), error = null) }
    fun setThirst(v: Int) = mutableState.update { it.copy(thirst = toggle(it.thirst, v), error = null) }
    fun setHeaviness(v: Int) = mutableState.update { it.copy(heaviness = toggle(it.heaviness, v), error = null) }

    fun toggleNote() = mutableState.update { it.copy(noteExpanded = !it.noteExpanded) }
    fun setNoteText(text: String) = mutableState.update { it.copy(noteText = text, error = null) }

    // -- morning save (merges into HC draft or writes NIGHT part_of_day sleep) -----

    fun saveMorning() {
        val current = mutableState.value
        val quality = current.morningQuality ?: return
        if (current.savingMorning) return
        mutableState.update { it.copy(savingMorning = true, error = null, message = null) }
        viewModelScope.launch {
            val draft = current.morningSleepDraft
            val answer = if (draft != null) {
                val merged = JsonObject(draft.payload + ("quality" to JsonPrimitive(quality)))
                val confirm = engine.call(
                    "store.confirm_draft",
                    buildJsonObject { put("entry_id", draft.entryId) },
                )
                if (confirm is EngineResult.Err) {
                    confirm
                } else {
                    engine.call(
                        "store.edit",
                        buildJsonObject {
                            put("entry_id", draft.entryId)
                            put("changes", buildJsonObject { put("payload", merged) })
                        },
                    )
                }
            } else {
                // Save subjective rested rating for last night without fabricating bed/wake times.
                val time = occurred(
                    WhenChoice.Part(current.todayLogicalDay.minusDays(1), DayPart.NIGHT),
                    zone(),
                    clock(),
                ) ?: return@launch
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
                    mutableState.update {
                        it.copy(
                            savingMorning = false,
                            morningSaved = true,
                            morningQuality = null,
                            watchSleepRevealed = true,
                            hasCheckInToday = true,
                            message = "Morning check saved.",
                        )
                    }
                    onSavedCallback()
                }
                is EngineResult.Err -> mutableState.update {
                    it.copy(savingMorning = false, error = "Could not save morning check: ${answer.message}")
                }
            }
        }
    }

    // -- evening anchor save (sequential retry-safe) -------------------------------

    fun saveCheckIn() {
        val current = mutableState.value
        if (!current.canSaveCheckIn) return
        val now = clock()
        val tz = zone()
        val part = currentDayPart(now, tz)
        val time = occurred(WhenChoice.Part(current.todayLogicalDay, part), tz, now) ?: return
        mutableState.update { it.copy(savingCheckIn = true, error = null, message = null) }

        viewModelScope.launch {
            var savedCount = 0

            suspend fun savePiece(kind: String, payload: JsonObject, clear: (TodayState) -> TodayState): Boolean {
                val args = buildJsonObject {
                    put("kind", kind)
                    put("payload", payload)
                    put("occurred", time.toJson())
                    put("source", "manual")
                    put("backfilled", false)
                }
                return when (val answer = engine.call("store.record", args)) {
                    is EngineResult.Ok -> {
                        savedCount += 1
                        mutableState.update { clear(it).copy(hasCheckInToday = true) }
                        true
                    }
                    is EngineResult.Err -> {
                        mutableState.update {
                            it.copy(savingCheckIn = false, error = "Not saved ($kind): ${answer.message}")
                        }
                        false
                    }
                }
            }

            current.phase?.let { phase ->
                if (!savePiece("phase_rating", buildJsonObject { put("phase", phase) }) { it.copy(phase = null) }) {
                    return@launch
                }
            }
            if (current.mood != null && current.energy != null) {
                val payload = buildJsonObject {
                    put("mood", current.mood)
                    put("energy", current.energy)
                }
                if (!savePiece("mood_moment", payload) { it.copy(mood = null, energy = null) }) {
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
                val ok = savePiece("mind", mind) {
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
                if (!savePiece("low_signs", lowSigns) { it.copy(fog = null, slowStart = null) }) {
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
                val ok = savePiece("body_signs", bodySigns) {
                    it.copy(thermal = null, dryness = null, thirst = null, heaviness = null)
                }
                if (!ok) return@launch
            }
            if (current.noteText.isNotBlank()) {
                val text = current.noteText.trim()
                val ok = savePiece("note", buildJsonObject { put("text", text) }) {
                    it.copy(noteText = "", noteExpanded = false)
                }
                if (!ok) return@launch
            }

            mutableState.update {
                val obs = if (!it.hasCheckInToday && savedCount > 0) it.observedDays28 + 1 else it.observedDays28
                it.copy(
                    savingCheckIn = false,
                    hasCheckInToday = savedCount > 0 || it.hasCheckInToday,
                    observedDays28 = obs,
                    message = if (savedCount > 0) "Saved · Observed $obs of last 28 days" else null,
                )
            }
            if (savedCount > 0) onSavedCallback()
        }
    }

    // -- 4-state habit log ("done", "skipped", "not_done", re-tap retracts to unknown) --

    fun logHabit(habit: HabitItem, status: String) {
        if (status !in setOf("done", "skipped", "not_done")) return
        val currentStatus = habit.summary?.todayStatus ?: "unknown"
        val retracting = currentStatus == status
        val now = clock()
        val tz = zone()
        val time = occurred(
            WhenChoice.Part(mutableState.value.todayLogicalDay, currentDayPart(now, tz)),
            tz,
            now,
        ) ?: return
        mutableState.update { it.copy(busyHabitId = habit.habitId, error = null) }
        viewModelScope.launch {
            val answer = if (retracting) {
                val existingId = mutableState.value.todayHabitEntryIds[habit.logKey]
                if (existingId != null) {
                    engine.call("store.retract", buildJsonObject { put("entry_id", existingId) })
                } else {
                    EngineResult.Ok(buildJsonObject {})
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
                    put("backfilled", false)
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
                    if (retracting) {
                        nextIds.remove(habit.logKey)
                    } else {
                        val newId = (answer.result as? JsonObject)?.string("entry_id")
                        if (newId != null) nextIds[habit.logKey] = newId
                    }
                    mutableState.update {
                        it.copy(
                            busyHabitId = null,
                            habits = updated ?: it.habits,
                            todayHabitEntryIds = nextIds,
                            hasCheckInToday = if (retracting) it.hasCheckInToday else true,
                        )
                    }
                    onSavedCallback()
                }
                is EngineResult.Err -> mutableState.update {
                    it.copy(busyHabitId = null, error = "Could not log ${habit.label}: ${answer.message}")
                }
            }
        }
    }
}
