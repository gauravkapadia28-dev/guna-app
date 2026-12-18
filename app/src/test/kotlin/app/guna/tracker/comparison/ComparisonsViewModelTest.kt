package app.guna.tracker.comparison

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.string
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private fun ok(result: String) = """{"v":1,"id":"1","ok":true,"result":$result}"""

private fun error(code: String, message: String) =
    """{"v":1,"id":"1","ok":false,"error":{"code":"$code","message":"$message"}}"""

private const val MEASURES =
    """{"measures":[{"id":"measure-a","english":"A measure","gate":"G0"},""" +
        """{"id":"measure-b","english":"B measure","gate":"G0"}]}"""

private const val LIST =
    """{"comparisons":[""" +
        """{"comparison_id":"c1","version":1,"status":"active","spec":{"arms":["measure-a","measure-b"],"unit":{"type":"day"}}},""" +
        """{"comparison_id":"c2","version":1,"status":"stopped","spec":{"arms":["measure-a","none"],"unit":{"type":"block","days":3}}}""" +
        """]}"""

private const val GET =
    """{"comparison_id":"c1","version":1,"status":"active","spec":{"arms":["measure-a","measure-b"],"unit":{"type":"day"}},"units":[]}"""

private const val RESULT =
    """{"result":{"arms":["measure-a","measure-b"],"reference":"measure-b","units_elapsed":6,"units_planned":10,"interim":true,"stopped_early":false,"outcomes":[""" +
        """{"outcome":{"kind":"mood_moment","field":"energy","better":"higher"},"role":"primary","exploratory":false,"itt":[""" +
        """{"arm":"measure-a","reference":"measure-b","diff":0.6,"ci80":[0.1,1.1],"n_by_arm":{"measure-a":3,"measure-b":3}},""" +
        """{"arm":"measure-b","reference":"none","diff":-0.2,"ci80":[-0.5,0.1],"n_by_arm":{"measure-b":3,"none":3}}""" +
        """],"n_unknown":2,"observations":[""" +
        """{"unit_index":0,"arm":"measure-a","outcome":2.0,"adherence":"followed","low_coverage":false},""" +
        """{"unit_index":1,"arm":"measure-b","outcome":null,"adherence":"unknown","low_coverage":false}]}]},""" +
        """"plain_words":["On days with A, your energy was a little higher. This is not certain."]}"""

@OptIn(ExperimentalCoroutinesApi::class)
class ComparisonsViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun listShowsAnActiveAndAStoppedComparison() {
        val engine = EngineFake(
            mapOf(
                "measures.list" to ok(MEASURES),
                "comparison.list" to ok(LIST),
                "comparison.today" to ok(
                    """{"unit":{"arm":"measure-a","withheld":null,"unit_index":0,"start":"s","end":"e"}}""",
                ),
            ),
        )
        val model = ComparisonsViewModel(engine) { true }

        model.refresh()

