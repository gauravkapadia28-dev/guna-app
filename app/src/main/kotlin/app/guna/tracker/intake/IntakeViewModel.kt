package app.guna.tracker.intake

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.logicalDate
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
    /** Monotonic revision of the current text; every preview/send/review/commit binds to it (de06204 #4). */
    val inputRevision: Long = 0L,
    val preview: String? = null,
    val previewSnapshot: IntakeRequestSnapshot? = null,
    val destination: String = "",
    val sensitiveHints: List<String> = emptyList(),
    val sending: Boolean = false,
    val rawResponse: String? = null,
    val proposals: List<IntakeProposalUi> = emptyList(),
    val selected: Set<String> = emptySet(),
    /** Inline user-supplied portion corrections on food proposals missing `portion` (no model call). */
    val portionOverrides: Map<String, String> = emptyMap(),
    val unassigned: List<String> = emptyList(),
    val actionId: String? = null,
    val reviewedContext: IntakeReviewedContext? = null,
    val reviewedSnapshot: IntakeRequestSnapshot? = null,
    val validationError: String? = null,
    val message: String? = null,
    val error: String? = null,
    val committedCount: Int? = null,
    val helperAvailable: Boolean = false,
) {
    /** True when the user can pick [proposal] right now (accounting for inline portion correction). */
    fun isSelectable(proposal: IntakeProposalUi): Boolean {
        val missingAfterOverride = if (proposal.kind == "food" && proposal.tempId in portionOverrides) {
            proposal.missingFields - "portion"
        } else {
            proposal.missingFields
        }
        if (missingAfterOverride.isNotEmpty()) return false
        return proposal.committable &&
            !proposal.requiresLocalConfirmation &&
            proposal.resolvedTime?.resolved == true &&
            (proposal.readyToCommit || (proposal.unresolvedRefs.isNotEmpty() && proposal.payload.isNotEmpty()) ||
                (proposal.kind == "food" && proposal.tempId in portionOverrides && proposal.payload.isNotEmpty()))
    }
}

