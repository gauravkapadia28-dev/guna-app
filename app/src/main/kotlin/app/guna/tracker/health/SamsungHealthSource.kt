package app.guna.tracker.health

import android.app.Activity
import android.content.Context
import android.os.Build
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import com.samsung.android.sdk.health.data.HealthDataService
import com.samsung.android.sdk.health.data.HealthDataStore
import com.samsung.android.sdk.health.data.data.ChangeType
import com.samsung.android.sdk.health.data.data.HealthDataPoint
import com.samsung.android.sdk.health.data.error.AuthorizationException
import com.samsung.android.sdk.health.data.error.ErrorCode
import com.samsung.android.sdk.health.data.error.HealthDataException
import com.samsung.android.sdk.health.data.permission.AccessType
import com.samsung.android.sdk.health.data.permission.Permission
import com.samsung.android.sdk.health.data.request.DataType
import com.samsung.android.sdk.health.data.request.DataTypes
import com.samsung.android.sdk.health.data.request.InstantTimeFilter
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The passive kind, and the heartbeat's name for this source. */
const val SKIN_TEMP_KIND = "skin_temp"

/** One series entry: an absolute skin temperature over an interval. */
data class SkinEntry(
    val start: Instant,
    val end: Instant,
    val celsius: Double,
    val min: Double,
    val max: Double,
)

/** One Samsung Health data point, reduced to what the app keeps. */
data class SkinPoint(val uid: String, val modified: Instant, val entries: List<SkinEntry>)

sealed interface SkinChange {
    data class Upsert(val point: SkinPoint) : SkinChange
    data class Delete(val uid: String) : SkinChange
}

data class SkinPage<T>(val items: List<T>, val nextPage: String?)

/** Why the source can't be read, as a [SignalStatus]. */
class SkinSourceException(val status: String, cause: Throwable? = null) : Exception(status, cause)

/** Samsung Health as the collector sees it. Failures are [SkinSourceException] or anything else. */
interface SkinTempSource {
    fun available(): Boolean
    suspend fun granted(): Boolean
    suspend fun read(from: Instant, to: Instant, page: String?): SkinPage<SkinPoint>
    suspend fun changes(from: Instant, to: Instant, page: String?): SkinPage<SkinChange>
}

/** Up to when Samsung Health has been read; the SDK filters changes by time and has no token. */
interface SkinWatermark {
    var at: Instant?
}

class PreferenceSkinWatermark(context: Context) : SkinWatermark {
    private val preferences = context.getSharedPreferences("samsung_health", Context.MODE_PRIVATE)

    override var at: Instant?
        get() = preferences.getLong("skin_ms", -1L).takeIf { it >= 0 }?.let(Instant::ofEpochMilli)
        set(value) {
            preferences.edit().putLong("skin_ms", value?.toEpochMilli() ?: -1L).apply()
        }
}

private fun skinRef(uid: String) = "sh:$SKIN_TEMP_KIND:$uid"

private fun hundredths(value: Double) = Math.round(value * 100) / 100.0

/** The writes one data point turns into: one passive row per series entry. */
fun skinWrites(point: SkinPoint, zone: ZoneId): List<PassiveWrite> = point.entries
    .filter { it.celsius.isFinite() && it.min.isFinite() && it.max.isFinite() }
    .map { entry ->
        val ref = "${skinRef(point.uid)}:${entry.start.epochSecond}"
        PassiveWrite(
            ref,
            buildJsonObject {
                put("kind", SKIN_TEMP_KIND)
                put(
                    "payload",
                    buildJsonObject {
                        put("celsius", hundredths(entry.celsius))
                        put("celsius_min", hundredths(entry.min))
                        put("celsius_max", hundredths(entry.max))
                    },
                )
                put(
                    "occurred",
                    buildJsonObject {
                        put("start", entry.start.toString())
                        put("end", entry.end.toString())
                        put("tz", zone.id)
                    },
                )
                put("external_ref", ref)
                put("modified_at", point.modified.toString())
                put("source", "passive")
            },
        )
    }

private val SKIN_FIRST_READ: Duration = Duration.ofDays(30)
private val SKIN_TIMEOUT: Duration = Duration.ofMinutes(2)

