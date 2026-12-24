package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One remembered meal. It has a [part] of the day or a rough [time], not both. */
data class RecapRow(
    val id: Int,
    /** Items as typed, separated by commas or newlines. */
    val items: String = "",
    val part: DayPart? = null,
    val time: LocalTime? = null,
    val portion: String? = null,
    /** When true, keeps commas/newlines inside a single dish name. */
    val keepAsOne: Boolean = false,
) {
    val itemList: List<String>
        get() = parseFoodItems(items, keepAsOne = keepAsOne)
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
    /** Rows matching an already-saved meal on [date] (same ordered folded item list). */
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
    private val pendingActionStore: PendingDiaryActionStore = MemoryPendingDiaryActionStore(),
) : ViewModel() {
    private val mutableState =
        MutableStateFlow(
            RecapState(date = logicalDate(clock(), zone(), rolloverHour()).minusDays(1)),
        )
    val state: StateFlow<RecapState> = mutableState.asStateFlow()
    private var nextId = 1
    private var loadedRolloverHour: Int? = null
    private var existingItemLists: Set<List<String>> = emptySet()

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

    private fun normalizedItems(items: List<String>): List<String> =
        items.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private fun rowActionKey(rowId: Int): String = "recap_row_$rowId"

    private fun isStaleInstance(err: EngineResult.Err): Boolean =
        err.code == "conflict" && err.detail?.string("reason") == "stale_instance"

    private suspend fun engineDbId(): String? =
        (engine.call("engine.info") as? EngineResult.Ok)
            ?.let { (it.result as? JsonObject)?.string("db_id") }
            ?.takeIf { it.isNotBlank() }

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
        existingItemLists = entries
            .filter { logicalDate(it.occurred.start, tz, rollover) == date }
            .mapNotNull { entry ->
                val list = (entry.payload["items"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.lowercase()?.takeIf(String::isNotEmpty) }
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
            val key = normalizedItems(row.itemList)
            if (key.isNotEmpty()) counts[key] = (counts[key] ?: 0) + 1
        }
        return rows.filter { row ->
            val key = normalizedItems(row.itemList)
            key.isNotEmpty() && (key in existingItemLists || (counts[key] ?: 0) > 1)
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

    fun removeRow(id: Int) {
        val current = mutableState.value
        if (!current.saving && !current.saved) {
            val key = rowActionKey(id)
            pendingActionStore.clear(key, pendingActionStore.load(key)?.actionId)
        }
        change { state -> state.copy(rows = state.rows.filter { it.id != id }) }
    }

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
            val dbId = engineDbId()
            if (dbId == null) {
                mutableState.update {
                    it.copy(
                        saving = false,
                        error = "Not saved: could not verify database instance.",
                    )
                }
                return@launch
            }
            for (row in current.rows.filterNot { it.blank }) {
                val choice = row.choice(current.date) ?: continue
                val time = occurred(choice, zone(), now) ?: continue
                val backfilled = isBackfilled(choice, zone(), now, loadedRolloverHour ?: rolloverHour())
                val portion = row.portion ?: continue
                val payload = buildJsonObject {
                    put("items", JsonArray(row.itemList.map { JsonPrimitive(it) }))
                    put("portion", portion)
                }
                val payloadJson = payload.toString()
                val occurredStart = time.start.toString()
                val occurredEnd = time.end.toString()
                val actionKey = rowActionKey(row.id)
                val existing = pendingActionStore.load(actionKey)
                if (existing != null && existing.instance != dbId) {
                    mutableState.update {
                        val saved = it.savedCount
                        val prefix = if (saved > 0) "Saved $saved earlier meal(s). " else ""
                        it.copy(
                            saving = false,
                            error = "${prefix}Database changed since you started saving. " +
                                "Please review the remaining meal(s) before retrying.",
                        )
                    }
                    return@launch
                }
                val action = if (
                    existing != null &&
                    existing.instance == dbId &&
                    existing.intent == "ate" &&
                    existing.payloadJson == payloadJson &&
                    existing.occurredStart == occurredStart &&
                    existing.occurredEnd == occurredEnd &&
                    existing.precision == time.precision &&
                    existing.tz == time.tz &&
                    existing.backfilled == backfilled
                ) {
                    existing
                } else {
                    val candidate = PendingDiaryAction(
                        actionKey = actionKey,
                        instance = dbId,
                        actionId = newDiaryActionId(),
                        intent = "ate",
                        occurredStart = occurredStart,
                        occurredEnd = occurredEnd,
                        precision = time.precision,
                        tz = time.tz,
                        payloadJson = payloadJson,
                        backfilled = backfilled,
                    )
                    if (!pendingActionStore.save(candidate)) {
                        mutableState.update {
                            val saved = it.savedCount
                            val prefix = if (saved > 0) "Saved $saved earlier meal(s). " else ""
                            it.copy(
                                saving = false,
                                error = "${prefix}Could not persist pending meal safely. Nothing was sent.",
                            )
                        }
                        return@launch
                    }
                    candidate
                }
                val args = buildJsonObject {
                    put("instance", action.instance)
                    put("action_id", action.actionId)
                    put("intent", "ate")
                    put("payload", payload)
                    put("occurred", time.toJson())
                    put("backfilled", action.backfilled)
                }
                val answer = engine.call("diary.save_meal", args)
                if (answer is EngineResult.Err) {
                    if (isStaleInstance(answer)) {
                        pendingActionStore.clear(actionKey, action.actionId)
                        mutableState.update {
                            val saved = it.savedCount
                            val prefix = if (saved > 0) "Saved $saved earlier meal(s). " else ""
                            it.copy(
                                saving = false,
                                error = "${prefix}Database changed since you started saving. " +
                                    "Please review the remaining meal(s) before retrying.",
                            )
                        }
                    } else {
                        mutableState.update {
                            val saved = it.savedCount
                            val prefix = if (saved > 0) "Saved $saved earlier meal(s). " else ""
                            it.copy(saving = false, error = "${prefix}Not saved: ${answer.message}")
                        }
                    }
                    return@launch
                }
                pendingActionStore.clear(actionKey, action.actionId)
                val retracted = (((answer as EngineResult.Ok).result as? JsonObject)
                    ?.get("retracted") as? JsonPrimitive)
                    ?.booleanOrNull
                    ?: false
                if (retracted) {
                    mutableState.update {
                        val saved = it.savedCount
                        val prefix = if (saved > 0) "Saved $saved earlier meal(s). " else ""
                        it.copy(
                            saving = false,
                            error = "${prefix}That earlier meal was already removed. " +
                                "Review before saving it again.",
                        )
                    }
                    return@launch
                }
                existingItemLists = existingItemLists + setOf(normalizedItems(row.itemList))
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
