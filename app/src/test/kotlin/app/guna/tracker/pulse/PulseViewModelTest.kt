package app.guna.tracker.pulse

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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PulseViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val payload = Fixtures.ok(
        """{"window_days":14,"span_days":28,"dates":["2026-01-01","2026-01-02"],
            "series":{
              "sleep_hours":[{"date":"2026-01-01","value":7.2,"excluded":false,"exclude_reason":null,"median":7.2,"q25":7.2,"q75":7.2,"baseline_n":1},
                             {"date":"2026-01-02","value":null,"excluded":false,"exclude_reason":null,"median":7.2,"q25":7.2,"q75":7.2,"baseline_n":1}],
              "night_hr_low":[],"spo2_percent":[],"hrv_rmssd":[],"skin_temp_delta":[]},
            "felt":[{"date":"2026-01-01","sleep_quality":4,"awakenings":1,"mood":1,"energy":2}],
            "notes":{"skin_temp":"Delta vs 14d","spo2":"Trend only","mapping":"Separate"},
            "input_report":{}}""",
    )

    @Test
    fun parsesHollowGapAndSendsArtifactFlagWithoutDeleting() {
        val engine = EngineFake(
            mapOf(
                "baselines.series" to payload,
                "biometric_flags.set" to Fixtures.ok("""{"date":"2026-01-01","excluded":true,"reason":"travel"}"""),
            ),
        )
        val model = PulseViewModel(engine)
        model.refresh()
        val data = model.state.value.data!!
        assertEquals(7.2, data.sleepHours[0].value!!, 0.001)
        assertNull(data.sleepHours[1].value)
        assertTrue(data.mappingNote.contains("Separate"))

        model.setFlag("2026-01-01", excluded = true, reason = "travel")
        val call = engine.calls.first { it.first == "biometric_flags.set" }.second
        assertEquals(JsonPrimitive("travel"), call["reason"])
        assertEquals(JsonPrimitive(true), call["excluded"])
    }
}