        val shown = model.state.value as ComparisonsState.Shown
        assertEquals(2, shown.rows.size)
        assertEquals("A measure vs B measure", shown.rows[0].armsText)
        assertEquals("day", shown.rows[0].unitText)
        assertEquals("Today: A measure", shown.rows[0].todayText)
        assertEquals("block of 3 days", shown.rows[1].unitText)
        assertNull(shown.rows[1].todayText)
        val asked = engine.calls.filter { it.first == "comparison.today" }
            .map { it.second.string("comparison_id") }
        assertEquals(listOf("c1"), asked)
    }

    @Test
    fun todayWordsShowsTheArmName() {
        val answer = Json.parseToJsonElement("""{"unit":{"arm":"measure-a","withheld":null}}""")
        assertEquals("Today: A measure", todayWords(answer, mapOf("measure-a" to "A measure")))
    }

    @Test
    fun todayWordsFallsBackToTheId() {
        val answer = Json.parseToJsonElement("""{"unit":{"arm":"measure-z","withheld":null}}""")
        assertEquals("Today: measure-z", todayWords(answer, emptyMap()))
    }

    @Test
    fun todayWordsForAWithheldArm() {
        val answer = Json.parseToJsonElement("""{"unit":{"arm":null,"withheld":"gate"}}""")
        assertEquals(
            "Today: paused, this measure is no longer offered freely",
            todayWords(answer, emptyMap()),
        )
    }

    @Test
    fun todayWordsWhenThereIsNoUnit() {
        assertEquals("No unit today", todayWords(Json.parseToJsonElement("""{"unit":null}"""), emptyMap()))
    }

    @Test
    fun aListErrorShowsItsMessage() {
        val engine = EngineFake(
            mapOf(
                "measures.list" to ok(MEASURES),
                "comparison.list" to error("internal", "boom"),
            ),
        )
        val model = ComparisonsViewModel(engine) { true }

        model.refresh()

        assertEquals(ComparisonsState.Failed("Comparisons aren't available: boom"), model.state.value)
    }

    @Test
    fun detailShowsTheResultWithTwoOutcomesAndInterim() {
        val engine = EngineFake(
            mapOf(
                "measures.list" to ok(MEASURES),
                "comparison.get" to ok(GET),
                "comparison.result" to ok(RESULT),
            ),
        )
        val model = ComparisonDetailViewModel(engine, "c1") { true }

        model.refresh()

        val detail = (model.state.value as ComparisonDetailState.Shown).detail
        assertTrue(detail.active)
        assertEquals("Comparing A measure vs B measure, one day at a time.", detail.specText)
        assertEquals("6 of 10 units done", detail.scheduleText)
        assertEquals(
            listOf("On days with A, your energy was a little higher. This is not certain."),
            detail.plainWords,
        )
        assertEquals(2, detail.outcomeLines.size)
        assertTrue(detail.outcomeLines[0].contains("diff 0.6 (80% 0.1 to 1.1)"))
        assertTrue(detail.outcomeLines[0].contains("n measure-a=3, measure-b=3"))
        assertTrue(detail.outcomeLines[0].endsWith("interim"))
        assertEquals("2 units with no outcome logged", detail.unknownText)
        assertEquals(1, detail.outcomePoints.size)
        assertEquals(2, detail.outcomePoints[0].points.size)
        assertEquals(2.0, detail.outcomePoints[0].points[0].outcome!!, 0.001)
        assertNull(detail.outcomePoints[0].points[1].outcome)
    }

    @Test
    fun stopSendsTheComparisonId() {
        val engine = EngineFake(
            mapOf(
                "measures.list" to ok(MEASURES),
                "comparison.get" to ok(GET),
                "comparison.result" to ok(RESULT),
                "comparison.stop" to ok("""{"comparison_id":"c1","version":2}"""),
            ),
        )
        val model = ComparisonDetailViewModel(engine, "c1") { true }
        model.refresh()

        model.stop()

        val (_, args) = engine.calls.last { it.first == "comparison.stop" }
        assertEquals("c1", args.string("comparison_id"))
        assertNull(model.message.value)
    }

    @Test
    fun addBlocksSendsTheCount() {
        val engine = EngineFake(
            mapOf(
                "measures.list" to ok(MEASURES),
                "comparison.get" to ok(GET),
                "comparison.result" to ok(RESULT),
                "comparison.extend" to ok("""{"comparison_id":"c1","version":2}"""),
            ),
        )
        val model = ComparisonDetailViewModel(engine, "c1") { true }
        model.refresh()

        model.extend(3)

        val (_, args) = engine.calls.last { it.first == "comparison.extend" }
        assertEquals("c1", args.string("comparison_id"))
        assertEquals(3, (args["extra_blocks"] as? JsonPrimitive)?.intOrNull)
    }

    @Test
    fun aResultErrorShowsItsMessage() {
        val engine = EngineFake(
            mapOf(
                "measures.list" to ok(MEASURES),
                "comparison.get" to ok(GET),
                "comparison.result" to error("not_found", "no such comparison"),
            ),
        )
        val model = ComparisonDetailViewModel(engine, "c1") { true }

        model.refresh()

        assertEquals(
            ComparisonDetailState.Failed("The result isn't available: no such comparison"),
            model.state.value,
        )
    }

    @Test
    fun aRefusedActionShowsTheEngineMessage() {
        val engine = EngineFake(
            mapOf(
                "measures.list" to ok(MEASURES),
                "comparison.get" to ok(GET),
                "comparison.result" to ok(RESULT),
                "comparison.stop" to error("conflict", "the comparison is already stopped"),
            ),
        )
        val model = ComparisonDetailViewModel(engine, "c1") { true }
        model.refresh()

        model.stop()

        assertEquals("the comparison is already stopped", model.message.value)
    }

    @Test
    fun ourOwnWordsNeverCallAnEffectProven() {
        val engine = EngineFake(
            mapOf(
                "measures.list" to ok(MEASURES),
                "comparison.get" to ok(GET),
                "comparison.result" to ok(RESULT),
            ),
        )
        val model = ComparisonDetailViewModel(engine, "c1") { true }
        model.refresh()
        val detail = (model.state.value as ComparisonDetailState.Shown).detail
        val strings = listOf(detail.specText, detail.scheduleText) + detail.outcomeLines +
            listOfNotNull(detail.unknownText, NO_COMPARISONS)
        for (text in strings) {
            assertFalse(text, text.contains("proven", ignoreCase = true))
            assertFalse(text, text.contains("established", ignoreCase = true))
        }
    }
}