package app.guna.tracker.quick

import android.content.SharedPreferences
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

const val QUICK_PREFS = "quick_marks"
internal const val QUICK_STATE_KEY = "state"
internal const val QUICK_CORRUPT_PREFIX = "corrupt_"

/**
 * Kept times in a private preferences file: never in Android backup (the rules exclude
 * everything), nor in the app's own backups or exports, which hold the engine's database.
 */
class QuickMarkStore(private val prefs: SharedPreferences) {
    private val mutableState = MutableStateFlow(synchronized(LOCK) { read() })
    val state: StateFlow<QuickState> = mutableState.asStateFlow()

    /** Reads, reduces and commits as one step, so the receiver and the app can't lose updates. */
    fun apply(action: QuickAction): QuickResult = synchronized(LOCK) {
        val current = read()
        val result = reduce(current, action)
        if (result.state == current) {
            mutableState.value = current
            return result
        }
        val before = prefs.getString(QUICK_STATE_KEY, null)
        if (prefs.edit().putString(QUICK_STATE_KEY, encode(result.state)).commit()) {
            mutableState.value = result.state
            result
        } else {
            // A failed commit still changes the in-memory copy, so put the old value back.
            prefs.edit().putString(QUICK_STATE_KEY, before).commit()
            mutableState.value = current
            QuickResult(current, QuickOutcome.Failed)
        }
    }

    /** Unreadable content is set aside under another key, and the feature starts off. */
    private fun read(): QuickState {
        val raw = prefs.all[QUICK_STATE_KEY] ?: return QuickState()
        return runCatching { decode(raw as String) }.getOrElse {
            prefs.edit()
                .putString(QUICK_CORRUPT_PREFIX + System.currentTimeMillis(), raw.toString())
                .remove(QUICK_STATE_KEY)
                .commit()
            QuickState()
        }
    }

    private companion object {
        val LOCK = Any()
    }
}

private fun encode(state: QuickState): String = buildJsonObject {
    put("enabled", state.enabled)
    put("allow_locked", state.allowLocked)
    put("paused", state.paused)
    put("trial", state.trial)
    put("token", state.token)
    put("last_mark_id", state.lastMarkId)
    put(
        "marks",
        JsonArray(
            state.marks.map { mark ->
                buildJsonObject {
                    put("id", mark.id)
                    put("at", mark.at.toString())
                    put("zone", mark.zone)
                    put("while_locked", mark.whileLocked)
                    put("trial", mark.trial)
                }
            },
        ),
    )
}.toString()

private fun decode(raw: String): QuickState {
    val json = Json.parseToJsonElement(raw).jsonObject
    fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.also { require(it.isString) }.content
    fun JsonObject.flag(key: String) = getValue(key).jsonPrimitive.boolean
    return QuickState(
        enabled = json.flag("enabled"),
        allowLocked = json.flag("allow_locked"),
        paused = json.flag("paused"),
        trial = json.flag("trial"),
        token = json.text("token"),
        lastMarkId = if (json.getValue("last_mark_id") is JsonNull) null else json.text("last_mark_id"),
        marks = json.getValue("marks").jsonArray.map {
            val mark = it.jsonObject
            Mark(
                id = mark.text("id"),
                at = Instant.parse(mark.text("at")),
                zone = mark.text("zone"),
                whileLocked = mark.flag("while_locked"),
                trial = mark.flag("trial"),
            )
        },
    )
}
