package app.guna.tracker.phone

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.provider.CallLog
import android.provider.CalendarContract
import app.guna.tracker.health.SignalStatus
import java.time.Instant
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private const val SENSOR_WAIT_MS = 5_000L

/** True once he has switched usage access on for the app in the system settings. */
fun usageAccessGranted(context: Context): Boolean {
    val ops = context.getSystemService(AppOpsManager::class.java)
    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
    } else {
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
    }
    return mode == AppOpsManager.MODE_ALLOWED
}

private fun granted(context: Context, permission: String) =
    context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

/** The real phone. Calendar and call queries ask for times and flags only, never content. */
class AndroidPhoneSource(private val context: Context) : PhoneSource {
    override val unlocksSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    override fun usage(from: Instant, to: Instant): PhoneRead<List<UsageEvent>> {
        if (!usageAccessGranted(context)) return PhoneRead.Off(SignalStatus.NO_PERMISSION)
        // Locked since boot: the system gives no events, which is not the same as no use.
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) {
            return PhoneRead.Off(SignalStatus.ERROR)
        }
        val events = context.getSystemService(UsageStatsManager::class.java)
            .queryEvents(from.toEpochMilli(), to.toEpochMilli())
            ?: return PhoneRead.Off(SignalStatus.ERROR)
        val out = mutableListOf<UsageEvent>()
        val event = UsageEvents.Event()
        while (events.getNextEvent(event)) {
            val type = typeOf(event.eventType) ?: continue
            out += UsageEvent(
                Instant.ofEpochMilli(event.timeStamp),
                type,
                event.packageName.orEmpty(),
                event.className.orEmpty(),
            )
        }
        return PhoneRead.Data(out)
    }

    // The newer constants are plain numbers that older systems simply never send.
    @Suppress("InlinedApi", "DEPRECATION")
    private fun typeOf(type: Int): UsageType? = when (type) {
        UsageEvents.Event.SCREEN_INTERACTIVE -> UsageType.SCREEN_ON
        UsageEvents.Event.SCREEN_NON_INTERACTIVE -> UsageType.SCREEN_OFF
        UsageEvents.Event.KEYGUARD_HIDDEN -> UsageType.UNLOCK
        UsageEvents.Event.MOVE_TO_FOREGROUND -> UsageType.RESUMED
        UsageEvents.Event.MOVE_TO_BACKGROUND, UsageEvents.Event.ACTIVITY_STOPPED -> UsageType.PAUSED
        UsageEvents.Event.FOREGROUND_SERVICE_START -> UsageType.SERVICE_START
        UsageEvents.Event.FOREGROUND_SERVICE_STOP -> UsageType.SERVICE_STOP
        UsageEvents.Event.DEVICE_SHUTDOWN -> UsageType.SHUTDOWN
        UsageEvents.Event.DEVICE_STARTUP -> UsageType.STARTUP
        else -> null
    }

    @Suppress("InlinedApi")
    override fun category(pkg: String): String {
        val info = try {
            context.packageManager.getApplicationInfo(pkg, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            return "other"
        }
        return when (info.category) {
            ApplicationInfo.CATEGORY_GAME -> "game"
            ApplicationInfo.CATEGORY_AUDIO -> "audio"
            ApplicationInfo.CATEGORY_VIDEO -> "video"
            ApplicationInfo.CATEGORY_IMAGE -> "image"
            ApplicationInfo.CATEGORY_SOCIAL -> "social"
            ApplicationInfo.CATEGORY_NEWS -> "news"
            ApplicationInfo.CATEGORY_MAPS -> "maps"
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> "productivity"
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> "accessibility"
            else -> "other"
        }
    }

    override fun calendar(from: Instant, to: Instant): PhoneRead<List<CalendarInstance>> {
        if (!granted(context, Manifest.permission.READ_CALENDAR)) {
            return PhoneRead.Off(SignalStatus.NO_PERMISSION)
        }
        val calendars = context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID),
            null, null, null,
        ) ?: return PhoneRead.Off(SignalStatus.NO_SOURCE)
        if (calendars.use { it.count } == 0) return PhoneRead.Off(SignalStatus.NO_SOURCE)

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from.toEpochMilli())
            ContentUris.appendId(it, to.toEpochMilli())
        }.build()
        val columns = arrayOf(
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.AVAILABILITY,
        )
        val cursor = context.contentResolver.query(uri, columns, null, null, null)
            ?: return PhoneRead.Off(SignalStatus.ERROR)
        return cursor.use {
            val out = mutableListOf<CalendarInstance>()
            while (it.moveToNext()) {
                out += CalendarInstance(
                    begin = Instant.ofEpochMilli(it.getLong(0)),
                    end = Instant.ofEpochMilli(it.getLong(1)),
                    allDay = it.getInt(2) != 0,
                    free = it.getInt(3) == CalendarContract.Events.AVAILABILITY_FREE,
                )
            }
            PhoneRead.Data(out)
        }
    }

    override fun calls(from: Instant, to: Instant): PhoneRead<List<CallRow>> {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) {
            return PhoneRead.Off(SignalStatus.NO_SOURCE)
        }
        if (!granted(context, Manifest.permission.READ_CALL_LOG)) {
            return PhoneRead.Off(SignalStatus.NO_PERMISSION)
        }
        val cursor = context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.DATE, CallLog.Calls.DURATION),
            "${CallLog.Calls.DATE} >= ? AND ${CallLog.Calls.DATE} < ?",
            arrayOf(from.toEpochMilli().toString(), to.toEpochMilli().toString()),
            null,
        ) ?: return PhoneRead.Off(SignalStatus.ERROR)
        return cursor.use {
            val out = mutableListOf<CallRow>()
            while (it.moveToNext()) out += CallRow(Instant.ofEpochMilli(it.getLong(0)), it.getLong(1))
            PhoneRead.Data(out)
        }
    }

    // In the background Android may send nothing; that run then has no reading.
    override suspend fun pressure(): PhoneRead<Double?> {
        val manager = context.getSystemService(SensorManager::class.java)
        val sensor = manager.getDefaultSensor(Sensor.TYPE_PRESSURE)
            ?: return PhoneRead.Off(SignalStatus.NO_SENSOR)
        var listener: SensorEventListener? = null
        return try {
            val hpa = withTimeoutOrNull(SENSOR_WAIT_MS) {
                suspendCancellableCoroutine<Double?> { waiting ->
                    val once = object : SensorEventListener {
                        override fun onSensorChanged(event: SensorEvent) {
                            manager.unregisterListener(this)
                            if (waiting.isActive) waiting.resume(event.values[0].toDouble())
                        }

                        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                    }
                    listener = once
                    if (!manager.registerListener(once, sensor, SensorManager.SENSOR_DELAY_NORMAL)) {
                        waiting.resume(null)
                    }
                }
            }
            PhoneRead.Data(hpa)
        } finally {
            listener?.let { manager.unregisterListener(it) }
        }
    }
}
