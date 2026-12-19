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
        assertEquals(90, summary.coveredMinutes)
        assertEquals(30, summary.gapMinutes)
        assertEquals(10, summary.awakeMinutes)
        assertEquals(30, summary.lightMinutes)
        assertEquals(30, summary.deepMinutes)
        assertEquals(20, summary.remMinutes)
    }

    @Test
    fun overlappingStagesCountOnceAndBadRangesAreIgnored() {
        val stages = listOf(
            HcStage(at(0), false, at(40), SleepStage.LIGHT),
            HcStage(at(20), false, at(60), SleepStage.DEEP),
            HcStage(at(70), false, at(60), SleepStage.LIGHT), // end before start: invalid
        )
        val summary = sleepStageSummary(stages, at(0), at(60))
        assertEquals(60, summary.coveredMinutes)
        assertEquals(0, summary.gapMinutes)
        assertEquals(40, summary.lightMinutes)
        assertEquals(20, summary.deepMinutes)
        val empty = sleepStageSummary(stages, at(60), at(60))
        assertEquals(0, empty.coveredMinutes)
    }
}
