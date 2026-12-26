package app.guna.tracker.hypothesis

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HypothesisViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun compareCallsEngineOnlyOnRequestAndParsesInsufficientGate() {
        val engine = EngineFake(
            mapOf(
                "habits.list" to Fixtures.ok(
                    """{"habits":[{"habit_id":"h1","label":"Walk","measure_id":null,"status":"active",
                        "cadence":"daily","target_per_week":null,"skip_reserves_per_week":0,
                        "cue":null,"first_action":null,"obstacle_plan":null,"summary":null}],
                      "active_count":1,"soft_cap":12,"over_soft_cap":false}""",
                ),
                "hypothesis.compare" to Fixtures.ok(
                    """{"trigger_measure_id":"habit:h1","outcome_kind":"mood_moment","outcome_field":"mood",
                        "lag_days":1,"min_paired_days":15,"n_with":4,"n_without":5,
                        "scale_min":-3.0,"scale_max":3.0,"status":"insufficient_data",
                        "median_diff":null,"higher_of_10":null,"summary":"Needs at least 15 paired days",
                        "points":[]}""",
                ),
            ),
        )
        val model = HypothesisViewModel(engine)
        model.refresh()
        assertEquals(0, engine.calls.count { it.first == "hypothesis.compare" })

        model.setLagDays(1)
        model.compare()
        val args = engine.calls.first { it.first == "hypothesis.compare" }.second
        assertEquals(JsonPrimitive(1), args["lag_days"])
        val res = model.state.value.result!!
        assertEquals("insufficient_data", res.status)
        assertNull(res.medianDiff)
        assertEquals(-3.0, res.scaleMin, 0.001)
        assertEquals(3.0, res.scaleMax, 0.001)
    }
}
