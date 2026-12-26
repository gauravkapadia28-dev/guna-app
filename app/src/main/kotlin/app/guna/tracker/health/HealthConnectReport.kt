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

/** Why a signal's diagnostic ended as it did (W3-5). */
enum class ProbeState(val words: String) {
    OK("records found"),
    DENIED("no permission granted"),
    UNSUPPORTED("not supported on this Health Connect version"),
    EMPTY("no records found"),
    STALE("stale: no recent records"),
    ERROR("could not read"),
    DISABLED("Health Connect unavailable"),
}

/** How long without a sample before a daily signal's data reads as stale; null for intermittent events. */
val PROBE_STALE_AFTER: Duration = Duration.ofHours(48)

fun staleAfter(signal: Signal): Duration? = when (signal) {
    Signal.EXERCISE, Signal.SEXUAL_ACTIVITY -> null
    else -> PROBE_STALE_AFTER
}

/** What the engine actually uses a signal for, or that it is stored only. */
fun signalUsage(signal: Signal): String = when (signal) {
    Signal.SLEEP, Signal.HEART_RATE -> "night heart rate and Pulse baselines"
    Signal.HRV, Signal.SKIN_TEMP, Signal.SPO2 -> "Pulse baselines"
    Signal.EXERCISE -> "quality ledger, effect checks, and similar days"
    Signal.STEPS -> "personal comparisons (step counts)"
    Signal.SEXUAL_ACTIVITY -> "stored only (manual context)"
}

/** Diagnostics for one signal: supported, granted, counts, coverage, origins and state. */
data class SignalProbe(
    val signal: Signal,
    val state: ProbeState,
    val supported: Boolean,
    val granted: Boolean,
    val records: Int = 0,
    val samples: Int = 0,
    val mostRecent: Instant? = null,
    val origins: List<String> = emptyList(),
    val coverageDays: Int = 0,
    val windowDays: Long = 0,
    val droppedInvalid: Int = 0,
    val lastRead: Instant? = null,
    val lastSyncedAt: Instant? = null,
    val message: String? = null,
    val persisted: Int? = null,
    val persistedDrafts: Int? = null,
    val usedBy: String = signalUsage(signal),
)

/** The full 8-signal diagnostic read (W3-5). */
data class ProbeReport(
    val signals: List<SignalProbe>,
    val availability: HcAvailability,
    val backgroundSupported: Boolean,
    val backgroundGranted: Boolean,
    val windowDays: Long,
    val readAt: Instant,
)

/** The most recent sample instant inside a source record, for staleness and display. */
fun mostRecentSample(record: HcRecord): Instant = when (record) {
    is HcRecord.Sleep -> record.end
    is HcRecord.Exercise -> record.end
    is HcRecord.SexualActivity -> record.at
    is HcRecord.Steps -> record.end
    is HcRecord.HeartRate -> record.samples.maxOfOrNull { it.first } ?: record.modified
    is HcRecord.Hrv -> record.at
    is HcRecord.SkinTemperature -> record.deltas.maxOfOrNull { it.first } ?: record.modified
    is HcRecord.Spo2 -> record.at
}

/** Sample-like count inside a record (heart-rate samples, stages, deltas; else one). */
fun sampleCount(record: HcRecord): Int = when (record) {
    is HcRecord.Sleep -> record.stages.size.coerceAtLeast(0)
    is HcRecord.HeartRate -> record.samples.size
    is HcRecord.SkinTemperature -> record.deltas.size
    else -> 1
}

private fun recordDays(record: HcRecord, zone: ZoneId): Set<java.time.LocalDate> {
    val (start, end) = record.span()
    val first = start.atZone(zone).toLocalDate()
    val last = end.atZone(zone).toLocalDate()
    val days = mutableSetOf(first)
    var day = first
    while (day.isBefore(last) && days.size < 400) {
        day = day.plusDays(1)
        days += day
    }
    return days
}

/**
 * Turns one signal's raw reads into diagnostics. Pure so states, coverage and sample
 * counts test without Android. Empty and stale are distinct; missing days are never zero.
 */
