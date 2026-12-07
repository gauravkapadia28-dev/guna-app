package app.guna.tracker

import android.app.Application
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineClient
import app.guna.tracker.engine.StartupState
import app.guna.tracker.engine.newEngineDispatcher
import app.guna.tracker.engine.startEngine
import app.guna.tracker.health.HealthCollector
import app.guna.tracker.health.HealthConnectSource
import app.guna.tracker.health.PreferenceTokenStore
import app.guna.tracker.health.Signal
import app.guna.tracker.health.scheduleHealthSync
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** The app's small service locator: one engine per process, started once. */
class GunaApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Use only after [startup] has given [StartupState.Ready]. */
    val engine: Engine by lazy { EngineClient(newEngineDispatcher(), ::callBridge) }

    private val healthCollector: HealthCollector by lazy {
        HealthCollector(HealthConnectSource(this), engine, PreferenceTokenStore(this))
    }

    lateinit var startup: Deferred<StartupState>
        private set

    override fun onCreate() {
        super.onCreate()
        startup = scope.async {
            try {
                val folder = File(filesDir, "engine").apply { mkdirs() }
                startEngine(engine, File(folder, "guna.db").absolutePath, BuildConfig.DEBUG)
            } catch (e: Exception) {
                StartupState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
        scheduleHealthSync(this)
    }

    /** Reads Health Connect once; null if the engine or the run failed. */
    suspend fun collectHealth(): Map<Signal, String>? = try {
        if (startup.await() is StartupState.Ready) healthCollector.collect() else null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** [collectHealth] without waiting, for when the app comes to the front. */
    fun collectHealthSoon() {
        scope.launch { collectHealth() }
    }

    // Runs on the engine thread, so Python starts there too and the main thread never waits.
    private fun callBridge(request: String): String {
        if (!Python.isStarted()) Python.start(AndroidPlatform(this))
        return Python.getInstance().getModule("guna_engine.bridge").callAttr("handle", request).toString()
    }
}
