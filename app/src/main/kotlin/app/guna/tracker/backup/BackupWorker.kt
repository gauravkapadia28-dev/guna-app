package app.guna.tracker.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.guna.tracker.GunaApp
import app.guna.tracker.engine.StartupState
import java.util.concurrent.TimeUnit

const val WORK_BACKUP_PERIODIC = "backup-periodic"

enum class BackupSchedule(val key: String, val label: String, val intervalDays: Long?) {
    OFF("off", "Off", null),
    DAILY("daily", "Daily", 1L),
    WEEKLY("weekly", "Weekly", 7L),
    ;

    companion object {
        fun fromKey(key: String?): BackupSchedule =
            entries.firstOrNull { it.key == key } ?: OFF
    }
}

/**
 * Recurring encrypted backup worker (`I11`).
 * Runs with NO network constraint (hard rule 1), battery-not-low only, silent on success.
 * Errors are saved to `BackupPreferences.error` and surfaced calmly in Settings.
 */
class BackupWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as GunaApp
        val prefs = app.backupPreferences
        if (prefs.schedule == BackupSchedule.OFF) return Result.success()
        if (prefs.folderUri == null || prefs.load() == null) return Result.success()
        if (app.startup.await() !is StartupState.Ready) return Result.success()
        try {
            app.backups.backUp()
            prefs.error = null
        } catch (e: Exception) {
            prefs.error = e.message ?: e.javaClass.simpleName
        }
        return Result.success()
    }
}

/** Schedules or cancels recurring local encrypted backups with zero network constraint. */
fun scheduleBackup(context: Context, schedule: BackupSchedule) {
    val work = WorkManager.getInstance(context)
    val days = schedule.intervalDays
    if (days == null) {
        work.cancelUniqueWork(WORK_BACKUP_PERIODIC)
        return
    }
    val request = PeriodicWorkRequestBuilder<BackupWorker>(days, TimeUnit.DAYS)
        .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
        .build()
    work.enqueueUniquePeriodicWork(
        WORK_BACKUP_PERIODIC,
        ExistingPeriodicWorkPolicy.UPDATE,
        request,
    )
}
