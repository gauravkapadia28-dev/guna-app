package app.guna.tracker.practice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.comparison.measureNames
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.DAY_SPAN
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.Occurred
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.humanise
import app.guna.tracker.entry.parseEntries
import app.guna.tracker.habits.HabitItem
import app.guna.tracker.habits.parseHabits
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The reference on a practice that names the walk or exercise it was (ADR-016). */
const val EXERCISE_ENTRY = "exercise_entry"
const val PRACTICE_LINK_TEXT = "Linked to a recorded walk or exercise"
const val STALE_PRACTICE_TEXT = "This changed since you opened it. Look at the latest version first."

private const val EXERCISE = "exercise"
private const val PRACTICE = "measure_log"
val PRACTICE_LINK_KINDS = setOf(EXERCISE, PRACTICE)

/** Half the width of an approximate time (hard rule 4). */
private val APPROXIMATE: Duration = Duration.ofMinutes(15)

/** A practice a walk can count as: a new "done", or one already marked done that day. */
data class PracticeChoice(val key: String, val label: String, val existing: EntryVersion? = null)

/** When a practice done as [walk] was done: at its end, with the walk's own precision. */
fun practiceTime(walk: Occurred): Occurred = when (walk.precision) {
    "exact" -> walk.copy(start = walk.end)
    "within_30min" -> if (Duration.between(walk.start, walk.end) <= APPROXIMATE.multipliedBy(2)) {
        walk
    } else {
        walk.copy(start = walk.end.minus(APPROXIMATE), end = walk.end.plus(APPROXIMATE))
    }
    else -> walk
}

private fun isDone(entry: EntryVersion): Boolean = entry.payload.string("status") == "done"

/**
 * What a walk can count as: his practices with nothing logged that day, and the ones marked done
 * that name no exercise. One marked not done or skipped is his answer and is left alone.
 */
fun practiceChoices(
    habits: List<HabitItem>,
    logged: List<EntryVersion>,
    name: (String) -> String,
): List<PracticeChoice> {
    val byKey = logged.groupBy { it.payload.string("measure_id").orEmpty() }
    val open = byKey.flatMap { (key, entries) ->
        entries.filter { isDone(it) && EXERCISE_ENTRY !in it.payload }
            .map { PracticeChoice(key, name(key), it) }
    }
    val fresh = habits.filter { !it.isArchived && it.logKey !in byKey }
        .map { PracticeChoice(it.logKey, it.label) }
    return (open + fresh).sortedBy { it.label.lowercase() }
}

data class PracticeLinksState(
    val loading: Boolean = true,
    val entry: EntryVersion? = null,
    /** For a practice: the exercise it names, if it can be read. */
    val exercise: EntryVersion? = null,
    /** For a practice: that day's exercises it could name. None is picked for him. */
    val exercises: List<EntryVersion> = emptyList(),
    /** For an exercise: the practices that name it. */
    val practices: List<PracticeChoice> = emptyList(),
    val choices: List<PracticeChoice> = emptyList(),
    val message: String? = null,
    val busy: Boolean = false,
    /** Counts the writes made here, so the screen around it can reload. */
    val saves: Int = 0,
)

