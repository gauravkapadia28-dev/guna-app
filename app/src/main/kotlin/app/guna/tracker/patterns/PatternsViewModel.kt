package app.guna.tracker.patterns

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.entry.DEFAULT_ROLLOVER_HOUR
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.logicalDate
import app.guna.tracker.entry.parseEntries
import app.guna.tracker.habits.HabitItem
import app.guna.tracker.habits.parseHabits
import app.guna.tracker.habits.parseRolloverHour
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

data class TernaryCoords(val x: Float, val y: Float)

/**
 * Exact barycentric projection onto an equilateral triangle with vertices
 * A = (0, 0), B = (1, 0), C = (0.5, sqrt(3)/2):
 *   x = 0.5 * (2b + c) / (a + b + c)
 *   y = (sqrt(3)/2) * c / (a + b + c)
 * Returns null when all three components are zero or non-positive.
 */
fun barycentricPoint(a: Double, b: Double, c: Double): TernaryCoords? {
    val ca = a.coerceAtLeast(0.0)
    val cb = b.coerceAtLeast(0.0)
    val cc = c.coerceAtLeast(0.0)
    val sum = ca + cb + cc
    if (sum <= 0.0) return null
    val x = 0.5 * (2.0 * cb + cc) / sum
    val y = (sqrt(3.0) / 2.0) * cc / sum
    return TernaryCoords(x.toFloat(), y.toFloat())
}

/** Shifts a simplex point around a 90d median reference triplet (centered-ternary mode). */
fun centerTriplet(
    a: Double,
    b: Double,
    c: Double,
    refA: Double,
    refB: Double,
    refC: Double,
): Triple<Double, Double, Double>? {
    val s = a + b + c
    val sr = refA + refB + refC
    if (s <= 0.0 || sr <= 0.0) return null
    val ra = (a / s) / ((refA / sr).coerceAtLeast(0.05))
    val rb = (b / s) / ((refB / sr).coerceAtLeast(0.05))
    val rc = (c / s) / ((refC / sr).coerceAtLeast(0.05))
    return Triple(ra, rb, rc)
}

fun medianOf(values: List<Double>): Double {
    if (values.isEmpty()) return 0.0
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
}

data class TernaryDayPoint(
    val date: LocalDate,
    val steady: Double, // inverse load / calm proxy (sattva-leaning share)
    val driven: Double, // wanting + irritation + racing proxy (rajas-leaning share)
    val heavy: Double, // inertia + fog + slow_start proxy (tamas-leaning share)
    val mood: Int?,
    val energy: Int?,
    val note: String? = null,
)

data class RareEventOption(val kind: String, val label: String)

val RARE_EVENT_OPTIONS = listOf(
    RareEventOption("substance", "Substance"),
    RareEventOption("travel", "Travel"),
    RareEventOption("stay", "Stay / change of place"),
    RareEventOption("illness", "Illness"),
    RareEventOption("medicine_dose", "Medicine dose"),
    RareEventOption("crying", "Crying / release"),
)

data class PatternsState(
    val loading: Boolean = true,
    val centered: Boolean = false,
    val showTrail7d: Boolean = false,
    val overlayHabitId: String? = null, // max 1 overlay chip at a time (trail OR habit)
    val rareEventKind: String? = null,
    val rareEventDates: List<LocalDate> = emptyList(),
    val points: List<TernaryDayPoint> = emptyList(),
    val habits: List<HabitItem> = emptyList(),
    val selectedDay: TernaryDayPoint? = null,
    val lastSeenText: String? = null,
    val error: String? = null,
)

class PatternsViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean = { true },
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
) : ViewModel() {
    private val mutableState = MutableStateFlow(PatternsState())
    val state: StateFlow<PatternsState> = mutableState.asStateFlow()
    private var cachedEntries: List<EntryVersion> = emptyList()
    private var rolloverHour: Int = DEFAULT_ROLLOVER_HOUR

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            val now = clock()
            val tz = zone()
            rolloverHour = (engine.call("settings.get") as? EngineResult.Ok)
                ?.let { parseRolloverHour(it.result) }
                ?: DEFAULT_ROLLOVER_HOUR
            val args = buildJsonObject {
                put("start", now.minus(90, ChronoUnit.DAYS).toString())
                put("end", now.plus(1, ChronoUnit.DAYS).toString())
                put("exclude_passive", true)
            }
            val entries = (engine.call("store.current", args) as? EngineResult.Ok)
                ?.let { parseEntries(it.result, "entries") }
                .orEmpty()
                .filter { it.source == "manual" }
            cachedEntries = entries
            val points = buildTernaryDays(entries, tz, rolloverHour)
            val habitsArgs = buildJsonObject {
                put("include_archived", false)
                put("days", 90)
                put("tz", tz.id)
            }
            val habits = (engine.call("habits.list", habitsArgs) as? EngineResult.Ok)
                ?.let { parseHabits(it.result).first }
                .orEmpty()
            mutableState.update {
                it.copy(loading = false, points = points, habits = habits, error = null)
            }
        }
    }

    fun setCentered(centered: Boolean) = mutableState.update { it.copy(centered = centered) }

    fun toggleTrail7d() = mutableState.update {
        val next = !it.showTrail7d
        it.copy(showTrail7d = next, overlayHabitId = if (next) null else it.overlayHabitId)
    }

    fun toggleOverlayHabit(habitId: String) = mutableState.update {
        val nextId = if (it.overlayHabitId == habitId) null else habitId
        it.copy(overlayHabitId = nextId, showTrail7d = if (nextId != null) false else it.showTrail7d)
    }

    fun selectDay(point: TernaryDayPoint?) = mutableState.update { it.copy(selectedDay = point) }

    fun selectRareEvent(kind: String?) {
        if (kind == null) {
            mutableState.update { it.copy(rareEventKind = null, rareEventDates = emptyList(), lastSeenText = null) }
            return
        }
        val tz = zone()
        val dates = cachedEntries
            .filter { it.kind == kind || (kind == "crying" && it.kind == "mind" && it.payload["crying_release"] == JsonPrimitive(true)) }
            .map { logicalDate(it.occurred.start, tz, rolloverHour) }
            .distinct()
            .sorted()
        val label = RARE_EVENT_OPTIONS.firstOrNull { it.kind == kind }?.label ?: kind
        val today = logicalDate(clock(), tz, rolloverHour)
        val text = dates.lastOrNull()?.let { last ->
            val daysAgo = ChronoUnit.DAYS.between(last, today).coerceAtLeast(0L)
            val agoText = if (daysAgo == 0L) "today" else "$daysAgo day(s) ago"
            "Last logged $label: $last ($agoText · ${dates.size} in 90 days)"
        } ?: "No $label entries in the last 90 days."
        mutableState.update { it.copy(rareEventKind = kind, rareEventDates = dates, lastSeenText = text) }
    }

    fun plottedPoints(state: PatternsState): List<Pair<TernaryDayPoint, TernaryCoords>> {
        if (state.points.isEmpty()) return emptyList()
        val medA = medianOf(state.points.map { it.steady })
        val medB = medianOf(state.points.map { it.driven })
        val medC = medianOf(state.points.map { it.heavy })
        return state.points.mapNotNull { pt ->
            val coords = if (state.centered) {
                centerTriplet(pt.steady, pt.driven, pt.heavy, medA, medB, medC)
                    ?.let { (a, b, c) -> barycentricPoint(a, b, c) }
            } else {
                barycentricPoint(pt.steady, pt.driven, pt.heavy)
            }
            coords?.let { pt to it }
        }
    }
}

private fun num(entry: EntryVersion, key: String): Double? =
    (entry.payload[key] as? JsonPrimitive)?.doubleOrNull

private fun buildTernaryDays(
    entries: List<EntryVersion>,
    zone: ZoneId,
    rolloverHour: Int,
): List<TernaryDayPoint> {
    val byDay = entries.groupBy { logicalDate(it.occurred.start, zone, rolloverHour) }
    return byDay.keys.sorted().mapNotNull { day ->
        val dayEntries = byDay[day].orEmpty()
        val mind = dayEntries.filter { it.kind == "mind" }
        val low = dayEntries.filter { it.kind == "low_signs" }
        if (mind.isEmpty() && low.isEmpty()) return@mapNotNull null

        val wanting = mind.mapNotNull { num(it, "wanting") }.average().takeIf { !it.isNaN() }
        val irritation = mind.mapNotNull { num(it, "irritation") }.average().takeIf { !it.isNaN() }
        val racing = mind.mapNotNull { num(it, "racing") }.average().takeIf { !it.isNaN() }
        val inertia = mind.mapNotNull { num(it, "inertia") }.average().takeIf { !it.isNaN() }
        val fog = low.mapNotNull { num(it, "fog") }.average().takeIf { !it.isNaN() }
        val slowStart = low.mapNotNull { num(it, "slow_start") }.average().takeIf { !it.isNaN() }

        val drivenParts = listOfNotNull(wanting, irritation, racing)
        val heavyParts = listOfNotNull(inertia, fog, slowStart)
        if (drivenParts.isEmpty() && heavyParts.isEmpty()) return@mapNotNull null

        val driven = drivenParts.takeIf { it.isNotEmpty() }?.average() ?: 0.0
        val heavy = heavyParts.takeIf { it.isNotEmpty() }?.average() ?: 0.0
        // Inverse load proxy for calm/steady share across the 0..3 sign scale.
        val load = maxOf(driven, heavy).coerceIn(0.0, 3.0)
        val steady = (3.0 - load).coerceAtLeast(0.0)

        val moodEntry = dayEntries.lastOrNull { it.kind == "mood_moment" }
        val mood = (moodEntry?.payload?.get("mood") as? JsonPrimitive)?.intOrNull
        val energy = (moodEntry?.payload?.get("energy") as? JsonPrimitive)?.intOrNull
        val note = (dayEntries.lastOrNull { it.kind == "note" }?.payload?.get("text") as? JsonPrimitive)
            ?.content?.take(120)
        TernaryDayPoint(day, steady, driven, heavy, mood, energy, note)
    }
}
