package app.guna.tracker.health

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class SleepStageSummaryTest {
    private val start = Instant.parse("2026-01-10T23:00:00Z")

    private fun at(minutes: Long) = start.plusSeconds(minutes * 60)

    @Test
    fun coveredAwakeLightDeepRemAndGapsComeFromRealBoundaries() {
        val stages = listOf(
            HcStage(at(0), false, at(30), SleepStage.LIGHT),
            HcStage(at(30), false, at(60), SleepStage.DEEP),
            HcStage(at(60), true, at(70), SleepStage.AWAKE),
            // Gap 70..90 stays a gap (unknown, never counted as sleep).
            HcStage(at(90), false, at(110), SleepStage.REM),
            HcStage(at(110), false, null, SleepStage.LIGHT), // no end boundary: ignored
        )
        val summary = sleepStageSummary(stages, at(0), at(120))
        assertEquals(90L, summary.coveredMinutes)
        assertEquals(30L, summary.gapMinutes)
        assertEquals(10L, summary.awakeMinutes)
        assertEquals(30L, summary.lightMinutes)
        assertEquals(30L, summary.deepMinutes)
        assertEquals(20L, summary.remMinutes)
    }

    @Test
    fun overlappingStagesCountOnceAndBadRangesAreIgnored() {
        val stages = listOf(
            HcStage(at(0), false, at(40), SleepStage.LIGHT),
            HcStage(at(20), false, at(60), SleepStage.DEEP),
            HcStage(at(70), false, at(60), SleepStage.LIGHT), // end before start: invalid
        )
        val summary = sleepStageSummary(stages, at(0), at(60))
        assertEquals(60L, summary.coveredMinutes)
        assertEquals(0L, summary.gapMinutes)
        // Highest precedence wins on overlap (DEEP over LIGHT), counted once.
        assertEquals(20L, summary.lightMinutes)
        assertEquals(40L, summary.deepMinutes)
        val empty = sleepStageSummary(stages, at(60), at(60))
        assertEquals(0L, empty.coveredMinutes)
    }

    @Test
    fun nestedAwakeInsideLightCountsInsteadOfBeingDropped() {
        val stages = listOf(
            HcStage(at(0), false, at(60), SleepStage.LIGHT),
            HcStage(at(10), true, at(15), SleepStage.AWAKE),
        )
        val summary = sleepStageSummary(stages, at(0), at(60))
        assertEquals(60L, summary.coveredMinutes)
        assertEquals(0L, summary.gapMinutes)
        assertEquals(5L, summary.awakeMinutes)
        assertEquals(55L, summary.lightMinutes)
    }

    @Test
    fun subMinuteSpansSumBeforeRoundingToWholeMinutes() {
        val stages = listOf(
            HcStage(start, false, start.plusSeconds(40), SleepStage.LIGHT),
            HcStage(start.plusSeconds(60), false, start.plusSeconds(100), SleepStage.LIGHT),
            HcStage(start.plusSeconds(120), false, start.plusSeconds(160), SleepStage.LIGHT),
        )
        val summary = sleepStageSummary(stages, start, at(60))
        // Three 40s spans = 120s = 2 minutes (not 0).
        assertEquals(2L, summary.coveredMinutes)
        assertEquals(2L, summary.lightMinutes)
        assertEquals(58L, summary.gapMinutes)
    }

    @Test
    fun overlappingAwakeEndIsCappedByNextAsleepStart() {
        val stages = listOf(
            HcStage(at(0), false, at(10), SleepStage.LIGHT),
            HcStage(at(10), true, at(30), SleepStage.AWAKE),
            HcStage(at(15), false, at(60), SleepStage.DEEP),
        )
        assertEquals(
            listOf(at(10) to at(15)),
            wakeBouts(stages, at(0) to at(60)),
        )
    }
}
