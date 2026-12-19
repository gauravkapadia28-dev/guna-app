package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Effort choices asked once when confirming an exercise draft (G-MIG-1). */
val EXERCISE_EFFORTS: List<Pair<String, String>> = listOf(
    "light" to "Light",
    "moderate" to "Moderate",
    "vigorous" to "Vigorous",
)

private val editFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

private fun zoneOf(entry: EntryVersion): ZoneId =
    runCatching { ZoneId.of(entry.occurred.tz) }.getOrDefault(ZoneId.of("UTC"))

/** A start or end time as the inbox shows it for editing. */
fun editText(entry: EntryVersion, at: Instant): String = editFormat.format(at.atZone(zoneOf(entry)))

data class Duplicate(val entryId: String, val description: String)

data class DraftRow(
    val entry: EntryVersion,
    val label: String,
    val duplicates: List<Duplicate>,
)

data class DraftsState(
    val loading: Boolean = true,
    val rows: List<DraftRow> = emptyList(),
    val error: String? = null,
)

/** The drafts inbox (ADR-001 section 5): nothing here counts until he confirms it. */
class DraftsViewModel(
    private val engine: Engine,
    private val clock: () -> Instant = Instant::now,
) : ViewModel() {
    private val mutableState = MutableStateFlow(DraftsState())
    val state: StateFlow<DraftsState> = mutableState.asStateFlow()
    private var busy = false

    fun refresh() {
        viewModelScope.launch { mutableState.value = load() }
    }

    /**
     * Confirms a draft, first moving it if [start] or [end] were changed. An incomplete
     * exercise draft needs [effort] chosen once here; a legacy placeholder is never confirmed
     * as effort on its own (G-MIG-1).
     */
    fun confirm(
        entry: EntryVersion,
        start: String? = null,
        end: String? = null,
        effort: String? = null,
    ) {
        val from = time(entry, start, entry.occurred.start)
        val to = time(entry, end, entry.occurred.end)
        if (from == null || to == null || to < from || to > clock()) {
            mutableState.value = mutableState.value.copy(
                error = "Enter a past start and end as yyyy-MM-dd HH:mm, the end not before the start",
            )
            return
        }
        if (entry.draftIncomplete && entry.kind == "exercise" && effort == null) {
            mutableState.value = mutableState.value.copy(
                error = "Choose the effort before confirming.",
            )
            return
        }
        val id = idArgs(entry.entryId)
        val confirmArgs = if (entry.draftIncomplete && entry.kind == "exercise") {
            val payload = JsonObject(entry.payload + ("intensity" to JsonPrimitive(effort)))
            buildJsonObject {
                put("entry_id", entry.entryId)
                put("payload", payload)
            }
        } else {
            id
        }
        act {
            if (from != entry.occurred.start || to != entry.occurred.end) {
                val moved = engine.call(
                    "store.edit",
                    buildJsonObject {
                        put("entry_id", entry.entryId)
                        put(
                            "changes",
                            buildJsonObject {
                                put(
                                    "occurred",
                                    buildJsonObject {
                                        put("start", from.toString())
                                        put("end", to.toString())
                                    },
                                )
                            },
                        )
                    },
                )
                if (moved is EngineResult.Err) return@act moved
            }
            engine.call("store.confirm_draft", confirmArgs)
        }
    }

    fun dismiss(draftId: String) = act { engine.call("store.retract", idArgs(draftId)) }

    /** Adds what the draft knows and his entry lacks; his values stay. */
    fun merge(draftId: String, entryId: String) = act {
        engine.call(
            "store.merge_draft",
            buildJsonObject {
                put("draft_id", draftId)
                put("entry_id", entryId)
            },
        )
    }

    // Unchanged text keeps the recorded instant, seconds and all.
    private fun time(entry: EntryVersion, text: String?, recorded: Instant): Instant? {
        if (text == null || text.trim() == editText(entry, recorded)) return recorded
        return runCatching {
            LocalDateTime.parse(text.trim(), editFormat).atZone(zoneOf(entry)).toInstant()
        }.getOrNull()
    }

    private fun idArgs(id: String): JsonObject = buildJsonObject { put("entry_id", id) }

    private fun act(call: suspend () -> EngineResult) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            val answer = call()
            val loaded = load()
            mutableState.value = if (answer is EngineResult.Err) {
                loaded.copy(error = "Not saved: ${answer.message}")
            } else {
                loaded
            }
            busy = false
        }
    }

    private suspend fun load(): DraftsState {
        val drafts = when (val answer = engine.call("store.drafts")) {
            is EngineResult.Err -> return DraftsState(loading = false, error = answer.message)
            is EngineResult.Ok -> parseEntries(answer.result, "entries")
        } ?: return DraftsState(loading = false, error = "The drafts could not be read")
        val kinds = (engine.call("kinds.list") as? EngineResult.Ok)?.let { parseKinds(it.result) }
        val labels = kinds.orEmpty().associate { it.id to it.label }
        val duplicates = ((engine.call("store.draft_duplicates") as? EngineResult.Ok)?.result as? JsonObject)
            ?.get("duplicates") as? JsonObject
        val rows = drafts.sortedByDescending { it.occurred.start }.map { draft ->
            val found = duplicates?.let { parseEntries(it, draft.entryId) }.orEmpty()
            DraftRow(
                draft,
                labels[draft.kind] ?: draft.kind,
                found.map { Duplicate(it.entryId, describeOccurred(it.occurred)) },
            )
        }
        return DraftsState(loading = false, rows = rows)
    }
}
