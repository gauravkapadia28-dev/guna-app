package app.guna.tracker.analysis

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.guna.tracker.GunaApp
import app.guna.tracker.engine.StartupState
import java.time.LocalDate
import java.util.concurrent.TimeUnit

const val WORK_ANALYSIS_OPEN = "analysis-open"
const val WORK_ANALYSIS_PERIODIC = "analysis-periodic"
const val WORK_ANALYSIS_NIGHTLY = "analysis-nightly"
const val WORK_ANALYSIS_CHARGING = "analysis-charging"

/** Every unique work name the analysis uses; each trigger has its own, so jobs never pile up. */
val ANALYSIS_WORK_NAMES = listOf(
    WORK_ANALYSIS_OPEN,
    WORK_ANALYSIS_PERIODIC,
    WORK_ANALYSIS_NIGHTLY,
    WORK_ANALYSIS_CHARGING,
)

private const val KEY_MODE = "mode"
private const val PREFERENCES = "analysis"
private const val KEY_LAST_REPORT = "last_report"

private fun triggerKey(mode: AnalysisMode, field: String): String =
    "trigger_${mode.name.lowercase()}_$field"

/** Off-charger milliseconds for one day at a time, in app preferences. */
class PreferenceDailyMs(context: Context) : DailyMs {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    override fun get(day: LocalDate): Long =
        if (preferences.getString("cap_day", null) == day.toString()) preferences.getLong("cap_ms", 0) else 0

    override fun set(day: LocalDate, ms: Long) {
        preferences.edit().putString("cap_day", day.toString()).putLong("cap_ms", ms).apply()
    }
}

/** The last analysis report, as JSON, for the debug screen. */
fun lastAnalysisReport(context: Context): String? =
    context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(KEY_LAST_REPORT, null)

/** Each trigger's last run, budget and reason, for the debug screen. Missing values stay null. */
fun lastTriggerRuns(context: Context): List<TriggerRun> {
    val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    return AnalysisMode.entries.map { mode ->
        val atKey = triggerKey(mode, "at")
        val budgetKey = triggerKey(mode, "budget")
        val reasonKey = triggerKey(mode, "reason")
        TriggerRun(
            mode = mode,
            lastRunMs = if (preferences.contains(atKey)) preferences.getLong(atKey, 0L) else null,
            budgetMs = if (preferences.contains(budgetKey)) preferences.getLong(budgetKey, 0L) else null,
            reason = preferences.getString(reasonKey, null),
        )
    }
}

/**
 * Runs the analysis queue within one trigger's budget. Silent: no notification, no foreground
 * service, nothing asked of him (hard rule 3; ADR-004 section 5).
 */
class AnalysisWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as GunaApp
        if (app.startup.await() !is StartupState.Ready) return Result.success()
        val mode = inputData.getString(KEY_MODE)
            ?.let { name -> AnalysisMode.entries.firstOrNull { it.name == name } }
            ?: AnalysisMode.PERIODIC
        val conditions = phoneConditions(applicationContext)
        val result = runAnalysis(
            app.engine,
            mode,
            conditions = conditions,
            today = LocalDate.now(),
            cap = OffChargerCap(PreferenceDailyMs(applicationContext)),
            elapsedMs = SystemClock::elapsedRealtime,
        )
        val preferences = applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val editor = preferences.edit()
        if (result.error == null) {
            editor.putLong(lastCompletedKey(mode), now)
        }
        result.lastJson?.let { json -> editor.putString(KEY_LAST_REPORT, json) }
        // A failed attempt keeps the last good run on the debug screen; the next trigger retries.
        if (result.error == null) {
            editor.putLong(triggerKey(mode, "at"), now)
            editor.putLong(triggerKey(mode, "budget"), result.budgetMs)
            editor.putString(triggerKey(mode, "reason"), result.reason ?: "unknown")
        }
        editor.apply()
        fun completed(of: AnalysisMode): Long? {
            val key = lastCompletedKey(of)
            return if (preferences.contains(key)) preferences.getLong(key, 0L) else null
        }
        val lastHeavy =
            lastHeavyRun(completed(AnalysisMode.NIGHTLY), completed(AnalysisMode.CHARGING))
        // A failed run isn't chained: the next trigger retries it.
        if (result.error == null && shouldEnqueueChargingFallback(lastHeavy, now, result.last)) {
            enqueueChargingFallback(applicationContext)
        }
        // A failed run is retried by the next trigger.
        return Result.success()
    }
}

/** Reads the battery, screen and thermal state; each unknown value stays unknown. */
private fun phoneConditions(context: Context): PhoneConditions {
    val battery = context.getSystemService(BatteryManager::class.java)
    val power = context.getSystemService(PowerManager::class.java)
    val percent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        ?.takeIf { it in 0..100 }
    val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power != null) {
        power.currentThermalStatus
    } else {
        0
    }
    val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && power != null) {
        power.getThermalHeadroom(10)
    } else {
        null
    }
    return PhoneConditions(
        charging = battery?.isCharging == true,
        batteryPercent = percent,
        interactive = power?.isInteractive == true,
        thermalStatus = status,
        thermalHeadroom = headroom,
    )
}

private fun modeData(mode: AnalysisMode) = workDataOf(KEY_MODE to mode.name)

/** The periodic (every 6 hours) and nightly (charging and idle) jobs. */
fun scheduleAnalysis(context: Context) {
    val work = WorkManager.getInstance(context)
    work.enqueueUniquePeriodicWork(
        WORK_ANALYSIS_PERIODIC,
        ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<AnalysisWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .setInputData(modeData(AnalysisMode.PERIODIC))
            .build(),
    )
    work.enqueueUniquePeriodicWork(
        WORK_ANALYSIS_NIGHTLY,
        ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<AnalysisWorker>(24, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder().setRequiresCharging(true).setRequiresDeviceIdle(true).build(),
            )
            .setInputData(modeData(AnalysisMode.NIGHTLY))
            .build(),
    )
}

/**
 * A short run when the app opens. Expedited only on Android 12 and later, where an expedited
 * job needs no foreground service; earlier versions run it as ordinary work.
 */
fun runAnalysisOnOpen(context: Context) {
    val request = OneTimeWorkRequestBuilder<AnalysisWorker>()
        .setInputData(modeData(AnalysisMode.OPEN))
        .apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
        }
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork(WORK_ANALYSIS_OPEN, ExistingWorkPolicy.KEEP, request)
}

/**
 * One-shot heavy work for when charging and idle never coincide (ADR-004 5a). Charging only, no
 * idle constraint, no foreground service and no notification.
 */
fun enqueueChargingFallback(context: Context) {
    val request = OneTimeWorkRequestBuilder<AnalysisWorker>()
        .setConstraints(Constraints.Builder().setRequiresCharging(true).build())
        .setInputData(modeData(AnalysisMode.CHARGING))
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork(
        WORK_ANALYSIS_CHARGING,
        ExistingWorkPolicy.KEEP,
        request,
    )
}
