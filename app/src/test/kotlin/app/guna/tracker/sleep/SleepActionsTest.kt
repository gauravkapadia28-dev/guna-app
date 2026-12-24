package app.guna.tracker.sleep

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.Fixtures
import app.guna.tracker.entry.Occurred
import app.guna.tracker.entry.describePayload
import app.guna.tracker.entry.parseEntry
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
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

@OptIn(ExperimentalCoroutinesApi::class)
class SleepActionsTest {
    private val utc = ZoneId.of("UTC")

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun sleep(
        id: String,
        start: String,
        end: String,
        payload: String = "{}",
        version: Int = 1,
        confirmed: Boolean = true,
    ): String = Fixtures.entry(
        id = id,
        version = version,
        kind = "sleep",
        payload = payload,
        start = "2031-05-$start:00Z",
        end = "2031-05-$end:00Z",
        source = if (confirmed) "manual" else "draft",
        confirmed = confirmed,
    )

    private fun rating(payload: String = """{"quality":4}""", version: Int = 1): String =
        sleep("r", "03T21:00", "04T05:00", payload, version).replace("\"exact\"", "\"part_of_day\"")

    private fun parsed(text: String): EntryVersion = parseEntry(Json.parseToJsonElement(text))!!

    private val night = sleep("night", "03T22:00", "04T02:00", confirmed = false)
    private val later = sleep("later", "04T03:00", "04T06:00")
    private val nap = sleep("nap", "04T14:00", "04T15:00")
    private val changes = """[{"entry_id":"r","before":1,"after":2}]"""

    private fun ok(text: String): EngineResult = EngineResult.Ok(Json.parseToJsonElement(text))

    private fun list(key: String, items: List<String>) = ok("""{"$key":[${items.joinToString(",")}]}""")

    private inner class Fake(vararg entries: String) : Engine {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var entries = entries.toList()
        var writes: EngineResult = ok("""{"entries":[],"changes":$changes}""")

        override suspend fun call(op: String, args: JsonObject): EngineResult {
            calls += op to args
            return when (op) {
                "engine.info" -> ok("""{"db_id":"db-1"}""")
                "store.history" -> list("versions", entries.filter { parsed(it).entryId == args.string("entry_id") })
                "store.current" -> list("entries", entries.filter { parsed(it).confirmed })
                "store.drafts" -> list("entries", entries.filter { !parsed(it).confirmed })
                else -> writes
            }
        }

        fun last(op: String): JsonObject = calls.last { it.first == op }.second
    }

    private fun open(engine: Fake, id: String) = SleepActionsViewModel(engine, id).also { it.refresh() }

    @Test
    fun aRatingOffersEverySleepOfItsNightAndLinksOnlyThePickedOne() {
        val engine = Fake(rating(), night, later, nap)
        val model = open(engine, "r")
        assertEquals(listOf("night", "later"), model.state.value.linkChoices.map { it.entryId })
        assertTrue(engine.calls.none { it.first.startsWith("sleep.") })

        model.link(model.state.value.linkChoices.first())
        assertEquals(
            Json.parseToJsonElement(
                """{"rating_id":"r","rating_version":1,"session_id":"night","session_version":1,
                    "confirm":true,"instance":"db-1"}""",
            ),
            engine.last("sleep.link_rating"),
        )
        assertTrue(model.state.value.canUndo)
        assertEquals(1, model.state.value.saves)

        model.undo()
        assertEquals(Json.parseToJsonElement(changes), engine.last("sleep.undo")["changes"])
        assertFalse(model.state.value.canUndo)
    }

    @Test
    fun aSleepThatChangedIsShownAgainAndNothingIsLinked() {
        val engine = Fake(rating(), night)
        val model = open(engine, "r")
        val choice = model.state.value.linkChoices.single()
        engine.writes = EngineResult.Err("conflict", "changed")
        engine.entries = listOf(rating(), sleep("night", "03T22:00", "04T01:30", version = 2, confirmed = false))
        model.link(choice)
        assertEquals(STALE_LINK_TEXT, model.state.value.message)
        assertEquals(2, model.state.value.linkChoices.single().version)
        assertFalse(model.state.value.canUndo)
    }

    @Test
    fun aLinkedRatingNamesItsSleepBothWays() {
        val linked = rating("""{"quality":4,"session":"later"}""", version = 2)
        val fromRating = open(Fake(linked, later), "r").state.value
        assertEquals("later", fromRating.linkedTo?.entryId)
        assertTrue(fromRating.linkChoices.isEmpty())
        val fromSleep = open(Fake(linked, later), "later").state.value
        assertEquals(listOf(4), fromSleep.ratings.map { restedness(it) })
        assertEquals(listOf("Quality: 4", "Linked to a recorded sleep"), describePayload(parsed(linked).payload))
    }

    @Test
    fun splittingNeedsTwoTimesInsideInOrder() {
        val engine = Fake(later)
        val model = open(engine, "later")
        for ((wake, asleep) in listOf("05:00" to "04:00", "02:00" to "05:00", "04:00" to "04:00")) {
            model.split(LocalTime.parse(wake), LocalTime.parse(asleep), utc)
            assertEquals("Pick two times inside this sleep, the waking first.", model.state.value.message)
        }
        assertTrue(engine.calls.none { it.first == "sleep.split" })
        model.split(LocalTime.parse("04:00"), LocalTime.parse("04:30"), utc)
        val args = engine.last("sleep.split")
        assertEquals("2031-05-04T04:00:00Z", args.string("first_end"))
        assertEquals("2031-05-04T04:30:00Z", args.string("second_start"))
    }

    @Test
    fun aClockTimeIsFoundOnTheRightSideOfMidnight() {
        val span = Occurred(Instant.parse("2031-05-03T22:00:00Z"), Instant.parse("2031-05-04T06:00:00Z"), "exact", "UTC")
        assertEquals(Instant.parse("2031-05-03T23:15:00Z"), momentInside(LocalTime.of(23, 15), span, utc))
        assertEquals(Instant.parse("2031-05-04T01:00:00Z"), momentInside(LocalTime.of(1, 0), span, utc))
        assertNull(momentInside(LocalTime.of(22, 0), span, utc))
        assertNull(momentInside(LocalTime.of(12, 0), span, utc))
    }

    @Test
    fun onlyCloseSleepsThatDoNotOverlapCanBeJoined() {
        val overlapping = sleep("copy", "03T22:10", "04T02:05")
        val engine = Fake(night, later, nap, overlapping)
        val model = open(engine, "night")
        assertEquals(listOf("later"), model.state.value.joinChoices.map { it.entryId })
        assertEquals(Duration.ofHours(1), gapBetween(parsed(later).occurred, parsed(night).occurred))
        engine.writes = EngineResult.Err("invalid_payload", "both sleeps have a restedness rating")
        model.join(model.state.value.joinChoices.single())
        assertEquals("true", engine.last("sleep.join")["awake_between"].toString())
        assertEquals("Not saved: both sleeps have a restedness rating", model.state.value.message)
    }

    @Test
    fun aRemovedSleepOffersNothingButKeepsItsUndo() {
        val engine = Fake(night, later)
        val model = open(engine, "later")
        engine.entries = listOf(night, later.replace("\"retracted\":false", "\"retracted\":true"))
        model.join(model.state.value.joinChoices.single())
        val state = model.state.value
        assertTrue(state.entry!!.retracted && state.canUndo)
        assertTrue(state.joinChoices.isEmpty() && state.linkChoices.isEmpty())
    }
}