/** Copies Samsung Health's skin temperature into the engine. Optional in every way (ADR-003). */
class SkinTempCollector(
    private val source: SkinTempSource,
    private val engine: Engine,
    private val watermark: SkinWatermark,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
) {
    private val running = Mutex()

    /** One run, giving the status for the heartbeat. Never throws, save for cancellation. */
    suspend fun collect(): String = running.withLock {
        try {
            if (!source.available()) return@withLock SignalStatus.NO_SOURCE
            // A read that never returns must not hold up the heartbeat.
            withTimeoutOrNull(SKIN_TIMEOUT.toMillis()) { sync() } ?: SignalStatus.ERROR
        } catch (e: CancellationException) {
            throw e
        } catch (e: SkinSourceException) {
            e.status
        } catch (e: Exception) {
            SignalStatus.ERROR
        }
    }

    private suspend fun sync(): String {
        if (!source.granted()) {
            // A later grant starts with a full read again.
            watermark.at = null
            return SignalStatus.NO_PERMISSION
        }
        val now = clock()
        val since = watermark.at
        var page: String? = null
        do {
            page = if (since == null) {
                val read = source.read(now.minus(SKIN_FIRST_READ), now, page)
                read.items.forEach { upsert(it, changed = false) }
                read.nextPage
            } else {
                val read = source.changes(since, now, page)
                read.items.forEach { change ->
                    when (change) {
                        is SkinChange.Upsert -> upsert(change.point, changed = true)
                        is SkinChange.Delete -> retract(skinRef(change.uid), emptyList())
                    }
                }
                read.nextPage
            }
        } while (!page.isNullOrEmpty())
        // Saved only after everything is stored; storing a row twice changes nothing.
        watermark.at = now
        return SignalStatus.OK
    }

    private suspend fun upsert(point: SkinPoint, changed: Boolean) {
        val writes = skinWrites(point, zone())
        // A changed point may have lost an entry it used to have.
        if (changed) retract(skinRef(point.uid), writes.map { it.externalRef })
        for (write in writes) {
            val answer = engine.call("store.record_passive", write.args)
            // A row that can never be stored is skipped; retrying is useless.
            if (answer is EngineResult.Err && answer.code !in setOf("invalid_args", "invalid_payload")) {
                error(answer.message)
            }
        }
    }

    private suspend fun retract(ref: String, keep: List<String>) {
        val answer = engine.call(
            "store.retract_external",
            buildJsonObject {
                put("external_ref", ref)
                put("keep", JsonArray(keep.map { JsonPrimitive(it) }))
            },
        )
        if (answer is EngineResult.Err) error(answer.message)
    }
}

private val SKIN_PERMISSIONS: Set<Permission>
    get() = setOf(Permission.of(DataTypes.SKIN_TEMPERATURE, AccessType.READ))

private fun statusOf(e: HealthDataException): String = when {
    e is AuthorizationException -> SignalStatus.NO_PERMISSION
    else -> when (e.errorCode) {
        ErrorCode.ERR_PLATFORM_NOT_INSTALLED,
        ErrorCode.ERR_OLD_VERSION_PLATFORM,
        ErrorCode.ERR_PLATFORM_DISABLED,
        ErrorCode.ERR_PLATFORM_NOT_INITIALIZED,
        -> SignalStatus.NO_SOURCE
        // Access control is the SDK's policy error: developer mode is off.
        ErrorCode.ERR_NO_USER_PERMISSION,
        ErrorCode.ERR_ACCESS_CONTROL,
        -> SignalStatus.NO_PERMISSION
        else -> SignalStatus.ERROR
    }
}

/** The real Samsung Health, through its Data SDK (Android 10 and later). Skin temperature only. */
class SamsungHealthSource(private val context: Context) : SkinTempSource {
    private val store: HealthDataStore by lazy { HealthDataService.getStore(context) }

    override fun available(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** Shows Samsung Health's own permission screen. Only ever called from his button press. */
    suspend fun requestPermission(activity: Activity) {
        guard { store.requestPermissions(SKIN_PERMISSIONS, activity) }
    }

    override suspend fun granted(): Boolean =
        guard { store.getGrantedPermissions(SKIN_PERMISSIONS).containsAll(SKIN_PERMISSIONS) }

    override suspend fun read(from: Instant, to: Instant, page: String?): SkinPage<SkinPoint> = guard {
        val builder = DataTypes.SKIN_TEMPERATURE.readDataRequestBuilder
            .setInstantTimeFilter(InstantTimeFilter.of(from, to))
        if (page != null) builder.setPageToken(page)
        val response = store.readData(builder.build())
        SkinPage(response.dataList.map { reduce(it) }, response.pageToken)
    }

    override suspend fun changes(from: Instant, to: Instant, page: String?): SkinPage<SkinChange> = guard {
        val builder = DataTypes.SKIN_TEMPERATURE.changedDataRequestBuilder
            .setChangeTimeFilter(InstantTimeFilter.of(from, to))
        if (page != null) builder.setPageToken(page)
        val response = store.readChanges(builder.build())
        val changes = response.dataList.mapNotNull { change ->
            when (change.changeType) {
                ChangeType.UPSERT -> SkinChange.Upsert(reduce(change.upsertDataPoint))
                ChangeType.DELETE -> change.deleteDataUid?.let { SkinChange.Delete(it) }
            }
        }
        SkinPage(changes, response.pageToken)
    }

    private fun reduce(point: HealthDataPoint): SkinPoint {
        val series = point.getValue(DataType.SkinTemperatureType.SERIES_DATA).orEmpty()
        return SkinPoint(
            point.uid,
            point.updateTime ?: point.startTime,
            series.map {
                SkinEntry(
                    it.startTime,
                    it.endTime,
                    it.skinTemperature.toDouble(),
                    it.min.toDouble(),
                    it.max.toDouble(),
                )
            },
        )
    }

    private suspend fun <T> guard(block: suspend () -> T): T = try {
        block()
    } catch (e: HealthDataException) {
        throw SkinSourceException(statusOf(e), e)
    }
}
