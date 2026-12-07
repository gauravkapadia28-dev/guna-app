package app.guna.tracker.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import kotlin.reflect.KClass

/**
 * Read-only Health Connect reader. Reads whatever any app or band wrote; it knows no brand.
 * Nothing is stored. Issue #26's collector reuses this class.
 */
class HealthConnectProbe(private val context: Context) {

    val permissions: Set<String> = setOf(
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
        HealthPermission.getReadPermission(RestingHeartRateRecord::class),
    )

    fun availability(): HcAvailability = when (HealthConnectClient.getSdkStatus(context)) {
        HealthConnectClient.SDK_AVAILABLE -> HcAvailability.AVAILABLE
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HcAvailability.NEEDS_INSTALL_OR_UPDATE
        else -> HcAvailability.NOT_SUPPORTED
    }

    /** Reads the last [days] days. Each type is read on its own; a refusal or error is reported per type. */
    suspend fun readLastDays(days: Long = 7, now: Instant = Instant.now()): ProbeReport {
        val client = HealthConnectClient.getOrCreate(context)
        val granted = client.permissionController.getGrantedPermissions()
        val range = TimeRangeFilter.between(now.minus(Duration.ofDays(days)), now)

        suspend fun <R : Record, T> readType(type: KClass<R>, map: (List<R>) -> T): TypeResult<T> {
            if (HealthPermission.getReadPermission(type) !in granted) return TypeResult.NoPermission
            return try {
                val all = mutableListOf<R>()
                var token: String? = null
                do {
                    val response = client.readRecords(ReadRecordsRequest(type, range, pageToken = token))
                    all += response.records
                    token = response.pageToken
                } while (token != null)
                TypeResult.Found(listOf(map(all)))
            } catch (e: Exception) {
                TypeResult.Failed(e.message ?: e.javaClass.simpleName)
            }
        }

        val sleep = readType(SleepSessionRecord::class) { records ->
            records.map {
                SleepSessionInfo(it.startTime, it.endTime, it.metadata.dataOrigin.packageName, it.stages.size)
            }
        }.flatten()
        return ProbeReport(
            sleep = sleep,
            heartRateCount = readType(HeartRateRecord::class) { it.sumOf { r -> r.samples.size } },
            hrvCount = readType(HeartRateVariabilityRmssdRecord::class) { it.size },
            restingHeartRateCount = readType(RestingHeartRateRecord::class) { it.size },
        )
    }

    // readType wraps its result in a one-element list; sleep wants the inner list.
    private fun TypeResult<List<SleepSessionInfo>>.flatten(): TypeResult<SleepSessionInfo> = when (this) {
        is TypeResult.Found -> TypeResult.Found(items.flatten())
        is TypeResult.NoPermission -> TypeResult.NoPermission
        is TypeResult.Failed -> this
    }
}
