package app.guna.tracker.hunch

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineInfo
import app.guna.tracker.engine.StartupState
import app.guna.tracker.entry.DetailState
import app.guna.tracker.entry.DetailViewModel
import app.guna.tracker.entry.Fixtures
import app.guna.tracker.entry.HomeState
import app.guna.tracker.entry.HomeViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

private const val RESULTS =
    """{"hunches":[""" +
        """{"entry_id":"h1","target":"phase_turn_down","confidence":70,"check_by":"2026-01-04","status":"scored","outcome":"happened","outcome_at":"2026-01-03T09:00:00Z","version":1,"brier":0.09,"log":-0.36,"climatology":0.4,"ensemble":null},""" +
        """{"entry_id":"h2","target":"phase_turn_up","confidence":30,"check_by":"2026-01-20","status":"pending","outcome":null,"outcome_at":null,"version":1,"brier":null,"log":null,"climatology":null,"ensemble":null},""" +
        """{"entry_id":"h3","target":"phase_turn_down","confidence":55,"check_by":"2026-01-02","status":"unknown","outcome":null,"outcome_at":null,"version":1,"brier":null,"log":null,"climatology":null,"ensemble":null},""" +
        """{"entry_id":"h4","target":"other_sign","confidence":90,"check_by":"2026-01-03","status":"awaiting_outcome","outcome":null,"outcome_at":null,"version":1,"brier":null,"log":null,"climatology":null,"ensemble":null}""" +
        """],"last_10":{"n":1,"brier":0.09,"climatology":{"n":1,"brier":0.16,"him_on_same":0.09},"ensemble":{"n":0,"brier":null,"him_on_same":null}},""" +
        """"all":{"n":0,"brier":null,"climatology":{"n":0,"brier":null,"him_on_same":null},"ensemble":{"n":0,"brier":null,"him_on_same":null}},""" +
        """"calibration":[{"low":0,"high":20,"n":0,"mean_confidence":null,"share_happened":null},""" +
        """{"low":60,"high":80,"n":1,"mean_confidence":70.0,"share_happened":1.0}],"input_report":{"used":[],"missing":[]}}"""

@OptIn(ExperimentalCoroutinesApi::class)
class HunchViewModelTest {
    private val zone = { ZoneId.of("UTC") }
    private val clock = { Instant.parse("2026-01-05T10:00:00Z") }
    private val ready = StartupState.Ready(EngineInfo("0.1.0", "3.13.1", null))

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun recorded(engine: EngineFake) = engine.calls.first { it.first == "store.record" }.second

    private fun hunchEntry(
        target: String = "other_sign",
        checkBy: String = "2026-01-03",
        retracted: Boolean = false,
    ) = Fixtures.entry(
        id = "h4",
        kind = "hunch",
        payload = """{"target":"$target","confidence":90,"check_by":"$checkBy"}""",
        retracted = retracted,
    )

    private fun detail(
        entry: String,
        vararg extra: Pair<String, String>,
    ): Pair<EngineFake, DetailViewModel> {
        val engine = EngineFake(
            mapOf(
                "store.history" to Fixtures.entries("versions", entry),
                "kinds.list" to Fixtures.kinds,
                *extra,
            ),
        )
        val model = DetailViewModel(engine, "h4", zone, clock)
        model.refresh()
        return engine to model
    }

    @Test
    fun savingAHunchBuildsTheStoreRecord() {
        val engine = EngineFake(mapOf("store.record" to Fixtures.ok(hunchEntry())))
        val model = HunchFormViewModel(engine, zone, clock)
        assertFalse(model.state.value.canSave)

        model.setTarget(HunchTarget.LOW_STARTING)
        assertFalse(model.state.value.canSave)
        model.setConfidence(72)
        model.setCheckByDays(10)
        model.setText("  Example words  ")
        assertTrue(model.state.value.canSave)
        model.save()

        assertEquals(
            json(
                """{"kind":"hunch","payload":{"target":"phase_turn_down","confidence":70,""" +
                    """"check_by":"2026-01-15","text":"Example words"},""" +
                    """"occurred":{"start":"2026-01-05T10:00:00Z","end":"2026-01-05T10:00:00Z",""" +
                    """"precision":"exact","tz":"UTC"},"source":"manual"}""",
            ),
            recorded(engine),
        )
        assertTrue(model.state.value.saved)
    }

