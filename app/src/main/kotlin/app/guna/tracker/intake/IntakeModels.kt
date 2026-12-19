package app.guna.tracker.intake

import android.content.Context
import app.guna.tracker.engine.string
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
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
) {
    /** Selectable only when complete enough locally; dependent temp refs are resolved on commit. */
    val selectable: Boolean
        get() = committable && !requiresLocalConfirmation &&
            (readyToCommit || (unresolvedRefs.isNotEmpty() && missingFields.isEmpty()))

    val summary: String
        get() = "$kind: $payload"
}

data class IntakeValidationUi(
    val proposals: List<IntakeProposalUi>,
    val sensitiveHints: List<String>,
    val unassigned: List<String>,
)

private fun JsonObject.stringList(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }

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
        )
    }
    val unassigned = (root["unassigned_fragments"] as? JsonArray).orEmpty().mapNotNull { el ->
        (el as? JsonObject)?.string("text")
    }
    val hints = (root["sensitive_hints"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.content }
    return IntakeValidationUi(proposals, hints, unassigned)
}

/** Persistent local intake capability switch and opt-in acknowledgement; default off. */
interface IntakeSettings {
    var enabled: Boolean
    var optInAcknowledged: Boolean
    fun clearTransient()
}

class MemoryIntakeSettings : IntakeSettings {
    override var enabled: Boolean = false
    override var optInAcknowledged: Boolean = false
    override fun clearTransient() = Unit
}

/** Private, non-backed-up preferences: no text, responses or credentials are stored here. */
class PrefsIntakeSettings(context: Context) : IntakeSettings {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    override var optInAcknowledged: Boolean
        get() = prefs.getBoolean(KEY_OPT_IN, false)
        set(value) = prefs.edit().putBoolean(KEY_OPT_IN, value).apply()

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