/** Lets a walk count as a practice, or a practice name its walk (ADR-016). Copies nothing. */
class PracticeLinksViewModel(private val engine: Engine, private val entryId: String) : ViewModel() {
    private val mutableState = MutableStateFlow(PracticeLinksState())
    val state: StateFlow<PracticeLinksState> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch { load(state.value.message) }
    }

    /** From the walk: marks the practice done, or links the one already marked done. */
    fun countAs(choice: PracticeChoice) {
        val walk = state.value.entry ?: return
        if (choice.existing != null) {
            edit(choice.existing, walk.entryId, "Linked. The walk still counts once.")
            return
        }
        val args = buildJsonObject {
            put("kind", PRACTICE)
            put(
                "payload",
                buildJsonObject {
                    put("measure_id", choice.key)
                    put("status", "done")
                    put(EXERCISE_ENTRY, walk.entryId)
                },
            )
            put("occurred", practiceTime(walk.occurred).toJson())
            put("source", "manual")
            put("backfilled", true)
        }
        write("store.record", args, "${choice.label} marked done. The walk still counts once.")
    }

    /** From the practice: names the walk it was. */
    fun link(exercise: EntryVersion) {
        val practice = state.value.entry ?: return
        edit(practice, exercise.entryId, "Linked. The walk still counts once.")
    }

    fun unlink(practice: EntryVersion) = edit(practice, null, "Unlinked. Both entries are kept.")

    private fun edit(practice: EntryVersion, exercise: String?, done: String) {
        val payload = practice.payload - EXERCISE_ENTRY +
            listOfNotNull(exercise?.let { EXERCISE_ENTRY to JsonPrimitive(it) })
        val args = buildJsonObject {
            put("entry_id", practice.entryId)
            put("changes", buildJsonObject { put("payload", JsonObject(payload)) })
            put("expected_version", practice.version)
        }
        write("store.edit", args, done)
    }

    private fun write(op: String, args: JsonObject, done: String) {
        val before = state.value
        if (before.busy) return
        mutableState.value = before.copy(busy = true, message = null)
        viewModelScope.launch {
            when (val answer = engine.call(op, args)) {
                is EngineResult.Ok -> load(done, before.saves + 1)
                is EngineResult.Err -> load(
                    if (answer.code == "conflict") STALE_PRACTICE_TEXT else "Not saved: ${answer.message}",
                )
            }
        }
    }

    private suspend fun load(message: String?, saves: Int = state.value.saves) {
        val entry = latest(entryId)
        val base = PracticeLinksState(loading = false, message = message, saves = saves)
        if (entry == null || entry.retracted || !entry.confirmed || entry.occurred.precision == DAY_SPAN) {
            mutableState.value = base
            return
        }
        mutableState.value = when (entry.kind) {
            EXERCISE -> {
                val logged = sameDay(PRACTICE, entry)
                val habits = habits()
                val measures = measures()
                val name = { key: String ->
                    habits.firstOrNull { it.logKey == key }?.label ?: measures[key] ?: humanise(key)
                }
                base.copy(
                    entry = entry,
                    practices = logged.filter { it.payload.string(EXERCISE_ENTRY) == entry.entryId }
                        .map { log ->
                            val key = log.payload.string("measure_id").orEmpty()
                            PracticeChoice(key, name(key), log)
                        },
                    choices = practiceChoices(habits, logged, name),
                )
            }
            PRACTICE -> {
                val named = entry.payload.string(EXERCISE_ENTRY)
                base.copy(
                    entry = entry,
                    exercise = named?.let { latest(it) },
                    exercises = if (named == null && isDone(entry)) sameDay(EXERCISE, entry) else emptyList(),
                )
            }
            else -> base
        }
    }

    private suspend fun latest(id: String): EntryVersion? {
        val answer = engine.call("store.history", buildJsonObject { put("entry_id", id) })
        return (answer as? EngineResult.Ok)?.let { parseEntries(it.result, "versions") }?.lastOrNull()
    }

    private suspend fun habits(): List<HabitItem> =
        (engine.call("habits.list", buildJsonObject { put("include_archived", true) }) as? EngineResult.Ok)
            ?.let { parseHabits(it.result).first }.orEmpty()

    private suspend fun measures(): Map<String, String> =
        (engine.call("measures.list") as? EngineResult.Ok)?.let { measureNames(it.result) }.orEmpty()

    /** Confirmed entries of [kind] on the day of [entry], in its own time zone. */
    private suspend fun sameDay(kind: String, entry: EntryVersion): List<EntryVersion> {
        val zone = runCatching { ZoneId.of(entry.occurred.tz) }.getOrDefault(ZoneId.systemDefault())
        val day: LocalDate = entry.occurred.day(zone)
        val args = buildJsonObject {
            put("kind", kind)
            put("start", entry.occurred.start.minus(Duration.ofDays(1)).toString())
            put("end", entry.occurred.end.plus(Duration.ofDays(1)).toString())
        }
        return (engine.call("store.current", args) as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }.orEmpty()
            .filter { it.confirmed && !it.retracted && it.occurred.precision != DAY_SPAN }
            .filter { it.occurred.day(zone) == day }
            .sortedWith(compareBy({ it.occurred.start }, { it.entryId }))
    }
}

/** One line for an exercise: what it was and when. */
fun describeExercise(entry: EntryVersion): String = listOfNotNull(
    entry.payload.string("type")?.let(::humanise) ?: "Exercise",
    describeOccurred(entry.occurred, entry.kind),
    if (entry.retracted) "removed" else null,
).joinToString(" · ")
