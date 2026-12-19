package app.guna.tracker.health

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.guna.tracker.GunaApp
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.StartupState
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.JsonPrimitive

/** Debug screen "Health Connect check": status, allow access, read the last 7 days. */
@Composable
fun HealthConnectCheckScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val probe = remember { HealthConnectProbe(context) }
    val scope = rememberCoroutineScope()
    var availability by remember { mutableStateOf(probe.availability()) }
    var message by remember { mutableStateOf("") }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                availability = probe.availability()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val launcher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        message = "Granted ${granted.size} of ${probe.permissions.size} permissions."
    }

    Column(Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState())) {
        Text("Health Connect check", style = MaterialTheme.typography.titleLarge)
        Text(describeAvailability(availability), Modifier.padding(top = 12.dp))
        // Launching the permission request without Health Connect installed has no activity to open.
        Button(
            onClick = { launcher.launch(probe.permissions) },
            modifier = Modifier.padding(top = 12.dp),
            enabled = availability == HcAvailability.AVAILABLE,
        ) { Text("Allow access") }
        Button(
            onClick = {
                scope.launch {
                    message = try {
                        val report = probe.readLastDays()
                        val enriched = withStoredCounts(context.applicationContext as GunaApp, report)
                        describeReport(enriched, ZoneId.systemDefault())
                    } catch (e: Exception) {
                        "Could not read: ${e.message ?: e.javaClass.simpleName}"
                    }
                }
            },
            modifier = Modifier.padding(top = 12.dp),
            enabled = availability == HcAvailability.AVAILABLE,
        ) { Text("Read last 7 days") }
        Text(message, Modifier.padding(top = 12.dp))
    }
}

/** Adds how many matching rows (including drafts) are stored locally and last collector sync time. */
private suspend fun withStoredCounts(app: GunaApp, report: ProbeReport): ProbeReport {
    if (app.startup.await() !is StartupState.Ready) return report
    val provenance = PreferenceProvenanceStore(app)
    val windowStart = report.readAt.minus(Duration.ofDays(report.windowDays))
    val from = windowStart.toString()
    val to = report.readAt.toString()
    val allDrafts = ((app.engine.call("store.drafts") as? EngineResult.Ok)?.result as? JsonObject)
        ?.get("entries") as? JsonArray
    val signals = report.signals.map { probe ->
        val args = buildJsonObject {
            put("kind", probe.signal.kind)
            put("start", from)
            put("end", to)
        }
        val answer = app.engine.call("store.current", args) as? EngineResult.Ok
        val entries = ((answer?.result as? JsonObject)?.get("entries") as? JsonArray)?.size
        val draftsCount = if (probe.signal.draft && allDrafts != null) {
            allDrafts.count { raw ->
                val obj = raw as? JsonObject ?: return@count false
                val kind = (obj["kind"] as? JsonPrimitive)?.content
                val occurred = obj["occurred"] as? JsonObject
                val start = (occurred?.get("start") as? JsonPrimitive)?.content
                    ?.let { runCatching { Instant.parse(it) }.getOrNull() }
                val end = (occurred?.get("end") as? JsonPrimitive)?.content
                    ?.let { runCatching { Instant.parse(it) }.getOrNull() }
                kind == probe.signal.kind &&
                    start != null && end != null &&
                    !end.isBefore(windowStart) && !start.isAfter(report.readAt)
            }
        } else {
            null
        }
        probe.copy(
            persisted = entries,
            persistedDrafts = draftsCount,
            lastSyncedAt = provenance.lastSyncedAt(probe.signal),
        )
    }
    return report.copy(signals = signals)
}
