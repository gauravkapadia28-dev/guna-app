package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.StartupState
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val MAX_RECENT = 20

/** The kinds that are logged by tapping their tile, with no form. */
val ONE_TAP_KINDS = setOf("laughing", "sexual_activity")

/** Kinds that need a picker the generic form doesn't have; they get their own screens later. */
val KINDS_WITHOUT_TILE = setOf("food_after")

data class Tile(val kind: String, val label: String)

data class RecentRow(val entryId: String, val label: String, val occurred: String)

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
        .map { Tile(it.id, it.label) }
}

class HomeViewModel(
    private val engine: Engine,
    private val startup: suspend () -> StartupState,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
) : ViewModel() {
    private val mutableState = MutableStateFlow<HomeState>(HomeState.Loading)
    val state: StateFlow<HomeState> = mutableState.asStateFlow()
    private var logging = false

    fun refresh() {
        viewModelScope.launch { mutableState.value = load() }
    }

    /** Records one entry of a kind in [ONE_TAP_KINDS], now. */
    fun logOneTap(kind: String) {
        if (kind !in ONE_TAP_KINDS || logging) return
        logging = true
        viewModelScope.launch {
            val now = occurred(WhenChoice.Now, zone(), clock()) ?: return@launch
            val args = buildJsonObject {
                put("kind", kind)
                put("payload", JsonObject(emptyMap()))
                put("occurred", now.toJson())
                put("source", "manual")
            }
            val message = when (val answer = engine.call("store.record", args)) {
                is EngineResult.Ok -> "Logged"
                is EngineResult.Err -> "Not saved: ${answer.message}"
            }
            val loaded = load()
            mutableState.value =
                if (loaded is HomeState.Ready) loaded.copy(message = message) else loaded
            logging = false
        }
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
        val labels = kinds.associate { it.id to it.label }
        val recent = entries.filter { it.source != "passive" }
            .sortedByDescending { it.occurred.start }
            .take(MAX_RECENT)
            .map { RecentRow(it.entryId, labels[it.kind] ?: it.kind, describeOccurred(it.occurred)) }
        val drafts = (engine.call("store.drafts") as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }
        return HomeState.Ready(tiles(kinds, entries), recent, draftCount = drafts?.size ?: 0)
    }
}
