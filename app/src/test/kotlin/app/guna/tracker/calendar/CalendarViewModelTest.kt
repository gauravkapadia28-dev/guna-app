package app.guna.tracker.calendar

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.DayPart
import app.guna.tracker.entry.Fixtures
import app.guna.tracker.entry.FormViewModel
import app.guna.tracker.entry.WhenChoice
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The calendar (ADR-008 §8, #324). Every value is synthetic. */
@OptIn(ExperimentalCoroutinesApi::class)
class CalendarViewModelTest {
    private val zone = { ZoneId.of("UTC") }
    private val today = LocalDate.of(2026, 3, 15)

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun day(date: String, body: String = "", state: String = "unknown") =
        """{"date":"$date","entries":{},"passive_signals":0,"drafts":0,"spans":[],"stays":[],""" +
            """"state":"$state"$body}"""

    private val span = """{"entry_id":"s1","kind":"fresh_air","mode":"typical",""" +
        """"first":"2026-03-10","last":"2026-03-12","excepted":false,"overridden":false}"""
    private val spanExcepted = span.replace("\"excepted\":false", "\"excepted\":true")
    private val stay = """{"entry_id":"t1","land":"dry","first":"2026-03-20","last":"2026-03-22"}"""

    private val month = Fixtures.ok(
        """{"days":[""" + listOf(
            day("2026-03-01"),
            day("2026-03-03", state = "logged").replace(
                "\"entries\":{}",
                "\"entries\":{\"food\":{\"manual\":1,\"confirmed_draft\":0,\"passive\":0,\"import\":0}}",
            ),
            day("2026-03-05").replace("\"drafts\":0", "\"drafts\":1"),
            day("2026-03-06").replace("\"passive_signals\":0", "\"passive_signals\":40"),
            day("2026-03-10", state = "logged").replace("\"spans\":[]", "\"spans\":[$span]"),
            day("2026-03-11").replace("\"spans\":[]", "\"spans\":[$spanExcepted]"),
            day("2026-03-21", state = "logged").replace("\"stays\":[]", "\"stays\":[$stay]"),
        ).joinToString(",") + """],"input_report":{"used":[],"missing":[]}}""",
    )

    private val daySheet = Fixtures.ok(
        """{"entries":[{"entry_id":"a1","kind":"sleep","source":"draft","confirmed":true,""" +
            """"occurred":{},"precision":"exact"},{"entry_id":"a2","kind":"food","source":"manual",""" +
            """"confirmed":true,"occurred":{},"precision":"part_of_day"}],"drafts":[],""" +
            """"spans":[$span],"stays":[]}""",
    )

    private fun model(engine: EngineFake) = CalendarViewModel(engine, zone, today)

    private fun days(engine: EngineFake): Map<Int, CalendarDay> =
        model(engine).state.value.days!!.associateBy { it.date.dayOfMonth }

    @Test
    fun monthParsingKeepsLoggedAndUnknownDaysApart() {
        val days = days(EngineFake(mapOf("calendar.month" to month)))

        assertFalse(days.getValue(1).logged)
        assertEquals(mapOf("food" to mapOf("manual" to 1)), days.getValue(3).entries)
        assertTrue(days.getValue(3).logged)
        assertEquals(1, days.getValue(5).drafts)
        assertFalse(days.getValue(5).logged)
        assertEquals(40, days.getValue(6).passiveSignals)
        assertTrue(days.getValue(6).entries.isEmpty())
        assertFalse(days.getValue(6).logged)
        assertEquals(listOf(Bar("s1", "Fresh air", false)), cellBars(days.getValue(10)))
        assertEquals(listOf(Bar("s1", null, true)), cellBars(days.getValue(11)))
        assertFalse(days.getValue(11).logged)
        assertEquals(listOf(Bar("t1", null, false)), cellBars(days.getValue(21)))
    }

    @Test
    fun monthNavigationRequestsTheRightMonth() {
        val engine = EngineFake(mapOf("calendar.month" to month))
        val model = model(engine)
        assertEquals(YearMonth.of(2026, 3), model.state.value.month)
        model.previous()
        model.previous()
        model.next()

        val asked = engine.calls.filter { it.first == "calendar.month" }.map { (_, args) ->
            (args["year"] as JsonPrimitive).content + "-" + (args["month"] as JsonPrimitive).content
        }
        assertEquals(listOf("2026-3", "2026-2", "2026-1", "2026-2"), asked)
        assertEquals(JsonPrimitive("UTC"), engine.calls.first().second["tz"])
        assertEquals(YearMonth.of(2026, 2), model.state.value.month)
    }

    @Test
    fun aYearBoundaryIsCrossed() {
        val engine = EngineFake(mapOf("calendar.month" to month))
        val model = CalendarViewModel(engine, zone, LocalDate.of(2026, 1, 9))
        model.previous()
        assertEquals(YearMonth.of(2025, 12), model.state.value.month)
    }

    @Test
    fun theDaySheetIsParsedWithProvenance() {
        val engine = EngineFake(mapOf("calendar.month" to month, "calendar.day" to daySheet))
        val model = model(engine)
        model.open(LocalDate.of(2026, 3, 10))

        val sheet = model.state.value.sheet!!
        assertEquals(LocalDate.of(2026, 3, 10), sheet.date)
        assertEquals(listOf("a1", "a2"), sheet.entries.map { it.entryId })
        assertEquals(
            listOf("Sleep · confirmed from Health Connect", "Food · you", "Fresh air: 2026-03-10 to 2026-03-12"),
            sheetLines(sheet),
        )
        assertEquals(0, sheet.drafts)
        assertEquals(true, sheet.entries.first().confirmed)
        assertEquals(JsonPrimitive("2026-03-10"), engine.calls.last().second["date"])
    }

    @Test
    fun notThisDayFromTheSheetEditsTheSpan() {
        val stored = """{"entry_id":"s1","version":1,"kind":"fresh_air",""" +
            """"payload":{"source":"walk","span":{"mode":"typical"}},""" +
            """"occurred":{"start":"2026-03-10T00:00:00Z","end":"2026-03-13T00:00:00Z",""" +
            """"precision":"day_span","tz":"UTC"},"logged_at":"2026-03-13T09:00:00Z",""" +
            """"retracted":false,"source":"manual"}"""
        val engine = EngineFake(
            mapOf(
                "calendar.month" to month,
                "calendar.day" to daySheet,
                "store.history" to Fixtures.entries("versions", stored),
                "store.edit" to Fixtures.ok(stored),
            ),
        )
        val model = model(engine)
        model.open(LocalDate.of(2026, 3, 11))
        model.notThisDay("s1")

        val edit = engine.calls.first { it.first == "store.edit" }.second
        assertEquals(
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"entry_id":"s1","changes":{"payload":{"source":"walk",""" +
                    """"span":{"mode":"typical","except_days":["2026-03-11"]}}}}""",
            ),
            edit,
        )
    }

    @Test
    fun missingCountsAndFlagsStayUnknown() {
        val bare = Fixtures.ok(
            """{"days":[{"date":"2026-03-02","entries":{},"state":"unknown"}]}""",
        )
        val day = days(EngineFake(mapOf("calendar.month" to bare))).getValue(2)
        assertEquals(null, day.drafts)
        assertEquals(null, day.passiveSignals)
        val sheet = parseDaySheet(
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"entries":[{"entry_id":"a1","kind":"sleep","source":"draft"}]}""",
            ),
            LocalDate.of(2026, 3, 2),
        )!!
        assertEquals(null, sheet.entries.single().confirmed)
        assertEquals("draft, confirmation unknown", provenance(sheet.entries.single()))
        assertEquals(listOf("Sleep · draft, confirmation unknown"), sheetLines(sheet))
    }

    @Test
    fun aCellShowsUpToThreeMarksThenACount() {
        fun withKinds(vararg kinds: String) = CalendarDay(
            date = LocalDate.of(2026, 3, 4),
            entries = kinds.associateWith { mapOf("manual" to 1) },
            passiveSignals = null,
            drafts = null,
            spans = emptyList(),
            stays = emptyList(),
            logged = true,
        )
        assertEquals(listOf("Food", "Note", "Sleep"), cellMarks(withKinds("sleep", "food", "note")))
        assertEquals(
            listOf("Food", "Libido", "Note", "+2"),
            cellMarks(withKinds("sleep", "food", "note", "libido", "stay")),
        )
    }

    @Test
    fun endEarlierFromTheSheetEditsTheSpanAndClosingClearsIt() {
        val stored = """{"entry_id":"s1","version":1,"kind":"fresh_air",""" +
            """"payload":{"source":"walk","span":{"mode":"typical"}},""" +
            """"occurred":{"start":"2026-03-10T00:00:00Z","end":"2026-03-13T00:00:00Z",""" +
            """"precision":"day_span","tz":"UTC"},"logged_at":"2026-03-13T09:00:00Z",""" +
            """"retracted":false,"source":"manual"}"""
        val engine = EngineFake(
            mapOf(
                "calendar.month" to month,
                "calendar.day" to daySheet,
                "store.history" to Fixtures.entries("versions", stored),
                "store.edit" to Fixtures.ok(stored),
            ),
        )
        val model = model(engine)
        model.open(LocalDate.of(2026, 3, 10))
        model.endEarlier("s1", LocalDate.of(2026, 3, 11))

        val changes = engine.calls.first { it.first == "store.edit" }.second["changes"]
        assertEquals(
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"start":"2026-03-10T00:00:00Z","end":"2026-03-12T00:00:00Z",""" +
                    """"precision":"day_span","tz":"UTC"}""",
            ),
            (changes as kotlinx.serialization.json.JsonObject)["occurred"],
        )
        model.closeSheet()
        assertEquals(null, model.state.value.sheet)
    }

    @Test
    fun noTextCountsMissingDaysOrStreaks() {
        val engine = EngineFake(mapOf("calendar.month" to month, "calendar.day" to daySheet))
        val model = model(engine)
        val days = model.state.value.days!!
        model.open(LocalDate.of(2026, 3, 1))
        val texts = days.flatMap { day -> cellMarks(day) + cellBars(day).mapNotNull { it.label } } +
            sheetLines(model.state.value.sheet!!)

        texts.forEach { text ->
            val lower = text.lowercase()
            assertFalse(text, "streak" in lower || "missed" in lower || "none" in lower)
            assertFalse(text, Regex("(^|\\D)0(\\D|$)").containsMatchIn(text))
        }
        days.filter { !it.logged && it.entries.isEmpty() && it.spans.isEmpty() && it.stays.isEmpty() }
            .forEach { assertTrue(cellMarks(it).isEmpty() && cellBars(it).isEmpty()) }
    }

    @Test
    fun aDayFromTheCalendarPresetsTheFormAndWaitsForATime() {
        val engine = EngineFake(
            mapOf(
                "kinds.list" to Fixtures.kinds,
                "settings.get" to Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}"""),
            ),
        )
        val date = LocalDate.of(2026, 3, 10)
        val model = FormViewModel(
            engine,
            "note",
            zone = zone,
            clock = { Instant.parse("2026-03-15T10:00:00Z") },
            date = date,
        )
        model.change("text") { it.withText("text", "Example") }
        assertEquals(WhenChoice.Part(date, DayPart.MORNING), model.state.value.choice)
        assertFalse(model.state.value.canSave)

        model.setWhen(WhenChoice.Part(date, DayPart.EVENING))
        assertTrue(model.state.value.canSave)
    }
}
