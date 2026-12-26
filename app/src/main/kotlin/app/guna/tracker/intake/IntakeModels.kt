package app.guna.tracker.intake

import android.content.Context
import android.content.SharedPreferences
import app.guna.tracker.engine.string
import app.guna.tracker.entry.FormInput
import app.guna.tracker.entry.Occurred
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.describePayload
import app.guna.tracker.entry.humanise
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** The exact outbound intake payload: user-selected text plus fixed public schema only. */
fun buildIntakePayload(text: String, publicSchemaJson: String): String {
    val schema = Json.parseToJsonElement(publicSchemaJson)
    return buildJsonObject {
        put("schema_version", 1)
        put("source_text", text)
        put("public_schema", schema)
    }.toString()
}

/** Result of one transport attempt. No retry queue and no content logging. */
sealed interface IntakeTransportResult {
    data class Ok(val rawResponse: String) : IntakeTransportResult
    data class Err(val message: String) : IntakeTransportResult
}

/** A transport for the optional separately installed helper; the core app has no network. */
interface IntakeTransport {
    val destination: String
    val installed: Boolean
    suspend fun send(payload: String): IntakeTransportResult
}

/** Default production transport: no helper installed, so AI intake behaves as off. */
class NoIntakeTransport : IntakeTransport {
    override val destination = "No intake helper installed (local only)"
    override val installed = false
    override suspend fun send(payload: String): IntakeTransportResult =
        IntakeTransportResult.Err("AI intake is off: no helper is installed. Save as note instead.")
}

/** One evidence span; offsets are Unicode code point indices into the source text (C2-1). */
data class IntakeEvidenceSpan(val start: Int, val end: Int, val text: String)

/** The locally resolved occurrence shown before saving (C2-1). */
data class ResolvedTimeUi(
    val precision: String,
    val start: String? = null,
    val end: String? = null,
    val tz: String? = null,
    val date: String? = null,
    val part: String? = null,
) {
    val resolved: Boolean get() = precision != "unresolved" && start != null && end != null
}

/** Immutable snapshot binding one preview/send/review/commit cycle to a single input revision (de06204 #4). */
data class IntakeRequestSnapshot(
    val revision: Long,
    val text: String,
    val preview: String,
    val destination: String,
)

/** Frozen reviewed context sent unchanged at commit (C5-1/C5-2). */
data class IntakeReviewedContext(
    val now: String,
    val tz: String,
    val rolloverHour: Int,
    val dbId: String? = null,
)

/** Human-readable labels for catalogue kinds on the review cards. */
private val INTAKE_KIND_LABELS = mapOf(
    "food" to "Food",
    "food_after" to "After a meal",
    "phase_rating" to "Phase",
    "mood_moment" to "Mood & energy",
    "effect_check" to "Effect check",
    "body_signs" to "Body signs",
    "low_signs" to "Low signs",
    "measure_log" to "Practice",
    "bowel" to "Bowel",
    "sleep" to "Sleep",
    "exercise" to "Exercise",
    "medicine" to "Medicine",
    "note" to "Note",
)

val FOOD_PORTION_OPTIONS: List<Pair<String, String>> = listOf(
    "small" to "Small",
    "usual" to "Usual",
    "large" to "Large",
    "overfull" to "Overfull",
)

fun intakeKindLabel(kind: String): String = INTAKE_KIND_LABELS[kind] ?: humanise(kind)

/**
 * Slice [source] using Unicode code point offsets (the same convention as the Python
 * validator), never UTF-16 code units. Returns null for out-of-range offsets.
 */
fun evidenceSlice(source: String, start: Int, end: Int): String? {
    if (start < 0 || end < start || end > source.codePointCount(0, source.length)) return null
    val from = source.offsetByCodePoints(0, start)
    val to = source.offsetByCodePoints(0, end)
    return source.substring(from, to)
}

/** Local time words with real precision (no raw UTC ISO timestamps in the main review card). */
fun describeResolvedTimeLocal(time: ResolvedTimeUi): String {
    if (!time.resolved) {
        return if (time.precision == "unresolved") "Needs a clearer time" else "No time yet"
    }
    val start = runCatching { Instant.parse(time.start!!) }.getOrNull()
    val end = runCatching { Instant.parse(time.end!!) }.getOrNull()
    if (start == null || end == null) return describeResolvedTime(time)
    val tz = time.tz?.takeIf { runCatching { ZoneId.of(it) }.isSuccess } ?: "UTC"
    val formatted = describeOccurred(Occurred(start, end, time.precision, tz))
    val precisionLabel = when (time.precision) {
        "part_of_day" -> "part of day"
        "within_30min" -> "within 30 min"
        "day_span" -> "day span"
        else -> "exact"
    }
    return "$formatted ($precisionLabel)"
}

