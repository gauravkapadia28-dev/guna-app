package app.guna.tracker.entry

import app.guna.tracker.engine.EngineFake
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhenTest {
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val now = Instant.parse("2026-03-10T12:00:00.750Z")

    private fun range(start: String, end: String, precision: String) =
        Occurred(Instant.parse(start), Instant.parse(end), precision, "Asia/Tokyo")

    @Test
    fun aBackDatedMorningIsTheLocalRange() {
        assertEquals(
            range("2026-03-01T20:00:00Z", "2026-03-02T03:00:00Z", "part_of_day"),
            occurred(WhenChoice.Part(LocalDate.of(2026, 3, 2), DayPart.MORNING), tokyo, now),
        )
    }

    @Test
    fun aNightRunsIntoTheNextDay() {
        assertEquals(
            range("2026-03-02T12:00:00Z", "2026-03-02T20:00:00Z", "part_of_day"),
            occurred(WhenChoice.Part(LocalDate.of(2026, 3, 2), DayPart.NIGHT), tokyo, now),
        )
    }

    @Test
    fun exactNowAndAround() {
        val at = LocalDateTime.of(2026, 3, 2, 9, 0)
        assertEquals(
            range("2026-03-02T00:00:00Z", "2026-03-02T00:00:00Z", "exact"),
            occurred(WhenChoice.Exact(at), tokyo, now),
        )
        assertEquals(
            range("2026-03-01T23:45:00Z", "2026-03-02T00:15:00Z", "within_30min"),
            occurred(WhenChoice.Around(at), tokyo, now),
        )
        assertEquals(
            range("2026-03-10T12:00:00Z", "2026-03-10T12:00:00Z", "exact"),
            occurred(WhenChoice.Now, tokyo, now),
        )
        assertNull(occurred(WhenChoice.Unchanged, tokyo, now))
    }

    @Test
    fun onlyATimeThatHasNotBegunIsInTheFuture() {
        val today = LocalDate.of(2026, 3, 10)
        // It is 21:00 in Tokyo.
        assertFalse(isInFuture(WhenChoice.Part(today, DayPart.NIGHT), tokyo, now))
        assertTrue(isInFuture(WhenChoice.Part(today.plusDays(1), DayPart.MORNING), tokyo, now))
        assertTrue(isInFuture(WhenChoice.Exact(today.atTime(22, 0)), tokyo, now))
        assertFalse(isInFuture(WhenChoice.Around(today.atTime(20, 0)), tokyo, now))
    }

    @Test
    fun anIntervalAcrossMidnightStartsTheDayBefore() {
        val choice = WhenChoice.Interval(LocalDate.of(2026, 3, 2), LocalTime.of(23, 10), LocalTime.of(6, 40))
        assertEquals(
            Occurred(
                Instant.parse("2026-03-01T14:10:00Z"),
                Instant.parse("2026-03-01T21:40:00Z"),
                "exact",
                "Asia/Tokyo",
            ),
            occurred(choice, ZoneId.of("Asia/Tokyo"), Instant.parse("2026-03-02T12:00:00Z")),
        )
        assertNull(intervalProblem(choice, ZoneId.of("Asia/Tokyo")))
    }

    @Test
    fun anApproximateIntervalCarriesThatPrecision() {
        val choice = WhenChoice.Interval(
            LocalDate.of(2026, 3, 2),
            LocalTime.of(17, 0),
            LocalTime.of(18, 0),
            approximate = true,
        )
        val result = occurred(choice, ZoneId.of("UTC"), Instant.parse("2026-03-02T20:00:00Z"))
        assertEquals("within_30min", result?.precision)
        assertEquals(Instant.parse("2026-03-02T17:00:00Z"), result?.start)
        assertEquals(Instant.parse("2026-03-02T18:00:00Z"), result?.end)
    }

    @Test
    fun anIntervalNeedsBothTimesAndALength() {
        val zone = ZoneId.of("UTC")
        val day = LocalDate.of(2026, 3, 2)
        val now = Instant.parse("2026-03-02T20:00:00Z")
        assertNull(occurred(WhenChoice.Interval(day, from = LocalTime.of(1, 0)), zone, now))
        val empty = WhenChoice.Interval(day, LocalTime.of(7, 0), LocalTime.of(7, 0))
        assertEquals("The end must be after the start", intervalProblem(empty, zone))
        val short = WhenChoice.Interval(day, LocalTime.of(7, 0), LocalTime.of(7, 30), approximate = true)
        assertEquals("For 30 minutes or less, enter exact times", intervalProblem(short, zone))
        val ahead = WhenChoice.Interval(day, LocalTime.of(19, 0), LocalTime.of(21, 0))
        assertTrue(isInFuture(ahead, zone, now))
    }

    @Test
    fun aStayOfWholeDaysRunsFromMidnightToMidnight() {
        val choice = WhenChoice.DayRange(LocalDate.of(2026, 3, 3), LocalDate.of(2026, 3, 5))
        assertEquals(
            range("2026-03-02T15:00:00Z", "2026-03-05T15:00:00Z", "part_of_day"),
            occurred(choice, tokyo, now),
        )
    }

    @Test
    fun aStayWithPartsOfDayUsesThem() {
        val choice = WhenChoice.DayRange(
            LocalDate.of(2026, 3, 3),
            LocalDate.of(2026, 3, 5),
            arrival = DayPart.EVENING,
            departure = DayPart.MORNING,
        )
        assertEquals(
            range("2026-03-03T07:00:00Z", "2026-03-05T03:00:00Z", "part_of_day"),
            occurred(choice, tokyo, now),
        )
    }

    @Test
    fun aNightDepartureEndsTheNextMorning() {
        val choice = WhenChoice.DayRange(
            LocalDate.of(2026, 3, 3),
            LocalDate.of(2026, 3, 5),
            departure = DayPart.NIGHT,
        )
        assertEquals(
            range("2026-03-02T15:00:00Z", "2026-03-05T20:00:00Z", "part_of_day"),
            occurred(choice, tokyo, now),
        )
    }

    @Test
    fun aStayIsCheckedForItsDates() {
        val today = LocalDate.of(2026, 3, 10)
        fun problem(
            start: LocalDate,
            end: LocalDate,
            arrival: DayPart? = null,
            departure: DayPart? = null,
        ) = dayRangeProblem(WhenChoice.DayRange(start, end, arrival, departure), today)

        assertEquals("The end must be on or after the start", problem(today, today.minusDays(1)))
        assertEquals(
            "The start can't be in the future",
            problem(today.plusDays(1), today.plusDays(1)),
        )
        assertEquals("The end can be at most 30 days ahead", problem(today, today.plusDays(31)))
        assertNull(problem(today, today.plusDays(30)))
        assertNull(problem(today, today))
        assertEquals(
            "The end must be after the start",
            problem(today, today, DayPart.EVENING, DayPart.MORNING),
        )
    }

    @Test
    fun aStayIsInTheFutureOnlyWhenItStartsLater() {
        val today = LocalDate.of(2026, 3, 10)
        // It is 21:00 in Tokyo.
        assertFalse(isInFuture(WhenChoice.DayRange(today, today.plusDays(2)), tokyo, now))
        assertTrue(isInFuture(WhenChoice.DayRange(today.plusDays(1), today.plusDays(2)), tokyo, now))
    }

    @Test
    fun aStoredStayComesBackAsItsDatesAndParts() {
        val stored = range("2026-03-03T07:00:00Z", "2026-03-05T03:00:00Z", "part_of_day")
        assertEquals(
            WhenChoice.DayRange(
                LocalDate.of(2026, 3, 3),
                LocalDate.of(2026, 3, 5),
                arrival = DayPart.EVENING,
                departure = DayPart.MORNING,
            ),
            dayRangeOf(stored, tokyo),
        )
    }

    private fun utc(start: String, end: String, precision: String) =
        Occurred(Instant.parse(start), Instant.parse(end), precision, "UTC")

    @Test
    fun sleepExactPointAndIntervalsKeepMeasuredLabels() {
        // S8: exact point
        assertEquals(
            "2026-03-08 13:00",
            describeOccurred(utc("2026-03-08T13:00:00Z", "2026-03-08T13:00:00Z", "exact"), SLEEP_KIND),
        )
        // S2: exact 30-min interval
        assertEquals(
            "2026-03-08 13:00 to 13:30",
            describeOccurred(utc("2026-03-08T13:00:00Z", "2026-03-08T13:30:00Z", "exact"), SLEEP_KIND),
        )
        // S9: exact overnight interval
        assertEquals(
            "2026-03-07 23:00 to 2026-03-08 07:00",
            describeOccurred(utc("2026-03-07T23:00:00Z", "2026-03-08T07:00:00Z", "exact"), SLEEP_KIND),
        )
    }

    @Test
    fun sleepWithin30MinShowsMidpointOnly() {
        // S1: 30-min approximate window around 13:00 (no elapsed duration claim)
        val label = describeOccurred(
            utc("2026-03-08T12:45:00Z", "2026-03-08T13:15:00Z", "within_30min"),
            SLEEP_KIND,
        )
        assertEquals("around 2026-03-08 13:00", label)
        assertFalse(label.contains("to"))
        assertFalse(label.contains("h"))
    }

    @Test
    fun sleepLongWithin30MinShowsApproximateBoundsWithoutDurationEstimate() {
        // S3: revised A2 — v13 stores no writer-intent field, so manual and imported are both bounds-only.
        val s3 = utc("2026-03-07T23:00:00Z", "2026-03-08T07:00:00Z", "within_30min")
        val manualEntry = EntryVersion(
            entryId = "s3-manual",
            version = 1,
            kind = SLEEP_KIND,
            payload = JsonObject(mapOf("quality" to JsonPrimitive(4))),
            occurred = s3,
            loggedAt = Instant.parse("2026-03-08T08:00:00Z"),
            retracted = false,
            source = "manual",
        )
        val importedEntry = manualEntry.copy(entryId = "s3-import", source = "import")
        for (entry in listOf(manualEntry, importedEntry)) {
            val label = describeOccurred(entry.occurred, entry.kind)
            assertEquals("around 2026-03-07 23:00 to 2026-03-08 07:00 (approximate)", label)
            assertFalse(label.contains("about 8"))
            assertFalse(label.contains("8 h"))
        }
        // Same-day >30 min approximate window uses short end time.
        assertEquals(
            "around 2026-03-08 13:00 to 14:30 (approximate)",
            describeOccurred(utc("2026-03-08T13:00:00Z", "2026-03-08T14:30:00Z", "within_30min"), SLEEP_KIND),
        )
    }

    @Test
    fun sleepPartOfDayUsesPartLabelAndFallsBackForUnknownBounds() {
        // S4: night part of day without suggesting continuous sleep 21:00 to 05:00.
        val s4 = utc("2026-03-07T21:00:00Z", "2026-03-08T05:00:00Z", "part_of_day")
        assertEquals(DayPart.NIGHT, partOfDayFor(s4, ZoneId.of("UTC")))
        val label = describeOccurred(s4, SLEEP_KIND)
        assertEquals("2026-03-07 · Night (approximate time)", label)
        assertFalse(label.contains("21:00"))
        assertFalse(label.contains("05:00"))

        val morning = utc("2026-03-08T05:00:00Z", "2026-03-08T12:00:00Z", "part_of_day")
        assertEquals(DayPart.MORNING, partOfDayFor(morning, ZoneId.of("UTC")))
        assertEquals("2026-03-08 · Morning (approximate time)", describeOccurred(morning, SLEEP_KIND))

        // DST night still matches DayPart.NIGHT in local wall-clock time.
        val nyNight = Occurred(
            Instant.parse("2026-03-08T02:00:00Z"), // 2026-03-07 21:00 EST
            Instant.parse("2026-03-08T09:00:00Z"), // 2026-03-08 05:00 EDT
            "part_of_day",
            "America/New_York",
        )
        assertEquals(DayPart.NIGHT, partOfDayFor(nyNight, ZoneId.of("America/New_York")))
        assertEquals("2026-03-07 · Night (approximate time)", describeOccurred(nyNight, SLEEP_KIND))

        // Non-matching part_of_day bounds fall back cleanly without implying continuous sleep.
        val customOvernight = utc("2026-03-07T20:00:00Z", "2026-03-08T06:00:00Z", "part_of_day")
        assertNull(partOfDayFor(customOvernight, ZoneId.of("UTC")))
        assertEquals("2026-03-07 to 2026-03-08 · approximate window", describeOccurred(customOvernight, SLEEP_KIND))

        val customSameDay = utc("2026-03-08T06:00:00Z", "2026-03-08T10:00:00Z", "part_of_day")
        assertNull(partOfDayFor(customSameDay, ZoneId.of("UTC")))
        assertEquals("2026-03-08 · approximate window", describeOccurred(customSameDay, SLEEP_KIND))

        // Exact precision with night boundaries is not classified as part_of_day.
        assertNull(partOfDayFor(utc("2026-03-07T21:00:00Z", "2026-03-08T05:00:00Z", "exact"), ZoneId.of("UTC")))
    }

    @Test
    fun sleepDaySpanAndUnknownPrecisionArePreserved() {
        assertEquals(
            "2026-03-07 to 2026-03-08",
            describeOccurred(utc("2026-03-07T00:00:00Z", "2026-03-09T00:00:00Z", DAY_SPAN), SLEEP_KIND),
        )
        assertEquals(
            "2026-03-08 13:00 to 14:00 (custom_precision)",
            describeOccurred(utc("2026-03-08T13:00:00Z", "2026-03-08T14:00:00Z", "custom_precision"), SLEEP_KIND),
        )
        assertEquals(
            "2026-03-08 13:00 (custom_precision)",
            describeOccurred(utc("2026-03-08T13:00:00Z", "2026-03-08T13:00:00Z", "custom_precision"), SLEEP_KIND),
        )
    }

    @Test
    fun nonSleepKindsKeepExistingTimeLabels() {
        val s4Bounds = utc("2026-03-07T21:00:00Z", "2026-03-08T05:00:00Z", "part_of_day")
        assertEquals("2026-03-07 21:00 to 05:00", describeOccurred(s4Bounds, "ac_fan"))
        assertEquals("2026-03-07 21:00 to 05:00", describeOccurred(s4Bounds, "mood_moment"))
        assertEquals("2026-03-07 21:00 to 05:00", describeOccurred(s4Bounds))

        val longApprox = utc("2026-03-07T23:00:00Z", "2026-03-08T07:00:00Z", "within_30min")
        assertEquals("around 2026-03-07 23:00 to 2026-03-08 07:00", describeOccurred(longApprox, "ac_fan"))
        assertEquals("around 2026-03-07 23:00 to 2026-03-08 07:00", describeOccurred(longApprox))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun payloadOnlySleepEditNeverRewritesOccurredBoundsOrPrecision() {
        val cases = listOf(
            Triple("2026-03-07T23:00:00Z", "2026-03-08T07:00:00Z", "exact"),
            Triple("2026-03-07T23:00:00Z", "2026-03-08T07:00:00Z", "within_30min"),
            Triple("2026-03-08T12:45:00Z", "2026-03-08T13:15:00Z", "within_30min"),
            Triple("2026-03-07T21:00:00Z", "2026-03-08T05:00:00Z", "part_of_day"),
        )
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            for ((idx, spec) in cases.withIndex()) {
                val (start, end, precision) = spec
                val entryJson = """{"entry_id":"sl-$idx","version":1,"kind":"sleep","payload":{"quality":4},""" +
                    """"occurred":{"start":"$start","end":"$end","precision":"$precision","tz":"UTC"},""" +
                    """"logged_at":"2026-03-08T08:00:00Z","retracted":false,"source":"manual","confirmed":true}"""
                val engine = EngineFake(
                    mapOf(
                        "kinds.list" to Fixtures.kinds,
                        "settings.get" to Fixtures.ok("""{"rollover_hour":3}"""),
                        "store.history" to Fixtures.entries("versions", entryJson),
                        "store.edit" to Fixtures.ok("""{"entry_id":"sl-$idx","version":2}"""),
                    ),
                )
                val vm = FormViewModel(
                    engine = engine,
                    kindId = SLEEP_KIND,
                    entryId = "sl-$idx",
                    zone = { ZoneId.of("UTC") },
                    clock = { Instant.parse("2026-03-08T18:00:00Z") },
                )
                // Payload-only edit: change quality (and on the last case, clear quality).
                vm.change("quality") { input ->
                    if (precision == "part_of_day") {
                        input.withValue("quality", null)
                    } else {
                        input.withValue("quality", JsonPrimitive(2))
                    }
                }
                assertEquals(WhenChoice.Unchanged, vm.state.value.choice)
                vm.save()
                val editCall = engine.calls.single { it.first == "store.edit" }.second
                val changes = editCall["changes"] as JsonObject
                assertFalse("occurred must not be sent for $precision ($start..$end)", "occurred" in changes)
                assertTrue("payload" in changes)
                assertTrue(vm.state.value.saved)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
