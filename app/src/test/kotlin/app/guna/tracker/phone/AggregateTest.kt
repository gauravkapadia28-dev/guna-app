package app.guna.tracker.phone

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** All events are synthetic. */
class AggregateTest {
    private val day = Day.of(LocalDate.parse("2026-01-02"), ZoneId.of("UTC"))

    private fun at(hour: Int, minute: Int = 0): Instant =
        day.span.start.plusSeconds(hour * 3600L + minute * 60L)

    private fun event(at: Instant, type: UsageType, pkg: String = "", component: String = "") =
        UsageEvent(at, type, pkg, component)

    private val categories = mapOf("a.video" to "video", "a.music" to "audio")
    private fun category(pkg: String) = categories[pkg] ?: "other"

    @Test
    fun screenSessionsPairOnWithOffAndKeepTheOpenOne() {
        val sessions = screenSessions(
            listOf(
                event(at(1), UsageType.SCREEN_OFF),
                event(at(2), UsageType.SCREEN_ON),
                event(at(2, 10), UsageType.SCREEN_OFF),
                event(at(3), UsageType.SCREEN_ON),
                event(at(4), UsageType.STARTUP),
                event(at(5), UsageType.SCREEN_ON),
                event(at(5, 1), UsageType.SHUTDOWN),
                event(at(6), UsageType.SCREEN_ON),
            ),
        )

        assertEquals(listOf(Span(at(2), at(2, 10)), Span(at(5), at(5, 1))), sessions.closed)
        assertEquals(at(6), sessions.openSince)
    }

    @Test
    fun unlockEventsBecomeSortedUniqueInstantsAndLeaveScreenSessionsAlone() {
        val events = listOf(
            event(at(9), UsageType.UNLOCK),
            event(at(7), UsageType.UNLOCK),
            event(at(9), UsageType.UNLOCK),
            event(at(8), UsageType.SCREEN_ON),
            event(at(8, 30), UsageType.SCREEN_OFF),
        )

        assertEquals(listOf(at(7), at(9)), unlocks(events))
        assertEquals(listOf(Span(at(8), at(8, 30))), screenSessions(events).closed)
    }

    @Test
    fun appUseClipsToTheDayAndNeverCountsAMinuteTwice() {
        val use = appUse(
            listOf(
                // In front since before midnight.
                event(at(-1), UsageType.RESUMED, "a.other", "One"),
                event(at(0, 30), UsageType.PAUSED, "a.other", "One"),
                // Two screens of one video app overlap.
                event(at(8), UsageType.RESUMED, "a.video", "One"),
                event(at(8, 10), UsageType.RESUMED, "a.video", "Two"),
                event(at(8, 20), UsageType.PAUSED, "a.video", "One"),
                event(at(8, 30), UsageType.PAUSED, "a.video", "Two"),
                // Playback with the screen off.
                event(at(9), UsageType.SERVICE_START, "a.music", "Play"),
                event(at(9, 45), UsageType.SERVICE_STOP, "a.music", "Play"),
            ),
            day,
            ::category,
        )!!

        assertEquals(60L, use.totalMinutes)
        assertEquals(mapOf("other" to 30L, "video" to 30L), use.byCategory)
        assertEquals(75L, use.mediaMinutes)
        assertEquals(1440L, use.coveredMinutes)
    }

    @Test
    fun timeSwitchedOffIsNotCovered() {
        val use = appUse(
            listOf(
                event(at(1), UsageType.RESUMED, "a.other"),
                event(at(2), UsageType.SHUTDOWN),
                event(at(10), UsageType.STARTUP),
            ),
            day,
            ::category,
        )!!

        assertEquals(60L, use.totalMinutes)
        assertEquals(1440L - 8 * 60, use.coveredMinutes)
    }

    @Test
    fun aStartWithoutAShutdownIsOffSinceTheLastEvent() {
        val events = listOf(event(at(3), UsageType.SCREEN_ON), event(at(5), UsageType.STARTUP))

        assertEquals(120L, offMinutes(events, day))
    }

    @Test
    fun aDayWithoutEventsIsUnknownNotZero() {
        assertNull(appUse(listOf(event(at(-2), UsageType.RESUMED, "a.other")), day, ::category))
    }

    @Test
    fun calendarCountsEventsAndMergesBusyTime() {
        val instances = listOf(
            CalendarInstance(at(9), at(10), allDay = false, free = false),
            CalendarInstance(at(9, 30), at(10, 30), allDay = false, free = false),
            CalendarInstance(at(12), at(13), allDay = false, free = true),
            CalendarInstance(at(23), at(25), allDay = false, free = false),
            CalendarInstance(at(0), at(24), allDay = true, free = false),
            // The day before, as an all-day event and as one ending at midnight.
            CalendarInstance(at(-24), at(0), allDay = true, free = false),
            CalendarInstance(at(-1), at(0), allDay = false, free = false),
        )

        assertEquals(CalendarTotal(events = 5, busyMinutes = 150), calendarTotal(instances, day))
    }

    @Test
    fun callsAreThoseThatStartedThatDay() {
        val rows = listOf(CallRow(at(-1), 600), CallRow(at(1), 90), CallRow(at(2), 0), CallRow(at(24), 60))

        assertEquals(CallTotal(calls = 2, minutes = 2), callTotal(rows, day))
    }
}