/** Technical UTC time string kept behind the optional Technical details disclosure. */
fun describeResolvedTime(time: ResolvedTimeUi): String {
    if (!time.resolved) {
        return if (time.precision == "unresolved") "Needs a clearer time" else "No time yet"
    }
    val zone = time.tz ?: "UTC"
    return if (time.precision == "part_of_day") {
        "${time.start} to ${time.end} (part of day, $zone)"
    } else {
        "${time.start} (exact, $zone)"
    }
}

/** Short recognisable label for a proposal (used to render `$temp:` meal links in plain words). */
fun describeProposalLink(proposal: IntakeProposalUi): String {
    val items = (proposal.payload["items"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.content }
        .joinToString(", ")
    val base = items.ifBlank { intakeKindLabel(proposal.kind) }
    val whenText = proposal.resolvedTime?.takeIf { it.resolved }?.let { describeResolvedTimeLocal(it) }
    return if (whenText != null) "$base ($whenText)" else base
}

/** Plain-language summary lines for a proposal (raw JSON, temp IDs and UTC stay in Technical details). */
fun describeProposalLines(
    proposal: IntakeProposalUi,
    allProposals: List<IntakeProposalUi>,
    portionOverride: String? = null,
): List<String> {
    val byId = allProposals.associateBy { it.tempId }
    val mealNames = buildMap {
        proposal.dependencies.forEach { depId ->
            byId[depId]?.let { put("\$temp:$depId", describeProposalLink(it)) }
        }
    }
    val effectivePayload = if (portionOverride != null && proposal.kind == "food") {
        JsonObject(proposal.payload + ("portion" to JsonPrimitive(portionOverride)))
    } else {
        proposal.payload
    }
    return describePayload(effectivePayload, mealNames = mealNames)
}

/** Builds a [FormInput] preset to open a proposal in the ordinary editor without a model call. */
fun proposalToFormInput(proposal: IntakeProposalUi, portionOverride: String? = null): FormInput {
    val values = mutableMapOf<String, JsonElement>()
    val texts = mutableMapOf<String, String>()
    val payload = if (portionOverride != null && proposal.kind == "food") {
        JsonObject(proposal.payload + ("portion" to JsonPrimitive(portionOverride)))
    } else {
        proposal.payload
    }
    for ((k, v) in payload.entries) {
        if (k == "meal" && (v as? JsonPrimitive)?.content?.startsWith("\$temp:") == true) continue
        if (k == "exposure" && (v as? JsonPrimitive)?.content?.startsWith("\$temp:") == true) continue
        when {
            v is JsonPrimitive && v.isString && k in setOf("text", "amount", "unit", "eaten_with", "place") ->
                texts[k] = v.content
            else -> values[k] = v
        }
    }
    return FormInput(values = values, texts = texts)
}

data class IntakeProposalUi(
    val tempId: String,
    val kind: String,
    val payload: JsonObject,
    val eventStatus: String,
    val committable: Boolean,
    val requiresLocalConfirmation: Boolean,
    val readyToCommit: Boolean,
    val uncertainFields: List<String>,
    val missingFields: List<String>,
    val unresolvedRefs: List<String>,
    val timePhrase: String?,
    val spans: List<IntakeEvidenceSpan> = emptyList(),
    val resolvedTime: ResolvedTimeUi? = null,
) {
    /** Selectable only when complete enough locally; dependent temp refs are resolved on commit. */
    val selectable: Boolean
        get() = committable && !requiresLocalConfirmation && missingFields.isEmpty() &&
            resolvedTime?.resolved == true &&
            (readyToCommit || (unresolvedRefs.isNotEmpty() && payload.isNotEmpty()))

    /** Proposal ids this payload depends on, for review display. */
    val dependencies: List<String>
        get() = unresolvedRefs.mapNotNull { field ->
            (payload[field] as? JsonPrimitive)?.content
                ?.takeIf { it.startsWith("\$temp:") }
                ?.removePrefix("\$temp:")
                ?.takeIf { it.isNotBlank() }
        }

    val summary: String
        get() = "$kind: $payload"
}

data class IntakeValidationUi(
    val proposals: List<IntakeProposalUi>,
    val sensitiveHints: List<String>,
    val unassigned: List<String>,
    val dbId: String? = null,
)

private fun JsonObject.stringList(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }

private fun parseSpans(obj: JsonObject): List<IntakeEvidenceSpan> =
    (obj["spans"] as? JsonArray).orEmpty().mapNotNull { element ->
        val span = element as? JsonObject ?: return@mapNotNull null
        val start = (span["start"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
        val end = (span["end"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
        val text = span.string("text") ?: return@mapNotNull null
        IntakeEvidenceSpan(start, end, text)
    }

private fun parseResolvedTime(obj: JsonObject): ResolvedTimeUi? {
    val resolved = obj["resolved_time"] as? JsonObject ?: return null
    val precision = resolved.string("precision") ?: return null
    return ResolvedTimeUi(
        precision = precision,
        start = resolved.string("start"),
        end = resolved.string("end"),
        tz = resolved.string("tz"),
        date = resolved.string("date"),
        part = resolved.string("part"),
    )
}

/** Reads the local `intake.validate` result into review cards; null when malformed. */
fun parseIntakeValidation(result: JsonElement): IntakeValidationUi? {
    val root = result as? JsonObject ?: return null
    val proposalsJson = root["proposals"] as? JsonArray ?: return null
    val proposals = proposalsJson.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val tempId = obj.string("temp_id") ?: return@mapNotNull null
        val kind = obj.string("kind") ?: return@mapNotNull null
        val payload = obj["payload"] as? JsonObject ?: return@mapNotNull null
        IntakeProposalUi(
            tempId = tempId,
            kind = kind,
            payload = payload,
            eventStatus = obj.string("event_status").orEmpty(),
            committable = (obj["committable"] as? JsonPrimitive)?.booleanOrNull ?: false,
            requiresLocalConfirmation =
                (obj["requires_local_confirmation"] as? JsonPrimitive)?.booleanOrNull ?: false,
            readyToCommit = (obj["ready_to_commit"] as? JsonPrimitive)?.booleanOrNull ?: false,
            uncertainFields = obj.stringList("uncertain_fields"),
            missingFields = obj.stringList("missing_fields"),
            unresolvedRefs = obj.stringList("unresolved_refs"),
            timePhrase = obj.string("time_phrase"),
            spans = parseSpans(obj),
            resolvedTime = parseResolvedTime(obj),
        )
    }
    val unassigned = (root["unassigned_fragments"] as? JsonArray).orEmpty().mapNotNull { el ->
        (el as? JsonObject)?.string("text")
    }
    val hints = (root["sensitive_hints"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.content }
    return IntakeValidationUi(proposals, hints, unassigned, root.string("db_id"))
}

/** One observable capability snapshot shared by Settings and every composer. */
data class IntakeCapability(val enabled: Boolean, val optInAcknowledged: Boolean)

/** Persistent local intake capability switch and opt-in acknowledgement; default off. */
interface IntakeSettings {
    /** One observable enablement authority (C4-1). */
    val capability: StateFlow<IntakeCapability>
    var enabled: Boolean
    var optInAcknowledged: Boolean
    fun clearTransient()
}

class MemoryIntakeSettings : IntakeSettings {
    private val mutable = MutableStateFlow(IntakeCapability(false, false))
    override val capability: StateFlow<IntakeCapability> = mutable.asStateFlow()

    override var enabled: Boolean
        get() = mutable.value.enabled
        set(value) = mutable.update { it.copy(enabled = value) }

    override var optInAcknowledged: Boolean
        get() = mutable.value.optInAcknowledged
        set(value) = mutable.update { it.copy(optInAcknowledged = value) }

    override fun clearTransient() = Unit
}

/** Private, non-backed-up preferences: no text, responses or credentials are stored here. */
class PrefsIntakeSettings(context: Context) : IntakeSettings {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(
        IntakeCapability(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            optInAcknowledged = prefs.getBoolean(KEY_OPT_IN, false),
        ),
    )
    override val capability: StateFlow<IntakeCapability> = mutable.asStateFlow()

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { changed, key ->
        if (key == KEY_ENABLED || key == KEY_OPT_IN) {
            mutable.value = IntakeCapability(
                enabled = changed.getBoolean(KEY_ENABLED, false),
                optInAcknowledged = changed.getBoolean(KEY_OPT_IN, false),
            )
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    override var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
            mutable.update { it.copy(enabled = value) }
        }

    override var optInAcknowledged: Boolean
        get() = prefs.getBoolean(KEY_OPT_IN, false)
        set(value) {
            prefs.edit().putBoolean(KEY_OPT_IN, value).apply()
            mutable.update { it.copy(optInAcknowledged = value) }
        }

    override fun clearTransient() {
        prefs.edit().remove(KEY_DRAFT).remove(KEY_PREVIEW).remove(KEY_RESPONSE).apply()
    }

    companion object {
        const val PREFS_NAME = "ai_intake"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_OPT_IN = "opt_in_seen"
        private const val KEY_DRAFT = "transient_text"
        private const val KEY_PREVIEW = "transient_preview"
        private const val KEY_RESPONSE = "transient_response"
    }
}
