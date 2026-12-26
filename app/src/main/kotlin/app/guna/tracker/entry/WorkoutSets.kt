package app.guna.tracker.entry

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The `exercise` field that holds the sets. */
const val SETS_FIELD = "sets"

/** The most sets one entry holds, as in the catalogue. */
const val MAX_SETS = 100

private const val MAX_EXERCISE_NAME = 80

val LOAD_UNITS = listOf("kg", "lb")

/** One set as it is being typed. Each part is optional; blank means not recorded. */
data class SetRow(
    val exercise: String = "",
    val reps: String = "",
    val load: String = "",
    val unit: String = "",
    val seconds: String = "",
    val rest: String = "",
) {
    val isBlank: Boolean
        get() = listOf(exercise, reps, load, unit, seconds, rest).all { it.isBlank() }
}

/** The rows kept in the form under [name]: the typed text, so a draft restores it as it was. */
fun FormInput.setRows(name: String): List<SetRow> =
    (values[name] as? JsonArray).orEmpty().mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        fun text(key: String) = (row[key] as? JsonPrimitive)?.content.orEmpty()
        SetRow(
            exercise = text("exercise"),
            reps = text("reps"),
            load = text("load"),
            unit = text("load_unit"),
            seconds = text("seconds"),
            rest = text("rest_seconds"),
        )
    }

/** Keeps [rows] under [name]; with none left the field goes back to unrecorded. */
fun FormInput.withSetRows(name: String, rows: List<SetRow>): FormInput =
    withValue(name, if (rows.isEmpty()) null else JsonArray(rows.map { rowText(it) }))

private fun rowText(row: SetRow): JsonObject = JsonObject(
    listOf(
        "exercise" to row.exercise,
        "reps" to row.reps,
        "load" to row.load,
        "load_unit" to row.unit,
        "seconds" to row.seconds,
        "rest_seconds" to row.rest,
    ).filter { it.second.isNotEmpty() }.associate { it.first to JsonPrimitive(it.second) },
)

/** A blank set after the others. */
fun addSet(rows: List<SetRow>): List<SetRow> = rows + SetRow()

/** A copy of the last set, only because he asked for it. */
fun sameAgain(rows: List<SetRow>): List<SetRow> = rows + (rows.lastOrNull() ?: SetRow())

private fun whole(text: String, range: IntRange): Int? = text.trim().toIntOrNull()?.takeIf { it in range }

private fun loadNumber(text: String): JsonPrimitive? {
    val trimmed = text.trim()
    val number = trimmed.toLongOrNull()
    val value = number?.toDouble() ?: trimmed.toDoubleOrNull() ?: return null
    // Written this way round so that NaN is refused too.
    if (!(value >= 0.0 && value <= 1000.0)) return null
    return if (number != null) JsonPrimitive(number) else JsonPrimitive(value)
}

/** What stops one set from being saved, or null. A blank set is dropped, so it has no problem. */
fun setProblem(row: SetRow): String? = when {
    row.isBlank -> null
    row.exercise.trim().length > MAX_EXERCISE_NAME -> "Keep the movement to $MAX_EXERCISE_NAME characters"
    row.reps.isNotBlank() && whole(row.reps, 0..1000) == null -> "Enter reps from 0 to 1000"
    row.load.isNotBlank() && loadNumber(row.load) == null -> "Enter a load from 0 to 1000"
    row.load.isNotBlank() && row.unit !in LOAD_UNITS -> "Pick kg or lb for the load"
    row.load.isBlank() && row.unit.isNotBlank() -> "Enter the load, or clear the unit"
    row.seconds.isNotBlank() && whole(row.seconds, 1..7200) == null -> "Enter seconds from 1 to 7200"
    row.rest.isNotBlank() && whole(row.rest, 0..7200) == null -> "Enter rest from 0 to 7200 seconds"
    listOf(row.exercise, row.reps, row.load, row.seconds).all { it.isBlank() } ->
        "Add what you did, or remove this set"
    else -> null
}

/** What stops the sets from being saved, naming the first set at fault; null if nothing does. */
fun setsProblem(rows: List<SetRow>): String? {
    rows.forEachIndexed { index, row ->
        setProblem(row)?.let { return "Set ${index + 1}: $it" }
    }
    return if (rows.count { !it.isBlank } > MAX_SETS) "At most $MAX_SETS sets" else null
}

/** The payload list for [rows] that have no problem; blank ones are dropped, null if none stay. */
fun setsPayload(rows: List<SetRow>): JsonArray? {
    val sets = rows.filterNot { it.isBlank }.map { row ->
        val set = mutableMapOf<String, JsonElement>()
        row.exercise.trim().takeIf { it.isNotEmpty() }?.let { set["exercise"] = JsonPrimitive(it) }
        row.reps.trim().toIntOrNull()?.let { set["reps"] = JsonPrimitive(it) }
        loadNumber(row.load)?.let {
            set["load"] = it
            set["load_unit"] = JsonPrimitive(row.unit)
        }
        row.seconds.trim().toIntOrNull()?.let { set["seconds"] = JsonPrimitive(it) }
        row.rest.trim().toIntOrNull()?.let { set["rest_seconds"] = JsonPrimitive(it) }
        JsonObject(set)
    }
    return if (sets.isEmpty()) null else JsonArray(sets)
}

/** One plain line for each recorded set; only what was recorded is said. */
fun describeSets(sets: JsonArray): List<String> = sets.mapIndexed { index, element ->
    val set = element as? JsonObject ?: return@mapIndexed "Set ${index + 1}: $element"
    fun text(key: String) = (set[key] as? JsonPrimitive)?.content
    val load = text("load")?.removeSuffix(".0")
    val parts = listOfNotNull(
        text("exercise"),
        text("reps")?.let { if (it == "1") "1 rep" else "$it reps" },
        load?.let { listOfNotNull(it, text("load_unit")).joinToString(" ") },
        text("seconds")?.let { "$it s" },
        text("rest_seconds")?.let { "rest $it s" },
    )
    "Set ${index + 1}: ${parts.joinToString(", ")}"
}
