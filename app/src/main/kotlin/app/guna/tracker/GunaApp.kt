package app.guna.tracker

import android.app.Application
import app.guna.tracker.analysis.runAnalysisOnOpen
import app.guna.tracker.analysis.scheduleAnalysis
import app.guna.tracker.backup.BackupManager
import app.guna.tracker.backup.BackupPreferences
import app.guna.tracker.backup.scheduleBackup
import app.guna.tracker.debug.CrashLog
import app.guna.tracker.entry.PendingDiaryActionStore
import app.guna.tracker.entry.PrefsPendingDiaryActionStore
import app.guna.tracker.entry.PrefsUnsavedDraftStore
import app.guna.tracker.entry.UnsavedDraftStore
import app.guna.tracker.ui.DisplayPreferences
import app.guna.tracker.ui.PreferenceDisplayStore
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineClient
import app.guna.tracker.engine.StartupState
import app.guna.tracker.engine.newEngineDispatcher
import app.guna.tracker.engine.startEngine
import app.guna.tracker.health.HealthCollector
import app.guna.tracker.health.HealthConnectSource
import app.guna.tracker.health.PreferenceProvenanceStore
import app.guna.tracker.health.Signal
import app.guna.tracker.health.SignalStatus
import app.guna.tracker.intake.IntakeSettings
import app.guna.tracker.intake.IntakeTransport
import app.guna.tracker.intake.NoIntakeTransport
import app.guna.tracker.intake.PrefsIntakeSettings
import app.guna.tracker.phone.AndroidPhoneSource
import app.guna.tracker.phone.BEAT_APP_OPEN
import app.guna.tracker.phone.BEAT_COLLECTOR
import app.guna.tracker.phone.PhoneCollector
import app.guna.tracker.phone.PreferenceWatermark
import app.guna.tracker.phone.heartbeat
import app.guna.tracker.phone.rewind
import app.guna.tracker.phone.scheduleCollector
import app.guna.tracker.quick.QUICK_PREFS
import app.guna.tracker.quick.QuickMarkStore
import app.guna.tracker.quick.QuickNotification
import app.guna.tracker.quick.repostQuickNotification
import app.guna.tracker.sleep.PreferenceWakeBoutSettings
import app.guna.tracker.sleep.WakeBoutSettings
import app.guna.tracker.widget.GunaWidget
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

    private val healthSyncStore: PreferenceProvenanceStore by lazy { PreferenceProvenanceStore(this) }

    private val healthCollector: HealthCollector by lazy {
        HealthCollector(
            source = HealthConnectSource(this),
            engine = engine,
            tokens = healthSyncStore,
            syncEnabled = { displayPreferences.hcSyncEnabled.value },
            sourcePriority = { displayPreferences.hcSourcePriority.value },
            onOriginsDiscovered = { displayPreferences.addHcDiscoveredOrigins(it) },
            provenance = healthSyncStore,
        )
    }

    val displayPreferences: DisplayPreferences by lazy { PreferenceDisplayStore(this) }

    /** Device-local unsaved editor drafts, excluded from backup/export/DB (`W1-6`). */
    val unsavedDraftStore: UnsavedDraftStore by lazy { PrefsUnsavedDraftStore(this) }

    /** Device-local pending diary action receipts/IDs, excluded from backup/export/DB (ADR-014 §2). */
    val pendingDiaryActionStore: PendingDiaryActionStore by lazy {
        PrefsPendingDiaryActionStore(this)
    }

    private val phoneCollector: PhoneCollector by lazy {
        PhoneCollector(AndroidPhoneSource(this), engine, PreferenceWatermark(this))
    }

    val backupPreferences: BackupPreferences by lazy { BackupPreferences(this) }

    /** AI intake capability switch; off by default, no text or response persisted. */
    val intakeSettings: IntakeSettings by lazy { PrefsIntakeSettings(this) }

    /** Production stays local-only; tests may inject a synthetic fake transport. */
    open val intakeTransport: IntakeTransport = NoIntakeTransport()

    /** How phone signals are grouped into wake bouts (ADR-009). */
    val wakeBoutSettings: WakeBoutSettings by lazy { PreferenceWakeBoutSettings(this) }

    /** Times kept from the notification, not yet entries. */
    val quickMarks: QuickMarkStore by lazy {
        QuickMarkStore(getSharedPreferences(QUICK_PREFS, MODE_PRIVATE))
    }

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
        scheduleBackup(this, backupPreferences.schedule)
    }

    /** Reads Health Connect once; null if the engine or the run failed. */
    suspend fun collectHealth(): Map<Signal, String>? = try {
        if (startup.await() is StartupState.Ready) healthCollector.collect() else null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * One full run: Health Connect, the phone signals, then a heartbeat naming what each gave.
     * Null if the engine or the run failed.
     */
    suspend fun collect(): Map<String, String>? = try {
        if (startup.await() is StartupState.Ready) {
            val health = collectHealth() ?: Signal.entries.associateWith { SignalStatus.ERROR }
            val signals = health.mapKeys { it.key.kind } + phoneCollector.collect()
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
        repostQuickNotification(quickMarks, QuickNotification(this))
        scope.launch {
            if (startup.await() is StartupState.Ready) {
                heartbeat(engine, BEAT_APP_OPEN, at)
                GunaWidget.syncFromEngine(this@GunaApp, engine)
            }
            collect()
            runAnalysisOnOpen(this@GunaApp)
        }
    }

    // versionCode alone does not change between CI builds; the install time does.
    private fun installedBuild(): String {
        val info = packageManager.getPackageInfo(packageName, 0)
        return "${info.longVersionCode}:${info.lastUpdateTime}"
    }

    // A restored database is older than what the collectors have read: clear cached provenance
    // and cursors so everything reconciles cleanly. Records already stored are recognised by
    // their external_ref.
    private fun rereadSources() {
        healthSyncStore.clearAll()
        PreferenceWatermark(this).rewind()
    }

    // Runs on the engine thread, so Python starts there too and the main thread never waits.
    private fun callBridge(request: String): String {
        if (!Python.isStarted()) Python.start(AndroidPlatform(this))
        return Python.getInstance().getModule("guna_engine.bridge").callAttr("handle", request).toString()
    }
}
