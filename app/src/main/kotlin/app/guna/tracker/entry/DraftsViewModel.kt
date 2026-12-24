package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.sleep.parseBouts
import app.guna.tracker.sleep.WAKE_BOUTS_KEY
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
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

fun zoneOfDraft(entry: EntryVersion): ZoneId =
    runCatching { ZoneId.of(entry.occurred.tz) }.getOrDefault(ZoneId.of("UTC"))

/** A start or end time as the inbox shows it for editing. */
fun editText(entry: EntryVersion, at: Instant): String = editFormat.format(at.atZone(zoneOfDraft(entry)))

/** Parses draft start/end text in [entry]'s own zone; unchanged text preserves exact recorded seconds. */
fun parseDraftTime(entry: EntryVersion, text: String?, recorded: Instant): Instant? {
    if (text == null || text.trim() == editText(entry, recorded)) return recorded
    return runCatching {
        LocalDateTime.parse(text.trim(), editFormat).atZone(zoneOfDraft(entry)).toInstant()
    }.getOrNull()
}

data class Duplicate(val entryId: String, val version: Int, val description: String)

data class DraftRow(
    val entry: EntryVersion,
    val label: String,
    val duplicates: List<Duplicate>,
)

data class DraftsState(
    val loading: Boolean = true,
    val rows: List<DraftRow> = emptyList(),
    val error: String? = null,
    /** Entry whose version check failed with `conflict`; user edits stay on screen until reviewed. */
    val conflictEntryId: String? = null,
    /** Brief status confirmation after a successful write. */
    val message: String? = null,
    /** Incremented only when the user explicitly loads updated records, never on conflict. */
    val reviewGeneration: Int = 0,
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

    /** Explicitly reloads latest drafts after a conflict, replacing the stale displayed copy. */
    fun reviewUpdatedRecord() {
        viewModelScope.launch {
            val nextGen = mutableState.value.reviewGeneration + 1
            mutableState.value = load().copy(reviewGeneration = nextGen)
        }
    }

    /**
     * Saves edits to a draft via a single version-guarded `store.edit` call.
     * Never confirms the draft (`confirmed` stays `false`).
     */
    fun saveDraftChanges(
        entry: EntryVersion,
        start: String? = null,
        end: String? = null,
        precision: String? = null,
        tz: String? = null,
        payload: JsonObject? = null,
    ) {
        val (from, to) = validatedRange(entry, start, end) ?: return
        val nextPrecision = precision ?: entry.occurred.precision
        val nextTz = tz ?: entry.occurred.tz
        val effectivePayload = payload ?: entry.payload
        if (!checkSleepWakeBouts(entry, from, to, effectivePayload)) return
        val timeChanged = from != entry.occurred.start ||
            to != entry.occurred.end ||
            nextPrecision != entry.occurred.precision ||
            nextTz != entry.occurred.tz
        val payloadChanged = payload != null && payload != entry.payload
        if (!timeChanged && !payloadChanged) return

        val changes = buildJsonObject {
            if (timeChanged) {
                put(
                    "occurred",
                    buildJsonObject {
                        put("start", from.toString())
                        put("end", to.toString())
                        put("precision", nextPrecision)
                        put("tz", nextTz)
                    },
                )
            }
            if (payload != null && payload != entry.payload) {
                put("payload", payload)
            }
        }
        val args = buildJsonObject {
            put("entry_id", entry.entryId)
            put("expected_version", entry.version)
            put("changes", changes)
        }
        act(entry.entryId, successMessage = "Draft changes saved") {
            engine.call("store.edit", args)
        }
    }

    /**
     * Confirms a draft in one atomic, version-guarded `store.confirm_draft` transaction.
     * Optional time/precision/tz/payload updates are committed together with confirmation.
     * An incomplete exercise draft needs [effort] chosen once here; a legacy placeholder is
     * never confirmed as effort on its own (G-MIG-1).
     */
    fun confirm(
        entry: EntryVersion,
        start: String? = null,
        end: String? = null,
        effort: String? = null,
        precision: String? = null,
        tz: String? = null,
        payload: JsonObject? = null,
    ) {
        val (from, to) = validatedRange(entry, start, end) ?: return
        if (entry.draftIncomplete && entry.kind == "exercise" && effort == null) {
            mutableState.value = mutableState.value.copy(
                error = "Choose the effort before confirming.",
                message = null,
            )
            return
        }
        val nextPrecision = precision ?: entry.occurred.precision
        val nextTz = tz ?: entry.occurred.tz
        val effectivePayload = when {
            entry.draftIncomplete && entry.kind == "exercise" ->
                JsonObject((payload ?: entry.payload) + ("intensity" to JsonPrimitive(effort)))
            else -> payload
        }
        if (!checkSleepWakeBouts(entry, from, to, effectivePayload ?: entry.payload)) return

        val timeChanged = from != entry.occurred.start ||
            to != entry.occurred.end ||
            nextPrecision != entry.occurred.precision ||
            nextTz != entry.occurred.tz

        val confirmArgs = buildJsonObject {
            put("entry_id", entry.entryId)
            put("expected_version", entry.version)
            if (timeChanged) {
                put(
                    "occurred",
                    buildJsonObject {
                        put("start", from.toString())
                        put("end", to.toString())
                        put("precision", nextPrecision)
                        put("tz", nextTz)
                    },
                )
            }
            if (effectivePayload != null) {
                put("payload", effectivePayload)
            }
        }
        val successMsg = if (entry.kind == SLEEP_KIND) "Sleep confirmed" else "Confirmed"
        act(entry.entryId, successMessage = successMsg) {
            engine.call("store.confirm_draft", confirmArgs)
        }
    }

    /** Dismisses a draft with a version-guarded `store.retract` call. */
    fun dismiss(draftId: String, expectedVersion: Int) = act(
        targetEntryId = draftId,
        successMessage = "Draft dismissed",
    ) {
        engine.call(
            "store.retract",
            buildJsonObject {
                put("entry_id", draftId)
                put("expected_version", expectedVersion)
            },
        )
    }

    /** Adds what the draft knows and his entry lacks; his values stay. Version-guarded. */
    fun merge(
        draftId: String,
        entryId: String,
        expectedDraftVersion: Int,
        expectedEntryVersion: Int,
    ) = act(
        targetEntryId = draftId,
        successMessage = "Draft merged",
    ) {
        engine.call(
            "store.merge_draft",
            buildJsonObject {
                put("draft_id", draftId)
                put("entry_id", entryId)
                put("expected_draft_version", expectedDraftVersion)
                put("expected_entry_version", expectedEntryVersion)
            },
        )
    }

    private fun validatedRange(
        entry: EntryVersion,
        start: String?,
        end: String?,
    ): Pair<Instant, Instant>? {
        val from = parseDraftTime(entry, start, entry.occurred.start)
        val to = parseDraftTime(entry, end, entry.occurred.end)
        if (from == null || to == null || to < from || to > clock()) {
            mutableState.value = mutableState.value.copy(
                error = "Enter a past start and end as yyyy-MM-dd HH:mm, the end not before the start",
                message = null,
            )
            return null
        }
        return from to to
    }

    private fun checkSleepWakeBouts(
        entry: EntryVersion,
        from: Instant,
        to: Instant,
        payload: JsonObject,
    ): Boolean {
        if (entry.kind != SLEEP_KIND) return true
        val rawBouts = payload[WAKE_BOUTS_KEY] as? JsonArray ?: return true
        val bouts = parseBouts(rawBouts)
        val problem = sleepBoutsValidationError(from, to, bouts, zoneOfDraft(entry)) ?: return true
        mutableState.value = mutableState.value.copy(
            error = "Cannot save yet: $problem",
            message = null,
        )
        return false
    }

    private fun act(
        targetEntryId: String,
        successMessage: String? = null,
        call: suspend () -> EngineResult,
    ) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            val answer = call()
            mutableState.value = if (answer is EngineResult.Err) {
                // Keep displayed rows and user's edited inputs intact on error or conflict.
                val isConflict = answer.code == "conflict"
                mutableState.value.copy(
                    error = if (isConflict) {
                        "This record changed since you opened it. Your edits are kept below."
                    } else {
                        "Not saved: ${answer.message}"
                    },
                    conflictEntryId = if (isConflict) targetEntryId else null,
                    message = null,
                )
            } else {
                val loaded = load()
                loaded.copy(
                    conflictEntryId = null,
                    message = successMessage,
                    reviewGeneration = mutableState.value.reviewGeneration + 1,
                )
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
                found.map { Duplicate(it.entryId, it.version, describeOccurred(it.occurred, it.kind)) },
            )
        }
        return DraftsState(loading = false, rows = rows)
    }
}
