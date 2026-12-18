package app.guna.tracker.habits

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HabitsViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun parseSafeMeasuresExcludesG2AndG3() {
        val raw = Json.parseToJsonElement(
            """{"measures":[
                {"id":"m0","english":"Walk","gate":"G0"},
                {"id":"m1","english":"Warm tea","gate":"G1"},
                {"id":"m2","english":"Gated G2","gate":"G2"},
                {"id":"m3","english":"Gated G3","gate":"G3"}
            ]}""",
        )
        val safe = parseSafeMeasures(raw)
        assertEquals(listOf("m0", "m1"), safe.map { it.id })
    }

    @Test
    fun archiveCallsHabitsArchiveAndNeverDeletes() {
        val listPayload = Fixtures.ok(
            """{"habits":[{"habit_id":"h1","label":"Morning walk","measure_id":null,"status":"active",
                "cadence":"per_week","target_per_week":4,"skip_reserves_per_week":1,
                "cue":null,"first_action":null,"obstacle_plan":null,
                "summary":{"days":28,"done":12,"not_done":2,"skipped":1,"unknown":13,
                  "week_done":3,"week_target":4,"reserve_skips_used_this_week":1,
                  "reserve_skips_total":1,"today_status":"done","daily_states":[]}}],
              "active_count":1,"soft_cap":12,"over_soft_cap":false}""",
        )
        val engine = EngineFake(
            mapOf(
                "measures.list" to Fixtures.ok("""{"measures":[]}"""),
                "habits.list" to listPayload,
                "habits.archive" to Fixtures.ok("""{"habit_id":"h1","status":"archived"}"""),
            ),
        )
        val model = HabitsViewModel(engine)
        model.refresh()
        assertEquals("3 of 4 this week · 12 of 28 days", habitCountText(model.state.value.habits.single()))
        assertFalse(model.state.value.overSoftCap)

        model.archive("h1")
        val call = engine.calls.first { it.first == "habits.archive" }.second
        assertEquals(JsonPrimitive("h1"), call["habit_id"])
        assertTrue(model.state.value.message?.contains("History is kept") == true)
    }
}
