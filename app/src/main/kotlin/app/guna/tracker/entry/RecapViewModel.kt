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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Pending keys of Recap actions: one per action, as `recap_action_<actionId>`. */
private const val RECAP_ACTION_PREFIX = "recap_action_"

/** Pending keys written by earlier builds, one per row; still recovered. */
private const val RECAP_ROW_PREFIX = "recap_row_"

private const val RECAP_DB_UNVERIFIED = "Not saved: could not verify database instance."
private const val RECAP_DB_CHANGED_SAVE =
    "Database changed since you started saving. Please review the remaining meal(s) before retrying."
private const val RECAP_DB_CHANGED_FINISH =
    "Database changed since you started saving. Check your diary before entering this meal again."
private const val RECAP_PERSIST_FAILED = "Could not persist pending meal safely. Nothing was sent."
private const val RECAP_REMOVED_SAVE =
    "That earlier meal was already removed. Review before saving it again."
private const val RECAP_REMOVED_FINISH =
    "That earlier meal was already removed. Enter it again if you still want it."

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

/** A meal from an earlier "Save all" whose result never came back. */
data class UnfinishedMeal(
    val actionKey: String,
    val items: List<String>,
    val portion: String,
    val occurred: Occurred,
    /** Started in another database, so it can't be finished in this one. */
    val databaseChanged: Boolean = false,
)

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
    /** Meals from earlier attempts that still need finishing, entering again or dismissing. */
    val unfinished: List<UnfinishedMeal> = emptyList(),
    /** A plain message, such as "Meal saved.", shown in the normal text colour. */
    val notice: String? = null,
) {
    /** Empty rows are skipped; every other row must be complete. */
    val canSave: Boolean
        get() {
            val filled = rows.filterNot { it.blank }
            return filled.isNotEmpty() && filled.all { it.complete } && future.isEmpty() &&
                !saving && !saved && unfinished.none { !it.databaseChanged }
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
    /** The action behind a row, and the row and date it was made for. */
    private data class RowAction(val row: RecapRow, val date: LocalDate, val action: PendingDiaryAction)

    private val mutableState =
        MutableStateFlow(
            RecapState(
                date = logicalDate(clock(), zone(), rolloverHour()).minusDays(1),
                unfinished = recoverUnfinished(),
            ),
        )
    val state: StateFlow<RecapState> = mutableState.asStateFlow()
    private var nextId = 1
    private var loadedRolloverHour: Int? = null
    private var existingItemLists: Set<List<String>> = emptySet()
    /** Each row's stored action, so a retry sends the same command again. */
    private val rowActions = mutableMapOf<Int, RowAction>()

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
            if (mutableState.value.unfinished.isNotEmpty()) markChangedCards()
            loadExistingForDate(mutableState.value.date)
        }
    }

    private fun normalizedItems(items: List<String>): List<String> =
        items.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private fun isStaleInstance(err: EngineResult.Err): Boolean =
        err.code == "conflict" && err.detail?.string("reason") == "stale_instance"

    private suspend fun engineDbId(): String? =
        (engine.call("engine.info") as? EngineResult.Ok)
            ?.let { (it.result as? JsonObject)?.string("db_id") }
            ?.takeIf { it.isNotBlank() }

    /** Unfinished meals from the store, in the order they happened. Unreadable ones are skipped. */
    private fun recoverUnfinished(): List<UnfinishedMeal> = pendingActionStore.loadAll()
        .filter { action ->
            action.intent == "ate" &&
                (action.actionKey.startsWith(RECAP_ACTION_PREFIX) || action.actionKey.startsWith(RECAP_ROW_PREFIX))
        }
        .mapNotNull { unfinishedFrom(it) }
        .sortedWith(compareBy<UnfinishedMeal>({ it.occurred.start }, { it.actionKey }))

    private fun unfinishedFrom(action: PendingDiaryAction): UnfinishedMeal? {
        val payload = payloadOf(action) ?: return null
        val portion = (payload["portion"] as? JsonPrimitive)?.content ?: return null
        val stamp = occurredOf(action) ?: return null
        val items = (payload["items"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.content }
        return UnfinishedMeal(actionKey = action.actionKey, items = items, portion = portion, occurred = stamp)
    }

    private fun payloadOf(action: PendingDiaryAction): JsonObject? =
        action.payloadJson?.let { raw -> runCatching { Json.parseToJsonElement(raw) }.getOrNull() } as? JsonObject

    private fun occurredOf(action: PendingDiaryAction): Occurred? {
        val start = action.occurredStart ?: return null
        val end = action.occurredEnd ?: return null
        val precision = action.precision ?: return null
        val tz = action.tz ?: return null
        return runCatching { Occurred(Instant.parse(start), Instant.parse(end), precision, tz) }.getOrNull()
    }

    private fun mintAction(
        instance: String,
        stamp: Occurred,
        payloadJson: String,
        backfilled: Boolean,
    ): PendingDiaryAction {
        val actionId = newDiaryActionId()
        return PendingDiaryAction(
            actionKey = RECAP_ACTION_PREFIX + actionId,
            instance = instance,
            actionId = actionId,
            intent = "ate",
            occurredStart = stamp.start.toString(),
            occurredEnd = stamp.end.toString(),
            precision = stamp.precision,
            tz = stamp.tz,
            payloadJson = payloadJson,
            backfilled = backfilled,
        )
    }

    /** The `diary.save_meal` answer for [action], built only from the stored action; null if unreadable. */
    private suspend fun dispatch(action: PendingDiaryAction): EngineResult? {
        val payload = payloadOf(action) ?: return null
        val stamp = occurredOf(action) ?: return null
        val args = buildJsonObject {
            put("instance", action.instance)
            put("action_id", action.actionId)
            put("intent", action.intent)
            put("payload", payload)
            put("occurred", stamp.toJson())
            put("backfilled", action.backfilled)
        }
        return engine.call("diary.save_meal", args)
    }

    private fun retractedOf(answer: EngineResult): Boolean {
        val result = (answer as? EngineResult.Ok)?.result as? JsonObject ?: return false
        return (result["retracted"] as? JsonPrimitive)?.booleanOrNull ?: false
    }

    /** Sets [RecapState.databaseChanged] on cards whose stored action came from another database. */
    private suspend fun markChangedCards() {
        val dbId = engineDbId() ?: return
        val changed = mutableState.value.unfinished
            .filter { card ->
                val instance = pendingActionStore.load(card.actionKey)?.instance
                instance != null && instance != dbId
            }
            .map { it.actionKey }
            .toSet()
        if (changed.isEmpty()) return
        mutableState.update { s ->
            s.copy(
                unfinished = s.unfinished.map {
                    if (it.actionKey in changed) it.copy(databaseChanged = true) else it
                },
            )
        }
    }

    private fun markCard(actionKey: String) {
        mutableState.update { s ->
            s.copy(
                unfinished = s.unfinished.map {
                    if (it.actionKey == actionKey) it.copy(databaseChanged = true) else it
                },
            )
        }
    }

    private fun dropCard(actionKey: String) {
        mutableState.update { s -> s.copy(unfinished = s.unfinished.filterNot { it.actionKey == actionKey }) }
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
            rowActions.remove(id)?.let { pendingActionStore.clear(it.action.actionKey, it.action.actionId) }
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
            next.copy(future = future, duplicates = findDuplicates(next.rows), error = null, notice = null)
        }
    }

    /** Marks a save or finish as under way. False if one already is, or the batch is done. */
    private fun startBusy(): Boolean {
        var started = false
        mutableState.update { s ->
            started = !s.saving && !s.saved
            if (started) s.copy(saving = true, error = null, notice = null) else s
        }
        return started
    }

    private fun finishBusy(edit: (RecapState) -> RecapState) {
        mutableState.update { s -> edit(s).copy(saving = false) }
    }

    private fun RecapState.prefix(): String =
        if (savedCount > 0) "Saved $savedCount earlier meal(s). " else ""

    /** Clears the actions minted in this call, then reports the failure. Nothing was sent. */
    private fun abandon(minted: List<PendingDiaryAction>, message: String) {
        minted.forEach { pendingActionStore.clear(it.actionKey, it.actionId) }
        finishBusy { it.copy(error = it.prefix() + message) }
    }

    /** Records the rows in order; the ones already saved leave the list, so a retry can't repeat them. */
    fun save() {
        val current = mutableState.value
        if (!current.canSave) return
        if (!startBusy()) return
        viewModelScope.launch { saveRows(current) }
    }

    private suspend fun saveRows(current: RecapState) {
        val now = clock()
        val dbId = engineDbId()
        if (dbId == null) {
            finishBusy { it.copy(error = RECAP_DB_UNVERIFIED) }
            return
        }
        val filled = current.rows.filterNot { it.blank }

        // A row remembered from another database: send nothing, and move those meals to cards.
        val foreign = filled.filter { row ->
            val instance = rowActions[row.id]?.action?.instance
            instance != null && instance != dbId
        }
        if (foreign.isNotEmpty()) {
            val moved = foreign.mapNotNull { row ->
                val action = rowActions[row.id]?.action ?: return@mapNotNull null
                unfinishedFrom(action)?.copy(databaseChanged = true)?.let { card -> row.id to card }
            }
            moved.forEach { (id, _) -> rowActions.remove(id) }
            val movedIds = moved.map { it.first }.toSet()
            val cards = moved.map { it.second }
            finishBusy { s ->
                s.copy(
                    rows = s.rows.filterNot { it.id in movedIds },
                    unfinished = s.unfinished + cards,
                    error = s.prefix() + RECAP_DB_CHANGED_SAVE,
                )
            }
            return
        }

        // Prepare every row before sending any. Each row gets exactly one stored action.
        val rollover = loadedRolloverHour ?: rolloverHour()
        val prepared = mutableListOf<Pair<RecapRow, PendingDiaryAction>>()
        val minted = mutableListOf<PendingDiaryAction>()
        val replaced = mutableListOf<PendingDiaryAction>()
        for (row in filled) {
            val remembered = rowActions[row.id]
            val reusable = remembered?.takeIf { it.row == row && it.date == current.date }?.action
            if (reusable != null) {
                val stored = pendingActionStore.load(reusable.actionKey)?.actionId == reusable.actionId
                if (!stored && !pendingActionStore.save(reusable)) {
                    abandon(minted, RECAP_PERSIST_FAILED)
                    return
                }
                prepared += (row to reusable)
                continue
            }
            val choice = row.choice(current.date) ?: continue
            val stamp = occurred(choice, zone(), now) ?: continue
            val portion = row.portion ?: continue
            val payloadJson = buildJsonObject {
                put("items", JsonArray(row.itemList.map { JsonPrimitive(it) }))
                put("portion", portion)
            }.toString()
            val action = mintAction(dbId, stamp, payloadJson, isBackfilled(choice, zone(), now, rollover))
            if (!pendingActionStore.save(action)) {
                abandon(minted, RECAP_PERSIST_FAILED)
                return
            }
            minted += action
            prepared += (row to action)
            if (remembered != null) replaced += remembered.action
        }
        // Every save has worked: the replaced actions can go, and the rows remember theirs.
        replaced.forEach { pendingActionStore.clear(it.actionKey, it.actionId) }
        prepared.forEach { (row, action) -> rowActions[row.id] = RowAction(row, current.date, action) }

        for (index in prepared.indices) {
            val (row, action) = prepared[index]
            val answer = dispatch(action)
            if (answer == null) {
                finishBusy { it.copy(error = it.prefix() + "Not saved: stored meal could not be read.") }
                return
            }
            if (answer is EngineResult.Err) {
                if (isStaleInstance(answer)) {
                    prepared.drop(index).forEach { (later, laterAction) ->
                        pendingActionStore.clear(laterAction.actionKey, laterAction.actionId)
                        rowActions.remove(later.id)
                    }
                    finishBusy { it.copy(error = it.prefix() + RECAP_DB_CHANGED_SAVE) }
                } else {
                    finishBusy { it.copy(error = it.prefix() + "Not saved: ${answer.message}") }
                }
                return
            }
            pendingActionStore.clear(action.actionKey, action.actionId)
            rowActions.remove(row.id)
            if (retractedOf(answer)) {
                finishBusy { it.copy(error = it.prefix() + RECAP_REMOVED_SAVE) }
                return
            }
            existingItemLists = existingItemLists + setOf(normalizedItems(row.itemList))
            mutableState.update { s ->
                val remaining = s.rows.filter { it.id != row.id }
                s.copy(
                    rows = remaining,
                    duplicates = findDuplicates(remaining),
                    savedCount = s.savedCount + 1,
                )
            }
        }
        if (mutableState.value.unfinished.any { it.databaseChanged }) {
            finishBusy { it.copy(notice = "Meals saved.") }
        } else {
            finishBusy { it.copy(saved = true) }
        }
    }

    /** Sends the stored meal again, unchanged, to finish an unfinished card. */
    fun finishUnfinished(actionKey: String) {
        val current = mutableState.value
        if (current.saving || current.saved) return
        val stored = pendingActionStore.load(actionKey)
        if (stored == null) {
            dropCard(actionKey)
            return
        }
        if (!startBusy()) return
        viewModelScope.launch { finishStored(stored) }
    }

    private suspend fun finishStored(stored: PendingDiaryAction) {
        val dbId = engineDbId()
        if (dbId == null) {
            finishBusy { it.copy(error = RECAP_DB_UNVERIFIED) }
            return
        }
        if (dbId != stored.instance) {
            markCard(stored.actionKey)
            finishBusy { it.copy(error = RECAP_DB_CHANGED_FINISH) }
            return
        }
        val answer = dispatch(stored)
        if (answer == null) {
            finishBusy { it.copy(error = "Not saved: stored meal could not be read.") }
            return
        }
        if (answer is EngineResult.Err) {
            if (isStaleInstance(answer)) {
                markCard(stored.actionKey)
                finishBusy { it.copy(error = RECAP_DB_CHANGED_FINISH) }
            } else {
                finishBusy { it.copy(error = "Not saved: ${answer.message}") }
            }
            return
        }
        pendingActionStore.clear(stored.actionKey, stored.actionId)
        dropCard(stored.actionKey)
        if (retractedOf(answer)) {
            finishBusy { it.copy(error = RECAP_REMOVED_FINISH) }
            return
        }
        finishBusy { it.copy(notice = "Meal saved.") }
        loadExistingForDate(mutableState.value.date)
    }

    /** Puts a card from another database back into the rows, for review, without sending it. */
    fun enterAgain(actionKey: String) {
        val current = mutableState.value
        if (current.saving || current.saved) return
        val card = current.unfinished.firstOrNull { it.actionKey == actionKey && it.databaseChanged } ?: return
        val localZone = runCatching { ZoneId.of(card.occurred.tz) }.getOrNull() ?: return
        val stamp = card.occurred
        val part = partOfDayFor(stamp, localZone)
        val anchor = if (stamp.precision == "within_30min") stamp.start.plusSeconds(15 * 60) else stamp.start
        val local = anchor.atZone(localZone)
        val date = local.toLocalDate()
        val filled = current.rows.filterNot { it.blank }
        if (filled.isNotEmpty() && date != current.date) {
            mutableState.update { s ->
                if (s.saving || s.saved) s else s.copy(
                    error = "Save or remove the meals below first. This one is from another day.",
                )
            }
            return
        }
        val row = RecapRow(
            id = nextId++,
            items = card.items.joinToString("\n"),
            part = part,
            time = if (part == null) local.toLocalTime() else null,
            portion = card.portion,
            keepAsOne = card.items.size == 1 && parseFoodItems(card.items.single()) != card.items,
        )
        pendingActionStore.clear(actionKey)
        change { s ->
            s.copy(
                rows = s.rows.filterNot { it.blank } + row,
                date = date,
                unfinished = s.unfinished.filterNot { it.actionKey == actionKey },
            )
        }
        viewModelScope.launch { loadExistingForDate(date) }
    }

    /** Forgets an unfinished meal without sending it. */
    fun dismissUnfinished(actionKey: String) {
        val current = mutableState.value
        if (current.saving || current.saved) return
        pendingActionStore.clear(actionKey)
        dropCard(actionKey)
    }
}
