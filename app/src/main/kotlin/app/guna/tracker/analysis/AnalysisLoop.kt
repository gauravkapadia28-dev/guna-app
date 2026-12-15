package app.guna.tracker.analysis

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import android.os.PowerManager
import java.time.LocalDate
import java.util.Locale
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** The most one `analysis.run` call may take, so other bridge calls interleave (ADR-004 section 5). */
const val STEP_MS = 500L

/** A nightly run older than this triggers the charging fallback (ADR-004 5a). */
const val CHARGING_FALLBACK_MS = 36L * 60 * 60 * 1000

/** True when no nightly run has completed, or the last one is at least 36 hours old. */
fun needsChargingFallback(lastNightly: Long?, now: Long): Boolean =
    lastNightly == null || now - lastNightly >= CHARGING_FALLBACK_MS

/**
 * When heavy work last ran: the later of the last completed nightly and charging-fallback runs,
 * or null if neither has. A fallback run counts, so it doesn't re-enqueue itself while the nightly
 * job keeps missing.
 */
fun lastHeavyRun(lastNightly: Long?, lastCharging: Long?): Long? =
    listOfNotNull(lastNightly, lastCharging).maxOrNull()

/**
 * True when the charging fallback should be enqueued after a run (ADR-004 5a). Pass
 * [lastHeavyRun] as [lastNightly].
 */
fun shouldEnqueueChargingFallback(lastNightly: Long?, now: Long, report: RunReport?): Boolean =
    needsChargingFallback(lastNightly, now) || report?.heavyBacklog == true

/** The analysis preference key holding when [mode] last completed, as epoch millis. */
fun lastCompletedKey(mode: AnalysisMode): String = "last_completed_${mode.name.lowercase()}"

/** Base of the off-charger allowance a day, before the battery and screen factors (ADR-004 5a). */
const val OFF_CHARGER_BASE_MS = 120_000L

/** The most off-charger analysis a day, whatever the factors (ADR-004 5a). */
const val OFF_CHARGER_MAX_MS = 360_000L

/** Headroom at or above this counts as hot (ADR-004 5a). */
const val HOT_HEADROOM = 0.85f

/** What one `analysis.run` call reported. */
data class RunReport(
    val done: Map<String, Long>,
    val backlog: Map<String, Long>,
    val elapsedMs: Long,
    val stoppedByBudget: Boolean,
    /** Backlog by priority 1 to 5, when the engine reports it; empty otherwise. */
    val byPriority: Map<Int, Long> = emptyMap(),
) {
    /** Work left at priorities up to [maxPriority]. */
    fun remaining(maxPriority: Int): Long {
        if (byPriority.isNotEmpty()) {
            return byPriority.filterKeys { it <= maxPriority }.values.sum()
        }
        return backlog.filterKeys { key ->
            when (key) {
                "recompute", "forecasts_due" -> true
                "backtests" -> maxPriority >= 5
                else -> maxPriority >= 3
            }
        }.values.sum()
    }

    /** Work left at priorities 3 and 4, or null when the report doesn't say. */
    fun backlog34(): Long? {
        if (byPriority.isEmpty()) return null
        return (byPriority[3] ?: 0L) + (byPriority[4] ?: 0L)
    }

    /** True when priority 5 work is left (ADR-004 5a). */
    val heavyBacklog: Boolean get() = (byPriority[5] ?: 0L) > 0L

    val didSomething: Boolean get() = done.values.any { it > 0 }
}