    @Test
    fun theDefaultCheckByIsSevenDaysAndTheWordsAreLeftOutWhenEmpty() {
        val engine = EngineFake(mapOf("store.record" to Fixtures.ok(hunchEntry())))
        val model = HunchFormViewModel(engine, zone, clock)
        assertEquals(LocalDate.of(2026, 1, 12), model.state.value.checkBy)

        model.setTarget(HunchTarget.OTHER)
        model.setConfidence(100)
        model.save()

        val payload = recorded(engine)["payload"] as JsonObject
        assertEquals(
            json("""{"target":"other_sign","confidence":100,"check_by":"2026-01-12"}"""),
            payload,
        )
    }

    @Test
    fun theCheckByDateStaysBetweenOneAndSixtyDaysAndConfidenceMovesInFives() {
        val model = HunchFormViewModel(EngineFake(emptyMap()), zone, clock)
        model.setCheckByDays(0)
        assertEquals(LocalDate.of(2026, 1, 6), model.state.value.checkBy)
        model.setCheckByDays(99)
        assertEquals(LocalDate.of(2026, 3, 6), model.state.value.checkBy)
        model.setConfidence(33)
        assertEquals(35, model.state.value.confidence)
        model.setConfidence(250)
        assertEquals(100, model.state.value.confidence)
        model.setConfidence(-4)
        assertEquals(0, model.state.value.confidence)
    }

    @Test
    fun anEngineRefusalOfTheDateShowsOnTheFieldAndSavesNothing() {
        val engine = EngineFake(
            mapOf("store.record" to Fixtures.error("invalid_payload", "check_by is at most 60 day(s) after", "check_by")),
        )
        val model = HunchFormViewModel(engine, zone, clock)
        model.setTarget(HunchTarget.HIGH_STARTING)
        model.setConfidence(40)
        model.save()

        assertEquals("check_by is at most 60 day(s) after", model.state.value.fieldErrors["check_by"])
        assertFalse(model.state.value.saved)
    }

