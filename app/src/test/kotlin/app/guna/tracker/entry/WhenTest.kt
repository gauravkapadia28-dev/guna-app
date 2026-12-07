package app.guna.tracker.entry

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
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
}
