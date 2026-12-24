package app.guna.tracker.entry

import android.content.Context
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Device-local pending diary write record (ADR-014 §2, pending action contract, Review C §1).
 *
 * Persisted privately before dispatch (excluded from Android backup/device transfer) so double
 * taps, process death, cleared ViewModel memory, and lost responses retry with the exact same
 * [actionId], [instance], and reviewed command ([payloadJson], time, [backfilled],
 * [clearVariations]). A restored database rotates `db_id`; callers must require fresh review
 * instead of retagging a pending command with a new [instance].
 */
data class PendingDiaryAction(
    val actionKey: String,
    val instance: String,
    val actionId: String,
    val intent: String,
    val entryId: String? = null,
    val expectedVersion: Int? = null,
    val occurredStart: String? = null,
    val occurredEnd: String? = null,
    val precision: String? = null,
    val tz: String? = null,
    /** Exact canonical payload JSON reviewed by the user before dispatch. */
    val payloadJson: String? = null,
    val clearVariations: Boolean = false,
    val backfilled: Boolean = false,
    /** The chosen day of a meal without a time (ADR-014 Phase 2), and its rollover hour. */
    val localDate: String? = null,
    val rolloverHour: Int? = null,
)

interface PendingDiaryActionStore {
    fun load(actionKey: String): PendingDiaryAction?

    /** Persists [action] synchronously and returns `true` only if durably committed. */
    fun save(action: PendingDiaryAction): Boolean

    fun clear(actionKey: String, actionId: String? = null)
    fun loadAll(): List<PendingDiaryAction>
}

class MemoryPendingDiaryActionStore(
    private val failSaves: Boolean = false,
) : PendingDiaryActionStore {
    private val items = linkedMapOf<String, PendingDiaryAction>()

    override fun load(actionKey: String): PendingDiaryAction? = items[actionKey]

    override fun save(action: PendingDiaryAction): Boolean {
        if (failSaves) return false
        items[action.actionKey] = action
        return true
    }

    override fun clear(actionKey: String, actionId: String?) {
        val current = items[actionKey] ?: return
        if (actionId == null || current.actionId == actionId) {
            items.remove(actionKey)
        }
    }

    override fun loadAll(): List<PendingDiaryAction> = items.values.toList()
}

fun newDiaryActionId(): String = "act-${UUID.randomUUID()}"

fun encodePendingDiaryAction(action: PendingDiaryAction): String = buildJsonObject {
    put("action_key", action.actionKey)
    put("instance", action.instance)
    put("action_id", action.actionId)
    put("intent", action.intent)
    action.entryId?.let { put("entry_id", it) }
    action.expectedVersion?.let { put("expected_version", it) }
    action.occurredStart?.let { put("occurred_start", it) }
    action.occurredEnd?.let { put("occurred_end", it) }
    action.precision?.let { put("precision", it) }
    action.tz?.let { put("tz", it) }
    action.payloadJson?.let { put("payload_json", it) }
    if (action.clearVariations) put("clear_variations", true)
    if (action.backfilled) put("backfilled", true)
    action.localDate?.let { put("local_date", it) }
    action.rolloverHour?.let { put("rollover_hour", it) }
}.toString()

fun decodePendingDiaryAction(raw: String?): PendingDiaryAction? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val o = Json.parseToJsonElement(raw) as? JsonObject ?: return null
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val actionKey = str("action_key") ?: return null
        val instance = str("instance") ?: return null
        val actionId = str("action_id") ?: return null
        val intent = str("intent") ?: return null
        PendingDiaryAction(
            actionKey = actionKey,
            instance = instance,
            actionId = actionId,
            intent = intent,
            entryId = str("entry_id"),
            expectedVersion = (o["expected_version"] as? JsonPrimitive)?.intOrNull,
            occurredStart = str("occurred_start"),
            occurredEnd = str("occurred_end"),
            precision = str("precision"),
            tz = str("tz"),
            payloadJson = str("payload_json"),
            clearVariations = (o["clear_variations"] as? JsonPrimitive)?.booleanOrNull ?: false,
            backfilled = (o["backfilled"] as? JsonPrimitive)?.booleanOrNull ?: false,
            localDate = str("local_date"),
            rolloverHour = (o["rollover_hour"] as? JsonPrimitive)?.intOrNull,
        )
    }.getOrNull()
}

/** Private non-backed-up SharedPreferences store using synchronous `.commit()`. */
class PrefsPendingDiaryActionStore(context: Context) : PendingDiaryActionStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(actionKey: String): PendingDiaryAction? =
        decodePendingDiaryAction(prefs.getString("$KEY_PREFIX$actionKey", null))

    override fun save(action: PendingDiaryAction): Boolean =
        prefs.edit().putString("$KEY_PREFIX${action.actionKey}", encodePendingDiaryAction(action)).commit()

    override fun clear(actionKey: String, actionId: String?) {
        val current = load(actionKey) ?: return
        if (actionId == null || current.actionId == actionId) {
            prefs.edit().remove("$KEY_PREFIX$actionKey").commit()
        }
    }

    override fun loadAll(): List<PendingDiaryAction> =
        prefs.all.entries
            .filter { it.key.startsWith(KEY_PREFIX) }
            .mapNotNull { decodePendingDiaryAction(it.value as? String) }

    companion object {
        const val PREFS_NAME = "pending_diary_actions"
        private const val KEY_PREFIX = "pending:"
    }
}