    @Test
    fun hunchHasItsOwnTileAndHunchOutcomeStaysHidden() {
        val engine = EngineFake(
            mapOf(
                "kinds.list" to Fixtures.kinds,
                "settings.get" to Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}"""),
                "store.drafts" to Fixtures.entries("entries"),
                "store.current" to Fixtures.entries("entries"),
            ),
        )
        val model = HomeViewModel(engine, { ready })
        model.refresh()

        val tiles = (model.state.value as HomeState.Ready).tiles
        assertTrue(tiles.none { it.kind == "hunch" || it.kind == "hunch_outcome" })
    }

    @Test
    fun theAnswerIsOfferedOnlyAfterCheckByAndOnlyForSomethingElse() {
        val results = "hunches.results" to Fixtures.ok(RESULTS)
        // Check-by is 2026-01-03 and today is 2026-01-05.
        assertTrue((detail(hunchEntry(), results).second.state.value as DetailState.Ready).answerDue)
        // Today is the check-by day itself: not yet after it.
        val sameDay = hunchEntry(checkBy = "2026-01-05")
        assertFalse((detail(sameDay, results).second.state.value as DetailState.Ready).answerDue)
        val future = hunchEntry(checkBy = "2026-01-06")
        assertFalse((detail(future, results).second.state.value as DetailState.Ready).answerDue)
        // A phase hunch is judged by the engine, never asked.
        val phase = hunchEntry(target = "phase_turn_down")
        val (engine, model) = detail(phase, results)
        assertFalse((model.state.value as DetailState.Ready).answerDue)
        assertTrue(engine.calls.none { it.first == "hunches.results" })
        assertFalse((detail(hunchEntry(retracted = true), results).second.state.value as DetailState.Ready).answerDue)
    }

    @Test
    fun anAnsweredHunchIsNotAskedAgain() {
        val scored = RESULTS.replace(
            """"entry_id":"h4","target":"other_sign","confidence":90,"check_by":"2026-01-03","status":"awaiting_outcome"""",
            """"entry_id":"h4","target":"other_sign","confidence":90,"check_by":"2026-01-03","status":"scored"""",
        )
        val (_, model) = detail(hunchEntry(), "hunches.results" to Fixtures.ok(scored))
        assertFalse((model.state.value as DetailState.Ready).answerDue)
    }

    @Test
    fun answeringRecordsAHunchOutcomeAndNothingElseIsRecordedBeforeThat() {
        val (engine, model) = detail(
            hunchEntry(),
            "hunches.results" to Fixtures.ok(RESULTS),
            "store.record" to Fixtures.ok(Fixtures.entry(id = "o1", kind = "hunch_outcome", payload = "{}")),
        )
        assertTrue(engine.calls.none { it.first == "store.record" })
        assertFalse((model.state.value as DetailState.Ready).editable)

        model.answerHunch(true)

        assertEquals(
            json(
                """{"kind":"hunch_outcome","payload":{"hunch":"h4","happened":true},""" +
                    """"occurred":{"start":"2026-01-05T10:00:00Z","end":"2026-01-05T10:00:00Z",""" +
                    """"precision":"exact","tz":"UTC"},"source":"manual"}""",
            ),
            recorded(engine),
        )
        val shown = model.state.value as DetailState.Ready
        assertFalse(shown.answerDue)
        assertEquals("You said: it happened", shown.answerNote)
    }

    @Test
    fun answeringNoRecordsHappenedFalseAndARefusalIsShown() {
        val (engine, model) = detail(
            hunchEntry(),
            "hunches.results" to Fixtures.ok(RESULTS),
            "store.record" to Fixtures.error("invalid_payload", "no such hunch"),
        )
        model.answerHunch(false)

        assertEquals(
            json("""{"hunch":"h4","happened":false}"""),
            recorded(engine)["payload"],
        )
        val shown = model.state.value as DetailState.Ready
        assertEquals("Not saved: no such hunch", shown.error)
        assertTrue(shown.answerDue)
    }

    @Test
    fun answeringIsIgnoredWhenNothingIsDue() {
        val (engine, model) = detail(hunchEntry(checkBy = "2026-01-06"), "hunches.results" to Fixtures.ok(RESULTS))
        model.answerHunch(true)
        assertTrue(engine.calls.none { it.first == "store.record" })
    }

    @Test
    fun resultsAreParsedWithTheirNulls() {
        val engine = EngineFake(mapOf("hunches.results" to Fixtures.ok(RESULTS)))
        val model = HunchResultsViewModel(engine) { true }
        model.refresh()

        val data = (model.state.value as HunchResultsState.Shown).data
        assertEquals(listOf("h1", "h2", "h3", "h4"), data.hunches.map { it.entryId })
        assertEquals(0.09, data.hunches[0].brier!!, 1e-9)
        assertNull(data.hunches[1].brier)
        assertNull(data.hunches[1].outcome)
        assertEquals(1, data.last10!!.n)
        assertEquals(0.16, data.last10!!.climatology.brier!!, 1e-9)
        assertEquals(0, data.last10!!.ensemble.n)
        assertNull(data.last10!!.ensemble.brier)
        assertNull(data.all!!.brier)
        assertNull(data.calibration[0].meanConfidence)
        assertEquals(70.0, data.calibration[1].meanConfidence!!, 1e-9)
    }

    @Test
    fun noHunchesIsEmptyAndAnErrorIsFailed() {
        val none = """{"hunches":[],"last_10":null,"all":null,"calibration":[],"input_report":{}}"""
        val empty = HunchResultsViewModel(EngineFake(mapOf("hunches.results" to Fixtures.ok(none)))) { true }
        empty.refresh()
        assertEquals(HunchResultsState.Empty, empty.state.value)

        val failed = HunchResultsViewModel(
            EngineFake(mapOf("hunches.results" to Fixtures.error("internal", "broken"))),
        ) { true }
        failed.refresh()
        assertTrue(failed.state.value is HunchResultsState.Failed)

        val odd = HunchResultsViewModel(EngineFake(mapOf("hunches.results" to Fixtures.ok("[]")))) { true }
        odd.refresh()
        assertTrue(odd.state.value is HunchResultsState.Failed)
    }

    @Test
    fun unscoredHunchesSayWhyAndNeverShowAScoreOfZero() {
        val data = parseHunchResults(json(RESULTS))!!
        assertEquals("It happened · Brier 0.09", scoreText(data.hunches[0]))
        assertEquals("Not scored yet", scoreText(data.hunches[1]))
        assertEquals("Can't score: no phase ratings in the window", scoreText(data.hunches[2]))
        assertEquals("Not scored yet: waiting for your answer", scoreText(data.hunches[3]))
        assertEquals("A low starting · 70% · check by 2026-01-04", rowTitle(data.hunches[0]))
    }

    @Test
    fun summaryAndCalibrationLinesNameTheReferencesAndLeaveUnknownsUnknown() {
        val data = parseHunchResults(json(RESULTS))!!
        assertEquals(
            listOf(
                "Your Brier score (lower is better): 0.09 (1 scored)",
                "Base rate: 0.16 (1 hunch; yours on those: 0.09)",
                "Engine: not available",
            ),
            summaryLines(data.last10!!),
        )
        assertEquals(
            "Your Brier score (lower is better): unknown (0 scored)",
            summaryLines(data.all!!).first(),
        )
        assertEquals("0–20%: none yet", bandLine(data.calibration[0]))
        assertEquals("60–80%: 1 hunch, you said 70%, happened 100% (about 10 of 10)", bandLine(data.calibration[1]))
    }
}