private fun counts(element: JsonElement?): Map<String, Long>? {
    val obj = element as? JsonObject ?: return null
    val found = mutableMapOf<String, Long>()
    for ((key, value) in obj) {
        if (value is JsonObject) continue // nested detail, such as backlog.by_priority
        found[key] = (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return null
    }
    return found
}

private fun priorityCounts(element: JsonElement?): Map<Int, Long> {
    val obj = element as? JsonObject ?: return emptyMap()
    val found = mutableMapOf<Int, Long>()
    for ((key, value) in obj) {
        val priority = key.toIntOrNull() ?: continue
        val count = (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: continue
        found[priority] = count
    }
    return found
}

/** Reads an `analysis.run` result; null if it doesn't have the documented shape. */
fun parseRunReport(result: JsonElement): RunReport? {
    val obj = result as? JsonObject ?: return null
    val done = counts(obj["done"]) ?: return null
    val backlog = counts(obj["backlog"]) ?: return null
    val elapsed = (obj["elapsed_ms"] as? JsonPrimitive)?.longOrNull ?: return null
    val stopped = (obj["stopped_by_budget"] as? JsonPrimitive)?.booleanOrNull ?: return null
    val byPriority = priorityCounts((obj["backlog"] as? JsonObject)?.get("by_priority"))
    return RunReport(done, backlog, elapsed, stopped, byPriority)
}

/** How a loop of runs ended. [lastJson] is the last report as the engine gave it. */
data class LoopResult(
    val runs: Int,
    val elapsedMs: Long,
    val last: RunReport?,
    val lastJson: String?,
    val error: String? = null,
    /** The budget the trigger was granted in ms, when known. */
    val budgetMs: Long = 0,
    /** Why that budget was granted, for the debug screen. */
    val reason: String? = null,
)

/**
 * Calls `analysis.run` with budgets of at most [STEP_MS] and `max_priority`, until [run]'s total
 * budget is spent or nothing is left to do at those priorities. [elapsedMs] is a monotonic clock in milliseconds.
 */
class AnalysisLoop(private val engine: Engine, private val elapsedMs: () -> Long) {
    suspend fun run(totalMs: Long, maxPriority: Int): LoopResult {
        val start = elapsedMs()
        var runs = 0
        var last: RunReport? = null
        var lastJson: String? = null
        while (true) {
            val remaining = totalMs - (elapsedMs() - start)
            if (remaining <= 0) break
            val args = buildJsonObject {
                put("budget_ms", minOf(STEP_MS, remaining))
                put("max_priority", maxPriority)
            }
            when (val answer = engine.call("analysis.run", args)) {
                is EngineResult.Err -> return LoopResult(
                    runs, elapsedMs() - start, last, lastJson, "${answer.code}: ${answer.message}",
                )
                is EngineResult.Ok -> {
                    val report = parseRunReport(answer.result) ?: return LoopResult(
                        runs, elapsedMs() - start, last, lastJson, "unreadable analysis report",
                    )
                    runs++
                    last = report
                    lastJson = answer.result.toString()
                    if (report.remaining(maxPriority) == 0L) break
                    // A run that did nothing and wasn't cut short can't make progress now.
                    if (!report.didSomething && !report.stoppedByBudget) break
                }
            }
        }
        return LoopResult(runs, elapsedMs() - start, last, lastJson)
    }
}

/** Milliseconds of off-charger analysis per local day. */
interface DailyMs {
    fun get(day: LocalDate): Long
    fun set(day: LocalDate, ms: Long)
}

/** What the phone is doing, as far as the analysis scheduling cares (ADR-004 5a). */
data class PhoneConditions(
    val charging: Boolean,
    val batteryPercent: Int?,
    val interactive: Boolean,
    val thermalStatus: Int,
    val thermalHeadroom: Float?,
)

/** True when the phone is too warm for anything above priorities 1 and 2. */
fun hot(c: PhoneConditions): Boolean {
    if (c.thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) return true
    val headroom = c.thermalHeadroom
    return headroom != null && !headroom.isNaN() && headroom >= HOT_HEADROOM
}

/** Stands for priority 3-4 work of unknown size in [offChargerAllowanceMs]. */
const val UNKNOWN_BACKLOG = 1L

/**
 * Off-charger milliseconds allowed in a day for priorities 3 and 4: 0 with no such backlog, when
 * hot, or when the battery is under 30% or unknown; otherwise 120 s times the battery and screen
 * factors, at most 360 s (ADR-004 5a).
 */
fun offChargerAllowanceMs(c: PhoneConditions, backlog34: Long): Long {
    if (backlog34 <= 0L || hot(c)) return 0L
    val percent = c.batteryPercent ?: return 0L
    val batteryFactor = when {
        percent >= 80 -> 1.5
        percent >= 50 -> 1.0
        percent >= 30 -> 0.5
        else -> 0.0
    }
    val screenFactor = if (c.interactive) 0.5 else 1.0
    val ms = (OFF_CHARGER_BASE_MS * batteryFactor * screenFactor).toLong()
    return minOf(ms, OFF_CHARGER_MAX_MS)
}

/** The thermal status as words, or the headroom when that is what made the phone hot. */
private fun thermalName(c: PhoneConditions): String {
    val status = when (c.thermalStatus) {
        0 -> "none"
        1 -> "light"
        2 -> "moderate"
        3 -> "severe"
        4 -> "critical"
        5 -> "emergency"
        6 -> "shutdown"
        else -> "unknown"
    }
    if (c.thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) return status
    val headroom = c.thermalHeadroom
    if (headroom != null && !headroom.isNaN() && headroom >= HOT_HEADROOM) {
        return "headroom ${String.format(Locale.US, "%.2f", headroom)}"
    }
    return status
}

/**
 * Why a trigger got the budget it did, for the debug screen (ADR-004 5a item 7). Hot phones run
 * only priorities 1-2; charging runs the trigger's full budget; off the charger the allowance is
 * named with the battery, screen and thermal state.
 */
fun budgetReason(c: PhoneConditions, allowanceMs: Long): String {
    if (hot(c)) return "thermal ${thermalName(c)}: priorities 1–2 only"
    if (c.charging) return "charging"
    val battery = c.batteryPercent?.let { "$it%" } ?: "unknown"
    val screen = if (c.interactive) "screen on" else "screen off"
    return "battery $battery, $screen, thermal ${thermalName(c)}: ${allowanceMs / 1000} s"
}

/** How long ago a stored run was, or "never" when it has not run (ADR-003). */
fun relativeTime(lastRunMs: Long?, now: Long): String {
    if (lastRunMs == null) return "never"
    val elapsed = (now - lastRunMs).coerceAtLeast(0L)
    return when {
        elapsed < 60_000 -> "${elapsed / 1000} s ago"
        elapsed < 3_600_000 -> "${elapsed / 60_000} m ago"
        elapsed < 86_400_000 -> "${elapsed / 3_600_000} h ago"
        else -> "${elapsed / 86_400_000} d ago"
    }
}

/** One debug line for a trigger: "Nightly: 2 h ago, 600 s (charging)". */
fun triggerLine(run: TriggerRun, now: Long): String {
    val budget = run.budgetMs?.let { "${it / 1000} s" } ?: "unknown"
    val reason = run.reason ?: "unknown"
    return "${run.mode.label}: ${relativeTime(run.lastRunMs, now)}, $budget ($reason)"
}

/** Off-charger time already used today, against an allowance given at the call (ADR-004 5a). */
class OffChargerCap(private val store: DailyMs) {
    fun remaining(day: LocalDate, allowanceMs: Long): Long =
        (allowanceMs - store.get(day)).coerceAtLeast(0)

    fun record(day: LocalDate, ms: Long) = store.set(day, store.get(day) + ms)
}

/** One trigger's total budget and the highest priority it runs while charging. */
enum class AnalysisMode(val totalMs: Long, val chargingPriority: Int) {
    OPEN(3_000, 4),
    PERIODIC(30_000, 4),
    NIGHTLY(600_000, 5),
    CHARGING(600_000, 5),
}

/** One trigger's last run, as stored for the debug screen. Missing values are null (ADR-003). */
data class TriggerRun(
    val mode: AnalysisMode,
    val lastRunMs: Long?,
    val budgetMs: Long?,
    val reason: String?,
)

private val AnalysisMode.label: String
    get() = name.lowercase().replaceFirstChar { it.uppercase() }

private fun merge(first: LoopResult, second: LoopResult): LoopResult = LoopResult(
    runs = first.runs + second.runs,
    elapsedMs = first.elapsedMs + second.elapsedMs,
    last = second.last ?: first.last,
    lastJson = second.lastJson ?: first.lastJson,
    error = second.error,
)

/**
 * One worker run (ADR-004 5a). Priorities 1 and 2 always run first, up to the trigger's total,
 * charging or not, hot or not. Unless the phone is hot, the rest of the total goes to higher
 * priorities: on the charger up to the mode's priority; off it, priorities 3 and 4 only, within
 * what is left of today's allowance, and the time used is recorded. Heavy work never runs off
 * the charger.
 */
suspend fun runAnalysis(
    engine: Engine,
    mode: AnalysisMode,
    conditions: PhoneConditions,
    today: LocalDate,
    cap: OffChargerCap,
    elapsedMs: () -> Long,
): LoopResult {
    val loop = AnalysisLoop(engine, elapsedMs)
    val first = loop.run(mode.totalMs, 2)
    val left = mode.totalMs - first.elapsedMs
    if (first.error != null || left <= 0 || hot(conditions)) {
        return first.copy(budgetMs = mode.totalMs, reason = budgetReason(conditions, 0))
    }
    if (conditions.charging) {
        val merged = merge(first, loop.run(left, mode.chargingPriority))
        return merged.copy(budgetMs = mode.totalMs, reason = budgetReason(conditions, mode.totalMs))
    }
    // A report that doesn't say how much priority 3-4 work is left may still hold some: an
    // unknown backlog is not read as none (ADR-003). Battery, screen and the cap still bound it.
    val backlog34 = first.last?.backlog34() ?: UNKNOWN_BACKLOG
    val allowance = offChargerAllowanceMs(conditions, backlog34)
    val budget = minOf(left, cap.remaining(today, allowance))
    // Off the charger the grant is the time priorities 1-2 took plus what priorities 3-4 got
    // after today's cap, and the reason names that second part.
    val granted = budget.coerceAtLeast(0)
    if (granted == 0L) {
        return first.copy(budgetMs = first.elapsedMs, reason = budgetReason(conditions, 0))
    }
    val second = loop.run(granted, 4)
    cap.record(today, second.elapsedMs)
    val merged = merge(first, second)
    return merged.copy(
        budgetMs = first.elapsedMs + granted,
        reason = budgetReason(conditions, granted),
    )
}

/** One line for the debug screen from a stored report, or null if it can't be read. */
fun backlogLine(json: String): String? {
    val report = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) }
        .getOrNull()?.let(::parseRunReport) ?: return null
    val parts = listOf("recompute", "forecasts_due", "unscored", "backtests")
        .joinToString(", ") { "${it.replace('_', ' ')} ${report.backlog[it] ?: 0}" }
    return "Backlog: $parts (last run ${report.elapsedMs} ms)"
}

/** One line for the debug screen with the backlog by priority, or null if unreadable. */
fun backlogByPriorityLine(json: String): String? {
    val report = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) }
        .getOrNull()?.let(::parseRunReport) ?: return null
    if (report.byPriority.isEmpty()) return "Backlog by priority: unknown"
    val parts = (1..5).joinToString(", ") { priority ->
        val count = report.byPriority[priority]
        "p$priority ${count ?: "unknown"}"
    }
    return "Backlog by priority: $parts"
}
