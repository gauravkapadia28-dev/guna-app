package app.guna.tracker.intake

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class IntakeState(
    val enabled: Boolean = false,
    val optInAcknowledged: Boolean = false,
    val showOptIn: Boolean = false,
    val text: String = "",
    val preview: String? = null,
    val destination: String = "",
    val sensitiveHints: List<String> = emptyList(),
    val sending: Boolean = false,
    val rawResponse: String? = null,
    val proposals: List<IntakeProposalUi> = emptyList(),
    val selected: Set<String> = emptySet(),
    val unassigned: List<String> = emptyList(),
    val actionId: String? = null,
    val reviewedContext: IntakeReviewedContext? = null,
    val validationError: String? = null,
    val message: String? = null,
    val error: String? = null,
    val committedCount: Int? = null,
    val helperAvailable: Boolean = false,
)

/**
 * Local AI intake composer and review (W5-2): default off, exact outbound preview, fake
 * transport only in tests, explicit selection, explicit local commit, no retry queue,
 * no conversation history, no text persisted or logged.
 */
class IntakeViewModel(
    private val engine: Engine,
    private val settings: IntakeSettings = MemoryIntakeSettings(),
    private val transport: IntakeTransport = NoIntakeTransport(),
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
    private val rolloverHour: () -> Int = { 3 },
    private val ready: suspend () -> Boolean = { true },
    private val newActionId: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        IntakeState(
            enabled = settings.enabled,
            optInAcknowledged = settings.optInAcknowledged,
            destination = transport.destination,
            helperAvailable = transport.installed,
        ),
    )
    val state: StateFlow<IntakeState> = mutableState.asStateFlow()
    private var schemaJson: String? = null
    private var sendJob: Job? = null
    private var generation = 0L

    init {
        // Observe the shared enablement authority; an external off invalidates outstanding work
        // and stale replies, and re-enable never resurrects them (C4-1).
        viewModelScope.launch {
            settings.capability.collect { capability ->
                val current = mutableState.value
                if (!capability.enabled && current.enabled) {
                    invalidateOutstanding(
                        message = "AI intake was turned off. Transient text and preview were cleared.",
                    )
                } else if (
                    current.enabled != capability.enabled ||
                    current.optInAcknowledged != capability.optInAcknowledged
                ) {
                    update {
                        it.copy(
                            enabled = capability.enabled,
                            optInAcknowledged = capability.optInAcknowledged,
                        )
                    }
                }
            }
        }
    }

    private fun update(transform: (IntakeState) -> IntakeState) {
        mutableState.value = transform(mutableState.value)
    }

    private fun invalidateOutstanding(message: String) {
        generation++
        sendJob?.cancel()
        sendJob = null
        settings.clearTransient()
        update {
            it.copy(
                enabled = settings.enabled,
                optInAcknowledged = settings.optInAcknowledged,
                showOptIn = false,
                sending = false,
                text = "",
                preview = null,
                sensitiveHints = emptyList(),
                rawResponse = null,
                proposals = emptyList(),
                selected = emptySet(),
                unassigned = emptyList(),
                actionId = null,
                reviewedContext = null,
                validationError = null,
                committedCount = null,
                error = null,
                message = message,
            )
        }
    }

    fun setText(text: String) {
        update {
            it.copy(
                text = text, preview = null, sensitiveHints = emptyList(), rawResponse = null,
                proposals = emptyList(), selected = emptySet(), unassigned = emptyList(),
                actionId = null, reviewedContext = null, validationError = null, error = null,
                committedCount = null,
            )
        }
    }

    fun requestEnable() {
        val current = mutableState.value
        if (current.enabled) return
        if (!current.optInAcknowledged) {
            update { it.copy(showOptIn = true, error = null) }
        } else {
            settings.enabled = true
            update { it.copy(enabled = true, showOptIn = false, error = null) }
        }
    }

    fun acknowledgeOptIn() {
        settings.optInAcknowledged = true
        settings.enabled = true
        update { it.copy(enabled = true, optInAcknowledged = true, showOptIn = false, error = null) }
    }

    fun declineOptIn() {
        update { it.copy(enabled = false, showOptIn = false, message = "AI intake stays off.") }
    }

    /** The visible off switch: revokes capability, cancels work, discards buffers and late replies. */
    fun disable() {
        generation++
        sendJob?.cancel()
        sendJob = null
        update {
            it.copy(
                enabled = false, optInAcknowledged = settings.optInAcknowledged, showOptIn = false,
                sending = false, text = "", preview = null, sensitiveHints = emptyList(),
                rawResponse = null, proposals = emptyList(), selected = emptySet(),
                unassigned = emptyList(), actionId = null, reviewedContext = null,
                validationError = null, committedCount = null, error = null,
                message = "AI intake is off. Nothing is sent and your transient text was cleared.",
            )
        }
        settings.enabled = false
        settings.clearTransient()
    }

    /** Builds the exact outbound preview and local sensitive hints without sending anything. */
    fun buildPreview() {
        val current = mutableState.value
        if (!settings.enabled || !current.enabled) {
            update { it.copy(error = "AI intake is off. Save as note or enable it explicitly.") }
            return
        }
        val text = current.text
        if (text.isBlank()) {
            update { it.copy(error = "Write something first, or save as a note.") }
            return
        }
        val runGeneration = generation
        viewModelScope.launch {
            if (!ready() || runGeneration != generation || !settings.enabled) return@launch
            val schema = schemaJson ?: when (val answer = engine.call("intake.schema")) {
                is EngineResult.Err -> {
                    update { it.copy(error = "The intake schema could not be read: ${answer.message}") }
                    return@launch
                }
                is EngineResult.Ok -> answer.result.toString().also { schemaJson = it }
            }
            if (runGeneration != generation || !settings.enabled) return@launch
            val hints = (engine.call("intake.hints", buildJsonObject { put("text", text) }) as? EngineResult.Ok)
                ?.result?.let { (it as? JsonObject)?.get("hints") as? JsonArray }
                ?.mapNotNull { (it as? JsonPrimitive)?.content }
                .orEmpty()
            if (runGeneration != generation || !settings.enabled) return@launch
            val payload = buildIntakePayload(text, schema)
            update {
                it.copy(
                    preview = payload,
                    destination = transport.destination,
                    sensitiveHints = hints,
                    error = null,
                    message = if (transport.installed) {
                        "Review the exact payload, then send or cancel."
                    } else {
                        "No helper is installed, so nothing can be sent. Manual note saving still works."
                    },
                )
            }
        }
    }

    fun cancelPreview() {
        update { it.copy(preview = null, message = "Cancelled. Nothing was sent.") }
    }

    /** Sends exactly the previewed payload to the fake/helper transport; never called automatically. */
    fun send() {
        val current = mutableState.value
        if (current.sending) return
        if (!settings.enabled || !current.enabled) {
            update { it.copy(error = "AI intake is off. Save as note or enable it explicitly.") }
            return
        }
        if (!transport.installed) {
            update {
                it.copy(error = "No intake helper is installed. AI intake stays off; save as note instead.")
            }
            return
        }
        val payload = current.preview
        if (payload == null || current.text.isBlank()) {
            update { it.copy(error = "Preview the exact payload before sending.") }
            return
        }
        val text = current.text
        val runGeneration = ++generation
        update { it.copy(sending = true, error = null, message = null) }
        sendJob = viewModelScope.launch {
            // Recheck the authority at dispatch (C4-1).
            if (runGeneration != generation) return@launch
            if (!settings.enabled || !mutableState.value.enabled) {
                update { it.copy(sending = false, error = "AI intake is off. Nothing was sent.") }
                return@launch
            }
            val result = runCatching { transport.send(payload) }.getOrNull()
                ?: IntakeTransportResult.Err("The helper did not answer.")
            if (runGeneration != generation || !settings.enabled || !mutableState.value.enabled) {
                return@launch
            }
            when (result) {
                is IntakeTransportResult.Err ->
                    update { it.copy(sending = false, error = result.message) }
                is IntakeTransportResult.Ok -> review(result.rawResponse, text, runGeneration)
            }
        }
    }

    private suspend fun review(raw: String, text: String, runGeneration: Long) {
        val reviewedNow = clock()
        val reviewedTz = zone().id
        val reviewedRollover = rolloverHour()
        val args = buildJsonObject {
            put("source_text", text)
            put("raw_response", raw)
            put("now", reviewedNow.toString())
            put("tz", reviewedTz)
            put("rollover_hour", reviewedRollover)
        }
        when (val answer = engine.call("intake.validate", args)) {
            is EngineResult.Err -> {
                if (runGeneration != generation) return
                update {
                    it.copy(
                        sending = false, rawResponse = null, proposals = emptyList(),
                        reviewedContext = null, error = "Not reviewed: ${answer.message}",
                    )
                }
            }
            is EngineResult.Ok -> {
                val parsed = parseIntakeValidation(answer.result)
                if (runGeneration != generation) return  // late reply after switch-off
                if (parsed == null) {
                    update { it.copy(sending = false, error = "The response could not be read") }
                } else {
                    val context = IntakeReviewedContext(
                        now = reviewedNow.toString(),
                        tz = reviewedTz,
                        rolloverHour = reviewedRollover,
                        dbId = parsed.dbId,
                    )
                    update {
                        it.copy(
                            sending = false,
                            rawResponse = raw,
                            proposals = parsed.proposals,
                            selected = emptySet(),  // never auto-select anything
                            unassigned = parsed.unassigned,
                            sensitiveHints = parsed.sensitiveHints.distinct(),
                            actionId = newActionId(),
                            reviewedContext = context,
                            validationError = null,
                            error = null,
                            message = if (parsed.proposals.isEmpty()) {
                                "No proposals were found. Your text is unchanged; nothing was saved."
                            } else {
                                "Review and choose what to save."
                            },
                        )
                    }
                }
            }
        }
    }

    fun cancelSend() {
        sendJob?.cancel()
        sendJob = null
        generation++
        update {
            it.copy(sending = false, reviewedContext = null, message = "Cancelled. Nothing was saved.")
        }
    }

    fun toggleSelected(tempId: String) {
        val proposal = mutableState.value.proposals.firstOrNull { it.tempId == tempId } ?: return
        if (!proposal.selectable) return
        update {
            val next = if (tempId in it.selected) it.selected - tempId else it.selected + tempId
            it.copy(selected = next, error = null)
        }
    }

    /** Local, offline dismissal: discards the response and raw text, writes nothing. */
    fun dismissReview() {
        generation++
        sendJob?.cancel()
        sendJob = null
        update {
            it.copy(
                sending = false, text = "", preview = null, rawResponse = null,
                proposals = emptyList(), selected = emptySet(), unassigned = emptyList(),
                actionId = null, reviewedContext = null, validationError = null,
                committedCount = null, error = null,
                message = "Dismissed. Nothing was saved and the text was cleared.",
            )
        }
    }

    /** Saves the typed text as an ordinary local note, with no helper or network involved. */
    fun saveAsNote() {
        val text = mutableState.value.text.trim()
        if (text.isEmpty()) {
            update { it.copy(error = "Nothing to save as a note yet.") }
            return
        }
        viewModelScope.launch {
            val instant = clock().toString()
            val args = buildJsonObject {
                put("kind", "note")
                put("payload", buildJsonObject { put("text", text) })
                put(
                    "occurred",
                    buildJsonObject {
                        put("start", instant)
                        put("end", instant)
                        put("precision", "exact")
                        put("tz", zone().id)
                    },
                )
                put("source", "manual")
                put("backfilled", false)
            }
            when (val answer = engine.call("store.record", args)) {
                is EngineResult.Err -> update { it.copy(error = "Not saved: ${answer.message}") }
                is EngineResult.Ok -> {
                    settings.clearTransient()
                    update {
                        it.copy(
                            text = "", preview = null, rawResponse = null, proposals = emptyList(),
                            selected = emptySet(), unassigned = emptyList(), actionId = null,
                            reviewedContext = null, sensitiveHints = emptyList(), error = null,
                            message = "Saved as a local note.",
                        )
                    }
                }
            }
        }
    }

    /** Commits only the explicitly selected, locally validated proposals with one action id. */
    fun commitSelected() {
        val current = mutableState.value
        val raw = current.rawResponse
        val actionId = current.actionId
        if (raw == null || actionId == null) {
            update { it.copy(error = "Nothing is ready to save.") }
            return
        }
        if (!settings.enabled || !current.enabled) {
            update { it.copy(error = "AI intake is off. Save as note or enable it explicitly.") }
            return
        }
        val reviewed = current.reviewedContext
        if (reviewed == null) {
            update { it.copy(error = "Preview and review the text again before saving.") }
            return
        }
        if (current.selected.isEmpty()) {
            update { it.copy(error = "Select at least one proposal, or dismiss.") }
            return
        }
        val runGeneration = generation
        viewModelScope.launch {
            // Recheck the authority and review generation before dispatching the commit (C4-1).
            if (runGeneration != generation) return@launch
            if (!settings.enabled || !mutableState.value.enabled) {
                update { it.copy(error = "AI intake is off. Nothing was saved.") }
                return@launch
            }
            val args = buildJsonObject {
                put("action_id", actionId)
                put("source_text", current.text)
                put("raw_response", raw)
                put("selected_temp_ids", JsonArray(current.selected.map { JsonPrimitive(it) }))
                put("now", reviewed.now)
                put("tz", reviewed.tz)
                put("rollover_hour", reviewed.rolloverHour)
                reviewed.dbId?.let { put("reviewed_db_id", it) }
            }
            when (val answer = engine.call("intake.commit", args)) {
                is EngineResult.Err -> {
                    if (runGeneration != generation) return@launch
                    val detailCode = answer.detail?.string("code")
                    if (detailCode == "stale_review") {
                        update {
                            it.copy(
                                preview = null, rawResponse = null, proposals = emptyList(),
                                selected = emptySet(), unassigned = emptyList(), actionId = null,
                                reviewedContext = null, validationError = null,
                                error = "The database changed since review. Preview and review again.",
                                message = null,
                            )
                        }
                    } else {
                        update { it.copy(error = "Not saved: ${answer.message}") }
                    }
                }
                is EngineResult.Ok -> {
                    val count = ((answer.result as? JsonObject)?.get("count") as? JsonPrimitive)
                        ?.content?.toIntOrNull() ?: current.selected.size
                    settings.clearTransient()
                    val stillCurrent = runGeneration == generation
                    if (stillCurrent) {
                        update {
                            it.copy(
                                text = "", preview = null, rawResponse = null,
                                proposals = emptyList(), selected = emptySet(),
                                unassigned = emptyList(), actionId = null, reviewedContext = null,
                                sensitiveHints = emptyList(), committedCount = count, error = null,
                                message = if (settings.enabled) {
                                    "Saved $count entry(s) locally."
                                } else {
                                    "AI intake is off. $count reviewed entry(s) were already saved locally."
                                },
                            )
                        }
                    } else {
                        // A transaction already committed before disable stays saved; make that
                        // outcome visible without resurrecting the cleared review (C4-1).
                        update {
                            it.copy(
                                committedCount = count,
                                error = if (it.enabled) it.error else null,
                                message = if (!it.enabled) {
                                    "AI intake is off. $count reviewed entry(s) were already saved locally."
                                } else {
                                    it.message
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

