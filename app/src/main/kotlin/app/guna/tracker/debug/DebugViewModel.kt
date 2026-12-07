package app.guna.tracker.debug

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.analysis.backlogLine
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineInfo
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.StartupState
import app.guna.tracker.engine.string
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

const val MAX_ENTRIES = 50

/** One line of the debug list. [occurred] is local time in the entry's own zone. */
data class EntryRow(val kind: String, val occurred: String, val source: String)

sealed interface DebugState {
    data object Loading : DebugState

    /** The engine could not start; nothing else in the app can work. */
    data class Blocked(val message: String) : DebugState

    data class Ready(
        val info: EngineInfo,
        val entries: List<EntryRow>,
        val entriesError: String? = null,
        /** The analysis backlog from the last background run (ADR-004 section 5). */
        val analysis: String? = null,
    ) : DebugState
}

class DebugViewModel(
    private val engine: Engine,
    private val startup: suspend () -> StartupState,
    private val lastAnalysis: () -> String? = { null },
) : ViewModel() {
    private val mutableState = MutableStateFlow<DebugState>(DebugState.Loading)
    val state: StateFlow<DebugState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch { mutableState.value = load() }
    }

    private suspend fun load(): DebugState {
        val info = when (val started = startup()) {
            is StartupState.Failed -> return DebugState.Blocked(started.message)
            is StartupState.Ready -> started.info
        }
        val analysis = lastAnalysis()?.let { backlogLine(it) ?: "Last analysis report unreadable" }
        return when (val answer = engine.call("store.current")) {
            is EngineResult.Err ->
                DebugState.Ready(info, emptyList(), "${answer.code}: ${answer.message}", analysis)
            is EngineResult.Ok -> {
                val rows = latestEntries(answer.result)
                if (rows == null) {
                    DebugState.Ready(info, emptyList(), "store.current gave no entry list", analysis)
                } else {
                    DebugState.Ready(info, rows, analysis = analysis)
                }
            }
        }
    }
}

private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** The [MAX_ENTRIES] most recently occurred entries of a `store.current` result, newest first. */
fun latestEntries(result: JsonElement): List<EntryRow>? {
    val entries = (result as? JsonObject)?.get("entries") as? JsonArray ?: return null
    return entries.mapNotNull { element ->
        val entry = element as? JsonObject ?: return@mapNotNull null
        val occurred = entry["occurred"] as? JsonObject ?: return@mapNotNull null
        val start = runCatching { Instant.parse(occurred.string("start")) }.getOrNull()
            ?: return@mapNotNull null
        val zone = runCatching { ZoneId.of(occurred.string("tz")) }.getOrDefault(ZoneId.of("UTC"))
        start to EntryRow(
            kind = entry.string("kind") ?: "?",
            occurred = timeFormat.format(start.atZone(zone)),
            source = entry.string("source") ?: "?",
        )
    }
        .sortedByDescending { it.first }
        .take(MAX_ENTRIES)
        .map { it.second }
}
