package app.guna.tracker.sleep

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.Occurred
import app.guna.tracker.entry.SLEEP_KIND
import app.guna.tracker.entry.databaseId
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.isStaleInstance
import app.guna.tracker.entry.parseEntries
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** The references a sleep can carry (ADR-015), with the words shown for each. */
val SLEEP_LINKS: Map<String, String> = mapOf(
    "session" to "Linked to a recorded sleep",
    "split_from" to "Split from another sleep record",
    "joined_into" to "Joined into another sleep record",
)

const val STALE_LINK_TEXT = "This sleep record changed. Review the latest version before linking."
const val STALE_ACTION_TEXT = "This sleep record changed. Review the latest version first."

/** How far apart two sleeps can be and still be offered for joining. */
private val JOIN_REACH: Duration = Duration.ofHours(6)

/** How far beyond a rating's night a sleep is still offered for linking. */
private val LINK_REACH: Duration = Duration.ofHours(6)

/** True for a sleep with a real start and end, as the engine's `has_precise_sleep_interval`. */
fun isSleepSession(entry: EntryVersion): Boolean =
    entry.kind == SLEEP_KIND && entry.occurred.precision == "exact" && entry.occurred.end > entry.occurred.start

/** True for a restedness rating that stands on its own. */
fun isOwnRating(entry: EntryVersion): Boolean =
    entry.kind == SLEEP_KIND && entry.source == "manual" && "quality" in entry.payload && !isSleepSession(entry)

/** The sleeps [rating] could be about, earliest first. None is picked for him. */
fun linkChoices(rating: EntryVersion, sleeps: List<EntryVersion>): List<EntryVersion> = sleeps
    .filter { isSleepSession(it) && !it.retracted }
    .filter {
        it.occurred.end > rating.occurred.start.minus(LINK_REACH) &&
            it.occurred.start < rating.occurred.end.plus(LINK_REACH)
    }
    .sortedWith(compareBy({ it.occurred.start }, { it.entryId }))

/** The sleeps close to [entry] that don't overlap it, earliest first. */
fun joinChoices(entry: EntryVersion, sleeps: List<EntryVersion>): List<EntryVersion> = sleeps
    .filter { it.entryId != entry.entryId && isSleepSession(it) && !it.retracted }
    .filter {
        val gap = gapBetween(entry.occurred, it.occurred)
        !gap.isNegative && gap <= JOIN_REACH
    }
    .sortedWith(compareBy({ it.occurred.start }, { it.entryId }))

/** The time between two sleeps; negative when they overlap. */
fun gapBetween(one: Occurred, other: Occurred): Duration {
    val (first, second) = if (one.start <= other.start) one to other else other to one
    return Duration.between(first.end, second.start)
}

/** The first moment strictly inside the sleep when the clock in [zone] shows [time], or null. */
fun momentInside(time: LocalTime, sleep: Occurred, zone: ZoneId): Instant? {
    var day = sleep.start.atZone(zone).toLocalDate()
    val last = sleep.end.atZone(zone).toLocalDate()
    while (day <= last) {
        val moment = day.atTime(time).atZone(zone).toInstant()
        if (moment > sleep.start && moment < sleep.end) return moment
        day = day.plusDays(1)
    }
    return null
}

data class SleepActionsState(
    val loading: Boolean = true,
    /** The entry the screen is about, at the version the actions will check. */
    val entry: EntryVersion? = null,
    /** For a rating: the sleep it names, if it can be read. */
    val linkedTo: EntryVersion? = null,
    /** For a sleep: the ratings that name it. */
    val ratings: List<EntryVersion> = emptyList(),
    val linkChoices: List<EntryVersion> = emptyList(),
    val joinChoices: List<EntryVersion> = emptyList(),
    val message: String? = null,
    val busy: Boolean = false,
    val canUndo: Boolean = false,
    /** Counts the writes made here, so the screen around it can reload. */
    val saves: Int = 0,
)

/** Linking a rating, splitting and joining sleeps, each with one undo (ADR-015). */
class SleepActionsViewModel(private val engine: Engine, private val entryId: String) : ViewModel() {
    private val mutableState = MutableStateFlow(SleepActionsState())
    val state: StateFlow<SleepActionsState> = mutableState.asStateFlow()

    private var instance: String? = null
    private var lastChanges: JsonArray? = null

    fun refresh() {
        viewModelScope.launch { load(message = state.value.message) }
    }

    fun link(session: EntryVersion) {
        val rating = state.value.entry ?: return
        run(
            "sleep.link_rating",
            buildJsonObject {
                put("rating_id", rating.entryId)
                put("rating_version", rating.version)
                put("session_id", session.entryId)
                put("session_version", session.version)
                put("confirm", !session.confirmed)
            },
            done = "Rating linked. Nothing was copied.",
            stale = STALE_LINK_TEXT,
        )
    }

    fun unlink() {
        val rating = state.value.entry ?: return
        run(
            "sleep.unlink_rating",
            buildJsonObject {
                put("rating_id", rating.entryId)
                put("rating_version", rating.version)
            },
            done = "Rating kept on its own.",
        )
    }

