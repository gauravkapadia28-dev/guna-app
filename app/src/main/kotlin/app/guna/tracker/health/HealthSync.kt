package app.guna.tracker.health

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.guna.tracker.GunaApp
import java.util.concurrent.TimeUnit

/** The changes tokens, in app preferences. */
class PreferenceTokenStore(context: Context) : TokenStore {
    private val preferences = context.getSharedPreferences("health_connect", Context.MODE_PRIVATE)

    override fun get(signal: Signal): String? = preferences.getString(signal.kind, null)

    override fun set(signal: Signal, token: String?) {
        preferences.edit().putString(signal.kind, token).apply()
    }
}

/** The periodic Health Connect run. It works silently and asks him for nothing (hard rule 3). */
class HealthSyncWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        (applicationContext as GunaApp).collectHealth()
        // Failures are per signal and the next run tries again.
        return Result.success()
    }
}

fun scheduleHealthSync(context: Context) {
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        "health-sync",
        ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<HealthSyncWorker>(15, TimeUnit.MINUTES).build(),
    )
}
