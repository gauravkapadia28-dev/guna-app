package app.guna.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrialCounterTest {
    private val start = 1_740_000_012_345L
    private val minute = 60_000L

    @Test
    fun intervalsNeedPositiveDurationAndMatchingGoodStatus() {
        assertEquals(1, goodIntervals(listOf(800, 0, 920, 760), listOf(0, 0, -1)))
        assertEquals(0, goodIntervals(emptyList(), listOf(0)))
        assertEquals(2, goodIntervals(listOf(750, 780), listOf(0, 0)))
    }

    @Test
    fun delayedSamplesUseMeasurementTimeAndMixedMinutesAreExcluded() {
        val trial = TrialCounter(start, screenOn = true)
        trial.screen(start + minute, false)
        trial.screen(start + 2 * minute + 1, true)
        trial.screen(start + 2 * minute + 2, false)
        trial.screen(start + 5 * minute, true)
        trial.ibi(start + 2 * minute, 4, 4) // Mixed minute.
        trial.ibi(start + minute, 1, 0)
        trial.ibi(start + minute + 1, 2, 1)
        trial.skin(start + 4 * minute)
        trial.skin(start + 5 * minute - 1)
        trial.skin(start + 3 * minute)
        assertEquals(
            """
            0.08 hours
            Minutes without IBI · 3
            Screen off
            IBI · 33.3%
            Skin temperature · 66.7%
            """.trimIndent(),
            trial.summary(start + 5 * minute, heart = true, temperature = true),
        )
    }

    @Test
    fun preTrialAndPartialMinutesAreIgnoredAndBadIntervalsStillCountAsReceived() {
        val trial = TrialCounter(start, screenOn = false)
        trial.ibi(start - 1, 1, 1)
        trial.ibi(start + minute, 3, 0)
        trial.ibi(start + 2 * minute, 2, 2)
        val result = trial.summary(start + 2 * minute + 30_000, heart = true, temperature = false)
        assertTrue(result.startsWith("0.04 hours"))
        assertTrue(result.contains("Minutes without IBI · 1"))
        assertTrue(result.contains("IBI · 50.0%"))
        assertTrue(result.contains("Skin temperature · unavailable"))
        assertTrue(result.contains("No valid screen-off IBI."))
    }

    @Test
    fun unavailableHeartTrackerDoesNotInvalidateTemperature() {
        val trial = TrialCounter(start, screenOn = false)
        trial.skin(start)
        val result = trial.summary(start + 2 * minute, heart = false, temperature = true)
        assertTrue(result.contains("Minutes without IBI · unavailable"))
        assertTrue(result.contains("\nIBI · unavailable"))
        assertTrue(result.contains("Skin temperature · 50.0%"))
        assertFalse(result.contains("No valid"))
    }

    @Test
    fun noFullScreenOffMinuteHasNoDenominator() {
        val trial = TrialCounter(start, screenOn = true)
        trial.screen(start + minute - 1, false)
        val result = trial.summary(start + minute, heart = true, temperature = true)
        assertTrue(result.contains("Minutes without IBI · 1"))
        assertFalse(result.contains("%"))
        assertFalse(result.contains("No valid"))
    }

    @Test
    fun overnightSilenceCountsEveryFullMinute() {
        val result = TrialCounter(start, false).summary(start + 480 * minute, true, true)
        assertTrue(result.startsWith("8.00 hours"))
        assertTrue(result.contains("Minutes without IBI · 480"))
        assertTrue(result.contains("IBI · 0.0%"))
        assertTrue(result.contains("Skin temperature · 0.0%"))
    }
}
