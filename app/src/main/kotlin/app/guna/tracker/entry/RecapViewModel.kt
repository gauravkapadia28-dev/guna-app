package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One remembered meal. It has a [part] of the day or a rough [time], not both. */
data class RecapRow(
    val id: Int,
    /** Items as typed, separated by commas. */
    val items: String = "",
    val part: DayPart? = null,
    val time: LocalTime? = null,
    val portion: String? = null,
) {
    val itemList: List<String>
        get() = items.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    val blank: Boolean get() = itemList.isEmpty() && part == null && time == null && portion == null
    val complete: Boolean
        get() = itemList.isNotEmpty() && (part != null || time != null) && portion != null

    /** A remembered clock time is rough, so it is stored as within 30 minutes. */
    fun choice(date: LocalDate): WhenChoice? = when {
        time != null -> WhenChoice.Around(date.atTime(time))
        part != null -> WhenChoice.Part(date, part)
        else -> null
    }
}

data class RecapState(
    val date: LocalDate,
    val rows: List<RecapRow> = listOf(RecapRow(0)),
    /** The portion values of the food kind. */
    val portions: List<String> = emptyList(),
    /** Rows whose time hasn't come yet. */
    val future: Set<Int> = emptySet(),
    /** Rows matching an already-saved meal on [date] (same normalised item set). */
    val duplicates: Set<Int> = emptySet(),
    /** Count of rows saved in the current batch attempt (for partial-failure reporting). */
    val savedCount: Int = 0,
    val error: String? = null,
    val saving: Boolean = false,
    val saved: Boolean = false,
) {
    /** Empty rows are skipped; every other row must be complete. */
    val canSave: Boolean
        get() {
            val filled = rows.filterNot { it.blank }
            return filled.isNotEmpty() && filled.all { it.complete } && future.isEmpty() &&
                !saving && !saved
        }
}

/** Several past meals of one day, each saved as its own `food` entry. */
class RecapViewModel(
    private val engine: Engine,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
    private val rolloverHour: () -> Int = { DEFAULT_ROLLOVER_HOUR },
) : ViewModel() {
    private val mutableState =
        MutableStateFlow(
            RecapState(date = logicalDate(clock(), zone(), rolloverHour()).minusDays(1)),
        )
    val state: StateFlow<RecapState> = mutableState.asStateFlow()
    private var nextId = 1
    private var loadedRolloverHour: Int? = null
    private var existingItemSets: Set<Set<String>> = emptySet()

    init {
        viewModelScope.launch {
            loadedRolloverHour = (engine.call("settings.get") as? EngineResult.Ok)
                ?.let { app.guna.tracker.habits.parseRolloverHour(it.result, rolloverHour()) }
            val answer = engine.call("kinds.list")
            val portions = (answer as? EngineResult.Ok)?.let { parseKinds(it.result) }
                ?.firstOrNull { it.id == FOOD_KIND }
                ?.fields?.firstOrNull { it.name == "portion" }
                ?.values
            mutableState.update {
                if (portions == null) {
                    it.copy(error = "The food form could not be read")
                } else {
                    it.copy(portions = portions)
                }
            }
            loadExistingForDate(mutableState.value.date)
        }
    }

    private suspend fun loadExistingForDate(date: LocalDate) {
        val tz = zone()
        val rollover = loadedRolloverHour ?: rolloverHour()
        val start = date.minusDays(1).atStartOfDay(tz).toInstant().toString()
        val end = date.plusDays(2).atStartOfDay(tz).toInstant().toString()
        val args = buildJsonObject {
            put("kind", FOOD_KIND)
            put("start", start)
            put("end", end)
            put("exclude_passive", true)
        }
        val entries = (engine.call("store.current", args) as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }
            .orEmpty()
        existingItemSets = entries
            .filter { logicalDate(it.occurred.start, tz, rollover) == date }
            .mapNotNull { entry ->
                val list = (entry.payload["items"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.lowercase()?.takeIf(String::isNotEmpty) }
                    .toSet()
                list.ifEmpty { null }
            }
            .toSet()
        mutableState.update { current ->
            if (current.date != date) current else current.copy(duplicates = findDuplicates(current.rows))
        }
    }

    private fun findDuplicates(rows: List<RecapRow>): Set<Int> {
        val counts = mutableMapOf<List<String>, Int>()
        rows.forEach { row ->
            val key = row.itemList.map { it.lowercase() }
            if (key.isNotEmpty()) counts[key] = (counts[key] ?: 0) + 1
        }
        return rows.filter { row ->
            val key = row.itemList.map { it.lowercase() }
            val setKey = key.toSet()
            key.isNotEmpty() && (setKey in existingItemSets || (counts[key] ?: 0) > 1)
        }.map { it.id }.toSet()
    }

    fun setDate(date: LocalDate) {
        change { it.copy(date = date) }
        viewModelScope.launch { loadExistingForDate(date) }
    }

    fun addRow() {
        val row = RecapRow(nextId++)
        change { it.copy(rows = it.rows + row) }
    }

    fun removeRow(id: Int) = change { state -> state.copy(rows = state.rows.filter { it.id != id }) }

    fun setRow(row: RecapRow) =
        change { state -> state.copy(rows = state.rows.map { if (it.id == row.id) row else it }) }

    /** Applies an edit, unless a save is under way, and finds the rows now in the future. */
    private fun change(edit: (RecapState) -> RecapState) {
        mutableState.update { current ->
            if (current.saving || current.saved) return@update current
            val next = edit(current)
            val now = clock()
            val future = next.rows
                .filter { row -> row.choice(next.date)?.let { isInFuture(it, zone(), now) } == true }
                .map { it.id }
                .toSet()
            next.copy(future = future, duplicates = findDuplicates(next.rows), error = null)
        }
    }

    /** Records the rows in order; the ones already saved leave the list, so a retry can't repeat them. */
    fun save() {
        val current = mutableState.value
        if (!current.canSave) return
        mutableState.value = current.copy(saving = true, error = null)
        viewModelScope.launch {
            val now = clock()
            for (row in current.rows.filterNot { it.blank }) {
                val choice = row.choice(current.date) ?: continue
                val time = occurred(choice, zone(), now) ?: continue
                val backfilled = isBackfilled(choice, zone(), now, loadedRolloverHour ?: rolloverHour())
                val portion = row.portion ?: continue
                val args = buildJsonObject {
                    put("kind", FOOD_KIND)
                    put(
                        "payload",
                        buildJsonObject {
                            put("items", JsonArray(row.itemList.map { JsonPrimitive(it) }))
                            put("portion", portion)
                        },
                    )
                    put("occurred", time.toJson())
                    put("source", "manual")
                    put("backfilled", backfilled)
                }
                val answer = engine.call("store.record", args)
                if (answer is EngineResult.Err) {
                    mutableState.update {
                        val saved = it.savedCount
                        val prefix = if (saved > 0) "Saved $saved earlier meal(s). " else ""
                        it.copy(saving = false, error = "${prefix}Not saved: ${answer.message}")
                    }
                    return@launch
                }
                existingItemSets = existingItemSets + setOf(row.itemList.map { it.lowercase() }.toSet())
                mutableState.update { state ->
                    val remaining = state.rows.filter { it.id != row.id }
                    state.copy(
                        rows = remaining,
                        duplicates = findDuplicates(remaining),
                        savedCount = state.savedCount + 1,
                    )
                }
            }
            mutableState.update { it.copy(saving = false, saved = true) }
        }
    }
}
