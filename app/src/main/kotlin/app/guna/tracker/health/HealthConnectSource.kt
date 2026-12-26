package app.guna.tracker.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.changes.DeletionChange
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SexualActivityRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.feature.ExperimentalFeatureAvailabilityApi
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.reflect.KClass

/** Lets the collector read while the app is closed. */
const val BACKGROUND_READ = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

internal fun recordType(signal: Signal): KClass<out Record> = when (signal) {
    Signal.SLEEP -> SleepSessionRecord::class
    Signal.EXERCISE -> ExerciseSessionRecord::class
    Signal.SEXUAL_ACTIVITY -> SexualActivityRecord::class
    Signal.STEPS -> StepsRecord::class
    Signal.HEART_RATE -> HeartRateRecord::class
    Signal.HRV -> HeartRateVariabilityRmssdRecord::class
    Signal.SKIN_TEMP -> SkinTemperatureRecord::class
    Signal.SPO2 -> OxygenSaturationRecord::class
}

fun readPermission(signal: Signal): String = HealthPermission.getReadPermission(recordType(signal))

/** Every permission the app asks for; each one may be refused. */
val COLLECTOR_PERMISSIONS: Set<String> = Signal.entries.map { readPermission(it) }.toSet() + BACKGROUND_READ

private fun exerciseType(type: Int): ExerciseType = when (type) {
    ExerciseSessionRecord.EXERCISE_TYPE_WALKING,
    ExerciseSessionRecord.EXERCISE_TYPE_HIKING,
    -> ExerciseType.WALK
    ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
    ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL,
    -> ExerciseType.RUN
    ExerciseSessionRecord.EXERCISE_TYPE_BIKING,
    ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY,
    -> ExerciseType.CYCLE
    ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> ExerciseType.YOGA
    ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING,
    ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING,
    -> ExerciseType.STRENGTH
    ExerciseSessionRecord.EXERCISE_TYPE_BADMINTON,
    ExerciseSessionRecord.EXERCISE_TYPE_BASEBALL,
    ExerciseSessionRecord.EXERCISE_TYPE_BASKETBALL,
    ExerciseSessionRecord.EXERCISE_TYPE_CRICKET,
    ExerciseSessionRecord.EXERCISE_TYPE_FOOTBALL_AMERICAN,
    ExerciseSessionRecord.EXERCISE_TYPE_GOLF,
    ExerciseSessionRecord.EXERCISE_TYPE_SOCCER,
    ExerciseSessionRecord.EXERCISE_TYPE_SQUASH,
    ExerciseSessionRecord.EXERCISE_TYPE_TABLE_TENNIS,
    ExerciseSessionRecord.EXERCISE_TYPE_TENNIS,
    ExerciseSessionRecord.EXERCISE_TYPE_VOLLEYBALL,
    -> ExerciseType.SPORT
    else -> ExerciseType.OTHER
}

private fun sleepStage(stage: Int): SleepStage = when (stage) {
    SleepSessionRecord.STAGE_TYPE_AWAKE,
    SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
    SleepSessionRecord.STAGE_TYPE_OUT_OF_BED,
    -> SleepStage.AWAKE
    SleepSessionRecord.STAGE_TYPE_SLEEPING -> SleepStage.SLEEPING
    SleepSessionRecord.STAGE_TYPE_LIGHT -> SleepStage.LIGHT
    SleepSessionRecord.STAGE_TYPE_DEEP -> SleepStage.DEEP
    SleepSessionRecord.STAGE_TYPE_REM -> SleepStage.REM
    else -> SleepStage.UNKNOWN
}

private fun awake(stage: SleepStage): Boolean? = when (stage) {
    SleepStage.AWAKE -> true
    SleepStage.SLEEPING, SleepStage.LIGHT, SleepStage.DEEP, SleepStage.REM -> false
    SleepStage.UNKNOWN -> null
}

internal fun reduceHcRecord(record: Record): HcRecord? {
    val id = record.metadata.id
    val modified = record.metadata.lastModifiedTime
    val origin = record.metadata.dataOrigin.packageName
    return when (record) {
        is SleepSessionRecord -> HcRecord.Sleep(
            id, modified, record.startTime, record.endTime,
            record.stages.map {
                val kind = sleepStage(it.stage)
                HcStage(it.startTime, awake(kind), end = it.endTime, stage = kind)
            },
            origin = origin,
        )
        is ExerciseSessionRecord -> HcRecord.Exercise(
            id, modified, record.startTime, record.endTime, exerciseType(record.exerciseType),
            origin = origin,
        )
        is SexualActivityRecord -> HcRecord.SexualActivity(id, modified, record.time, origin = origin)
        is StepsRecord -> HcRecord.Steps(
            id, modified, record.startTime, record.endTime, record.count, origin = origin,
        )
        is HeartRateRecord -> HcRecord.HeartRate(
            id, modified, record.samples.map { it.time to it.beatsPerMinute }, origin = origin,
        )
        is HeartRateVariabilityRmssdRecord ->
            HcRecord.Hrv(id, modified, record.time, record.heartRateVariabilityMillis, origin = origin)
        is SkinTemperatureRecord -> HcRecord.SkinTemperature(
            id, modified, record.deltas.map { it.time to it.delta.inCelsius }, origin = origin,
        )
        is OxygenSaturationRecord ->
            HcRecord.Spo2(id, modified, record.time, record.percentage.value, origin = origin)
        else -> null
    }
}