fun summarizeProbe(
    signal: Signal,
    days: Long,
    now: Instant,
    zone: ZoneId,
    supported: Boolean,
    granted: Boolean,
    records: List<HcRecord>,
    error: String? = null,
    droppedInvalid: Int = 0,
): SignalProbe {
    if (!supported) {
        return SignalProbe(signal, ProbeState.UNSUPPORTED, supported = false, granted = granted)
    }
    if (!granted) {
        return SignalProbe(signal, ProbeState.DENIED, supported = supported, granted = false)
    }
    if (error != null) {
        return SignalProbe(
            signal, ProbeState.ERROR, supported = true, granted = true,
            droppedInvalid = droppedInvalid, message = error,
        )
    }
    if (records.isEmpty()) {
        return SignalProbe(
            signal, ProbeState.EMPTY, supported = true, granted = true,
            windowDays = days, droppedInvalid = droppedInvalid, lastRead = now,
        )
    }
    val mostRecent = records.maxOf { mostRecentSample(it) }
    val threshold = staleAfter(signal)
    val stale = threshold != null && mostRecent.isBefore(now.minus(threshold))
    return SignalProbe(
        signal = signal,
        state = if (stale) ProbeState.STALE else ProbeState.OK,
        supported = supported,
        granted = granted,
        records = records.size,
        samples = records.sumOf { sampleCount(it) },
        mostRecent = mostRecent,
        origins = records.mapNotNull { it.origin }.distinct().sorted(),
        coverageDays = records.flatMap { recordDays(it, zone) }.distinct().size,
        windowDays = days,
        droppedInvalid = droppedInvalid,
        lastRead = now,
    )
}

/** Plain-words availability, from the SDK status code (mapped in [HealthConnectProbe]). */
enum class HcAvailability { AVAILABLE, NEEDS_INSTALL_OR_UPDATE, NOT_SUPPORTED }

fun describeAvailability(a: HcAvailability): String = when (a) {
    HcAvailability.AVAILABLE -> "Health Connect: available"
    HcAvailability.NEEDS_INSTALL_OR_UPDATE -> "Health Connect: needs to be installed or updated"
    HcAvailability.NOT_SUPPORTED -> "Health Connect: not supported on this phone"
}

private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

private fun durationText(d: Duration): String = "${d.toHours()} h ${(d.toMinutes() % 60).toInt()} min"

/** One line per sleep session. */
fun describeSleepSession(s: SleepSessionInfo, zone: ZoneId): String {
    val start = timeFormat.format(s.start.atZone(zone))
    val end = timeFormat.format(s.end.atZone(zone))
    val stages = if (s.stageCount == 0) "no sleep-stage data" else "${s.stageCount} sleep stages"
    return "$start to $end (${durationText(Duration.between(s.start, s.end))}), from ${s.sourcePackage}, $stages"
}

private val instantFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** One signal's line(s), with state, counts, coverage, origins, persistence and use. */
fun describeSignalProbe(probe: SignalProbe, zone: ZoneId): String {
    val label = probe.signal.label
    val head = "$label: ${probe.state.words}"
    val extra = mutableListOf<String>()
    if (probe.state == ProbeState.OK || probe.state == ProbeState.STALE) {
        extra += "${probe.records} record(s), ${probe.samples} sample(s)"
        probe.mostRecent?.let { extra += "most recent ${instantFormat.format(it.atZone(zone))}" }
        extra += "origins ${probe.origins.joinToString(", ").ifEmpty { "none" }}"
        extra += "coverage ${probe.coverageDays}/${probe.windowDays} day(s)"
    }
    if (probe.droppedInvalid > 0) extra += "${probe.droppedInvalid} dropped/invalid"
    probe.lastRead?.let { extra += "probe read ${instantFormat.format(it.atZone(zone))}" }
    probe.lastSyncedAt?.let { extra += "last synced ${instantFormat.format(it.atZone(zone))}" }
    if (probe.persisted != null || probe.persistedDrafts != null) {
        val confirmed = probe.persisted ?: 0
        extra += if (probe.signal.draft && probe.persistedDrafts != null) {
            "persisted $confirmed confirmed, ${probe.persistedDrafts} draft"
        } else {
            "persisted $confirmed"
        }
    }
    extra += "used: ${probe.usedBy}"
    probe.message?.let { extra += it }
    return if (extra.isEmpty()) head else "$head\n  " + extra.joinToString("; ")
}

/** The whole report as the screen shows it (W3-5). */
fun describeReport(report: ProbeReport, zone: ZoneId): String {
    val head = listOf(
        describeAvailability(report.availability),
        "Background read: " + when {
            !report.backgroundSupported -> "${ProbeState.UNSUPPORTED.words} (records sync when the app opens)"
            report.backgroundGranted -> "granted (records can also sync in the background)"
            else -> "not granted (records sync when the app opens)"
        },
        "Window: ${report.windowDays} day(s), probe read ${instantFormat.format(report.readAt.atZone(zone))}",
    )
    return (head + report.signals.map { describeSignalProbe(it, zone) }).joinToString("\n")
}
