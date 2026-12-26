package app.guna.wear

import android.app.*
import android.content.*
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.samsung.android.service.health.tracking.*
import com.samsung.android.service.health.tracking.data.DataPoint
import com.samsung.android.service.health.tracking.data.HealthTrackerType
import com.samsung.android.service.health.tracking.data.HealthTrackerType.HEART_RATE_CONTINUOUS
import com.samsung.android.service.health.tracking.data.HealthTrackerType.SKIN_TEMPERATURE_CONTINUOUS
import com.samsung.android.service.health.tracking.data.ValueKey.HeartRateSet
import com.samsung.android.service.health.tracking.data.ValueKey.SkinTemperatureSet

class TrialService : Service() {
    companion object {
        const val STOP = "app.guna.wear.STOP"
        var running = false
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private val trackers = mutableMapOf<HealthTrackerType, HealthTracker>()
    private val waiting = mutableSetOf<HealthTrackerType>()
    private var sdk: HealthTrackingService? = null
    private var counter: TrialCounter? = null
    private var stoppedAt: Long? = null
    private var closed = false
    private val display = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            counter?.screen(System.currentTimeMillis(), intent.action == Intent.ACTION_SCREEN_ON)
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            if (running) stopTrial() else stopSelf()
        } else if (!running && !closed) {
            running = true
            try {
                startForeground(1, notification())
                publish("Connecting to sensors…")
                sdk = HealthTrackingService(connection, this)
                sdk!!.connectService()
                main.postDelayed({
                    if (counter == null) finish("Connection timed out. Check Health Sensor Service.")
                }, 30_000)
            } catch (_: Exception) {
                finish("Cannot start. Check sensor permissions and developer mode.")
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val channel = NotificationChannel("trial", "Overnight trial", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val stop = PendingIntent.getService(
            this, 0, Intent(this, TrialService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, channel.id)
            .setSmallIcon(android.R.drawable.ic_media_pause)
            .setContentTitle("Guna trial running")
            .setContentIntent(PendingIntent.getActivity(
                this, 0, Intent(this, TrialActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            ))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun publish(message: String) {
        getSharedPreferences("trial", MODE_PRIVATE).edit()
            .putBoolean("active", running).putString("message", message).apply()
    }

    private val connection = object : ConnectionListener {
        override fun onConnectionSuccess() {
            main.post {
                if (closed || counter != null) return@post
                val service = sdk ?: return@post
                val supported = runCatching {
                    service.trackingCapability.supportHealthTrackerTypes
                }.getOrNull().orEmpty()
                val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                }
                registerReceiver(display, filter)
                counter = TrialCounter(
                    System.currentTimeMillis(), getSystemService(PowerManager::class.java).isInteractive
                )
                for (type in listOf(HEART_RATE_CONTINUOUS, SKIN_TEMPERATURE_CONTINUOUS)) {
                    if (type !in supported) continue
                    runCatching {
                        val tracker = service.getHealthTracker(type)
                        tracker.setEventListener(listener(type))
                        trackers[type] = tracker
                    }
                }
                status()
            }
        }

        override fun onConnectionEnded() {
            main.post { finish("Trial interrupted. Sensor service disconnected.") }
        }

        override fun onConnectionFailed(error: HealthTrackerException) {
            main.post { finish("Check Health Sensor Service developer mode and permissions.") }
        }
    }

    private fun status() {
        if (trackers.isEmpty()) {
            finish("No sensors available. Check permissions and developer mode.")
            return
        }
        fun state(type: HealthTrackerType) = if (type in trackers) "running" else "unavailable"
        publish("IBI · ${state(HEART_RATE_CONTINUOUS)}\nSkin · ${state(SKIN_TEMPERATURE_CONTINUOUS)}")
    }

    private fun listener(type: HealthTrackerType) = object : HealthTracker.TrackerEventListener {
        override fun onDataReceived(points: List<DataPoint>) {
            // Reduce each point before crossing threads. Never queue sensor values.
            for (point in points) {
                val at = point.timestamp
                if (type == HEART_RATE_CONTINUOUS) {
                    val values = point.getValue(HeartRateSet.IBI_LIST).orEmpty()
                    val statuses = point.getValue(HeartRateSet.IBI_STATUS_LIST).orEmpty()
                    val total = values.size
                    val good = goodIntervals(values, statuses)
                    main.post { counter?.ibi(at, total, good) }
                } else if (point.getValue(SkinTemperatureSet.STATUS) == 0 &&
                    point.getValue(SkinTemperatureSet.OBJECT_TEMPERATURE)?.isFinite() == true
                ) {
                    main.post { counter?.skin(at) }
                }
            }
        }

        override fun onError(error: HealthTracker.TrackerError) {
            main.post {
                runCatching { trackers.remove(type)?.unsetEventListener() }
                if (!closed) status()
                flushed(type)
            }
        }

        override fun onFlushCompleted() {
            main.post { flushed(type) }
        }
    }

    private fun stopTrial() {
        if (stoppedAt != null) return
        stoppedAt = System.currentTimeMillis()
        if (counter == null) return finish("Stopped before sensors connected.")
        publish("Finishing…")
        for ((type, tracker) in trackers) {
            if (runCatching { tracker.flush() }.getOrDefault(false)) waiting.add(type)
        }
        if (waiting.isEmpty()) summarize() else main.postDelayed({ summarize() }, 5_000)
    }

    private fun flushed(type: HealthTrackerType) {
        if (waiting.remove(type) && waiting.isEmpty()) summarize()
    }

    private fun summarize() {
        val result = counter?.summary(
            stoppedAt ?: return, HEART_RATE_CONTINUOUS in trackers, SKIN_TEMPERATURE_CONTINUOUS in trackers
        ) ?: return
        finish(if (waiting.isEmpty()) result else "Final samples may be missing.\n$result")
    }

    private fun finish(message: String) {
        if (closed) return
        closed = true
        running = false
        main.removeCallbacksAndMessages(null)
        if (counter != null) unregisterReceiver(display)
        counter = null
        trackers.values.forEach { runCatching { it.unsetEventListener() } }
        trackers.clear()
        runCatching { sdk?.disconnectService() }
        sdk = null
        publish(message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (running) finish("Trial interrupted. Start again.")
        super.onDestroy()
    }
}
