package app.guna.tracker.entry

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Said when the database was replaced between two tries of the same save. */
const val MEAL_DB_CHANGED = "The database changed since you last tried to save. Review the meal and save it again."
const val MEAL_DB_UNVERIFIED = "Not saved: could not verify database instance."
const val MEAL_PERSIST_FAILED = "Could not save pending action safely. Nothing was sent."

/** Puts the time of a `diary.save_meal` request: `time` for a date-only meal, else `occurred`. */
fun JsonObjectBuilder.putMealTime(time: Occurred) {
    if (time.isDateOnly) put("time", time.dateOnlyJson()) else put("occurred", time.toJson())
}

/** The stored time of a pending action, or null if there is none or it can't be read. */
fun pendingOccurred(action: PendingDiaryAction): Occurred? {
    fun instant(text: String?) = text?.let { runCatching { Instant.parse(it) }.getOrNull() }
    val start = instant(action.occurredStart) ?: return null
    // A date that can't be read must never turn into a timed meal at the envelope's edge.
    val localDate = action.localDate?.let { parseLocalDate(it) ?: return null }
    return Occurred(
        start = start,
        end = instant(action.occurredEnd) ?: start,
        precision = action.precision ?: return null,
        tz = action.tz ?: return null,
        localDate = localDate,
        rolloverHour = action.rolloverHour,
    )
}

/** This action with [time] as its reviewed time. */
fun PendingDiaryAction.withTime(time: Occurred?): PendingDiaryAction = copy(
    occurredStart = time?.start?.toString(),
    occurredEnd = time?.end?.toString(),
    precision = time?.precision,
    tz = time?.tz,
    localDate = time?.localDate?.toString(),
    rolloverHour = time?.rolloverHour,
)

/** [element] with its keys sorted at every level, so equal payloads compare equal. */
fun canonicalJson(element: JsonElement): String = when (element) {
    is JsonObject -> element.entries
        .sortedBy { it.key }
        .joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
            "${JsonPrimitive(k)}:${canonicalJson(v)}"
        }
    is JsonArray -> element.joinToString(prefix = "[", postfix = "]", separator = ",") { canonicalJson(it) }
    else -> element.toString()
}

/** The open database's instance id, or null if it can't be read. */
suspend fun databaseId(engine: Engine): String? =
    (engine.call("engine.info") as? EngineResult.Ok)
        ?.let { (it.result as? JsonObject)?.string("db_id") }
        ?.takeIf { it.isNotBlank() }

fun isStaleInstance(error: EngineResult.Err): Boolean =
    error.code == "conflict" && error.detail?.string("reason") == "stale_instance"

/** What became of a new meal. */
sealed interface NewMealResult {
    data class Saved(
        val entryId: String,
        val version: Int,
        val instance: String,
        /** False when the meal was removed or changed after the save this answers. */
        val untouched: Boolean,
        val retracted: Boolean,
    ) : NewMealResult

    /** Another database is open now: nothing was sent. He has to review and save again. */
    data object DatabaseChanged : NewMealResult

    /** [error] is the engine's answer, or null when nothing was sent. */
    data class Failed(val message: String, val error: EngineResult.Err? = null) : NewMealResult
}

/**
 * Saves one new confirmed meal exactly once (ADR-014 §2). The reviewed command is stored under
 * [actionKey] before it is sent; the same command tried again reuses it, so a lost answer or a
 * killed process never makes a second meal.
 */
suspend fun saveNewMeal(
    engine: Engine,
    store: PendingDiaryActionStore,
    actionKey: String,
    payload: JsonObject,
    time: Occurred,
    backfilled: Boolean,
): NewMealResult {
    val instance = databaseId(engine) ?: return NewMealResult.Failed(MEAL_DB_UNVERIFIED)
    val existing = store.load(actionKey)
    if (existing != null && existing.instance != instance) {
        store.clear(actionKey, existing.actionId)
        return NewMealResult.DatabaseChanged
    }
    val wanted = PendingDiaryAction(
        actionKey = actionKey,
        instance = instance,
        actionId = existing?.actionId ?: newDiaryActionId(),
        intent = "ate",
        payloadJson = canonicalJson(payload),
        backfilled = backfilled,
    ).withTime(time)
    val action = if (existing == null || existing == wanted) wanted else wanted.copy(actionId = newDiaryActionId())
    if (action != existing && !store.save(action)) return NewMealResult.Failed(MEAL_PERSIST_FAILED)

    val args = buildJsonObject {
        put("instance", instance)
        put("action_id", action.actionId)
        put("intent", "ate")
        put("payload", Json.parseToJsonElement(action.payloadJson!!))
        putMealTime(time)
        put("backfilled", backfilled)
    }
    return when (val answer = engine.call("diary.save_meal", args)) {
        is EngineResult.Ok -> {
            store.clear(actionKey, action.actionId)
            val result = answer.result as? JsonObject
            val version = (result?.get("version") as? JsonPrimitive)?.intOrNull ?: 1
            val current = (result?.get("current_version") as? JsonPrimitive)?.intOrNull ?: version
            val retracted = (result?.get("retracted") as? JsonPrimitive)?.booleanOrNull ?: false
            NewMealResult.Saved(
                entryId = result?.string("entry_id")
                    ?: return NewMealResult.Failed("The saved meal could not be read. Check your diary."),
                version = version,
                instance = instance,
                untouched = current == version && !retracted,
                retracted = retracted,
            )
        }
        is EngineResult.Err -> when {
            isStaleInstance(answer) -> {
                store.clear(actionKey, action.actionId)
                NewMealResult.DatabaseChanged
            }
            else -> {
                // Refused outright: nothing is pending. Any other failure keeps the command.
                if (answer.code in REFUSALS) store.clear(actionKey, action.actionId)
                NewMealResult.Failed("Not saved: ${answer.message}", answer)
            }
        }
    }
}

private val REFUSALS = setOf("invalid_payload", "invalid_args")

/** Removes a meal that [saveNewMeal] just made. Null when it worked, else what to say. */
suspend fun undoNewMeal(
    engine: Engine,
    store: PendingDiaryActionStore,
    actionKey: String,
    meal: NewMealResult.Saved,
): String? {
    val existing = store.load(actionKey)?.takeIf {
        it.instance == meal.instance && it.entryId == meal.entryId && it.expectedVersion == meal.version
    }
    val action = existing ?: PendingDiaryAction(
        actionKey = actionKey,
        instance = meal.instance,
        actionId = newDiaryActionId(),
        intent = "retract_meal",
        entryId = meal.entryId,
        expectedVersion = meal.version,
    ).also { if (!store.save(it)) return MEAL_PERSIST_FAILED }
    val args = buildJsonObject {
        put("instance", action.instance)
        put("action_id", action.actionId)
        put("entry_id", meal.entryId)
        put("expected_version", meal.version)
    }
    val answer = engine.call("diary.retract_meal", args)
    if (answer is EngineResult.Err) {
        if (answer.code == "conflict") {
            store.clear(actionKey, action.actionId)
            return "This meal changed since it was saved. Open it to review it."
        }
        return "Not removed: ${answer.message}"
    }
    store.clear(actionKey, action.actionId)
    return null
}
