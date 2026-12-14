package app.guna.tracker.analysis

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import java.time.LocalDate
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** The most one `analysis.run` call may take, so other bridge calls interleave (ADR-004 section 5). */
const val STEP_MS = 500L

/** Analysis time allowed per local day while the phone is not charging. */
const val OFF_CHARGER_CAP_MS = 120_000L

/** What one `analysis.run` call reported. */
data class RunReport(
    val done: Map<String, Long>,
    val backlog: Map<String, Long>,
    val elapsedMs: Long,
    val stoppedByBudget: Boolean,
) {
    /** Work left, leaving out backtests unless heavy work is allowed. */
    fun remaining(allowHeavy: Boolean): Long =
        backlog.filterKeys { allowHeavy || it != "backtests" }.values.sum()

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

/** Reads an `analysis.run` result; null if it doesn't have the documented shape. */
fun parseRunReport(result: JsonElement): RunReport? {
    val obj = result as? JsonObject ?: return null
    val done = counts(obj["done"]) ?: return null
    val backlog = counts(obj["backlog"]) ?: return null
    val elapsed = (obj["elapsed_ms"] as? JsonPrimitive)?.longOrNull ?: return null
    val stopped = (obj["stopped_by_budget"] as? JsonPrimitive)?.booleanOrNull ?: return null
    return RunReport(done, backlog, elapsed, stopped)
}

/** How a loop of runs ended. [lastJson] is the last report as the engine gave it. */
data class LoopResult(
    val runs: Int,
    val elapsedMs: Long,
    val last: RunReport?,
    val lastJson: String?,
    val error: String? = null,
)

/**
 * Calls `analysis.run` with budgets of at most [STEP_MS] until [run]'s total budget is spent
 * or nothing is left to do. [elapsedMs] is a monotonic clock in milliseconds.
 */
class AnalysisLoop(private val engine: Engine, private val elapsedMs: () -> Long) {
    suspend fun run(totalMs: Long, allowHeavy: Boolean): LoopResult {
        val start = elapsedMs()
        var runs = 0
        var last: RunReport? = null
        var lastJson: String? = null
        while (true) {
            val remaining = totalMs - (elapsedMs() - start)
            if (remaining <= 0) break
            val args = buildJsonObject {
                put("budget_ms", minOf(STEP_MS, remaining))
                put("allow_heavy", allowHeavy)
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
                    if (report.remaining(allowHeavy) == 0L) break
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

/** At most [capMs] of analysis a day while not charging (ADR-004 section 5). */
class OffChargerCap(private val store: DailyMs, private val capMs: Long = OFF_CHARGER_CAP_MS) {
    fun remaining(day: LocalDate): Long = (capMs - store.get(day)).coerceAtLeast(0)

    fun record(day: LocalDate, ms: Long) = store.set(day, store.get(day) + ms)
}

/** One trigger's total budget and whether it may do heavy work. */
enum class AnalysisMode(val totalMs: Long, val allowHeavy: Boolean) {
    OPEN(3_000, false),
    PERIODIC(30_000, false),
    NIGHTLY(600_000, true),
}

/**
 * One worker run. Off the charger the budget is cut to what is left of today's cap, and heavy
 * work never runs; nothing runs once the cap is spent. Returns null when skipped.
 */
suspend fun runAnalysis(
    engine: Engine,
    mode: AnalysisMode,
    charging: Boolean,
    today: LocalDate,
    cap: OffChargerCap,
    elapsedMs: () -> Long,
): LoopResult? {
    val total = if (charging) mode.totalMs else minOf(mode.totalMs, cap.remaining(today))
    if (total <= 0) return null
    val result = AnalysisLoop(engine, elapsedMs).run(total, mode.allowHeavy && charging)
    if (!charging) cap.record(today, result.elapsedMs)
    return result
}

/** One line for the debug screen from a stored report, or null if it can't be read. */
fun backlogLine(json: String): String? {
    val report = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) }
        .getOrNull()?.let(::parseRunReport) ?: return null
    val parts = listOf("recompute", "forecasts_due", "unscored", "backtests")
        .joinToString(", ") { "${it.replace('_', ' ')} ${report.backlog[it] ?: 0}" }
    return "Backlog: $parts (last run ${report.elapsedMs} ms)"
}
