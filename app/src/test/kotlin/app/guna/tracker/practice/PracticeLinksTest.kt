package app.guna.tracker.practice

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.Fixtures
import app.guna.tracker.entry.Occurred
import app.guna.tracker.entry.describePayload
import app.guna.tracker.entry.parseEntry
import java.time.Instant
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PracticeLinksTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun walk(id: String = "walk", day: String = "03", retracted: Boolean = false) = Fixtures.entry(
        id = id,
        kind = "exercise",
        payload = """{"type":"walk"}""",
        start = "2031-05-${day}T10:00:00Z",
        end = "2031-05-${day}T10:40:00Z",
        retracted = retracted,
    )

    private fun practice(
        key: String,
        status: String = "done",
        exercise: String? = null,
        id: String = "p-$key",
        version: Int = 1,
        day: String = "03",
    ): String {
        val link = exercise?.let { ""","exercise_entry":"$it"""" }.orEmpty()
        return Fixtures.entry(
            id = id,
            version = version,
            kind = "measure_log",
            payload = """{"measure_id":"$key","status":"$status"$link}""",
            start = "2031-05-${day}T20:00:00Z",
        )
    }

    private fun parsed(text: String): EntryVersion = parseEntry(Json.parseToJsonElement(text))!!

    private fun ok(text: String): EngineResult = EngineResult.Ok(Json.parseToJsonElement(text))

    private inner class Fake(vararg entries: String) : Engine {
        val writes = mutableListOf<Pair<String, JsonObject>>()
        var entries = entries.toList()
        var answer: EngineResult = ok("{}")

        override suspend fun call(op: String, args: JsonObject): EngineResult = when (op) {
            "store.history" -> list("versions", entries.filter { parsed(it).entryId == args.string("entry_id") })
            "store.current" -> list(
                "entries",
                entries.filter { parsed(it).kind == args.string("kind") && !parsed(it).retracted },
            )
            "habits.list" -> ok(
                """{"habits":[{"habit_id":"a","label":"Practice A","status":"active"},
                    {"habit_id":"b","label":"Practice B","status":"active"},
                    {"habit_id":"c","label":"Practice C","status":"archived"}]}""",
            )
            "measures.list" -> ok("""{"measures":[{"id":"m1","english":"Measure one"}]}""")
            else -> {
                writes += op to args
                answer
            }
        }

        private fun list(key: String, items: List<String>) = ok("""{"$key":[${items.joinToString(",")}]}""")
    }

    private fun open(engine: Fake, id: String) = PracticeLinksViewModel(engine, id).also { it.refresh() }

    @Test
    fun aWalkOffersPracticesAndNothingIsLinkedUntilHePicksOne() {
        val engine = Fake(walk(), practice("m1"), practice("habit:b", "not_done"), practice("m2", day = "05"))
        val model = open(engine, "walk")
        // B is marked not done that day, C is archived, and m2 is on another day.
        assertEquals(listOf("Measure one", "Practice A"), model.state.value.choices.map { it.label })
        assertTrue(engine.writes.isEmpty())

        model.countAs(model.state.value.choices.last())
        val (op, args) = engine.writes.single()
        assertEquals("store.record", op)
        assertEquals(
            Json.parseToJsonElement("""{"measure_id":"habit:a","status":"done","exercise_entry":"walk"}"""),
            args["payload"],
        )
        val occurred = args["occurred"] as JsonObject
        assertEquals("2031-05-03T10:40:00Z", occurred.string("start"))
        assertEquals("2031-05-03T10:40:00Z", occurred.string("end"))
        assertEquals(1, model.state.value.saves)
    }

    @Test
    fun aPracticeAlreadyDoneIsLinkedInsteadOfLoggedTwice() {
        val engine = Fake(walk(), practice("m1", version = 3))
        val model = open(engine, "walk")
        model.countAs(model.state.value.choices.first { it.existing != null })
        val (op, args) = engine.writes.single()
        assertEquals("store.edit", op)
        assertEquals("p-m1", args.string("entry_id"))
        assertEquals(JsonPrimitive(3), args["expected_version"])
        assertEquals(
            Json.parseToJsonElement(
                """{"payload":{"measure_id":"m1","status":"done","exercise_entry":"walk"}}""",
            ),
            args["changes"],
        )
    }

    @Test
    fun bothSidesShowTheLinkAndCanUnlink() {
        val linked = practice("m1", exercise = "walk")
        val fromWalk = open(Fake(walk(), linked), "walk")
        assertEquals(listOf("Measure one"), fromWalk.state.value.practices.map { it.label })
        assertFalse(fromWalk.state.value.choices.any { it.key == "m1" })

        val engine = Fake(walk(), linked)
        val model = open(engine, "p-m1")
        assertEquals("walk", model.state.value.exercise?.entryId)
        assertTrue(model.state.value.exercises.isEmpty())
        model.unlink(model.state.value.entry!!)
        assertEquals(
            Json.parseToJsonElement("""{"payload":{"measure_id":"m1","status":"done"}}"""),
            engine.writes.single().second["changes"],
        )
    }

    @Test
    fun aRemovedWalkStillShowsOnThePractice() {
        val model = open(Fake(walk(retracted = true), practice("m1", exercise = "walk")), "p-m1")
        assertTrue(model.state.value.exercise!!.retracted)
        assertTrue(describeExercise(model.state.value.exercise!!).endsWith("removed"))
        assertNull(open(Fake(walk(retracted = true)), "walk").state.value.entry)
    }

    @Test
    fun aPracticeOffersOnlyThatDaysExercisesAndOnlyWhenDone() {
        val engine = Fake(walk(), walk("other", "05"), practice("m1"), practice("m2", "skipped"))
        val model = open(engine, "p-m1")
        assertEquals(listOf("walk"), model.state.value.exercises.map { it.entryId })
        assertTrue(open(engine, "p-m2").state.value.exercises.isEmpty())

        engine.answer = EngineResult.Err("conflict", "changed")
        model.link(model.state.value.exercises.single())
        assertEquals(STALE_PRACTICE_TEXT, model.state.value.message)
        assertEquals(0, model.state.value.saves)
        assertFalse(model.state.value.busy)
    }

    @Test
    fun thePracticeKeepsThePrecisionOfTheWalk() {
        val start = Instant.parse("2031-05-03T10:00:00Z")
        val end = Instant.parse("2031-05-03T11:00:00Z")
        val exact = practiceTime(Occurred(start, end, "exact", "UTC"))
        assertEquals(end to end, exact.start to exact.end)
        val rough = practiceTime(Occurred(start, end, "within_30min", "UTC"))
        assertEquals("2031-05-03T10:45:00Z", rough.start.toString())
        assertEquals("2031-05-03T11:15:00Z", rough.end.toString())
        val part = Occurred(start, end, "part_of_day", "UTC")
        assertEquals(part, practiceTime(part))
    }

    @Test
    fun theLinkIsDescribedInWords() {
        val lines = describePayload(parsed(practice("m1", exercise = "walk")).payload)
        assertTrue(PRACTICE_LINK_TEXT in lines)
        assertTrue(lines.none { "exercise_entry" in it.lowercase() || "walk\"" in it })
    }
}
