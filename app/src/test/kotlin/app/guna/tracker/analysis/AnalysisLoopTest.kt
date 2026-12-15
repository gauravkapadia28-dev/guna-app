package app.guna.tracker.analysis

import android.os.PowerManager
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers `analysis.run` from a script and moves a fake clock by each run's budget. */
private class ScriptedEngine(
    private val clock: FakeClock,
    private val backlogs: List<Int>,
    private val didWork: Boolean = true,
    private val byPriority: Boolean = true,
) : Engine {
    val budgets = mutableListOf<Long>()
    val priorities = mutableListOf<Int>()

    override suspend fun call(op: String, args: JsonObject): EngineResult {
        require(op == "analysis.run")
        val budget = args.getValue("budget_ms").jsonPrimitive.long
        priorities += args.getValue("max_priority").jsonPrimitive.int
        budgets += budget
        clock.now += budget
        val backlog = backlogs.getOrElse(budgets.size - 1) { backlogs.last() }
        val done = if (didWork) 1 else 0
        return parseResponse(
            """{"v":1,"id":"1","ok":true,"result":{"done":{"scored":$done},""" +
                """"backlog":{"recompute":0,"forecasts_due":0,"unscored":$backlog,"backtests":2,""" +
                (
                    if (byPriority) {
                        """"by_priority":{"1":0,"2":0,"3":$backlog,"4":0,"5":2}},"""
                    } else {
                        """"x":0},"""
                    }
                ) +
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

private fun phone(
    charging: Boolean = false,
    battery: Int? = 90,
    interactive: Boolean = false,
    thermal: Int = 0,
    headroom: Float? = null,
) = PhoneConditions(charging, battery, interactive, thermal, headroom)

class AnalysisLoopTest {
    private val today: LocalDate = LocalDate.of(2030, 1, 1)

    @Test
    fun loopsInSteps_untilTheBacklogIsEmpty() = runTest {
        val clock = FakeClock()
        val engine = ScriptedEngine(clock, listOf(30, 10, 0))
        val result = AnalysisLoop(engine) { clock.now }.run(3_000, 4)
        assertEquals(3, result.runs)
        assertEquals(listOf(500L, 500L, 500L), engine.budgets)
        assertEquals(listOf(4, 4, 4), engine.priorities)
        assertNull(result.error)
    }

    @Test
    fun stopsWhenTheTotalBudgetIsSpent() = runTest {
        val clock = FakeClock()
        val engine = ScriptedEngine(clock, listOf(99))
        val result = AnalysisLoop(engine) { clock.now }.run(1_200, 4)
        assertEquals(listOf(500L, 500L, 200L), engine.budgets)
        assertEquals(1_200L, result.elapsedMs)
    }

    @Test
    fun heavyBacklogCountsOnlyAtPriorityFive() = runTest {
        val clock = FakeClock()
        val light = ScriptedEngine(clock, listOf(0))
        AnalysisLoop(light) { clock.now }.run(3_000, 4)
        assertEquals(1, light.budgets.size)
        val heavy = ScriptedEngine(clock, listOf(0))
        AnalysisLoop(heavy) { clock.now }.run(1_000, 5)
        assertEquals(2, heavy.budgets.size) // the priority 5 backlog keeps it going
        assertEquals(listOf(5, 5), heavy.priorities)
    }

    @Test
    fun aRunThatCanMakeNoProgressEndsTheLoop() = runTest {
        val clock = FakeClock()
        val engine = ScriptedEngine(clock, listOf(0), didWork = false)
        val stuck = object : Engine by engine {}
        val result = AnalysisLoop(stuck) { clock.now }.run(3_000, 5)
        assertEquals(1, result.runs)
    }

    @Test
    fun anEngineErrorStopsTheLoop() = runTest {
        val failing = object : Engine {
            override suspend fun call(op: String, args: JsonObject) =
                EngineResult.Err("not_open", "engine.open has not been called")
        }
        val result = AnalysisLoop(failing) { 0L }.run(3_000, 2)
        assertEquals(0, result.runs)
        assertEquals("not_open: engine.open has not been called", result.error)
    }

    @Test
    fun allowanceTable() {
        assertEquals(180_000L, offChargerAllowanceMs(phone(battery = 85), 5))
        assertEquals(60_000L, offChargerAllowanceMs(phone(battery = 60, interactive = true), 5))
        assertEquals(60_000L, offChargerAllowanceMs(phone(battery = 40), 5))
        assertEquals(0L, offChargerAllowanceMs(phone(battery = 25), 5))
        assertEquals(0L, offChargerAllowanceMs(phone(battery = null), 5))
        assertEquals(0L, offChargerAllowanceMs(phone(battery = 85), 0))
        assertEquals(0L, offChargerAllowanceMs(phone(battery = 85, thermal = 3), 5))
        assertTrue(offChargerAllowanceMs(phone(battery = 100), 5) <= OFF_CHARGER_MAX_MS)
    }

    @Test
    fun hotByStatusOrHeadroom() {
        assertTrue(hot(phone(thermal = 3)))
        assertTrue(hot(phone(thermal = 4)))
        assertTrue(hot(phone(thermal = PowerManager.THERMAL_STATUS_MODERATE)))
        assertTrue(hot(phone(headroom = 0.85f)))
        assertTrue(!hot(phone(headroom = 0.84f)))
        assertTrue(!hot(phone(headroom = Float.NaN)))
        assertTrue(!hot(phone(headroom = null)))
    }

    @Test
    fun hotPhoneRunsOnlyPriorityOneAndTwoWork() = runTest {
        val clock = FakeClock()
        val engine = ScriptedEngine(clock, listOf(99))
        runAnalysis(engine, AnalysisMode.NIGHTLY, phone(charging = true, thermal = 3), today,
            OffChargerCap(MemoryDailyMs())) { clock.now }
        assertTrue(engine.priorities.isNotEmpty())
        assertTrue(engine.priorities.all { it == 2 })
        val cool = ScriptedEngine(clock, listOf(0))
        runAnalysis(cool, AnalysisMode.OPEN, phone(charging = false, headroom = 0.9f), today,
            OffChargerCap(MemoryDailyMs())) { clock.now }
        assertTrue(cool.priorities.all { it == 2 })
    }

    @Test
    fun offTheChargerPriorityOneAndTwoRunEvenWithTheAllowanceSpent() = runTest {
        val clock = FakeClock()
        val store = MemoryDailyMs()
        store.set(today, 1_000_000L)
        val engine = ScriptedEngine(clock, listOf(99))
        val result = runAnalysis(engine, AnalysisMode.OPEN, phone(), today, OffChargerCap(store)) {
            clock.now
        }
        assertTrue(engine.priorities.isNotEmpty())
        assertTrue(engine.priorities.all { it == 2 })
        assertEquals(1_000_000L, store.get(today)) // priorities 1 and 2 are not counted
        assertNull(result.error)
    }

    @Test
    fun offTheChargerPriorityThreeAndFourUseTheAllowanceAndRecordIt() = runTest {
        val clock = FakeClock()
        val store = MemoryDailyMs()
        val engine = ScriptedEngine(clock, listOf(99))
        // 85%, screen off: 180 s. The OPEN trigger only has 3 s in total.
        val first = runAnalysis(engine, AnalysisMode.PERIODIC, phone(battery = 85), today,
            OffChargerCap(store)) { clock.now }
        assertTrue(engine.priorities.contains(4))
        assertTrue(!engine.priorities.contains(5))
        assertEquals(30_000L, first.elapsedMs)
        assertTrue(store.get(today) > 0L)
        assertTrue(store.get(today) <= 180_000L)
    }

    @Test
    fun anUnknownPriorityThreeAndFourBacklogIsNotReadAsNone() = runTest {
        val clock = FakeClock()
        val store = MemoryDailyMs()
        val engine = ScriptedEngine(clock, listOf(0), byPriority = false)
        runAnalysis(engine, AnalysisMode.PERIODIC, phone(battery = 85), today,
            OffChargerCap(store)) { clock.now }
        assertTrue(engine.priorities.contains(4))
        assertTrue(store.get(today) > 0L)
    }

    @Test
    fun theGrantedOffChargerBudgetIsReportedAfterTheCap() = runTest {
        suspend fun grant(usedToday: Long): LoopResult {
            val clock = FakeClock()
            val store = MemoryDailyMs().apply { days[today] = usedToday }
            // 85%, screen off: a 180 s allowance; PERIODIC has 30 s in all.
            return runAnalysis(ScriptedEngine(clock, listOf(99)), AnalysisMode.PERIODIC,
                phone(battery = 85), today, OffChargerCap(store)) { clock.now }
        }
        val open = grant(0)  // the trigger's own total is the limit
        assertEquals(30_000L, open.budgetMs)
        assertTrue(open.reason!!.endsWith(": 29 s"))
        val capped = grant(170_000)  // 10 s left of today's allowance
        assertEquals(10_500L, capped.budgetMs)
        assertTrue(capped.reason!!.endsWith(": 10 s"))
        val spent = grant(180_000)  // nothing left: priorities 1-2 only
        assertEquals(500L, spent.budgetMs)
        assertTrue(spent.reason!!.endsWith(": 0 s"))
    }

    @Test
    fun noPriorityThreeAndFourWhenTheBatteryIsLow() = runTest {
        val clock = FakeClock()
        val engine = ScriptedEngine(clock, listOf(99))
        runAnalysis(engine, AnalysisMode.PERIODIC, phone(battery = 25), today,
            OffChargerCap(MemoryDailyMs())) { clock.now }
        assertTrue(engine.priorities.all { it == 2 })
    }

    @Test
    fun onTheChargerTheAllowanceDoesNotApplyAndNightlyIsHeavy() = runTest {
        val clock = FakeClock()
        val store = MemoryDailyMs()
        val engine = ScriptedEngine(clock, listOf(99))
        val result = runAnalysis(engine, AnalysisMode.OPEN, phone(charging = true, battery = 10), today,
            OffChargerCap(store)) { clock.now }
        assertEquals(3_000L, result.elapsedMs)
        assertEquals(0L, store.get(today))
        assertTrue(!engine.priorities.contains(5))
        val night = ScriptedEngine(clock, listOf(99))
        runAnalysis(night, AnalysisMode.NIGHTLY, phone(charging = true), today, OffChargerCap(store)) {
            clock.now
        }
        assertTrue(night.priorities.contains(5))
    }

    @Test
    fun heavyWorkNeverRunsOffTheCharger() = runTest {
        val clock = FakeClock()
        val engine = ScriptedEngine(clock, listOf(99))
        runAnalysis(engine, AnalysisMode.NIGHTLY, phone(battery = 100), today,
            OffChargerCap(MemoryDailyMs())) { clock.now }
        assertTrue(engine.priorities.none { it == 5 })
    }

    @Test
    fun workNamesAreUnique() {
        assertEquals(ANALYSIS_WORK_NAMES.size, ANALYSIS_WORK_NAMES.toSet().size)
        assertTrue(ANALYSIS_WORK_NAMES.none { it == "collector" })
    }

    @Test
    fun chargingWorkNameIsRegistered() {
        assertTrue(ANALYSIS_WORK_NAMES.contains("analysis-charging"))
        assertTrue(ANALYSIS_WORK_NAMES.contains(WORK_ANALYSIS_CHARGING))
    }

    @Test
    fun chargingFallbackNeeds36HoursWithoutANightlyRun() {
        val now = 1_000_000_000_000L
        val hour = 60L * 60 * 1000
        assertFalse(needsChargingFallback(now - 35 * hour, now))
        assertTrue(needsChargingFallback(now - 36 * hour, now))
        assertTrue(needsChargingFallback(null, now))
    }

    @Test
    fun chargingFallbackIsEnqueuedAfterHeavyBacklog() {
        val now = 1_000_000_000_000L
        val heavy = RunReport(
            done = emptyMap(),
            backlog = emptyMap(),
            elapsedMs = 0,
            stoppedByBudget = false,
            byPriority = mapOf(5 to 1L),
        )
        assertTrue(shouldEnqueueChargingFallback(now, now, heavy))
        assertFalse(
            shouldEnqueueChargingFallback(now, now, heavy.copy(byPriority = mapOf(5 to 0L))),
        )
        assertTrue(
            shouldEnqueueChargingFallback(null, now, heavy.copy(byPriority = emptyMap())),
        )
    }

    @Test
    fun aRecentFallbackRunStopsTheChainWhenNoHeavyWorkIsLeft() {
        val now = 1_000_000_000_000L
        val hour = 60L * 60 * 1000
        val done = RunReport(
            done = emptyMap(),
            backlog = emptyMap(),
            elapsedMs = 0,
            stoppedByBudget = false,
            byPriority = mapOf(5 to 0L),
        )
        val staleNightly = now - 48 * hour
        // A charging-fallback run just completed and left no heavy work: no new job.
        assertFalse(shouldEnqueueChargingFallback(lastHeavyRun(staleNightly, now), now, done))
        // The same, with heavy work still left: the chain continues.
        val left = done.copy(byPriority = mapOf(5 to 3L))
        assertTrue(shouldEnqueueChargingFallback(lastHeavyRun(staleNightly, now), now, left))
        // Neither has run for 36 hours: enqueue.
        assertTrue(shouldEnqueueChargingFallback(lastHeavyRun(staleNightly, null), now, done))
        assertEquals(null, lastHeavyRun(null, null))
    }

    @Test
    fun chargingModeAppliesTheThermalGuard() = runTest {
        val clock = FakeClock()
        val engine = ScriptedEngine(clock, listOf(99))
        runAnalysis(
            engine,
            AnalysisMode.CHARGING,
            phone(charging = true, thermal = 3),
            today,
            OffChargerCap(MemoryDailyMs()),
        ) { clock.now }
        assertTrue(engine.priorities.isNotEmpty())
        assertTrue(engine.priorities.all { it == 2 })
    }

    @Test
    fun lastCompletedKeysArePerTrigger() {
        assertEquals("last_completed_open", lastCompletedKey(AnalysisMode.OPEN))
        assertEquals("last_completed_charging", lastCompletedKey(AnalysisMode.CHARGING))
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

    @Test
    fun byPriorityBacklogIsParsed() {
        val json = """{"done":{},"backlog":{"recompute":1,"forecasts_due":0,"unscored":3,"backtests":0,""" +
            """"by_priority":{"1":1,"2":0,"3":3,"4":2,"5":0}},""" +
            """"elapsed_ms":412,"stopped_by_budget":true}"""
        val report = parseRunReport(kotlinx.serialization.json.Json.parseToJsonElement(json))
        assertEquals(5L, report?.backlog34())
        assertEquals(1L, report?.remaining(2))
        assertEquals(6L, report?.remaining(4))
    }
}
