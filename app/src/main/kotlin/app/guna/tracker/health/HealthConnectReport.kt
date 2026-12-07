package app.guna.tracker.health

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One sleep session as the probe reports it. Plain data, so the text mapping tests without Android. */
data class SleepSessionInfo(
    val start: Instant,
    val end: Instant,
    val sourcePackage: String,
    val stageCount: Int,
)

/** What reading one data type gave. A refused or failed type never stops the others. */
sealed interface TypeResult<out T> {
    data class Found<T>(val items: List<T>) : TypeResult<T>
    data object NoPermission : TypeResult<Nothing>
    data class Failed(val message: String) : TypeResult<Nothing>
}

/** The four reads of "Read last 7 days", each on its own. */
data class ProbeReport(
    val sleep: TypeResult<SleepSessionInfo>,
    val heartRateCount: TypeResult<Int>,
    val hrvCount: TypeResult<Int>,
    val restingHeartRateCount: TypeResult<Int>,
)

/** Plain-words availability, from the SDK status code (mapped in [HealthConnectProbe]). */
enum class HcAvailability { AVAILABLE, NEEDS_INSTALL_OR_UPDATE, NOT_SUPPORTED }

fun describeAvailability(a: HcAvailability): String = when (a) {
    HcAvailability.AVAILABLE -> "Health Connect: available"
    HcAvailability.NEEDS_INSTALL_OR_UPDATE -> "Health Connect: needs to be installed or updated"
    HcAvailability.NOT_SUPPORTED -> "Health Connect: not supported on this phone"
}

private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

private fun durationText(d: Duration): String = "${d.toHours()} h ${d.toMinutesPart()} min"

/** One line per sleep session. */
fun describeSleepSession(s: SleepSessionInfo, zone: ZoneId): String {
    val start = timeFormat.format(s.start.atZone(zone))
    val end = timeFormat.format(s.end.atZone(zone))
    val stages = if (s.stageCount == 0) "no sleep-stage data" else "${s.stageCount} sleep stages"
    return "$start to $end (${durationText(Duration.between(s.start, s.end))}), from ${s.sourcePackage}, $stages"
}

/** Sleep block of the screen. Zero sessions is a normal result, not an error. */
fun describeSleep(r: TypeResult<SleepSessionInfo>, zone: ZoneId): String = when (r) {
    is TypeResult.NoPermission -> "Sleep: no permission granted"
    is TypeResult.Failed -> "Sleep: could not read (${r.message})"
    is TypeResult.Found ->
        if (r.items.isEmpty()) "Sleep: no sleep sessions found"
        else "Sleep: ${r.items.size} session(s)\n" + r.items.joinToString("\n") { "  " + describeSleepSession(it, zone) }
}

/** One count line, such as "Heart rate: 120 records". */
fun describeCount(label: String, r: TypeResult<Int>): String = when (r) {
    is TypeResult.NoPermission -> "$label: no permission granted"
    is TypeResult.Failed -> "$label: could not read (${r.message})"
    is TypeResult.Found -> "$label: ${r.items.sum()} record(s)"
}

/** The whole report as the screen shows it. */
fun describeReport(report: ProbeReport, zone: ZoneId): String = listOf(
    describeSleep(report.sleep, zone),
    describeCount("Heart rate", report.heartRateCount),
    describeCount("Heart rate variability", report.hrvCount),
    describeCount("Resting heart rate", report.restingHeartRateCount),
).joinToString("\n")
