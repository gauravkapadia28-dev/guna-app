package app.guna.tracker

import android.app.Activity
import android.app.Application
import app.guna.tracker.analysis.runAnalysisOnOpen
import app.guna.tracker.analysis.scheduleAnalysis
import app.guna.tracker.backup.BackupManager
import app.guna.tracker.backup.BackupPreferences
import app.guna.tracker.debug.CrashLog
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineClient
import app.guna.tracker.engine.StartupState
import app.guna.tracker.engine.newEngineDispatcher
import app.guna.tracker.engine.startEngine
import app.guna.tracker.health.HealthCollector
import app.guna.tracker.health.HealthConnectSource
import app.guna.tracker.health.PreferenceSkinWatermark
import app.guna.tracker.health.PreferenceTokenStore
import app.guna.tracker.health.SKIN_TEMP_KIND
import app.guna.tracker.health.SamsungHealthSource
import app.guna.tracker.health.Signal
import app.guna.tracker.health.SignalStatus
import app.guna.tracker.health.SkinTempCollector
import app.guna.tracker.phone.AndroidPhoneSource
import app.guna.tracker.phone.BEAT_APP_OPEN
import app.guna.tracker.phone.BEAT_COLLECTOR
import app.guna.tracker.phone.PhoneCollector
import app.guna.tracker.phone.PreferenceWatermark
import app.guna.tracker.phone.heartbeat
import app.guna.tracker.phone.rewind
import app.guna.tracker.phone.scheduleCollector
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** The app's small service locator: one engine per process, started once. */
open class GunaApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Use only after [startup] has given [StartupState.Ready]. */
    open val engine: Engine by lazy { EngineClient(newEngineDispatcher(), ::callBridge) }

    private val healthCollector: HealthCollector by lazy {
        HealthCollector(HealthConnectSource(this), engine, PreferenceTokenStore(this))
    }

    private val samsungHealth: SamsungHealthSource by lazy { SamsungHealthSource(this) }

    private val skinTempCollector: SkinTempCollector by lazy {
        SkinTempCollector(samsungHealth, engine, PreferenceSkinWatermark(this))
    }

    private val phoneCollector: PhoneCollector by lazy {
        PhoneCollector(AndroidPhoneSource(this), engine, PreferenceWatermark(this))
    }

    val backupPreferences: BackupPreferences by lazy { BackupPreferences(this) }

    val backups: BackupManager by lazy {
        BackupManager(
            engine,
            backupPreferences,
            backupPreferences::folder,
            staging = File(filesDir, "engine/staging"),
            afterRestore = ::rereadSources,
        )
    }

    val crashLog: CrashLog by lazy {
        CrashLog(File(filesDir, "crash"), { "${BuildConfig.VERSION_NAME} (${installedBuild()})" })
    }

    lateinit var startup: Deferred<StartupState>
        private set

    override fun onCreate() {
        super.onCreate()
        // First, so that a crash anywhere after this leaves a record.
        crashLog.install()
        startup = scope.async {
            try {
                val folder = File(filesDir, "engine").apply { mkdirs() }
                val database = File(folder, "guna.db")
                // A plain-text copy left by an interrupted backup or restore.
                File(folder, "staging").deleteRecursively()
                // Before engine.open, so before an update's migrations touch the database.
                backups.backUpBeforeUpdate(database, installedBuild(), backupPreferences)
                startEngine(engine, database.absolutePath, BuildConfig.DEBUG)
            } catch (e: Exception) {
                StartupState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
        scheduleBackgroundWork()
    }

    /** Open so tests can leave WorkManager out. */
    protected open fun scheduleBackgroundWork() {
        scheduleCollector(this)
        scheduleAnalysis(this)
    }

    /** Reads Health Connect once; null if the engine or the run failed. */
    suspend fun collectHealth(): Map<Signal, String>? = try {
        if (startup.await() is StartupState.Ready) healthCollector.collect() else null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Reads Samsung Health's skin temperature once, giving its status. */
    suspend fun collectSkinTemp(): String = try {
        if (startup.await() is StartupState.Ready) skinTempCollector.collect() else SignalStatus.ERROR
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SignalStatus.ERROR
    } catch (e: LinkageError) {
        // The vendor library failing to load must not stop the other signals.
        SignalStatus.ERROR
    }

    /** Samsung Health's permission screen, then one read. Only from his button press. */
    suspend fun allowSkinTemp(activity: Activity): String {
        try {
            if (samsungHealth.available()) samsungHealth.requestPermission(activity)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The read below reports why.
        }
        return collectSkinTemp()
    }

    /**
     * One full run: Health Connect, the phone signals, then a heartbeat naming what each gave.
     * Null if the engine or the run failed.
     */
    suspend fun collect(): Map<String, String>? = try {
        if (startup.await() is StartupState.Ready) {
            val health = collectHealth() ?: Signal.entries.associateWith { SignalStatus.ERROR }
            val skin = SKIN_TEMP_KIND to collectSkinTemp()
            val signals = health.mapKeys { it.key.kind } + skin + phoneCollector.collect()
            heartbeat(engine, BEAT_COLLECTOR, Instant.now(), signals)
            signals
        } else {
            null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * For when the app comes to the front: notes the opening, then collects, without waiting.
     * A short analysis run follows as its own job (ADR-004 section 5).
     */
    open fun appOpened() {
        val at = Instant.now()
        scope.launch {
            if (startup.await() is StartupState.Ready) heartbeat(engine, BEAT_APP_OPEN, at)
            collect()
            runAnalysisOnOpen(this@GunaApp)
        }
    }

    // versionCode alone does not change between CI builds; the install time does.
    private fun installedBuild(): String {
        val info = packageManager.getPackageInfo(packageName, 0)
        return "${info.longVersionCode}:${info.lastUpdateTime}"
    }

    // A restored database is older than what the collectors have read: read again. Records
    // already stored are recognised by their external_ref.
    private fun rereadSources() {
        val tokens = PreferenceTokenStore(this)
        Signal.entries.forEach { tokens.set(it, null) }
        PreferenceWatermark(this).rewind()
        PreferenceSkinWatermark(this).at = null
    }

    // Runs on the engine thread, so Python starts there too and the main thread never waits.
    private fun callBridge(request: String): String {
        if (!Python.isStarted()) Python.start(AndroidPlatform(this))
        return Python.getInstance().getModule("guna_engine.bridge").callAttr("handle", request).toString()
    }
}