/** The real Health Connect. Reads whatever any app or band wrote; it knows no brand. */
@OptIn(ExperimentalFeatureAvailabilityApi::class)
class HealthConnectSource(private val context: Context) : HealthSource {
    private val client by lazy { HealthConnectClient.getOrCreate(context) }

    override fun available(): Boolean =
        HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE

    /** Feature support before asking for a permission: skin temperature needs its feature. */
    override fun supported(signal: Signal): Boolean = when (signal) {
        Signal.SKIN_TEMP -> featureAvailable(HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE)
        else -> true
    }

    override fun backgroundSupported(): Boolean =
        featureAvailable(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)

    private fun featureAvailable(feature: Int): Boolean = runCatching {
        client.features.getFeatureStatus(feature) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
    }.getOrDefault(false)

    override suspend fun granted(): Set<Signal> {
        val granted = client.permissionController.getGrantedPermissions()
        return Signal.entries.filter { readPermission(it) in granted && supported(it) }.toSet()
    }

    override fun supportsStepAggregates(): Boolean = true

    /**
     * Daily step totals from Health Connect aggregates for one origin (never summed with raw).
     * Propagates cancellation, permission, and transient read failures so callers never retract
     * existing days on an aggregate error. Days with no COUNT_TOTAL key stay absent (empty),
     * while an explicit 0L is preserved as a real zero.
     */
    override suspend fun dailyStepTotals(
        origin: String?,
        from: Instant,
        to: Instant,
        zone: ZoneId,
    ): Map<LocalDate, Long> {
        // Never aggregate across all origins when no single origin is selected (E3-1).
        val origins = origin?.let { setOf(DataOrigin(it)) } ?: return emptyMap()
        val totals = mutableMapOf<LocalDate, Long>()
        var day = from.atZone(zone).toLocalDate()
        val last = to.atZone(zone).toLocalDate()
        while (!day.isAfter(last)) {
            val start = maxOf(day.atStartOfDay(zone).toInstant(), from)
            val end = minOf(day.plusDays(1).atStartOfDay(zone).toInstant(), to)
            if (end.isAfter(start)) {
                val result = client.aggregate(
                    AggregateRequest(
                        setOf(StepsRecord.COUNT_TOTAL),
                        TimeRangeFilter.between(start, end),
                        origins,
                    ),
                )
                if (result.contains(StepsRecord.COUNT_TOTAL)) {
                    result[StepsRecord.COUNT_TOTAL]?.let { totals[day] = it }
                }
            }
            day = day.plusDays(1)
        }
        return totals
    }

    override suspend fun grantedBackgroundRead(): Boolean {
        val granted = client.permissionController.getGrantedPermissions()
        return BACKGROUND_READ in granted
    }

    override suspend fun changesToken(signal: Signal): String =
        client.getChangesToken(ChangesTokenRequest(setOf(recordType(signal))))

    override suspend fun read(signal: Signal, from: Instant, to: Instant): List<HcRecord> =
        readAll(recordType(signal), TimeRangeFilter.between(from, to)).mapNotNull { reduceHcRecord(it) }

    private suspend fun <R : Record> readAll(type: KClass<R>, range: TimeRangeFilter): List<R> {
        val all = mutableListOf<R>()
        var page: String? = null
        do {
            val response = client.readRecords(ReadRecordsRequest(type, range, pageToken = page))
            all += response.records
            page = response.pageToken
        } while (page != null)
        return all
    }

    override suspend fun changes(signal: Signal, token: String): ChangesPage {
        val response = client.getChanges(token)
        val changes = response.changes.mapNotNull { change ->
            when (change) {
                is UpsertionChange -> reduceHcRecord(change.record)?.let { HcChange.Upsert(it) }
                is DeletionChange -> HcChange.Delete(change.recordId)
                else -> null
            }
        }
        return ChangesPage(changes, response.nextChangesToken, response.hasMore, response.changesTokenExpired)
    }
}
