package app.guna.tracker.debug

import android.os.PowerManager
import app.guna.tracker.analysis.AnalysisMode
import app.guna.tracker.analysis.PhoneConditions
import app.guna.tracker.analysis.TriggerRun
import app.guna.tracker.analysis.backlogByPriorityLine
import app.guna.tracker.analysis.budgetReason
import app.guna.tracker.analysis.relativeTime
import app.guna.tracker.analysis.triggerLine
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineInfo
import app.guna.tracker.engine.StartupState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DebugViewModelTest {
    private val info = EngineInfo("0.1.0", "3.13.1", null)

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun entry(kind: String, start: String, tz: String = "UTC") =
        """{"kind":"$kind","source":"manual","occurred":{"start":"$start","tz":"$tz"}}"""

    private fun answer(vararg entries: String) =
        """{"v":1,"id":"1","ok":true,"result":{"entries":[${entries.joinToString(",")}]}}"""

    @Test
    fun listsEntriesNewestFirstInTheirOwnZone() {
        val fake = EngineFake(
            mapOf(
                "store.current" to answer(
                    entry("bowel", "2026-01-02T08:10:00.000000Z"),
                    entry("mood", "2026-01-03T09:00:00.000000Z", "Asia/Tokyo"),
                ),
            ),
        )
        val model = DebugViewModel(fake) { StartupState.Ready(info) }

        val expected = listOf(
            EntryRow("mood", "2026-01-03 18:00", "manual"),
            EntryRow("bowel", "2026-01-02 08:10", "manual"),
        )
        assertEquals(DebugState.Ready(info, expected), model.state.value)
    }

    @Test
    fun aFailedStartBlocksAndCallsNothing() {
        val fake = EngineFake(emptyMap())
        val model = DebugViewModel(fake) { StartupState.Failed("wrong version") }

        assertEquals(DebugState.Blocked("wrong version"), model.state.value)
        assertEquals(0, fake.calls.size)
    }

    @Test
    fun aStoreErrorStillShowsTheVersions() {
        val error = """{"v":1,"id":"1","ok":false,"error":{"code":"internal","message":"m","detail":null}}"""
        val model = DebugViewModel(EngineFake(mapOf("store.current" to error))) { StartupState.Ready(info) }

        assertEquals(DebugState.Ready(info, emptyList(), "internal: m"), model.state.value)
    }

    @Test
    fun keepsOnlyTheLatestFifty() {
        val entries = (0 until 60).map { entry("k$it", "2026-01-01T00:%02d:00Z".format(it)) }
        val result = Json.parseToJsonElement("""{"entries":[${entries.joinToString(",")}]}""")

        val rows = latestEntries(result)!!
        assertEquals(MAX_ENTRIES, rows.size)
        assertEquals("k59", rows.first().kind)
        assertEquals("k10", rows.last().kind)
    }

    @Test
    fun showsTheLastAnalysisBacklog() {
        val fake = EngineFake(mapOf("store.current" to answer()))
        val report = """{"done":{},"backlog":{"recompute":0,"forecasts_due":0,"unscored":2,"backtests":0},""" +
            """"elapsed_ms":300,"stopped_by_budget":false}"""
        val model = DebugViewModel(fake, { report }) { StartupState.Ready(info) }

        val ready = model.state.value as DebugState.Ready
        assertEquals(
            "Backlog: recompute 0, forecasts due 0, unscored 2, backtests 0 (last run 300 ms)",
            ready.analysis,
        )
    }

    @Test
    fun budgetReasonNamesConditionsAndAllowance() {
        val cool = PhoneConditions(
            charging = false,
            batteryPercent = 64,
            interactive = false,
            thermalStatus = PowerManager.THERMAL_STATUS_NONE,
            thermalHeadroom = null,
        )
        assertEquals(
            "battery 64%, screen off, thermal none: 180 s",
            budgetReason(cool, 180_000L),
        )
        assertEquals(
            "battery 64%, screen on, thermal none: 60 s",
            budgetReason(cool.copy(interactive = true), 60_000L),
        )
        assertEquals(
            "battery unknown, screen off, thermal none: 0 s",
            budgetReason(cool.copy(batteryPercent = null), 0L),
        )
        assertEquals("charging", budgetReason(cool.copy(charging = true), 600_000L))
        assertEquals(
            "thermal moderate: priorities 1–2 only",
            budgetReason(cool.copy(thermalStatus = PowerManager.THERMAL_STATUS_MODERATE), 180_000L),
        )
        assertEquals(
            "thermal headroom 0.90: priorities 1–2 only",
            budgetReason(cool.copy(thermalHeadroom = 0.90f), 180_000L),
        )
    }

    @Test
    fun triggerLineShowsStoredRunAndUnknowns() {
        val now = 1_000_000_000_000L
        val hour = 60L * 60 * 1000
        assertEquals(
            "Nightly: 2 h ago, 600 s (charging)",
            triggerLine(TriggerRun(AnalysisMode.NIGHTLY, now - 2 * hour, 600_000L, "charging"), now),
        )
        assertEquals(
            "Nightly: never, unknown (unknown)",
            triggerLine(TriggerRun(AnalysisMode.NIGHTLY, null, null, null), now),
        )
        assertEquals("5 m ago", relativeTime(now - 5 * 60_000, now))
    }

    @Test
    fun showsBacklogByPriorityAndTriggerLines() {
        val fake = EngineFake(mapOf("store.current" to answer()))
        val report = """{"done":{},"backlog":{"recompute":1,"forecasts_due":0,"unscored":3,"backtests":0,""" +
            """"by_priority":{"1":1,"2":0,"3":3,"4":2,"5":0}},""" +
            """"elapsed_ms":412,"stopped_by_budget":true}"""
        val now = 1_000_000_000_000L
        val hour = 60L * 60 * 1000
        val runs = listOf(
            TriggerRun(AnalysisMode.NIGHTLY, now - 2 * hour, 600_000L, "charging"),
            TriggerRun(AnalysisMode.PERIODIC, null, null, null),
        )
        val model = DebugViewModel(
            fake,
            lastAnalysis = { report },
            triggerRuns = { runs },
            now = { now },
        ) { StartupState.Ready(info) }

        val ready = model.state.value as DebugState.Ready
        assertEquals(
            "Backlog by priority: p1 1, p2 0, p3 3, p4 2, p5 0",
            ready.backlogByPriority,
        )
        assertEquals(
            listOf(
                "Nightly: 2 h ago, 600 s (charging)",
                "Periodic: never, unknown (unknown)",
            ),
            ready.triggers,
        )
    }

    @Test
    fun backlogByPriorityIsUnknownWhenTheReportHasNone() {
        val report = """{"done":{},"backlog":{"recompute":0},"elapsed_ms":1,"stopped_by_budget":false}"""
        assertEquals("Backlog by priority: unknown", backlogByPriorityLine(report))
        assertEquals(null, backlogByPriorityLine("not json"))
    }
}
