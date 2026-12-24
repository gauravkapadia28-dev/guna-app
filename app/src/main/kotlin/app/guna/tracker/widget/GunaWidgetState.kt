package app.guna.tracker.widget

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

const val MAX_WIDGET_HABITS = 3
const val EXTRA_OPEN_TODAY = "app.guna.tracker.EXTRA_OPEN_TODAY"
const val EXTRA_OPEN_KIND = "app.guna.tracker.EXTRA_OPEN_KIND"
/** Kinds that MainActivity opens a form for from an intent extra: widget buttons and launcher shortcuts. */
val ALLOWED_WIDGET_EDITOR_KINDS = setOf("food", "note", "sleep", "mood_moment")

/** Snapshot rendered by the home-screen Glance widget (`I10`). */
data class WidgetHabit(
    val habitId: String,
    val logKey: String,
    val label: String,
    val status: String, // "done" | "skipped" | "not_done" | "unknown"
    val retryFailed: Boolean = false,
    val lastEntryId: String? = null,
    val lastEntryVersion: Int? = null,
)

data class WidgetSnapshot(
    val habits: List<WidgetHabit> = emptyList(),
    val discreet: Boolean = true,
)

/** Cycles a single tap on the widget row: unknown -> done -> skipped -> unknown (spec R1.5). */
fun nextWidgetHabitStatus(current: String): String = when (current) {
    "unknown", "not_done" -> "done"
    "done" -> "skipped"
    "skipped" -> "unknown"
    else -> "done"
}

/** Returns a copy with [habitId]'s status flipped optimistically. */
fun WidgetSnapshot.withHabitStatus(
    habitId: String,
    status: String,
    retryFailed: Boolean = false,
    lastEntryId: String? = null,
    lastEntryVersion: Int? = null,
    updateEntryId: Boolean = false,
): WidgetSnapshot = copy(
    habits = habits.map {
        if (it.habitId == habitId) {
            it.copy(
                status = status,
                retryFailed = retryFailed,
                lastEntryId = if (updateEntryId) lastEntryId else it.lastEntryId,
                lastEntryVersion = if (updateEntryId) lastEntryVersion else it.lastEntryVersion,
            )
        } else {
            it
        }
    },
)

/** Rolls back [habitId] to [previousStatus] and marks it for retry. */
fun WidgetSnapshot.withHabitError(habitId: String, previousStatus: String): WidgetSnapshot =
    withHabitStatus(habitId, previousStatus, retryFailed = true)

fun encodeWidgetSnapshot(snapshot: WidgetSnapshot): String = buildJsonObject {
    put("discreet", snapshot.discreet)
    put(
        "habits",
        JsonArray(
            snapshot.habits.take(MAX_WIDGET_HABITS).map { h ->
                buildJsonObject {
                    put("habit_id", h.habitId)
                    put("log_key", h.logKey)
                    put("label", h.label)
                    put("status", h.status)
                    put("retry_failed", h.retryFailed)
                    h.lastEntryId?.let { put("last_entry_id", it) }
                    h.lastEntryVersion?.let { put("last_entry_version", it) }
                }
            },
        ),
    )
}.toString()

fun decodeWidgetSnapshot(raw: String?): WidgetSnapshot {
    if (raw.isNullOrBlank()) return WidgetSnapshot()
    return runCatching {
        val obj = Json.parseToJsonElement(raw) as? JsonObject ?: return WidgetSnapshot()
        val discreet = (obj["discreet"] as? JsonPrimitive)?.booleanOrNull ?: true
        val habits = (obj["habits"] as? JsonArray)?.mapNotNull { el ->
            val h = el as? JsonObject ?: return@mapNotNull null
            val id = (h["habit_id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val logKey = (h["log_key"] as? JsonPrimitive)?.contentOrNull ?: "habit:$id"
            val label = (h["label"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val status = (h["status"] as? JsonPrimitive)?.contentOrNull ?: "unknown"
            val retry = (h["retry_failed"] as? JsonPrimitive)?.booleanOrNull ?: false
            val lastEntryId = (h["last_entry_id"] as? JsonPrimitive)?.contentOrNull
            val lastEntryVersion = (h["last_entry_version"] as? JsonPrimitive)?.intOrNull
            WidgetHabit(id, logKey, label, status, retry, lastEntryId, lastEntryVersion)
        }.orEmpty().take(MAX_WIDGET_HABITS)
        WidgetSnapshot(habits, discreet)
    }.getOrDefault(WidgetSnapshot())
}

/** Device-local snapshot storage for the home-screen widget (private prefs, never backed up). */
class WidgetStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): WidgetSnapshot = decodeWidgetSnapshot(prefs.getString(KEY_SNAPSHOT, null))

    fun save(snapshot: WidgetSnapshot) {
        prefs.edit().putString(KEY_SNAPSHOT, encodeWidgetSnapshot(snapshot)).apply()
    }

    companion object {
        private const val PREFS_NAME = "widget_state"
        private const val KEY_SNAPSHOT = "snapshot"
    }
}
