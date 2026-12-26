package app.guna.tracker.phone

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.guna.tracker.GunaApp
import app.guna.tracker.widget.GunaWidget
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** The collector's watermarks, in app preferences. */
class PreferenceWatermark(context: Context) : Watermark {
    private val preferences = context.getSharedPreferences("phone_signals", Context.MODE_PRIVATE)

    override var screen: Instant?
        get() = preferences.getLong("screen_ms", -1L).takeIf { it >= 0 }?.let(Instant::ofEpochMilli)
        set(value) {
            preferences.edit().putLong("screen_ms", value?.toEpochMilli() ?: -1L).apply()
        }

    override fun day(signal: PhoneSignal): LocalDate? =
        preferences.getString("day_${signal.kind}", null)?.let(LocalDate::parse)

    override fun setDay(signal: PhoneSignal, date: LocalDate) {
        preferences.edit().putString("day_${signal.kind}", date.toString()).apply()
    }
}

/**
 * The one periodic run: Health Connect, phone signals and a heartbeat. It works silently and
 * asks him for nothing (hard rule 3).
 */
class CollectorWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as GunaApp
        app.collect()
        runCatching { GunaWidget.syncFromEngine(app, app.engine) }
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
