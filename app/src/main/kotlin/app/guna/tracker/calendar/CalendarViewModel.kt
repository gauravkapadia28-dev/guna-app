package app.guna.tracker.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.entry.DEFAULT_ROLLOVER_HOUR
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.MEAL_DB_CHANGED
import app.guna.tracker.entry.MemoryPendingDiaryActionStore
import app.guna.tracker.entry.NewMealResult
import app.guna.tracker.entry.PendingDiaryActionStore
import app.guna.tracker.entry.WhenChoice
import app.guna.tracker.entry.endEarlierArgs
import app.guna.tracker.entry.isBackfilled
import app.guna.tracker.entry.isInFuture
import app.guna.tracker.entry.notThisDayArgs
import app.guna.tracker.entry.occurred
import app.guna.tracker.entry.parseEntries
import app.guna.tracker.entry.saveNewMeal
import app.guna.tracker.entry.undoNewMeal
import app.guna.tracker.habits.parseRolloverHour
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class CalendarState(
    val month: YearMonth,
    /** Null while loading or when the month could not be read. */
    val days: List<CalendarDay>? = null,
    val error: String? = null,
    /** The open day sheet, if any. */
    val sheet: DaySheet? = null,
    val sheetError: String? = null,
    val savingMeal: Boolean = false,
    /** The meal just saved from the open sheet, while it can be undone. */
    val savedMeal: NewMealResult.Saved? = null,
    val mealMessage: String? = null,
)

/** Before the date, in the pending-action key of a meal saved from a day sheet. */
private const val DAY_MEAL_PREFIX = "day_meal_"

/**
 * The calendar (ADR-008 §8): what is logged or stated for each day of a month. It only reads,
 * except for the span edits he starts from a day sheet; it never counts or flags missing days.
 */
