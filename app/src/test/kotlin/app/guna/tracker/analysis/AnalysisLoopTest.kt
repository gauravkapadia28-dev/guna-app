package app.guna.tracker.analysis

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers `analysis.run` from a script and moves a fake clock by each run's budget. */
private class ScriptedEngine(
    private val clock: FakeClock,
    private val backlogs: List<Int>,
    private val didWork: Boolean = true,
) : Engine {
    val budgets = mutableListOf<Long>()

    override suspend fun call(op: String, args: JsonObject): EngineResult {
        require(op == "analysis.run")
        val budget = args.getValue("budget_ms").jsonPrimitive.long
        budgets += budget
        clock.now += budget
        val backlog = backlogs.getOrElse(budgets.size - 1) { backlogs.last() }
        val done = if (didWork) 1 else 0
        return parseResponse(
            """{"v":1,"id":"1","ok":true,"result":{"done":{"scored":$done},""" +
                """"backlog":{"recompute":0,"forecasts_due":0,"unscored":$backlog,"backtests":2},""" +
                """"elapsed_ms":$budget,"stopped_by_budget":${backlog > 0}}}""",
        )
    }
}

private class FakeClock {
    var now = 0L
}

private class MemoryDailyMs : DailyMs {
    val days = mutableMapOf<LocalDate, Long>()
    override fun get(day: LocalDate) = days[day] ?: 0L
    override fun set(day: LocalDate, ms: Long) {
        days[day] = ms
    }
}

class AnalysisLoopTest {
    private val today: LocalDate = LocalDate.of(2030, 1, 1)

    @Test
    fun loopsInSteps_untilTheBacklogIsEmpty() = runTest {
        val clock = FakeClock()
        val engine = ScriptedEngine(clock, listOf(30, 10, 0))
        val result = AnalysisLoop(engine) { clock.now }.run(3_000, allowHeavy = false)
        assertEquals(3, result.runs)
        assertEquals(listOf(500L, 500L, 500L), engine.budgets)
        assertNull(result.error)
    }

    @Test
    fun stopsWhenTheTotalBudgetIsSpent() = runTest {
        val clock = FakeClock()
        val engine = ScriptedEngine(clock, listOf(99))
        val result = AnalysisLoop(engine) { clock.now }.run(1_200, allowHeavy = false)
        assertEquals(listOf(500L, 500L, 200L), engine.budgets)
        assertEquals(1_200L, result.elapsedMs)
    }

    @Test
    fun backtestsCountOnlyWhenHeavyWorkIsAllowed() = runTest {
        val clock = FakeClock()
        val light = ScriptedEngine(clock, listOf(0))
        AnalysisLoop(light) { clock.now }.run(3_000, allowHeavy = false)
        assertEquals(1, light.budgets.size)
        val heavy = ScriptedEngine(clock, listOf(0))
        AnalysisLoop(heavy) { clock.now }.run(1_000, allowHeavy = true)
        assertEquals(2, heavy.budgets.size) // the backtests backlog keeps it going
    }

    @Test
    fun aRunThatCanMakeNoProgressEndsTheLoop() = runTest {
        val clock = FakeClock()
        val engine = ScriptedEngine(clock, listOf(0), didWork = false)
        val stuck = object : Engine by engine {}
        val result = AnalysisLoop(stuck) { clock.now }.run(3_000, allowHeavy = true)
        assertEquals(1, result.runs)
    }

    @Test
    fun anEngineErrorStopsTheLoop() = runTest {
        val failing = object : Engine {
            override suspend fun call(op: String, args: JsonObject) =
                EngineResult.Err("not_open", "engine.open has not been called")
        }
        val result = AnalysisLoop(failing) { 0L }.run(3_000, allowHeavy = false)
        assertEquals(0, result.runs)
        assertEquals("not_open: engine.open has not been called", result.error)
    }

    @Test
    fun offTheChargerTheDailyCapLimitsAndThenStopsRuns() = runTest {
        val clock = FakeClock()
        val store = MemoryDailyMs()
        val cap = OffChargerCap(store, capMs = 1_000)
        val engine = ScriptedEngine(clock, listOf(99))
        val first = runAnalysis(engine, AnalysisMode.PERIODIC, false, today, cap) { clock.now }
        assertEquals(1_000L, first?.elapsedMs)
        assertEquals(1_000L, store.get(today))
        val skipped = runAnalysis(engine, AnalysisMode.PERIODIC, false, today, cap) { clock.now }
        assertNull(skipped)
        val nextDay = runAnalysis(engine, AnalysisMode.OPEN, false, today.plusDays(1), cap) { clock.now }
        assertEquals(1_000L, nextDay?.elapsedMs)
    }

    @Test
    fun onTheChargerTheCapDoesNotApply() = runTest {
        val clock = FakeClock()
        val store = MemoryDailyMs()
        val cap = OffChargerCap(store, capMs = 0)
        val engine = ScriptedEngine(clock, listOf(99))
        val result = runAnalysis(engine, AnalysisMode.OPEN, true, today, cap) { clock.now }
        assertEquals(3_000L, result?.elapsedMs)
        assertEquals(0L, store.get(today))
    }

    @Test
    fun heavyWorkNeverRunsOffTheCharger() = runTest {
        val clock = FakeClock()
        val engine = ScriptedEngine(clock, listOf(0))
        runAnalysis(engine, AnalysisMode.NIGHTLY, false, today, OffChargerCap(MemoryDailyMs())) { clock.now }
        assertEquals(1, engine.budgets.size) // backtests ignored, so one run empties the backlog
    }

    @Test
    fun workNamesAreUnique() {
        assertEquals(ANALYSIS_WORK_NAMES.size, ANALYSIS_WORK_NAMES.toSet().size)
        assertTrue(ANALYSIS_WORK_NAMES.none { it == "collector" })
    }

    @Test
    fun backlogLineForTheDebugScreen() {
        val json = """{"done":{},"backlog":{"recompute":1,"forecasts_due":0,"unscored":3,"backtests":0},""" +
            """"elapsed_ms":412,"stopped_by_budget":true}"""
        assertEquals(
            "Backlog: recompute 1, forecasts due 0, unscored 3, backtests 0 (last run 412 ms)",
            backlogLine(json),
        )
        assertNull(backlogLine("not json"))
    }

    @Test
    fun backlogWithPerPriorityDetailStillParses() {
        val json = """{"done":{},"backlog":{"recompute":1,"forecasts_due":0,"unscored":3,"backtests":0,""" +
            """"by_priority":{"1":1,"2":0,"3":3,"4":0,"5":0}},""" +
            """"elapsed_ms":412,"stopped_by_budget":true}"""
        assertEquals(
            "Backlog: recompute 1, forecasts due 0, unscored 3, backtests 0 (last run 412 ms)",
            backlogLine(json),
        )
    }
}