/**
 * Local AI intake composer and review (W5-2, de06204 #4): default off, exact outbound preview,
 * immutable input-revision binding across preview/send/review/commit, fake transport only in
 * tests, explicit selection, explicit local commit, no retry queue, no conversation history,
 * no text persisted or logged.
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
    private var previewJob: Job? = null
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

    private fun cancelJobs() {
        previewJob?.cancel()
        previewJob = null
        sendJob?.cancel()
        sendJob = null
    }

    private fun invalidateOutstanding(message: String) {
        generation++
        cancelJobs()
        settings.clearTransient()
        update {
            it.copy(
                enabled = settings.enabled,
                optInAcknowledged = settings.optInAcknowledged,
                showOptIn = false,
                sending = false,
                text = "",
                inputRevision = it.inputRevision + 1L,
                preview = null,
                previewSnapshot = null,
                sensitiveHints = emptyList(),
                rawResponse = null,
                proposals = emptyList(),
                selected = emptySet(),
                portionOverrides = emptyMap(),
                unassigned = emptyList(),
                actionId = null,
                reviewedContext = null,
                reviewedSnapshot = null,
                validationError = null,
                committedCount = null,
                error = null,
                message = message,
            )
        }
    }

    /**
     * Any edit advances [IntakeState.inputRevision] and [generation] and cancels in-flight
     * preview/send jobs, so stale replies for earlier text can never land on or wipe newer text.
     */
    fun setText(text: String) {
        val current = mutableState.value
        if (text == current.text) return
        generation++
        cancelJobs()
        update {
            it.copy(
                text = text,
                inputRevision = it.inputRevision + 1L,
                sending = false,
                preview = null,
                previewSnapshot = null,
                sensitiveHints = emptyList(),
                rawResponse = null,
                proposals = emptyList(),
                selected = emptySet(),
                portionOverrides = emptyMap(),
                unassigned = emptyList(),
                actionId = null,
                reviewedContext = null,
                reviewedSnapshot = null,
                validationError = null,
                error = null,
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
        cancelJobs()
        update {
            it.copy(
                enabled = false,
                optInAcknowledged = settings.optInAcknowledged,
                showOptIn = false,
                sending = false,
                text = "",
                inputRevision = it.inputRevision + 1L,
                preview = null,
                previewSnapshot = null,
                sensitiveHints = emptyList(),
                rawResponse = null,
                proposals = emptyList(),
                selected = emptySet(),
                portionOverrides = emptyMap(),
                unassigned = emptyList(),
                actionId = null,
                reviewedContext = null,
                reviewedSnapshot = null,
                validationError = null,
                committedCount = null,
                error = null,
                message = "AI intake is off. Nothing is sent and your transient text was cleared.",
            )
        }
        settings.enabled = false
        settings.clearTransient()
    }

    /** Builds the exact outbound preview bound to this immutable input revision. */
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
        // Superseding preview invalidates any earlier preview/send/review request.
        cancelJobs()
        val runGeneration = ++generation
        val runRevision = current.inputRevision
        update {
            it.copy(
                sending = false,
                preview = null,
                previewSnapshot = null,
                rawResponse = null,
                proposals = emptyList(),
                selected = emptySet(),
                portionOverrides = emptyMap(),
                unassigned = emptyList(),
                actionId = null,
                reviewedContext = null,
                reviewedSnapshot = null,
                validationError = null,
                error = null,
                message = null,
            )
        }
        previewJob = viewModelScope.launch {
            if (!ready() || !isStillCurrent(runGeneration, runRevision)) return@launch
            val schema = schemaJson ?: when (val answer = engine.call("intake.schema")) {
                is EngineResult.Err -> {
                    if (!isStillCurrent(runGeneration, runRevision)) return@launch
                    update { it.copy(error = "The intake schema could not be read: ${answer.message}") }
                    return@launch
                }
                is EngineResult.Ok -> answer.result.toString().also { schemaJson = it }
            }
            if (!isStillCurrent(runGeneration, runRevision)) return@launch
            val hints = (engine.call("intake.hints", buildJsonObject { put("text", text) }) as? EngineResult.Ok)
                ?.result?.let { (it as? JsonObject)?.get("hints") as? JsonArray }
                ?.mapNotNull { (it as? JsonPrimitive)?.content }
                .orEmpty()
            if (!isStillCurrent(runGeneration, runRevision)) return@launch
            val payload = buildIntakePayload(text, schema)
            val destination = transport.destination
            val snapshot = IntakeRequestSnapshot(
                revision = runRevision,
                text = text,
                preview = payload,
                destination = destination,
            )
            update {
                it.copy(
                    preview = payload,
                    previewSnapshot = snapshot,
                    destination = destination,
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

    private fun isStillCurrent(runGeneration: Long, runRevision: Long): Boolean =
        runGeneration == generation &&
            runRevision == mutableState.value.inputRevision &&
            settings.enabled &&
            mutableState.value.enabled

    fun cancelPreview() {
        generation++
        cancelJobs()
        update {
            it.copy(
                sending = false,
                preview = null,
                previewSnapshot = null,
                sensitiveHints = emptyList(),
                error = null,
                message = "Cancelled. Nothing was sent.",
            )
        }
    }

    /** Sends the exact immutable previewed snapshot; never called automatically or twice during review. */
    fun send() {
        val current = mutableState.value
        if (current.sending || current.proposals.isNotEmpty()) return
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
        val snapshot = current.previewSnapshot
        if (
            snapshot == null ||
            snapshot.revision != current.inputRevision ||
            snapshot.text != current.text ||
            snapshot.preview != current.preview ||
            snapshot.text.isBlank()
        ) {
            update { it.copy(error = "Preview the exact payload before sending.") }
            return
        }
        cancelJobs()
        val runGeneration = ++generation
        update { it.copy(sending = true, error = null, message = null) }
        sendJob = viewModelScope.launch {
            if (!isStillCurrent(runGeneration, snapshot.revision)) {
                return@launch
            }
            val result = runCatching { transport.send(snapshot.preview) }.getOrNull()
                ?: IntakeTransportResult.Err("The helper did not answer.")
            if (!isStillCurrent(runGeneration, snapshot.revision)) return@launch
            when (result) {
                is IntakeTransportResult.Err ->
                    update { it.copy(sending = false, error = result.message) }
                is IntakeTransportResult.Ok -> review(result.rawResponse, snapshot, runGeneration)
            }
        }
    }

    private suspend fun review(
        raw: String,
        snapshot: IntakeRequestSnapshot,
        runGeneration: Long,
    ) {
        val reviewedNow = clock()
        val reviewedTz = zone().id
        val reviewedRollover = rolloverHour()
        val args = buildJsonObject {
            put("source_text", snapshot.text)
            put("raw_response", raw)
            put("now", reviewedNow.toString())
            put("tz", reviewedTz)
            put("rollover_hour", reviewedRollover)
        }
        when (val answer = engine.call("intake.validate", args)) {
            is EngineResult.Err -> {
                if (!isStillCurrent(runGeneration, snapshot.revision)) return
                update {
                    it.copy(
                        sending = false,
                        rawResponse = null,
                        proposals = emptyList(),
                        reviewedContext = null,
                        reviewedSnapshot = null,
                        error = "Not reviewed: ${answer.message}",
                    )
                }
            }
            is EngineResult.Ok -> {
                val parsed = parseIntakeValidation(answer.result)
                if (!isStillCurrent(runGeneration, snapshot.revision)) return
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
                            selected = emptySet(), // never auto-select anything
                            portionOverrides = emptyMap(),
                            unassigned = parsed.unassigned,
                            sensitiveHints = parsed.sensitiveHints.distinct(),
                            actionId = newActionId(),
                            reviewedContext = context,
                            reviewedSnapshot = snapshot,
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
        generation++
        cancelJobs()
        update {
            it.copy(
                sending = false,
                reviewedContext = null,
                reviewedSnapshot = null,
                error = null,
                message = "Cancelled. Nothing was saved.",
            )
        }
    }

    /** Records an explicit local portion choice on a `food` proposal without another model request. */
    fun setProposalPortion(tempId: String, portion: String?) {
        val current = mutableState.value
        val proposal = current.proposals.firstOrNull { it.tempId == tempId } ?: return
        if (proposal.kind != "food" || proposal.requiresLocalConfirmation || !proposal.committable) return
        if (portion != null && portion !in FOOD_PORTION_OPTIONS.map { it.first }) return
        val nextOverrides = if (portion == null) {
            current.portionOverrides - tempId
        } else {
            current.portionOverrides + (tempId to portion)
        }
        val nextSelected = if (portion == null && !proposal.selectable) {
            current.selected - tempId
        } else {
            current.selected
        }
        update {
            it.copy(
                portionOverrides = nextOverrides,
                selected = nextSelected,
                error = null,
            )
        }
    }

    fun toggleSelected(tempId: String) {
        val current = mutableState.value
        val proposal = current.proposals.firstOrNull { it.tempId == tempId } ?: return
        if (!current.isSelectable(proposal)) return
        update {
            val next = if (tempId in it.selected) it.selected - tempId else it.selected + tempId
            it.copy(selected = next, error = null)
        }
    }

    /** Local, offline dismissal: discards the response and raw text, writes nothing. */
    fun dismissReview() {
        generation++
        cancelJobs()
        update {
            it.copy(
                sending = false,
                text = "",
                inputRevision = it.inputRevision + 1L,
                preview = null,
                previewSnapshot = null,
                rawResponse = null,
                proposals = emptyList(),
                selected = emptySet(),
                portionOverrides = emptyMap(),
                unassigned = emptyList(),
                actionId = null,
                reviewedContext = null,
                reviewedSnapshot = null,
                validationError = null,
                committedCount = null,
                error = null,
                message = "Dismissed. Nothing was saved and the text was cleared.",
            )
        }
    }

    /** Saves the typed text as an ordinary local note, cancelling any in-flight intake request. */
    fun saveAsNote() {
        val current = mutableState.value
        val text = current.text.trim()
        if (text.isEmpty()) {
            update { it.copy(error = "Nothing to save as a note yet.") }
            return
        }
        val savedRevision = current.inputRevision
        generation++
        cancelJobs()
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
                    // Do not wipe newer text typed while the note write was completing.
                    if (mutableState.value.inputRevision == savedRevision) {
                        update {
                            it.copy(
                                text = "",
                                inputRevision = it.inputRevision + 1L,
                                sending = false,
                                preview = null,
                                previewSnapshot = null,
                                rawResponse = null,
                                proposals = emptyList(),
                                selected = emptySet(),
                                portionOverrides = emptyMap(),
                                unassigned = emptyList(),
                                actionId = null,
                                reviewedContext = null,
                                reviewedSnapshot = null,
                                sensitiveHints = emptyList(),
                                error = null,
                                message = "Saved as a local note.",
                            )
                        }
                    } else {
                        update { it.copy(error = null, message = "Saved earlier text as a local note.") }
                    }
                }
            }
        }
    }

    /**
     * Commits only the explicitly selected proposals bound to the reviewed snapshot.
     * Unmodified proposals go through `intake.commit`; food proposals with an inline user
     * portion choice (and dependent proposals) save directly through ordinary `store.record`
     * without mutating the raw model response or making another model request.
     */
    fun commitSelected() {
        val current = mutableState.value
        val raw = current.rawResponse
        val actionId = current.actionId
        val snapshot = current.reviewedSnapshot
        val reviewed = current.reviewedContext
        if (raw == null || actionId == null || snapshot == null || reviewed == null) {
            update { it.copy(error = "Preview and review the text again before saving.") }
            return
        }
        if (snapshot.revision != current.inputRevision || snapshot.text != current.text) {
            update { it.copy(error = "The text changed since review. Preview and review again.") }
            return
        }
        if (!settings.enabled || !current.enabled) {
            update { it.copy(error = "AI intake is off. Save as note or enable it explicitly.") }
            return
        }
        if (current.selected.isEmpty()) {
            update { it.copy(error = "Select at least one proposal, or dismiss.") }
            return
        }
        val selectedProposals = current.proposals.filter { it.tempId in current.selected }
        if (selectedProposals.any { !current.isSelectable(it) }) {
            update { it.copy(error = "Complete missing fields or unselect incomplete proposals.") }
            return
        }
        val overriddenIds = current.portionOverrides.keys.intersect(current.selected).toMutableSet()
        // Any selected proposal depending on an overridden meal also commits via store.record.
        var expanded = true
        while (expanded) {
            expanded = false
            for (p in selectedProposals) {
                if (p.tempId !in overriddenIds && p.dependencies.any { it in overriddenIds }) {
                    overriddenIds += p.tempId
                    expanded = true
                }
            }
        }
        val engineIds = current.selected - overriddenIds
        val manualList = selectedProposals.filter { it.tempId in overriddenIds }
        val runGeneration = generation

        viewModelScope.launch {
            if (!isStillCurrent(runGeneration, snapshot.revision)) return@launch
            var savedCount = 0
            val savedEntryIds = mutableMapOf<String, String>()

            if (engineIds.isNotEmpty()) {
                val args = buildJsonObject {
                    put("action_id", actionId)
                    put("source_text", snapshot.text)
                    put("raw_response", raw)
                    put("selected_temp_ids", JsonArray(engineIds.map { JsonPrimitive(it) }))
                    put("now", reviewed.now)
                    put("tz", reviewed.tz)
                    put("rollover_hour", reviewed.rolloverHour)
                    reviewed.dbId?.let { put("reviewed_db_id", it) }
                }
                when (val answer = engine.call("intake.commit", args)) {
                    is EngineResult.Err -> {
                        if (runGeneration != generation || snapshot.revision != mutableState.value.inputRevision) {
                            return@launch
                        }
                        val detailCode = answer.detail?.string("code")
                        if (detailCode == "stale_review") {
                            update {
                                it.copy(
                                    preview = null,
                                    previewSnapshot = null,
                                    rawResponse = null,
                                    proposals = emptyList(),
                                    selected = emptySet(),
                                    portionOverrides = emptyMap(),
                                    unassigned = emptyList(),
                                    actionId = null,
                                    reviewedContext = null,
                                    reviewedSnapshot = null,
                                    validationError = null,
                                    error = "The database changed since review. Preview and review again.",
                                    message = null,
                                )
                            }
                        } else {
                            update { it.copy(error = "Not saved: ${answer.message}") }
                        }
                        return@launch
                    }
                    is EngineResult.Ok -> {
                        val obj = answer.result as? JsonObject
                        savedCount += (obj?.get("count") as? JsonPrimitive)?.content?.toIntOrNull()
                            ?: engineIds.size
                        (obj?.get("entry_ids") as? JsonObject)?.forEach { (k, v) ->
                            (v as? JsonPrimitive)?.content?.let { savedEntryIds[k] = it }
                        }
                    }
                }
            }

            // Locally corrected proposals (e.g., missing portion supplied on review card).
            if (manualList.isNotEmpty()) {
                val reviewInstant = runCatching { Instant.parse(reviewed.now) }.getOrDefault(clock())
                val reviewZone = runCatching { ZoneId.of(reviewed.tz) }.getOrDefault(zone())
                val today = logicalDate(reviewInstant, reviewZone, reviewed.rolloverHour)
                val pending = manualList.toMutableList()
                while (pending.isNotEmpty()) {
                    var progressed = false
                    val iter = pending.iterator()
                    while (iter.hasNext()) {
                        if (!isStillCurrent(runGeneration, snapshot.revision)) return@launch
                        val proposal = iter.next()
                        if (proposal.dependencies.any { it !in savedEntryIds }) continue
                        val resolved = proposal.resolvedTime ?: continue
                        val start = resolved.start ?: continue
                        val end = resolved.end ?: continue
                        val tz = resolved.tz ?: reviewed.tz
                        val entryZone = runCatching { ZoneId.of(tz) }.getOrDefault(reviewZone)
                        val startDay = runCatching { Instant.parse(start).atZone(entryZone).toLocalDate() }
                            .getOrDefault(today)
                        val baseMap = proposal.payload.toMutableMap()
                        current.portionOverrides[proposal.tempId]?.let { baseMap["portion"] = JsonPrimitive(it) }
                        for ((k, v) in proposal.payload.entries) {
                            val rawRef = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                            if (rawRef.startsWith("\$temp:")) {
                                val targetId = rawRef.removePrefix("\$temp:")
                                savedEntryIds[targetId]?.let { baseMap[k] = JsonPrimitive(it) }
                            }
                        }
                        val recordArgs = buildJsonObject {
                            put("kind", proposal.kind)
                            put("payload", JsonObject(baseMap))
                            put(
                                "occurred",
                                buildJsonObject {
                                    put("start", start)
                                    put("end", end)
                                    put("precision", resolved.precision)
                                    put("tz", tz)
                                },
                            )
                            put("source", "manual")
                            put("backfilled", startDay.isBefore(today))
                        }
                        when (val answer = engine.call("store.record", recordArgs)) {
                            is EngineResult.Err -> {
                                update { it.copy(error = "Not saved: ${answer.message}") }
                                return@launch
                            }
                            is EngineResult.Ok -> {
                                (answer.result as? JsonObject)?.string("entry_id")?.let {
                                    savedEntryIds[proposal.tempId] = it
                                }
                                savedCount++
                                iter.remove()
                                progressed = true
                            }
                        }
                    }
                    if (!progressed) {
                        update { it.copy(error = "Select the meal this entry depends on first.") }
                        return@launch
                    }
                }
            }

            settings.clearTransient()
            val stillCurrent = runGeneration == generation && snapshot.revision == mutableState.value.inputRevision
            if (stillCurrent) {
                update {
                    it.copy(
                        text = "",
                        inputRevision = it.inputRevision + 1L,
                        preview = null,
                        previewSnapshot = null,
                        rawResponse = null,
                        proposals = emptyList(),
                        selected = emptySet(),
                        portionOverrides = emptyMap(),
                        unassigned = emptyList(),
                        actionId = null,
                        reviewedContext = null,
                        reviewedSnapshot = null,
                        sensitiveHints = emptyList(),
                        committedCount = savedCount,
                        error = null,
                        message = if (settings.enabled) {
                            "Saved $savedCount entry(s) locally."
                        } else {
                            "AI intake is off. $savedCount reviewed entry(s) were already saved locally."
                        },
                    )
                }
            } else {
                // Transaction already committed before disable stays visible without wiping newer text.
                update {
                    it.copy(
                        committedCount = savedCount,
                        error = if (it.enabled) it.error else null,
                        message = if (!it.enabled) {
                            "AI intake is off. $savedCount reviewed entry(s) were already saved locally."
                        } else {
                            it.message
                        },
                    )
                }
            }
        }
    }
}