class CalendarViewModel(
    private val engine: Engine,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    today: LocalDate = LocalDate.now(),
    private val clock: () -> Instant = Instant::now,
    private val pendingActions: PendingDiaryActionStore = MemoryPendingDiaryActionStore(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(CalendarState(YearMonth.from(today)))
    val state: StateFlow<CalendarState> = mutableState.asStateFlow()

    init {
        load(mutableState.value.month)
    }

    /** Shows the month of [date] with its day open. */
    fun showDay(date: LocalDate) {
        if (YearMonth.from(date) != mutableState.value.month) load(YearMonth.from(date))
        open(date)
    }

    fun previous() = load(mutableState.value.month.minusMonths(1))

    fun next() = load(mutableState.value.month.plusMonths(1))

    /** Refreshes the displayed month and open day sheet without clearing loaded cells on error. */
    fun refresh() {
        val month = mutableState.value.month
        val openDate = mutableState.value.sheet?.date
        viewModelScope.launch {
            val read = readMonth(month)
            mutableState.update { state ->
                if (state.month == month) {
                    state.copy(days = read.first ?: state.days, error = read.second)
                } else {
                    state
                }
            }
            if (openDate != null) {
                val (sheet, error) = readDay(openDate)
                mutableState.update {
                    if (it.sheet?.date == openDate) {
                        it.copy(sheet = sheet ?: it.sheet, sheetError = error)
                    } else {
                        it
                    }
                }
            }
        }
    }

    private fun load(month: YearMonth) {
        mutableState.update { CalendarState(month, sheet = null) }
        viewModelScope.launch { mutableState.update { it.withMonth(month, readMonth(month)) } }
    }

    private suspend fun readMonth(month: YearMonth): Pair<List<CalendarDay>?, String?> {
        val args = buildJsonObject {
            put("year", month.year)
            put("month", month.monthValue)
            put("tz", zone().id)
        }
        return when (val answer = engine.call("calendar.month", args)) {
            is EngineResult.Err -> null to answer.message
            is EngineResult.Ok -> parseMonth(answer.result)?.let { it to null }
                ?: (null to "The month could not be read")
        }
    }

    private fun CalendarState.withMonth(
        month: YearMonth,
        read: Pair<List<CalendarDay>?, String?>,
    ): CalendarState = if (this.month == month) copy(days = read.first, error = read.second) else this

    /** Opens the sheet of [date]. */
    fun open(date: LocalDate) {
        viewModelScope.launch {
            val (sheet, error) = readDay(date)
            mutableState.update {
                it.copy(sheet = sheet, sheetError = error, savedMeal = null, mealMessage = null)
            }
        }
    }

    fun closeSheet() = mutableState.update {
        it.copy(sheet = null, sheetError = null, savedMeal = null, mealMessage = null)
    }

    /**
     * Saves that he ate on the sheet's day, with no time, dish or portion (ADR-014 Phase 2).
     * Details can be added to the same meal later.
     */
    fun saveMealForDay() {
        val date = mutableState.value.sheet?.date ?: return
        if (mutableState.value.savingMeal) return
        mutableState.update { it.copy(savingMeal = true, sheetError = null, savedMeal = null, mealMessage = null) }
        viewModelScope.launch {
            val rollover = (engine.call("settings.get") as? EngineResult.Ok)
                ?.let { parseRolloverHour(it.result) } ?: DEFAULT_ROLLOVER_HOUR
            val now = clock()
            val choice = WhenChoice.DateOnly(date)
            val time = occurred(choice, zone(), now, rollover)
            val answer = if (time == null || isInFuture(choice, zone(), now, rollover)) {
                NewMealResult.Failed("That day is in the future")
            } else {
                saveNewMeal(
                    engine = engine,
                    store = pendingActions,
                    actionKey = "$DAY_MEAL_PREFIX$date",
                    payload = JsonObject(emptyMap()),
                    time = time,
                    backfilled = isBackfilled(choice, zone(), now, rollover),
                )
            }
            val saved = answer as? NewMealResult.Saved
            afterMealChange(
                date,
                error = when (answer) {
                    is NewMealResult.Failed -> answer.message
                    NewMealResult.DatabaseChanged -> MEAL_DB_CHANGED
                    is NewMealResult.Saved -> null
                },
                message = when {
                    saved == null -> null
                    saved.retracted -> "That meal was already removed."
                    else -> "Meal saved for $date. Time not recorded."
                },
                saved = saved?.takeIf { it.untouched },
            )
        }
    }

    /** Removes the meal [saveMealForDay] just saved. */
    fun undoSavedMeal() {
        val state = mutableState.value
        val meal = state.savedMeal ?: return
        val date = state.sheet?.date ?: return
        if (state.savingMeal) return
        mutableState.update { it.copy(savingMeal = true, sheetError = null, mealMessage = null) }
        viewModelScope.launch {
            val problem = undoNewMeal(engine, pendingActions, "${DAY_MEAL_PREFIX}undo_${meal.entryId}", meal)
            afterMealChange(
                date,
                error = problem,
                message = if (problem == null) "Meal removed." else null,
                saved = if (problem == null) null else meal,
            )
        }
    }

    private suspend fun afterMealChange(
        date: LocalDate,
        error: String?,
        message: String?,
        saved: NewMealResult.Saved?,
    ) {
        val month = mutableState.value.month
        val read = readMonth(month)
        val (sheet, sheetError) = readDay(date)
        mutableState.update { state ->
            val refreshed = state.withMonth(month, read).copy(savingMeal = false)
            if (state.sheet?.date != date) {
                refreshed
            } else {
                refreshed.copy(
                    sheet = sheet ?: state.sheet,
                    sheetError = error ?: sheetError,
                    savedMeal = saved,
                    mealMessage = message,
                )
            }
        }
    }

    private suspend fun readDay(date: LocalDate): Pair<DaySheet?, String?> {
        val args = buildJsonObject {
            put("date", date.toString())
            put("tz", zone().id)
        }
        return when (val answer = engine.call("calendar.day", args)) {
            is EngineResult.Err -> null to answer.message
            is EngineResult.Ok -> parseDaySheet(answer.result, date)?.let { it to null }
                ?: (null to "The day could not be read")
        }
    }

    /** Ends span [entryId] on [to], as a new version (the span edit path of #322). */
    fun endEarlier(entryId: String, to: LocalDate) = editSpan(entryId) { endEarlierArgs(it, to) }

    /** Leaves the sheet's day out of span [entryId], as a new version. */
    fun notThisDay(entryId: String) {
        val day = mutableState.value.sheet?.date ?: return
        editSpan(entryId) { notThisDayArgs(it, day) }
    }

    private fun editSpan(
        entryId: String,
        args: (EntryVersion) -> JsonObject?,
    ) {
        val sheet = mutableState.value.sheet ?: return
        viewModelScope.launch {
            val history = engine.call("store.history", buildJsonObject { put("entry_id", entryId) })
            val latest = (history as? EngineResult.Ok)?.let { parseEntries(it.result, "versions") }?.lastOrNull()
            val edit = latest?.let(args)
            val problem = when {
                latest == null -> "The entry could not be read"
                edit == null -> "That day doesn't fit this span"
                else -> (engine.call("store.edit", edit) as? EngineResult.Err)?.let { "Not saved: ${it.message}" }
            }
            val month = mutableState.value.month
            val read = readMonth(month)
            val (reread, error) = readDay(sheet.date)
            mutableState.update {
                it.withMonth(month, read).copy(sheet = reread ?: sheet, sheetError = problem ?: error)
            }
        }
    }
}
