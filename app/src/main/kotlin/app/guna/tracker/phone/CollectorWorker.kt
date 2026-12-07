package app.guna.tracker.phone

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.guna.tracker.GunaApp
import java.time.Instant
import java.util.concurrent.TimeUnit

/** The screen-session watermark, in app preferences. */
class PreferenceWatermark(context: Context) : Watermark {
    private val preferences = context.getSharedPreferences("phone_signals", Context.MODE_PRIVATE)

    override var screen: Instant?
        get() = preferences.getLong("screen_ms", -1L).takeIf { it >= 0 }?.let(Instant::ofEpochMilli)
        set(value) {
            preferences.edit().putLong("screen_ms", value?.toEpochMilli() ?: -1L).apply()
        }
}

/**
 * The one periodic run: Health Connect, phone signals and a heartbeat. It works silently and
 * asks him for nothing (hard rule 3).
 */
class CollectorWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        (applicationContext as GunaApp).collect()
        // Failures are per signal and the next run tries again.
        return Result.success()
    }
}

fun scheduleCollector(context: Context) {
    val work = WorkManager.getInstance(context)
    // Earlier builds ran Health Connect alone under this name.
    work.cancelUniqueWork("health-sync")
    work.enqueueUniquePeriodicWork(
        "collector",
        ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<CollectorWorker>(15, TimeUnit.MINUTES).build(),
    )
}
