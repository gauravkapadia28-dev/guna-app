package app.guna.tracker.entry

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineInfo
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.StartupState
import app.guna.tracker.engine.parseResponse
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "How strongly now?": the form, the 24-hour picker and the checks on an exposure (#335). */
@OptIn(ExperimentalCoroutinesApi::class)
class EffectCheckTest {
    private val zone = { ZoneId.of("UTC") }
    private val clock = { Instant.parse("2026-01-05T10:00:00Z") }
    private val ready = StartupState.Ready(EngineInfo("0.1.0", "3.13.1", null))

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun fake(vararg answers: Pair<String, String>) = EngineFake(
        mapOf(
            "kinds.list" to Fixtures.kinds,
            "store.drafts" to Fixtures.entries("entries"),
            "settings.get" to Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}"""),
            "store.current" to Fixtures.entries("entries"),
            "engine.info" to Fixtures.ok("""{"db_id":"db-1"}"""),
            *answers,
        ),
    )

    private val coffee = Fixtures.entry(
        id = "x1",
        kind = "substance",
        payload = """{"substance":"caffeine"}""",
        start = "2026-01-05T08:00:00Z",
    )

    private fun checkForm(engine: EngineFake, exposure: String? = "x1") = FormViewModel(
        engine,
        EFFECT_CHECK_KIND,
        null,
        zone,
        clock,
        preset = exposure?.let { aboutExposure(it) } ?: FormInput(),
    )

    private fun rating(model: FormViewModel, name: String, value: Int?) =
        model.change(name) { it.withValue(name, value?.let { v -> JsonPrimitive(v) }) }

    private fun entryAt(id: String, kind: String, payload: String, start: String) =
        Fixtures.entry(id = id, kind = kind, payload = payload, start = start)

    private fun runEffectCheckTest(block: suspend () -> Unit) = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            block()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun savingRecordsAnEffectCheckOfTheExposureWithOnlyTheRatingsGiven() = runEffectCheckTest {
        val engine = fake(
            "store.history" to Fixtures.entries("versions", coffee),
            "store.record" to Fixtures.ok(Fixtures.entry(kind = EFFECT_CHECK_KIND)),
        )
        val model = checkForm(engine)
        rating(model, "mind", 2)
        model.change("wearing_off") { it.withValue("wearing_off", JsonPrimitive(true)) }
        model.save()

        val record = engine.calls.single { it.first == "store.record" }.second
        assertEquals(JsonPrimitive(EFFECT_CHECK_KIND), record["kind"])
        assertEquals(json("""{"exposure":"x1","mind":2,"wearing_off":true}"""), record["payload"])
        assertEquals(JsonPrimitive("manual"), record["source"])
        assertEquals(
            json(
                """{"start":"2026-01-05T10:00:00Z","end":"2026-01-05T10:00:00Z",""" +
                    """"precision":"exact","tz":"UTC"}""",
            ),
            record["occurred"],
        )
        assertTrue(model.state.value.saved)
    }

    @Test
    fun saveStaysOffUntilMindOrBodyIsSet() = runEffectCheckTest {
        val engine = fake(
            "store.history" to Fixtures.entries("versions", coffee),
            "store.record" to Fixtures.ok(Fixtures.entry(kind = EFFECT_CHECK_KIND)),
        )
        val model = checkForm(engine)
        assertFalse(model.state.value.canSave)
        assertTrue(model.state.value.needsRating)

        model.change("wearing_off") { it.withValue("wearing_off", JsonPrimitive(true)) }
        assertFalse(model.state.value.canSave)

        rating(model, "body", 0)
        assertTrue(model.state.value.canSave)

        rating(model, "body", null)
        assertFalse(model.state.value.canSave)
        rating(model, "mind", 3)
        assertTrue(model.state.value.canSave)
        model.save()
        assertEquals(
            json("""{"exposure":"x1","mind":3,"wearing_off":true}"""),
            engine.calls.first { it.first == "store.record" }.second["payload"],
        )
    }

    @Test
    fun theTimeIsNowAndEditableLikeOtherEntries() = runEffectCheckTest {
        val engine = fake(
            "store.history" to Fixtures.entries("versions", coffee),
            "store.record" to Fixtures.ok(Fixtures.entry(kind = EFFECT_CHECK_KIND)),
        )
        val model = checkForm(engine)
        assertEquals(WhenChoice.Now, model.state.value.choice)
        rating(model, "mind", 1)
        model.setWhen(WhenChoice.Exact(LocalDateTime.of(2026, 1, 5, 9, 30)))
        model.save()

        val occurred = engine.calls.first { it.first == "store.record" }.second["occurred"] as JsonObject
        assertEquals(JsonPrimitive("2026-01-05T09:30:00Z"), occurred["start"])
        assertEquals(JsonPrimitive("exact"), occurred["precision"])
    }

    @Test
    fun theAddListPicksFromTheLast24HoursByKindNewestFirst() = runEffectCheckTest {
        val current = Fixtures.entries(
            "entries",
            entryAt("old_food", "food", """{"items":["rice"]}""", "2026-01-04T08:00:00Z"),
            entryAt("coffee", "substance", """{"substance":"caffeine"}""", "2026-01-05T08:00:00Z"),
            entryAt("walk", "exercise", """{"type":"walk"}""", "2026-01-04T11:00:00Z"),
            entryAt("note", "note", """{"text":"Example"}""", "2026-01-05T09:00:00Z"),
            entryAt("done", "measure_log", """{"measure_id":"m1","status":"done"}""", "2026-01-05T09:30:00Z"),
            entryAt("skipped", "measure_log", """{"measure_id":"m2","status":"not_done"}""", "2026-01-05T09:40:00Z"),
            entryAt("dose", "medicine_dose", """{"medicine_id":"med-a"}""", "2026-01-05T07:00:00Z"),
            entryAt("gone", "substance", """{"substance":"other"}""", "2026-01-05T09:50:00Z")
                .replace(""""retracted":false""", """"retracted":true"""),
            entryAt("lunch", "food", """{"items":["dal","roti"]}""", "2026-01-05T09:55:00Z"),
        )
        val engine = fake("store.current" to current)
        val model = checkForm(engine, exposure = null)

        val state = model.state.value
        assertTrue(state.picksExposure)
        assertEquals(listOf("lunch", "done", "coffee", "dose", "walk"), state.exposures.map { it.entryId })
        assertTrue(state.exposures.first().label.startsWith("Food: dal, roti"))
        assertTrue(state.exposures[1].label.contains("m1"))
        assertFalse(state.canSave)

        val args = engine.calls.first { it.first == "store.current" }.second
        assertEquals(JsonPrimitive("2026-01-04T10:00:00Z"), args["start"])
        assertEquals(JsonPrimitive("2026-01-05T10:00:00Z"), args["end"])
        assertEquals(JsonPrimitive(true), args["exclude_passive"])
    }

    @Test
    fun pickingAnExposureOpensTheFormAndSavingRatesIt() = runEffectCheckTest {
        val engine = fake(
            "store.current" to Fixtures.entries("entries", coffee),
            "store.record" to Fixtures.ok(Fixtures.entry(kind = EFFECT_CHECK_KIND)),
        )
        val model = checkForm(engine, exposure = null)
        model.pickExposure(model.state.value.exposures.single())

        assertFalse(model.state.value.picksExposure)
        assertTrue(model.state.value.exposureName!!.startsWith("Substance: Caffeine"))
        rating(model, "body", 1)
        model.save()
        assertEquals(
            json("""{"exposure":"x1","body":1}"""),
            engine.calls.first { it.first == "store.record" }.second["payload"],
        )
    }

    @Test
    fun changingTheExposureGoesBackToTheList() = runEffectCheckTest {
        val engine = fake("store.current" to Fixtures.entries("entries", coffee))
        val model = checkForm(engine, exposure = null)
        model.pickExposure(model.state.value.exposures.single())
        rating(model, "mind", 1)
        model.changeExposure()

        assertTrue(model.state.value.picksExposure)
        assertNull(model.state.value.exposureName)
        assertFalse(model.state.value.canSave)
    }

    @Test
    fun aFailedExposureListShowsTheErrorAndSavesNothing() = runEffectCheckTest {
        val engine = fake("store.current" to Fixtures.error("internal", "disk"))
        val model = checkForm(engine, exposure = null)

        assertEquals("disk", model.state.value.exposuresError)
        assertTrue(model.state.value.exposures.isEmpty())
        assertTrue(engine.calls.none { it.first == "store.record" })
    }

    @Test
    fun theAddListTileSaysEffectCheck() = runEffectCheckTest {
        val engine = fake()
        val model = HomeViewModel(engine, { ready })
        model.refresh()

        val tile = (model.state.value as HomeState.Ready).tiles.single { it.kind == EFFECT_CHECK_KIND }
        assertEquals("Effect check", tile.label)
    }

    @Test
    fun theCatalogueSaysWhichKindsAnExposureMayBe() = runEffectCheckTest {
        val kinds = parseKinds((parseResponse(Fixtures.kinds) as EngineResult.Ok).result)!!
        val exposure = kinds.first { it.id == EFFECT_CHECK_KIND }.fields.first { it.name == "exposure" }

        assertEquals(EXPOSURE_KINDS, exposure.refKinds.toSet())
    }

    private fun effectCheckJson(id: String, payload: String, start: String, precision: String = "exact"): String =
        Fixtures.entry(id = id, kind = EFFECT_CHECK_KIND, payload = payload, start = start)
            .replace(""""precision":"exact"""", """"precision":"$precision"""")

    @Test
    fun anExposureListsItsChecksWithTimeSinceMindAndBody() = runEffectCheckTest {
        val checks = Fixtures.entries(
            "entries",
            effectCheckJson("c2", """{"exposure":"x1","body":0,"wearing_off":true}""", "2026-01-05T09:30:00Z"),
            effectCheckJson("c1", """{"exposure":"x1","mind":2,"body":1}""", "2026-01-05T08:20:00Z"),
            effectCheckJson("other", """{"exposure":"x2","mind":3}""", "2026-01-05T08:30:00Z"),
            effectCheckJson("coarse", """{"exposure":"x1","mind":1}""", "2026-01-05T08:00:00Z", "part_of_day"),
            effectCheckJson("gone", """{"exposure":"x1","mind":1}""", "2026-01-05T08:40:00Z")
                .replace(""""retracted":false""", """"retracted":true"""),
        )
        val engine = fake(
            "store.history" to Fixtures.entries("versions", coffee),
            "store.current" to checks,
        )
        val model = DetailViewModel(engine, "x1")
        model.refresh()

        val state = model.state.value as DetailState.Ready
        assertTrue(state.canCheck)
        assertEquals(listOf("c1", "c2", "coarse").sorted(), state.checks.map { it.entryId }.sorted())
        assertEquals(
            listOf(
                "Time since: not known · Mind: A little",
                "After 20 min · Mind: Clearly · Body: A little",
                "After 1 h 30 min · Body: Not at all · Wearing off",
            ),
            state.checks.map { it.describe() },
        )
        val args = engine.calls.first { it.first == "store.current" }.second
        assertEquals(JsonPrimitive(EFFECT_CHECK_KIND), args["kind"])
    }

    @Test
    fun onlyALiveExposureOffersTheButton() = runEffectCheckTest {
        fun canCheck(kind: String, payload: String, retracted: Boolean = false): Boolean {
            val engine = fake(
                "store.history" to Fixtures.entries(
                    "versions",
                    Fixtures.entry(kind = kind, payload = payload, retracted = retracted),
                ),
                "pack.medicines" to Fixtures.ok("""{"items":[]}"""),
            )
            val model = DetailViewModel(engine, "a1")
            model.refresh()
            return (model.state.value as DetailState.Ready).canCheck
        }

        assertTrue(canCheck("measure_log", """{"measure_id":"m1","status":"done"}"""))
        assertFalse(canCheck("measure_log", """{"measure_id":"m1","status":"not_done"}"""))
        assertTrue(canCheck("food", """{"items":["rice"]}"""))
        assertTrue(canCheck("exercise", """{"type":"walk"}"""))
        assertTrue(canCheck("medicine_dose", """{"medicine_id":"med-a"}"""))
        assertFalse(canCheck("note", """{"text":"Example"}"""))
        assertFalse(canCheck("substance", """{"substance":"caffeine"}""", retracted = true))
    }

    @Test
    fun anEffectCheckShowsWhatItRates() = runEffectCheckTest {
        val rated = Fixtures.entry(
            kind = EFFECT_CHECK_KIND,
            payload = """{"exposure":"x1","mind":1}""",
        )
        val engine = fake("store.history" to Fixtures.entries("versions", rated))
        val model = DetailViewModel(engine, "a1")
        model.refresh()

        val state = model.state.value as DetailState.Ready
        assertFalse(state.canCheck)
        assertTrue(state.checks.isEmpty())
        assertTrue(state.exposureNames.containsKey("x1"))
        val lines = describePayload(state.current.payload, exposureNames = state.exposureNames)
        assertTrue(lines.first().startsWith("Rated: "))
    }

    @Test
    fun timeSinceIsKnownOnlyForExactOrNearTimes() = runEffectCheckTest {
        fun at(start: String, precision: String, end: String = start) =
            Occurred(Instant.parse(start), Instant.parse(end), precision, "UTC")
        val exposure = at("2026-01-05T08:00:00Z", "exact")

        assertEquals(
            Duration.ofMinutes(75),
            elapsedBetween(exposure, at("2026-01-05T09:15:00Z", "exact")),
        )
        assertEquals(
            Duration.ofMinutes(90),
            elapsedBetween(
                at("2026-01-05T07:45:00Z", "within_30min", "2026-01-05T08:15:00Z"),
                at("2026-01-05T09:15:00Z", "exact"),
            ),
        )
        assertNull(
            elapsedBetween(exposure, at("2026-01-05T09:00:00Z", "part_of_day", "2026-01-05T13:00:00Z")),
        )
        assertNull(elapsedBetween(at("2026-01-05T08:00:00Z", "day_span"), exposure))
        assertNull(elapsedBetween(exposure, at("2026-01-05T07:00:00Z", "exact")))
        assertEquals("1 h", formatElapsed(Duration.ofMinutes(60)))
        assertEquals("5 min", formatElapsed(Duration.ofMinutes(5)))
        assertEquals("2 h 5 min", formatElapsed(Duration.ofMinutes(125)))
    }
}
