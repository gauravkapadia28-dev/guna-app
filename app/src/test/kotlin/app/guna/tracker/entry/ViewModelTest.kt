package app.guna.tracker.entry

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineInfo
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.StartupState
import app.guna.tracker.engine.parseResponse
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelTest {
    private val zone = { ZoneId.of("UTC") }
    private val clock = { Instant.parse("2026-01-05T10:00:00Z") }
    private val ready = StartupState.Ready(EngineInfo("0.1.0", "3.13.1", null))

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun fake(vararg answers: Pair<String, String>) =
        EngineFake(
            mapOf("kinds.list" to Fixtures.kinds, "store.drafts" to Fixtures.entries("entries"), *answers),
        )

    private fun form(engine: EngineFake, kind: String, entryId: String? = null) =
        FormViewModel(engine, kind, entryId, zone, clock)

    @Test
    fun homePutsTheMostUsedKindFirstAndHidesKindsThatNeedAPicker() {
        val engine = fake(
            "store.current" to Fixtures.entries(
                "entries",
                Fixtures.entry(id = "a1"),
                Fixtures.entry(id = "a2", start = "2026-01-03T08:00:00Z"),
            ),
        )
        val model = HomeViewModel(engine, { ready }, zone, clock)
        model.refresh()

        val state = model.state.value as HomeState.Ready
        assertEquals("note", state.tiles.first().kind)
        assertEquals("mood_moment", state.tiles[1].kind)
        assertTrue(state.tiles.none { it.kind in KINDS_WITHOUT_TILE })
        assertEquals(listOf("a2", "a1"), state.recent.map { it.entryId })
    }

    @Test
    fun oneTapRecordsAnEmptyLaughingEntry() {
        val engine = fake(
            "store.current" to Fixtures.entries("entries"),
            "store.record" to Fixtures.ok(Fixtures.entry(kind = "laughing", payload = "{}")),
        )
        val model = HomeViewModel(engine, { ready }, zone, clock)
        model.logOneTap("laughing")

        val args = engine.calls.first { it.first == "store.record" }.second
        assertEquals(JsonPrimitive("laughing"), args["kind"])
        assertEquals(json("{}"), args["payload"])
        assertEquals("Logged", (model.state.value as HomeState.Ready).message)
    }

    @Test
    fun aBackDatedPartOfDayIsSavedWithItsLocalRange() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry()))
        val model = form(engine, "note")
        assertFalse(model.state.value.canSave)

        model.change("text") { it.withText("text", "Example") }
        model.setWhen(WhenChoice.Part(LocalDate.of(2026, 1, 2), DayPart.EVENING))
        model.save()

        val args = engine.calls.first { it.first == "store.record" }.second
        assertEquals(
            json(
                """{"start":"2026-01-02T16:00:00Z","end":"2026-01-02T21:00:00Z",""" +
                    """"precision":"part_of_day","tz":"UTC"}""",
            ),
            args["occurred"],
        )
        assertEquals(JsonPrimitive("manual"), args["source"])
        assertTrue(model.state.value.saved)
    }

    @Test
    fun aSleepStartsAsAnEmptyIntervalAndIsSavedAsTheRange() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry(kind = "sleep", payload = "{}")))
        val model = form(engine, "sleep")
        val empty = WhenChoice.Interval(LocalDate.of(2026, 1, 5))
        assertEquals(empty, model.state.value.choice)
        assertFalse(model.state.value.canSave)

        model.setWhen(empty.copy(from = LocalTime.of(23, 10)))
        assertFalse(model.state.value.canSave)
        model.setWhen(empty.copy(from = LocalTime.of(23, 10), to = LocalTime.of(6, 40)))
        model.save()

        val args = engine.calls.first { it.first == "store.record" }.second
        assertEquals(
            json(
                """{"start":"2026-01-04T23:10:00Z","end":"2026-01-05T06:40:00Z",""" +
                    """"precision":"exact","tz":"UTC"}""",
            ),
            args["occurred"],
        )
    }

    @Test
    fun aFutureTimeCannotBeSaved() {
        val model = form(fake(), "note")
        model.change("text") { it.withText("text", "Example") }
        model.setWhen(WhenChoice.Part(LocalDate.of(2026, 1, 6), DayPart.MORNING))

        assertFalse(model.state.value.canSave)
    }

    @Test
    fun anEngineErrorIsShownOnItsField() {
        val engine = fake("store.record" to Fixtures.error("invalid_payload", "text is too long", "text"))
        val model = form(engine, "note")
        model.change("text") { it.withText("text", "Example") }
        model.save()

        assertEquals(mapOf("text" to "text is too long"), model.state.value.engineErrors)
        assertFalse(model.state.value.saved)
    }

    @Test
    fun editingKeepsTheTimeUnlessItIsChanged() {
        val engine = fake(
            "store.history" to Fixtures.entries("versions", Fixtures.entry()),
            "store.edit" to Fixtures.ok(Fixtures.entry(version = 2)),
        )
        val model = form(engine, "note", "a1")
        assertEquals("Example", model.state.value.input.texts["text"])

        model.change("text") { it.withText("text", "Changed") }
        model.save()

        val args = engine.calls.first { it.first == "store.edit" }.second
        assertEquals(json("""{"payload":{"text":"Changed"}}"""), args["changes"])
        assertTrue(model.state.value.saved)
    }

    @Test
    fun savingAnUntouchedEditWritesNothing() {
        val engine = fake("store.history" to Fixtures.entries("versions", Fixtures.entry()))
        val model = form(engine, "note", "a1")
        model.save()

        assertTrue(model.state.value.saved)
        assertTrue(engine.calls.none { it.first == "store.edit" })
    }

    @Test
    fun detailShowsEveryVersionAndRetracts() {
        val engine = fake(
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(),
                Fixtures.entry(version = 2, retracted = true),
            ),
            "store.retract" to Fixtures.ok(Fixtures.entry(version = 2, retracted = true)),
        )
        val model = DetailViewModel(engine, "a1")
        model.retract()

        val state = model.state.value as DetailState.Ready
        assertEquals(listOf(1, 2), state.versions.map { it.version })
        assertFalse(state.editable)
        assertEquals(Instant.parse("2026-01-02T09:00:00Z"), state.current.loggedAt)
        assertEquals("store.retract", engine.calls.first().first)
    }

    private fun recorded(engine: EngineFake) = engine.calls.first { it.first == "store.record" }.second

    private val medicines = Fixtures.ok(
        """{"items":[{"id":"med-a","name":"Medicine A","classes":["other"],""" +
            """"doses":[{"amount":2.5,"unit":"mg"},{"amount":9,"unit":"mg"}]},""" +
            """{"id":"med-b","name":"Medicine B","classes":["other"]}]}""",
    )

    @Test
    fun sexualActivityIsLoggedWithOneTap() {
        val engine = fake(
            "store.current" to Fixtures.entries("entries"),
            "store.record" to Fixtures.ok(Fixtures.entry(kind = "sexual_activity", payload = "{}")),
        )
        HomeViewModel(engine, { ready }, zone, clock).logOneTap("sexual_activity")

        assertEquals(JsonPrimitive("sexual_activity"), recorded(engine)["kind"])
        assertEquals(json("{}"), recorded(engine)["payload"])
    }

    @Test
    fun bowelNeedsATypeAndKeepsItsFlags() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry(kind = "bowel")))
        val model = form(engine, "bowel")
        model.change("gas") { it.withValue("gas", JsonPrimitive(true)) }
        assertFalse(model.state.value.canSave)

        model.change("bristol") { it.withValue("bristol", JsonPrimitive(4)) }
        model.save()

        assertEquals(json("""{"bristol":4,"gas":true}"""), recorded(engine)["payload"])
    }

    @Test
    fun bodySignsNeedAtLeastOneAndTakeANegativeThermal() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry(kind = "body_signs")))
        val model = form(engine, "body_signs")
        assertFalse(model.state.value.canSave)

        model.change("thermal") { it.withValue("thermal", JsonPrimitive(-2)) }
        model.change("thirst") { it.withValue("thirst", JsonPrimitive(0)) }
        model.save()

        assertEquals(json("""{"thermal":-2,"thirst":0}"""), recorded(engine)["payload"])
    }

    @Test
    fun aMedicineDoseIsPrefilledFromTheFirstDose() {
        val engine = fake(
            "pack.medicines" to medicines,
            "store.record" to Fixtures.ok(Fixtures.entry(kind = "medicine_dose")),
        )
        val model = form(engine, "medicine_dose")
        assertFalse(model.state.value.canSave)
        val (first, second) = model.state.value.medicines

        model.pickMedicine(second)
        assertEquals("", model.state.value.input.texts["amount"])
        model.pickMedicine(first)
        model.save()

        assertEquals(
            json("""{"medicine_id":"med-a","amount":2.5,"unit":"mg"}"""),
            recorded(engine)["payload"],
        )
    }

    @Test
    fun pickingTheSameMedicineAgainKeepsATypedAmount() {
        val model = form(fake("pack.medicines" to medicines), "medicine_dose")
        val first = model.state.value.medicines.first()
        model.pickMedicine(first)
        model.change("amount") { it.withText("amount", "5") }
        model.pickMedicine(first)

        assertEquals("5", model.state.value.input.texts["amount"])
    }

    @Test
    fun withoutAPackNoMedicineCanBeLogged() {
        val answers = listOf(
            Fixtures.ok("""{"items":[]}"""),
            Fixtures.error("unknown_op", "unknown op"),
        )
        for (answer in answers) {
            val state = form(fake("pack.medicines" to answer), "medicine_dose").state.value
            assertTrue(state.medicines.isEmpty())
            assertEquals(null, state.medicinesError)
            assertFalse(state.canSave)
        }
    }

    @Test
    fun aMedicineEntryShowsTheMedicineByName() {
        val engine = fake(
            "pack.medicines" to medicines,
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(kind = "medicine_dose", payload = """{"medicine_id":"med-a"}"""),
            ),
        )
        val model = DetailViewModel(engine, "a1")
        model.refresh()

        val state = model.state.value as DetailState.Ready
        assertEquals(
            listOf("Medicine: Medicine A"),
            describePayload(state.current.payload, state.medicineNames),
        )
    }

    @Test
    fun everyBodyAndEnvironmentKindSavesAndReadsBack() {
        val payloads = mapOf(
            "sleep" to """{"awakenings":2,"quality":3,"nap":true}""",
            "exercise" to """{"type":"walk","intensity":"light"}""",
            "bowel" to """{"bristol":3,"strain":true}""",
            "body_signs" to """{"dryness":1,"thermal":-3}""",
            "cravings" to """{"warm_cool":-2,"company_solitude":0}""",
            "mind" to """{"immersed_hours":1.5,"crying_release":true}""",
            "libido" to """{"level":2}""",
            "sexual_activity" to "{}",
            "substance" to """{"substance":"caffeine","amount":1,"unit":"cup"}""",
            "fresh_air" to """{"source":"window","minutes":10}""",
            "ac_fan" to """{"device":"ac","setting_c":24}""",
        )
        val kinds = parseKinds((parseResponse(Fixtures.kinds) as EngineResult.Ok).result)!!
        for ((id, payload) in payloads) {
            val kind = kinds.first { it.id == id }
            val check = checkPayload(kind, inputFrom(kind, json(payload)))
            assertTrue(id, check.ok)
            assertEquals(id, json(payload), check.payload)
        }
    }
}
