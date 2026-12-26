package app.guna.tracker.review

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.entry.DEFAULT_ROLLOVER_HOUR
import app.guna.tracker.entry.WhenChoice
import app.guna.tracker.entry.logicalDate
import app.guna.tracker.entry.occurred
import app.guna.tracker.entry.parseEntries
import app.guna.tracker.habits.HabitItem
import app.guna.tracker.habits.parseHabits
import app.guna.tracker.habits.parseRolloverHour
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class WeeklyReviewState(
    val loading: Boolean = true,
    val step: Int = 0, // 0 = Noticing, 1 = Understanding, 2 = Next week
    val loggedDays: Int = 0,
    val unloggedDays: Int = 0,
    val observedDays28: Int = 0,
    val skippedCount: Int = 0,
    val draftCount: Int = 0,
    val activeComparisons: Int = 0,
    val sleepTimingNote: String? = null,
    val totalEntries: Int = 0,
    val habits: List<HabitItem> = emptyList(),
    val noteText: String = "",
    val savingNote: Boolean = false,
    val noteSaved: Boolean = false,
    val error: String? = null,
)

/**
 * Pull-only weekly self-review (`I16`). Zero notifications, alarms, or pop-ups (hard rule 3).
 * Three calm steps: Noticing -> Understanding -> Next week.
 */
class WeeklyReviewViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean = { true },
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
) : ViewModel() {
    private val mutableState = MutableStateFlow(WeeklyReviewState())
    val state: StateFlow<WeeklyReviewState> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            val now = clock()
            val tz = zone()
            val rollover = (engine.call("settings.get") as? EngineResult.Ok)
                ?.let { parseRolloverHour(it.result) }
                ?: DEFAULT_ROLLOVER_HOUR
            val today = logicalDate(now, tz, rollover)
            val weekStart = today.minusDays(6)
            val start28 = today.minusDays(27)
            val args = buildJsonObject {
                put("start", now.minus(30, ChronoUnit.DAYS).toString())
                put("end", now.plus(1, ChronoUnit.DAYS).toString())
                put("exclude_passive", true)
                put("include_date_only", true)
            }
            val allManual = (engine.call("store.current", args) as? EngineResult.Ok)
                ?.let { parseEntries(it.result, "entries") }
                .orEmpty()
                .filter { it.source == "manual" }
            val observed28 = allManual
                .map { it.occurred.day(tz, rollover) }
                .filter { !it.isBefore(start28) && !it.isAfter(today) }
                .toSet()
                .size
            val entries = allManual.filter {
                val d = it.occurred.day(tz, rollover)
                !d.isBefore(weekStart) && !d.isAfter(today)
            }
            val sleepDurations = entries
                .filter { it.kind == "sleep" && it.occurred.precision != "part_of_day" }
                .map { ChronoUnit.MINUTES.between(it.occurred.start, it.occurred.end) / 60.0 }
                .filter { it > 0.0 }
            val sleepNote = if (sleepDurations.isNotEmpty()) {
                "Logged sleep range: %.1f–%.1f h (no grade)".format(sleepDurations.minOrNull(), sleepDurations.maxOrNull())
            } else {
                null
            }
            val loggedDays = entries.map { it.occurred.day(tz, rollover) }.toSet().size
            val skippedCount = entries.count {
                it.kind == "measure_log" &&
                    it.payload["status"]?.toString()?.trim('"') == "skipped"
            }
            val drafts = (engine.call("store.drafts") as? EngineResult.Ok)
                ?.let { parseEntries(it.result, "entries")?.size }
                ?: 0
            val activeComps = (engine.call("comparison.list", buildJsonObject { put("status", "active") }) as? EngineResult.Ok)
                ?.let {
                    ((it.result as? kotlinx.serialization.json.JsonObject)?.get("comparisons") as? kotlinx.serialization.json.JsonArray)?.size
                } ?: 0
            val habitsArgs = buildJsonObject {
                put("include_archived", false)
                put("days", 7)
                put("tz", tz.id)
            }
            val habits = (engine.call("habits.list", habitsArgs) as? EngineResult.Ok)
                ?.let { parseHabits(it.result).first }
                .orEmpty()
            mutableState.update {
                it.copy(
                    loading = false,
                    loggedDays = loggedDays,
                    unloggedDays = (7 - loggedDays).coerceAtLeast(0),
                    observedDays28 = observed28,
                    skippedCount = skippedCount,
                    draftCount = drafts,
                    activeComparisons = activeComps,
                    sleepTimingNote = sleepNote,
                    totalEntries = entries.size,
                    habits = habits,
                    error = null,
                )
            }
        }
    }

    fun setStep(step: Int) = mutableState.update { it.copy(step = step.coerceIn(0, 2)) }
    fun setNoteText(text: String) = mutableState.update { it.copy(noteText = text, noteSaved = false, error = null) }

    fun saveReflectionNote() {
        val text = mutableState.value.noteText.trim()
        if (text.isEmpty() || mutableState.value.savingNote) return
        val now = clock()
        val time = occurred(WhenChoice.Now, zone(), now) ?: return
        mutableState.update { it.copy(savingNote = true, error = null) }
        viewModelScope.launch {
            val args = buildJsonObject {
                put("kind", "note")
                put("payload", buildJsonObject { put("text", text) })
                put("occurred", time.toJson())
                put("source", "manual")
                put("backfilled", false)
            }
            when (val res = engine.call("store.record", args)) {
                is EngineResult.Ok -> mutableState.update {
                    it.copy(savingNote = false, noteSaved = true, noteText = "")
                }
                is EngineResult.Err -> mutableState.update {
                    it.copy(savingNote = false, error = res.message)
                }
            }
        }
    }
}
