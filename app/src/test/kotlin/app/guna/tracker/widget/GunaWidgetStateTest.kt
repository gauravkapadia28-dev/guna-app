package app.guna.tracker.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GunaWidgetStateTest {
    @Test
    fun encodeDecodeRoundTripsAndCapsAtThreeHabits() {
        val snapshot = WidgetSnapshot(
            habits = (1..5).map { i ->
                WidgetHabit("h$i", "habit:h$i", "Habit $i", if (i == 1) "done" else "unknown")
            },
            discreet = true,
        )
        val decoded = decodeWidgetSnapshot(encodeWidgetSnapshot(snapshot))
        assertTrue(decoded.discreet)
        assertEquals(MAX_WIDGET_HABITS, decoded.habits.size)
        assertEquals("done", decoded.habits[0].status)
    }

    @Test
    fun optimisticUpdateAndRollbackPreserveRetryFlag() {
        val start = WidgetSnapshot(listOf(WidgetHabit("h1", "habit:h1", "Walk", "unknown")))
        val optimistic = start.withHabitStatus("h1", nextWidgetHabitStatus("unknown"))
        assertEquals("done", optimistic.habits.single().status)
        assertFalse(optimistic.habits.single().retryFailed)
        assertEquals("skipped", nextWidgetHabitStatus("done"))
        assertEquals("unknown", nextWidgetHabitStatus("skipped"))

        val rolledBack = optimistic.withHabitError("h1", "unknown")
        assertEquals("unknown", rolledBack.habits.single().status)
        assertTrue(rolledBack.habits.single().retryFailed)
    }

    @Test
    fun defaultSnapshotIsDiscreetAndPreservesLastEntryId() {
        assertTrue(WidgetSnapshot().discreet)
        assertTrue(decodeWidgetSnapshot(null).discreet)
        val saved = WidgetSnapshot(
            habits = listOf(
                WidgetHabit(
                    "h1", "habit:h1", "Walk", "done", lastEntryId = "e-42", lastEntryVersion = 3,
                ),
            ),
            discreet = true,
        )
        val decoded = decodeWidgetSnapshot(encodeWidgetSnapshot(saved))
        assertEquals("e-42", decoded.habits.single().lastEntryId)
        assertEquals(3, decoded.habits.single().lastEntryVersion)
    }
}
