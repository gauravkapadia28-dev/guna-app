package app.guna.tracker.health

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthConnectReportTest {
    private val utc = ZoneId.of("UTC")
    private val start = Instant.parse("2026-01-10T22:30:00Z")
    private val end = Instant.parse("2026-01-11T06:15:00Z")

    @Test
    fun zeroSessionsIsNormal() {
        assertEquals("Sleep: no sleep sessions found", describeSleep(TypeResult.Found(emptyList()), utc))
    }

    @Test
    fun sessionWithoutStages() {
        val s = SleepSessionInfo(start, end, "com.example.band", 0)
        val text = describeSleep(TypeResult.Found(listOf(s)), utc)
        assertTrue(text.contains("1 session(s)"))
        assertTrue(text.contains("2026-01-10 22:30 to 2026-01-11 06:15 (7 h 45 min), from com.example.band, no sleep-stage data"))
    }

    @Test
    fun sessionWithStages() {
        val s = SleepSessionInfo(start, end, "com.example.band", 12)
        assertTrue(describeSleep(TypeResult.Found(listOf(s)), utc).contains("12 sleep stages"))
    }

    @Test
    fun typeWithNoPermissionDoesNotStopTheOthers() {
        val report = ProbeReport(
            sleep = TypeResult.NoPermission,
            heartRateCount = TypeResult.Found(listOf(120)),
            hrvCount = TypeResult.Found(listOf(0)),
            restingHeartRateCount = TypeResult.Failed("boom"),
        )
        val lines = describeReport(report, utc).lines()
        assertEquals("Sleep: no permission granted", lines[0])
        assertEquals("Heart rate: 120 record(s)", lines[1])
        assertEquals("Heart rate variability: 0 record(s)", lines[2])
        assertEquals("Resting heart rate: could not read (boom)", lines[3])
    }

    @Test
    fun availabilityWords() {
        assertEquals("Health Connect: available", describeAvailability(HcAvailability.AVAILABLE))
        assertTrue(describeAvailability(HcAvailability.NEEDS_INSTALL_OR_UPDATE).contains("installed or updated"))
        assertTrue(describeAvailability(HcAvailability.NOT_SUPPORTED).contains("not supported"))
    }
}
