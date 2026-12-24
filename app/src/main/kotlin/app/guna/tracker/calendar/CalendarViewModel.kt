package app.guna.tracker.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.endEarlierArgs
import app.guna.tracker.entry.notThisDayArgs
import app.guna.tracker.entry.parseEntries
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
)

/**
 * The calendar (ADR-008 §8): what is logged or stated for each day of a month. It only reads,
 * except for the span edits he starts from a day sheet; it never counts or flags missing days.
 */
class CalendarViewModel(
    private val engine: Engine,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    today: LocalDate = LocalDate.now(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(CalendarState(YearMonth.from(today)))
    val state: StateFlow<CalendarState> = mutableState.asStateFlow()

    init {
        load(mutableState.value.month)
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
            mutableState.update { it.copy(sheet = sheet, sheetError = error) }
        }
    }

    fun closeSheet() = mutableState.update { it.copy(sheet = null, sheetError = null) }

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
