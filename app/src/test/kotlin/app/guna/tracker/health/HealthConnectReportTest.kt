package app.guna.tracker.health

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthConnectReportTest {
    private val utc = ZoneId.of("UTC")
    private val now = Instant.parse("2026-01-12T12:00:00Z")

    @Test
    fun statesAreDistinguishedForEveryKindOfOutcome() {
        val unsupported = summarizeProbe(Signal.SKIN_TEMP, 7, now, utc, false, true, emptyList())
        assertEquals(ProbeState.UNSUPPORTED, unsupported.state)

        val denied = summarizeProbe(Signal.SLEEP, 7, now, utc, true, false, emptyList())
        assertEquals(ProbeState.DENIED, denied.state)

        val failed = summarizeProbe(
            Signal.HRV, 7, now, utc, true, true, emptyList(), error = "boom", droppedInvalid = 2,
        )
        assertEquals(ProbeState.ERROR, failed.state)
        assertEquals("boom", failed.message)
        assertEquals(2, failed.droppedInvalid)

        val empty = summarizeProbe(Signal.SPO2, 7, now, utc, true, true, emptyList())
        assertEquals(ProbeState.EMPTY, empty.state)
        assertEquals(now, empty.lastRead)

        val recent = HcRecord.Hrv("h1", now, now.minus(Duration.ofHours(2)), 48.0, origin = "com.watch")
        val ok = summarizeProbe(Signal.HRV, 7, now, utc, true, true, listOf(recent))
        assertEquals(ProbeState.OK, ok.state)
        assertEquals(listOf("com.watch"), ok.origins)
        assertEquals(now, ok.lastRead)
        assertTrue(ok.usedBy.contains("baselines"))

        val old = HcRecord.Spo2("s1", now, now.minus(Duration.ofDays(5)), 97.0, origin = "com.watch")
        assertEquals(ProbeState.STALE, summarizeProbe(Signal.SPO2, 7, now, utc, true, true, listOf(old)).state)

        // Intermittent signals are never marked stale solely for being infrequent (E4-1).
        val oldEx = HcRecord.Exercise("e1", now, now.minus(Duration.ofDays(5)), now.minus(Duration.ofDays(5)).plusSeconds(1800), ExerciseType.WALK, origin = "com.watch")
        assertEquals(ProbeState.OK, summarizeProbe(Signal.EXERCISE, 7, now, utc, true, true, listOf(oldEx)).state)
        assertEquals("personal comparisons (step counts)", signalUsage(Signal.STEPS))
    }

    @Test
    fun countsSamplesMostRecentAndCoverageAreReported() {
        val first = Instant.parse("2026-01-10T23:00:00Z")
        val last = Instant.parse("2026-01-11T06:30:00Z")
        val sleep = HcRecord.Sleep(
            "sl1", now, first, last,
            listOf(
                HcStage(first, false, first.plusSeconds(60), SleepStage.LIGHT),
                HcStage(last.minusSeconds(60), true, last, SleepStage.AWAKE),
            ),
            origin = "com.sec.android.app.shealth",
        )
        val probe = summarizeProbe(Signal.SLEEP, 7, now, utc, true, true, listOf(sleep))
        assertEquals(1, probe.records)
        assertEquals(2, probe.samples)
        assertEquals(last, probe.mostRecent)
        assertEquals(2, probe.coverageDays)
        assertEquals(7, probe.windowDays)

        val hr = HcRecord.HeartRate(
            "hr1", now,
            listOf(
                Instant.parse("2026-01-11T01:00:00Z") to 60L,
                Instant.parse("2026-01-11T01:05:00Z") to 64L,
                Instant.parse("2026-01-11T01:10:00Z") to 58L,
            ),
            origin = "com.watch",
        )
        val hrProbe = summarizeProbe(Signal.HEART_RATE, 7, now, utc, true, true, listOf(hr))
        assertEquals(3, hrProbe.samples)
        assertEquals(Instant.parse("2026-01-11T01:10:00Z"), hrProbe.mostRecent)
    }

    @Test
    fun invalidValuesAreRejectedAndSensitiveProbePermissionStaysSeparate() {
        assertFalse(validProbeRecord(HcRecord.Spo2("s", now, now, 120.0)))
        assertFalse(validProbeRecord(HcRecord.HeartRate("h", now, listOf(now to 0L))))
        assertFalse(validProbeRecord(HcRecord.Sleep("sl", now, now, now)))
        assertTrue(validProbeRecord(HcRecord.Steps("st", now, now, now.plusSeconds(60), 10)))
        assertFalse(readPermission(Signal.SEXUAL_ACTIVITY) in probePermissions())
        assertEquals(7, probePermissions().size)
    }

    @Test
    fun signalLinesAndReportShowScaleCoverageOriginsPersistenceAndUse() {
        val probe = SignalProbe(
            signal = Signal.HEART_RATE,
            state = ProbeState.OK,
            supported = true,
            granted = true,
            records = 12,
            samples = 120,
            mostRecent = Instant.parse("2026-01-12T06:30:00Z"),
            origins = listOf("com.sec.android.app.shealth"),
            coverageDays = 4,
            windowDays = 7,
            droppedInvalid = 1,
            lastRead = now,
            lastSyncedAt = Instant.parse("2026-01-12T07:00:00Z"),
            persisted = 9,
        )
        val line = describeSignalProbe(probe, utc)
        assertTrue(line.startsWith("Heart rate: records found"))
        assertTrue(line.contains("12 record(s), 120 sample(s)"))
        assertTrue(line.contains("origins com.sec.android.app.shealth"))
        assertTrue(line.contains("coverage 4/7 day(s)"))
        assertTrue(line.contains("1 dropped/invalid"))
        assertTrue(line.contains("probe read 2026-01-12 12:00"))
        assertTrue(line.contains("last synced 2026-01-12 07:00"))
        assertTrue(line.contains("persisted 9"))
        assertTrue(line.contains("used: night heart rate"))

        val draftProbe = SignalProbe(
            signal = Signal.SLEEP,
            state = ProbeState.OK,
            supported = true,
            granted = true,
            persisted = 1,
            persistedDrafts = 2,
        )
        assertTrue(describeSignalProbe(draftProbe, utc).contains("persisted 1 confirmed, 2 draft"))

        val signals = Signal.entries.map { signal ->
            SignalProbe(signal, ProbeState.DENIED, supported = true, granted = false, windowDays = 7)
        }
        val report = ProbeReport(signals, HcAvailability.AVAILABLE, true, false, 7, now)
        val text = describeReport(report, utc)
        assertTrue(text.lines().size >= 11)
        assertTrue(text.contains("Health Connect: available"))
        assertTrue(text.contains("Background read: not granted (records sync when the app opens)"))
        assertTrue(text.contains("Sleep: no permission granted"))

        val bgReport = ProbeReport(signals, HcAvailability.AVAILABLE, true, true, 7, now)
        val bgText = describeReport(bgReport, utc)
        assertTrue(bgText.contains("Background read: granted (records can also sync in the background)"))
        assertFalse(bgText.contains("records sync when the app opens"))
    }

    @Test
    fun availabilityAndSleepSessionWords() {
        assertEquals("Health Connect: available", describeAvailability(HcAvailability.AVAILABLE))
        assertTrue(describeAvailability(HcAvailability.NEEDS_INSTALL_OR_UPDATE).contains("installed or updated"))
        assertTrue(describeAvailability(HcAvailability.NOT_SUPPORTED).contains("not supported"))
        val start = Instant.parse("2026-01-10T22:30:00Z")
        val end = Instant.parse("2026-01-11T06:15:00Z")
        assertTrue(
            describeSleepSession(SleepSessionInfo(start, end, "com.example.band", 0), utc)
                .contains("2026-01-10 22:30 to 2026-01-11 06:15 (7 h 45 min), from com.example.band, no sleep-stage data"),
        )
        assertTrue(
            describeSleepSession(SleepSessionInfo(start, end, "com.example.band", 12), utc)
                .contains("12 sleep stages"),
        )
    }
}
