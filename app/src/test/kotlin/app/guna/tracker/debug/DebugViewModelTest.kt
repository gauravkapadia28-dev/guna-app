package app.guna.tracker.debug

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
}
