package app.guna.tracker.entry

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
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
}
