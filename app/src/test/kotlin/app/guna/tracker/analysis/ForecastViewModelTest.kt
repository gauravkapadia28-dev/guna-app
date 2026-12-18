package app.guna.tracker.analysis

import app.guna.tracker.engine.EngineFake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForecastViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val mixtureMood = """{"target":"mood.next_day","origin":"o","window_start":"s","window_end":"e",
        "distribution":{"type":"mixture","components":[{"w":0.5,"mu":0,"sigma":1},{"w":0.5,"mu":2,"sigma":1}]},
        "input_report":{"basis":"data"}}"""

    private val sleep = """{"target":"sleep_hours.night","origin":"o","window_start":"s","window_end":"e",
        "distribution":{"type":"gaussian","mu":7.5,"sigma":1},"input_report":{"basis":"data"}}"""

    private val vata = """{"target":"signs.vata.next_day","origin":"o","window_start":"s","window_end":"e",
        "distribution":{"type":"gaussian","mu":0.2,"sigma":1},"input_report":{"basis":"data"}}"""

    private val phase = """{"target":"phase.next_day","origin":"o","window_start":"s","window_end":"e",
        "distribution":{"type":"categorical","probs":{"-4":0.0,"-1":0.0,"0":0.2,"1":0.4,"2":0.4}},
        "input_report":{"basis":"data"}}"""

    private fun answer(vararg forecasts: String) =
        """{"v":1,"id":"1","ok":true,"result":{"forecasts":[${forecasts.joinToString(",")}]}}"""

    private fun lines(vararg forecasts: String) =
        forecastLines(Json.parseToJsonElement("""{"forecasts":[${forecasts.joinToString(",")}]}"""))

    @Test
    fun mixtureMoodGivesMeanAndClippedBand() {
        assertEquals(listOf("Mood tomorrow: about 1.0 (likely -0.8 to 2.8)"), lines(mixtureMood))
    }

    @Test
    fun gaussianSleepHours() {
        assertEquals(listOf("Sleep tonight, hours: about 7.5 (likely 6.2 to 8.8)"), lines(sleep))
    }

    @Test
    fun signBandIsClippedAtZero() {
        assertEquals(listOf("Vāta signs tomorrow: about 0.2 (likely 0.0 to 1.5)"), lines(vata))
    }

    @Test
    fun phaseShowsTheMostLikelyLabelAndTiesGoLower() {
        assertEquals(listOf("Phase tomorrow: most likely +1 (about 4 of 10, 40%)"), lines(phase))
    }

    @Test
    fun defaultsBasisAddsTheSuffix() {
        val prior = mixtureMood.replace(""""basis":"data"""", """"basis":"prior"""")
        assertEquals(
            listOf("Mood tomorrow: about 1.0 (likely -0.8 to 2.8) · from defaults, not your data yet"),
            lines(prior),
        )
    }

    @Test
    fun noForecastsShowsTheWaitingLine() {
        assertEquals(listOf(NO_FORECAST_LINE), forecastLines(Json.parseToJsonElement("""{"forecasts":[]}""")))
    }

    @Test
    fun linesFollowTheTableOrderWhateverTheAnswerOrder() {
        val out = lines(phase, sleep, mixtureMood)
        assertEquals(
            listOf(
                "Mood tomorrow: about 1.0 (likely -0.8 to 2.8)",
                "Phase tomorrow: most likely +1 (about 4 of 10, 40%)",
                "Sleep tonight, hours: about 7.5 (likely 6.2 to 8.8)",
            ),
            out,
        )
    }

    @Test
    fun unknownTargetComesLastUnderItsOwnId() {
        val unknown = """{"target":"custom.thing","origin":"o","window_start":"s","window_end":"e",
            "distribution":{"type":"gaussian","mu":2,"sigma":0},"input_report":{"basis":"data"}}"""
        assertEquals(
            listOf(
                "Mood tomorrow: about 1.0 (likely -0.8 to 2.8)",
                "custom.thing: about 2.0 (likely 2.0 to 2.0)",
            ),
            lines(unknown, mixtureMood),
        )
    }

    @Test
    fun viewModelShowsTheLinesWhenTheEngineAnswers() {
        val engine = EngineFake(mapOf("analysis.forecast_today" to answer(sleep)))
        val model = ForecastViewModel(engine) { true }

        model.refresh()

        assertEquals(listOf("Sleep tonight, hours: about 7.5 (likely 6.2 to 8.8)"), model.state.value)
    }

    @Test
    fun anEngineErrorShowsNothing() {
        val error = """{"v":1,"id":"1","ok":false,"error":{"code":"internal","message":"x"}}"""
        val model = ForecastViewModel(EngineFake(mapOf("analysis.forecast_today" to error))) { true }

        model.refresh()

        assertTrue(model.state.value.isEmpty())
    }

    @Test
    fun asksNothingBeforeTheEngineIsReady() {
        val fake = EngineFake(mapOf("analysis.forecast_today" to answer()))

        ForecastViewModel(fake) { false }.refresh()

        assertTrue(fake.calls.isEmpty())
    }
}
