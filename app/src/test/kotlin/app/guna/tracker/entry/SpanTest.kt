package app.guna.tracker.entry

import app.guna.tracker.engine.EngineFake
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Stretches and period summaries (ADR-008, #322). Every value is synthetic. */
@OptIn(ExperimentalCoroutinesApi::class)
class SpanTest {
    private val utc = { ZoneId.of("UTC") }
    private val clock = { Instant.parse("2026-01-05T10:00:00Z") }
    private val today = LocalDate.of(2026, 1, 5)

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun fake(vararg answers: Pair<String, String>) =
        EngineFake(
            mapOf(
                "kinds.list" to Fixtures.kinds,
                "settings.get" to Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}"""),
                *answers,
            ),
        )

    private fun kind(id: String): KindSpec =
        parseKinds(Json.parseToJsonElement(java.io.File("../data/kinds/entry_kinds.json").readText()))!!
            .first { it.id == id }

    /** A stored span entry; [start] and [end] are UTC instants. */
    private fun spanEntry(
        kind: String,
        payload: String,
        start: String,
        end: String,
        tz: String = "UTC",
    ) = """{"entry_id":"s1","version":1,"kind":"$kind","payload":$payload,""" +
        """"occurred":{"start":"$start","end":"$end","precision":"day_span","tz":"$tz"},""" +
        """"logged_at":"2026-01-05T09:00:00.000000Z","retracted":false,"source":"manual"}"""

    private fun version(entry: String): EntryVersion = parseEntry(Json.parseToJsonElement(entry))!!

    @Test
    fun theCatalogueSaysWhichKindsTakeSpans() {
        assertEquals(listOf("typical"), kind("fresh_air").spanModes)
        assertEquals("minutes", kind("fresh_air").spanAmountField)
        assertEquals(SPAN_HOLDS, kind("ac_fan").spanMode)
        assertNull(kind("ac_fan").spanAmountField)
        assertNull(kind("sleep").spanMode)
    }

    @Test
    fun aTypicalFreshAirSpanIsRecordedFromLocalMidnightToTheMidnightAfter() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry()))
        val model = FormViewModel(engine, "fresh_air", null, { ZoneId.of("Asia/Kolkata") }, clock)
        assertEquals(WhenChoice.Span(today, today), model.state.value.span)

        model.change("source") { it.withValue("source", JsonPrimitive("walk")) }
        model.setWhen(WhenChoice.Span(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 4)))
        model.changeSpan { it.copy(low = "20", high = "40", daysOff = "1", confidence = "rough") }
        assertTrue(model.state.value.canSave)
        model.save()

        val args = engine.calls.first { it.first == "store.record" }.second
        assertEquals(
            json(
                """{"start":"2025-12-31T18:30:00Z","end":"2026-01-04T18:30:00Z",""" +
                    """"precision":"day_span","tz":"Asia/Kolkata"}""",
            ),
            args["occurred"],
        )
        assertEquals(
            json(
                """{"source":"walk","span":{"mode":"typical","low":20,"high":40,""" +
                    """"days_off":1,"confidence":"rough"}}""",
            ),
            args["payload"],
        )
        assertTrue(model.state.value.saved)
    }

    @Test
    fun aHoldsSpanHasNoLowOrHigh() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry()))
        val model = FormViewModel(engine, "ac_fan", null, utc, clock)
        model.change("device") { it.withValue("device", JsonPrimitive("fan")) }
        // A holds span may run up to 30 days ahead.
        model.setWhen(WhenChoice.Span(LocalDate.of(2026, 1, 3), LocalDate.of(2026, 1, 20)))
        model.changeSpan { it.copy(low = "2", high = "3", daysOff = "1") }
        model.save()

        val args = engine.calls.first { it.first == "store.record" }.second
        assertEquals(json("""{"device":"fan","span":{"mode":"holds"}}"""), args["payload"])
        assertEquals(JsonPrimitive("2026-01-21T00:00:00Z"), (args["occurred"] as JsonObject)["end"])
    }

    @Test
    fun eachValidationMessageAppears() {
        val typical = kind("fresh_air")
        val holds = kind("ac_fan")
        fun span(from: String, to: String) = WhenChoice.Span(LocalDate.parse(from), LocalDate.parse(to))
        fun problems(kind: KindSpec, range: WhenChoice.Span, input: SpanInput = SpanInput()) =
            spanProblems(kind, range, input, today)

        assertEquals(
            mapOf("dates" to "To must be on or after From"),
            problems(typical, span("2026-01-04", "2026-01-03")),
        )
        assertEquals(
            mapOf("dates" to "A span can be at most 92 days"),
            problems(holds, span("2025-10-01", "2026-01-01")),
        )
        assertEquals(emptyMap<String, String>(), problems(holds, span("2025-10-02", "2026-01-01")))
        assertEquals(
            mapOf("dates" to "A summary can't end after today"),
            problems(typical, span("2026-01-04", "2026-01-06")),
        )
        assertEquals(
            mapOf("dates" to "It can end at most 30 days ahead"),
            problems(holds, span("2026-01-04", "2026-02-05")),
        )
        assertEquals(emptyMap<String, String>(), problems(holds, span("2026-01-04", "2026-02-04")))
        val days = span("2026-01-01", "2026-01-04")
        assertEquals(
            mapOf("high" to "Low must not be above high"),
            problems(typical, days, SpanInput(low = "40", high = "20")),
        )
        assertEquals(
            mapOf("high" to "Enter both, or neither"),
            problems(typical, days, SpanInput(low = "40")),
        )
        assertEquals(
            mapOf("low" to "Enter a number of at least 0"),
            problems(typical, days, SpanInput(low = "-1", high = "20")),
        )
        assertEquals(
            mapOf("days_off" to "Days off can't be more than the 4 days"),
            problems(typical, days, SpanInput(daysOff = "5")),
        )
        assertEquals(emptyMap<String, String>(), problems(typical, days, SpanInput(daysOff = "4")))
    }

    @Test
    fun theFormCannotSaveASpanWithAProblem() {
        val model = FormViewModel(fake(), "fresh_air", null, utc, clock)
        model.change("source") { it.withValue("source", JsonPrimitive("walk")) }
        model.setWhen(WhenChoice.Span(LocalDate.of(2026, 1, 4), LocalDate.of(2026, 1, 3)))
        assertEquals("To must be on or after From", model.state.value.whenError)
        assertFalse(model.state.value.canSave)

        model.setWhen(WhenChoice.Span(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 4)))
        model.changeSpan { it.copy(low = "40", high = "20") }
        assertEquals(mapOf("high" to "Low must not be above high"), model.state.value.spanErrors)
        assertFalse(model.state.value.canSave)

        model.changeSpan { it.copy(high = "60") }
        assertTrue(model.state.value.canSave)
    }

    @Test
    fun anEngineSpanErrorIsShownBesideTheSpan() {
        val engine = fake(
            "store.record" to Fixtures.error("invalid_args", "a typical span can't end after today", "occurred"),
        )
        val model = FormViewModel(engine, "fresh_air", null, utc, clock)
        model.change("source") { it.withValue("source", JsonPrimitive("walk")) }
        model.setWhen(WhenChoice.Span(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 4)))
        model.save()

        assertEquals(
            mapOf("occurred" to "a typical span can't end after today"),
            model.state.value.engineErrors,
        )
        assertFalse(model.state.value.saved)
    }

    @Test
    fun editingASpanKeepsItsSpanAndLeftOutDays() {
        val stored = spanEntry(
            "fresh_air",
            """{"source":"window","span":{"mode":"typical","low":10,"high":30,"except_days":["2026-01-02"]}}""",
            "2026-01-01T00:00:00.000000Z",
            "2026-01-05T00:00:00.000000Z",
        )
        val engine = fake(
            "store.history" to Fixtures.entries("versions", stored),
            "store.edit" to Fixtures.ok(stored),
        )
        val model = FormViewModel(engine, "fresh_air", "s1", utc, clock)
        assertEquals(WhenChoice.Span(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 4)), model.state.value.span)
        assertEquals("10", model.state.value.spanInput.low)

        model.change("source") { it.withValue("source", JsonPrimitive("ride")) }
        model.save()

        val args = engine.calls.first { it.first == "store.edit" }.second
        assertEquals(
            json(
                """{"payload":{"source":"ride","span":{"mode":"typical","low":10,"high":30,""" +
                    """"except_days":["2026-01-02"]}}}""",
            ),
            args["changes"],
        )
    }

    @Test
    fun notThisDayAddsTheDateSortedAndUnique() {
        val entry = version(
            spanEntry(
                "ac_fan",
                """{"device":"ac","span":{"mode":"holds","except_days":["2026-01-03"]}}""",
                "2026-01-01T00:00:00.000000Z",
                "2026-01-05T00:00:00.000000Z",
            ),
        )
        assertEquals(
            json(
                """{"entry_id":"s1","changes":{"payload":{"device":"ac",""" +
                    """"span":{"mode":"holds","except_days":["2026-01-02","2026-01-03"]}}}}""",
            ),
            notThisDayArgs(entry, LocalDate.of(2026, 1, 2)),
        )
        assertNull(notThisDayArgs(entry, LocalDate.of(2026, 1, 3)))
        assertNull(notThisDayArgs(entry, LocalDate.of(2026, 1, 5)))
    }

    @Test
    fun notThisDayOnTheDetailScreenSavesANewVersion() {
        val stored = spanEntry(
            "ac_fan",
            """{"device":"ac","span":{"mode":"holds"}}""",
            "2026-01-01T00:00:00.000000Z",
            "2026-01-05T00:00:00.000000Z",
        )
        val engine = fake(
            "store.history" to Fixtures.entries("versions", stored),
            "store.edit" to Fixtures.ok(stored),
        )
        val model = DetailViewModel(engine, "s1")
        model.refresh()
        model.notThisDay(LocalDate.of(2026, 1, 4))

        val args = engine.calls.first { it.first == "store.edit" }.second
        assertEquals(
            json("""{"payload":{"device":"ac","span":{"mode":"holds","except_days":["2026-01-04"]}}}"""),
            args["changes"],
        )
    }

    @Test
    fun endEarlierMovesTheEndAndDropsLaterLeftOutDays() {
        val entry = version(
            spanEntry(
                "fresh_air",
                """{"source":"walk","span":{"mode":"typical","days_off":3,"except_days":["2026-01-02","2026-01-04"]}}""",
                "2025-12-31T18:30:00.000000Z",
                "2026-01-04T18:30:00.000000Z",
                tz = "Asia/Kolkata",
            ),
        )
        assertEquals(
            json(
                """{"entry_id":"s1","changes":{"payload":{"source":"walk",""" +
                    """"span":{"mode":"typical","except_days":["2026-01-02"]}},""" +
                    """"occurred":{"start":"2025-12-31T18:30:00Z","end":"2026-01-02T18:30:00Z",""" +
                    """"precision":"day_span","tz":"Asia/Kolkata"}}}""",
            ),
            endEarlierArgs(entry, LocalDate.of(2026, 1, 2)),
        )
        assertNull(endEarlierArgs(entry, LocalDate.of(2026, 1, 4)))
        assertEquals(
            "2026-01-01 to 2026-01-04",
            describeOccurred(entry.occurred),
        )
    }
}
