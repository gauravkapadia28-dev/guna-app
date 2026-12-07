package app.guna.tracker.entry

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineInfo
import app.guna.tracker.engine.StartupState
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
        EngineFake(mapOf("kinds.list" to Fixtures.kinds, *answers))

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
        model.logOneTap()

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
}
