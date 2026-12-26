package app.guna.tracker.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.feature.ExperimentalFeatureAvailabilityApi
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.reflect.KClass

/** Only the non-sensitive read permissions are offered together; sexual activity stays separate. */
fun probePermissions(): Set<String> = Signal.entries
    .filterNot { it == Signal.SEXUAL_ACTIVITY }
    .map { readPermission(it) }
    .toSet()

/** A record's values are usable: otherwise it is counted as dropped/invalid, never stored. */
fun validProbeRecord(record: HcRecord): Boolean = when (record) {
    is HcRecord.Sleep -> record.end.isAfter(record.start)
    is HcRecord.Exercise -> !record.end.isBefore(record.start)
    is HcRecord.SexualActivity -> true
    is HcRecord.Steps -> record.count >= 0
    is HcRecord.HeartRate -> record.samples.isNotEmpty() &&
        record.samples.all { (_, bpm) -> bpm in 1..300 }
    is HcRecord.Hrv -> record.rmssdMs >= 0.0 && record.rmssdMs.isFinite()
    is HcRecord.SkinTemperature -> record.deltas.isNotEmpty() &&
        record.deltas.all { (_, delta) -> delta.isFinite() }
    is HcRecord.Spo2 -> record.percent in 0.0..100.0
}

/**
 * Read-only Health Connect diagnostic reader (W3-5). Reads all eight signals on their own,
 * checks feature support first, and reads only into memory for this screen. Nothing is
 * stored and nothing leaves the phone.
 */
@OptIn(ExperimentalFeatureAvailabilityApi::class)
class HealthConnectProbe(private val context: Context) {

    val permissions: Set<String> = probePermissions()

    fun availability(): HcAvailability = when (HealthConnectClient.getSdkStatus(context)) {
        HealthConnectClient.SDK_AVAILABLE -> HcAvailability.AVAILABLE
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HcAvailability.NEEDS_INSTALL_OR_UPDATE
        else -> HcAvailability.NOT_SUPPORTED
    }

    /** Reads every supported signal for the last [days] days, each reported on its own. */
    suspend fun readLastDays(days: Long = 7, now: Instant = Instant.now()): ProbeReport {
        val zone = ZoneId.systemDefault()
        val status = availability()
        if (status != HcAvailability.AVAILABLE) {
            val disabled = Signal.entries.map { signal ->
                SignalProbe(
                    signal = signal,
                    state = ProbeState.DISABLED,
                    supported = false,
                    granted = false,
                    windowDays = days,
                )
            }
            return ProbeReport(disabled, status, backgroundSupported = false, backgroundGranted = false, windowDays = days, readAt = now)
        }
        val client = HealthConnectClient.getOrCreate(context)
        fun feature(id: Int): Boolean = runCatching {
            client.features.getFeatureStatus(id) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        }.getOrDefault(false)
        val support = Signal.entries.filter {
            if (it == Signal.SKIN_TEMP) feature(HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE) else true
        }.toSet()
        val granted: Set<String> = runCatching { client.permissionController.getGrantedPermissions() }
            .getOrDefault(emptySet<String>())
        val backgroundSupported = feature(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
        val backgroundGranted = BACKGROUND_READ in granted
        val range = TimeRangeFilter.between(now.minus(Duration.ofDays(days)), now)

        suspend fun <R : Record> readTyped(type: KClass<R>, window: TimeRangeFilter): List<R> {
            val all = mutableListOf<R>()
            var token: String? = null
            do {
                val response = client.readRecords(ReadRecordsRequest(type, window, pageToken = token))
                all += response.records
                token = response.pageToken
            } while (token != null)
            return all
        }
        @Suppress("UNCHECKED_CAST")
        suspend fun readAll(type: KClass<out Record>, window: TimeRangeFilter): List<Record> =
            readTyped(type as KClass<Record>, window)

        suspend fun probeSignal(signal: Signal): SignalProbe {
            if (signal !in support) {
                return summarizeProbe(
                    signal, days, now, zone, false,
                    readPermission(signal) in granted, emptyList<HcRecord>(),
                )
            }
            if (readPermission(signal) !in granted) {
                return summarizeProbe(
                    signal, days, now, zone, true, false, emptyList<HcRecord>(),
                )
            }
            return try {
                val all: List<Record> = readAll(recordType(signal), range)
                val records = mutableListOf<HcRecord>()
                var dropped = 0
                for (raw in all) {
                    val reduced = reduceHcRecord(raw)
                    if (reduced != null && validProbeRecord(reduced)) records += reduced else dropped++
                }
                summarizeProbe(
                    signal, days, now, zone, true, true, records, droppedInvalid = dropped,
                )
            } catch (e: Exception) {
                summarizeProbe(
                    signal, days, now, zone, true, true, emptyList<HcRecord>(),
                    error = e.message ?: e.javaClass.simpleName,
                )
            }
        }
        val probes = Signal.entries.map { signal -> probeSignal(signal) }
        return ProbeReport(
            signals = probes,
            availability = status,
            backgroundSupported = backgroundSupported,
            backgroundGranted = backgroundGranted,
            windowDays = days,
            readAt = now,
        )
    }
}
