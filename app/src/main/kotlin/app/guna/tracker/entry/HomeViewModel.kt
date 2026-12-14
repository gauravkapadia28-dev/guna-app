package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.StartupState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val MAX_RECENT = 20

/**
 * Kinds the generic form can't enter. `food_after` is opened from a meal; `hunch` has its own
 * form and tile (see HomeScreen); `hunch_outcome` is answered from a hunch's detail screen.
 */
val KINDS_WITHOUT_TILE = setOf("food_after", "hunch", "hunch_outcome")

/** Tile words that say more than the catalogue's label. */
private val tileLabels = mapOf(EFFECT_CHECK_KIND to "Effect check")

data class Tile(val kind: String, val label: String)

/** One recent entry; [detail] is the card's second line. */
data class RecentRow(val entryId: String, val label: String, val detail: String)

sealed interface HomeState {
    data object Loading : HomeState
    data class Blocked(val message: String) : HomeState
    data class Ready(
        val tiles: List<Tile>,
        val recent: List<RecentRow>,
        val message: String? = null,
        /** Detected events waiting to be confirmed. */
        val draftCount: Int = 0,
    ) : HomeState
}

/** Tiles for [kinds], the most often logged by hand first, otherwise in catalogue order. */
fun tiles(kinds: List<KindSpec>, entries: List<EntryVersion>): List<Tile> {
    val uses = entries.filter { it.source == "manual" }.groupingBy { it.kind }.eachCount()
    return kinds.filter { it.id !in KINDS_WITHOUT_TILE }
        .sortedByDescending { uses[it.id] ?: 0 }
        .map { Tile(it.id, tileLabels[it.id] ?: it.label) }
}

/** How many filled values a recent card shows after the time. */
private const val RECENT_VALUES = 2

/**
 * The second line of a recent card: the time, then up to [RECENT_VALUES] filled values in the
 * catalogue's field order. An entry with no values to show reads "Logged", so its card doesn't
 * look blank.
 * An id with no name to show for it is left out.
 */
fun recentDetail(
    kind: KindSpec?,
    entry: EntryVersion,
    medicineNames: Map<String, String> = emptyMap(),
): String {
    val time = describeOccurred(entry.occurred)
    if (kind == null) return time
    val shown = kind.fields.map { it.name }
        .filter {
            it != "meal" && it != "exposure" && (it != "medicine_id" || medicineNames.isNotEmpty())
        }
        .mapNotNull { name -> entry.payload[name]?.let { name to it } }
        .take(RECENT_VALUES)
    val values = describePayload(JsonObject(shown.toMap()), medicineNames)
    if (values.isEmpty()) return "Logged · $time"
    return (listOf(time) + values).joinToString(" · ")
}

class HomeViewModel(
    private val engine: Engine,
    private val startup: suspend () -> StartupState,
) : ViewModel() {
    private val mutableState = MutableStateFlow<HomeState>(HomeState.Loading)
    val state: StateFlow<HomeState> = mutableState.asStateFlow()

    /** Kind ids in the order the tiles were first shown; kept so tiles don't move under a finger. */
    private var tileOrder: List<String>? = null

    fun refresh() {
        viewModelScope.launch { mutableState.value = load() }
    }

    private suspend fun load(): HomeState {
        val started = startup()
        if (started is StartupState.Failed) return HomeState.Blocked(started.message)
        val kinds = when (val answer = engine.call("kinds.list")) {
            is EngineResult.Err -> return HomeState.Blocked("kinds.list: ${answer.message}")
            is EngineResult.Ok -> parseKinds(answer.result)
        } ?: return HomeState.Blocked("kinds.list gave no catalogue")
        val noPassive = buildJsonObject { put("exclude_passive", true) }
        val entries = when (val answer = engine.call("store.current", noPassive)) {
            is EngineResult.Err -> null
            is EngineResult.Ok -> parseEntries(answer.result, "entries")
        } ?: return HomeState.Ready(tiles(kinds, emptyList()), emptyList(), "Could not read entries")
        val byId = kinds.associateBy { it.id }
        val latest = entries.filter { it.source != "passive" }
            .sortedByDescending { it.occurred.start }
            .take(MAX_RECENT)
        val medicineNames = medicineNames(latest)
        val recent = latest.map {
            val kind = byId[it.kind]
            RecentRow(it.entryId, kind?.label ?: it.kind, recentDetail(kind, it, medicineNames))
        }
        val drafts = (engine.call("store.drafts") as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }
        return HomeState.Ready(stableTiles(kinds, entries), recent, draftCount = drafts?.size ?: 0)
    }

    /** [tiles] as first computed; saves after that don't re-sort them until the app restarts. */
    private fun stableTiles(kinds: List<KindSpec>, entries: List<EntryVersion>): List<Tile> {
        val sorted = tiles(kinds, entries)
        val order = tileOrder ?: sorted.map { it.kind }.also { tileOrder = it }
        return sorted.sortedBy { order.indexOf(it.kind) }
    }

    private suspend fun medicineNames(entries: List<EntryVersion>): Map<String, String> {
        if (entries.none { it.kind == MEDICINE_KIND }) return emptyMap()
        val answer = engine.call("pack.medicines") as? EngineResult.Ok ?: return emptyMap()
        return parseMedicines(answer.result).orEmpty().associate { it.id to it.name }
    }
}