    /** Splits the sleep: asleep until [firstEnd], up, asleep again from [secondStart]. */
    fun split(firstEnd: LocalTime, secondStart: LocalTime, zone: ZoneId) {
        val sleep = state.value.entry ?: return
        val end = momentInside(firstEnd, sleep.occurred, zone)
        val start = momentInside(secondStart, sleep.occurred, zone)
        if (end == null || start == null || end >= start) {
            mutableState.value = state.value.copy(
                message = "Pick two times inside this sleep, the waking first.",
            )
            return
        }
        run(
            "sleep.split",
            buildJsonObject {
                put("entry_id", sleep.entryId)
                put("version", sleep.version)
                put("first_end", end.toString())
                put("second_start", start.toString())
            },
            done = "Split into two sleeps.",
        )
    }

    /** Joins with [other]. Only called after he said he was awake in any time between them. */
    fun join(other: EntryVersion) {
        val sleep = state.value.entry ?: return
        run(
            "sleep.join",
            buildJsonObject {
                put("first_id", sleep.entryId)
                put("first_version", sleep.version)
                put("second_id", other.entryId)
                put("second_version", other.version)
                put("awake_between", true)
            },
            done = "Joined into one sleep.",
        )
    }

    fun undo() {
        val changes = lastChanges ?: return
        run(
            "sleep.undo",
            buildJsonObject { put("changes", changes) },
            done = "Undone.",
            stale = "Cannot undo: this entry changed since it was saved.",
        )
    }

    private fun run(op: String, args: JsonObject, done: String, stale: String = STALE_ACTION_TEXT) {
        val before = state.value
        if (before.busy) return
        val reviewed = instance
        if (reviewed == null) {
            mutableState.value = before.copy(message = "Not saved: could not verify the database.")
            return
        }
        mutableState.value = before.copy(busy = true, message = null)
        viewModelScope.launch {
            when (val answer = engine.call(op, JsonObject(args + ("instance" to JsonPrimitive(reviewed))))) {
                is EngineResult.Ok -> {
                    lastChanges = if (op == "sleep.undo") {
                        null
                    } else {
                        (answer.result as? JsonObject)?.get("changes") as? JsonArray
                    }
                    load(message = done, saves = before.saves + 1)
                }
                is EngineResult.Err -> when {
                    isStaleInstance(answer) -> {
                        lastChanges = null
                        load(message = "The database was replaced. Review this entry again.")
                    }
                    answer.code == "conflict" -> {
                        if (op == "sleep.undo") lastChanges = null
                        load(message = stale)
                    }
                    else -> mutableState.value = before.copy(message = "Not saved: ${answer.message}")
                }
            }
        }
    }

    private suspend fun load(message: String? = null, saves: Int = state.value.saves) {
        instance = databaseId(engine)
        val entry = latest(entryId)
        if (entry == null || entry.kind != SLEEP_KIND) {
            mutableState.value = SleepActionsState(loading = false, message = message, saves = saves)
            return
        }
        val nearby = if (entry.retracted) emptyList() else sleepsAround(entry.occurred)
        val rating = isOwnRating(entry)
        val named = entry.payload.string("session")
        mutableState.value = SleepActionsState(
            loading = false,
            entry = entry,
            linkedTo = named?.let { id -> nearby.firstOrNull { it.entryId == id } ?: latest(id) },
            ratings = nearby.filter { it.payload.string("session") == entry.entryId },
            linkChoices = if (rating && named == null) linkChoices(entry, nearby) else emptyList(),
            joinChoices = if (isSleepSession(entry)) joinChoices(entry, nearby) else emptyList(),
            message = message,
            canUndo = lastChanges != null,
            saves = saves,
        )
    }

    private suspend fun latest(id: String): EntryVersion? {
        val answer = engine.call("store.history", buildJsonObject { put("entry_id", id) })
        return (answer as? EngineResult.Ok)?.let { parseEntries(it.result, "versions") }?.lastOrNull()
    }

    /** Confirmed sleeps and drafts within a day of [occurred]. */
    private suspend fun sleepsAround(occurred: Occurred): List<EntryVersion> {
        val from = occurred.start.minus(Duration.ofDays(1))
        val to = occurred.end.plus(Duration.ofDays(1))
        val args = buildJsonObject {
            put("kind", SLEEP_KIND)
            put("start", from.toString())
            put("end", to.toString())
        }
        val confirmed = (engine.call("store.current", args) as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }.orEmpty()
        val drafts = (engine.call("store.drafts") as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }.orEmpty()
            .filter { it.kind == SLEEP_KIND && it.occurred.end > from && it.occurred.start < to }
        return (confirmed + drafts).distinctBy { it.entryId }
    }
}

/** One line for a sleep: when, where it came from and whether he confirmed it. */
fun describeSleepChoice(entry: EntryVersion): String = listOfNotNull(
    describeOccurred(entry.occurred, entry.kind),
    entry.sourceOrigin?.let { "from $it" },
    if ((entry.payload["nap"] as? JsonPrimitive)?.content == "true") "nap" else null,
    if (entry.confirmed) null else "not confirmed",
).joinToString(" · ")

/** The 1 to 5 restedness of [entry], or null. */
fun restedness(entry: EntryVersion): Int? = (entry.payload["quality"] as? JsonPrimitive)?.intOrNull
