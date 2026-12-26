package app.guna.tracker.health

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.guna.tracker.GunaApp
import kotlinx.coroutines.launch

/** What each Health Connect permission is for, Sync toggle, status, and refused-twice recovery (`I13`). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HealthPermissionsScreen() {
    val context = LocalContext.current
    val app = context.applicationContext as GunaApp
    val display = app.displayPreferences
    val syncEnabled by display.hcSyncEnabled.collectAsState()
    val cancelledCount by display.hcCancelledCount.collectAsState()
    val priority by display.hcSourcePriority.collectAsState()
    val discoveredOrigins by display.hcDiscoveredOrigins.collectAsState()
    val source = remember { HealthConnectSource(context) }
    val available = remember { source.available() }
    // Feature support is checked before requesting anything (W3-3).
    val supported = remember(available) {
        if (!available) emptySet()
        else Signal.entries.filter { runCatching { source.supported(it) }.getOrDefault(true) }.toSet()
    }
    val backgroundSupported = remember(available) {
        available && runCatching { source.backgroundSupported() }.getOrDefault(true)
    }
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    var granted by remember { mutableStateOf<Set<Signal>>(emptySet()) }
    var bgGranted by remember { mutableStateOf(false) }
    var pendingSignalRequest by remember { mutableStateOf<Signal?>(null) }
    var priorityDraft by remember(priority) { mutableStateOf(priority.joinToString("\n")) }

    suspend fun refreshGranted(): Set<Signal> {
        if (!available) return emptySet()
        bgGranted = runCatching { source.grantedBackgroundRead() }.getOrDefault(false)
        return runCatching { source.granted() }.getOrDefault(emptySet()).also { granted = it }
    }

    LaunchedEffect(available) { refreshGranted() }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, available) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch { refreshGranted() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun readNow() {
        scope.launch {
            if (!syncEnabled) {
                message = "Sync is paused."
                return@launch
            }
            message = "Reading..."
            refreshGranted()
            val statuses = app.collectHealth()
            message = statuses?.entries?.joinToString("\n") {
                "${it.key.label}: ${it.value.replace('_', ' ')}"
            } ?: "Could not read Health Connect."
        }
    }

    fun openManageAccess() {
        val hcIntent = Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)
        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        try {
            context.startActivity(hcIntent)
        } catch (e: ActivityNotFoundException) {
            runCatching { context.startActivity(fallback) }
        }
    }

    val launcher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract(),
    ) { result ->
        val requestedOne = pendingSignalRequest
        pendingSignalRequest = null
        scope.launch {
            val nowGranted = refreshGranted()
            if (result.isEmpty() && nowGranted.isEmpty()) {
                display.incrementHcCancelled()
                message = "Permission dialog dismissed. Nothing was read."
            } else {
                display.resetHcCancelled()
                if (result.isNotEmpty()) {
                    readNow()
                } else if (requestedOne != null) {
                    message = "${requestedOne.label}: permission not granted."
                }
            }
        }
    }

    val missing = Signal.entries.filter { it !in granted }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Health Connect", style = MaterialTheme.typography.titleLarge)
        Text(
            "All read-only, and everything stays on this phone. Each permission is optional: " +
                "without it you can still log by hand.",
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Sync Health Connect", style = MaterialTheme.typography.titleMedium)
            Switch(checked = syncEnabled, onCheckedChange = display::setHcSyncEnabled)
        }

        val warnBackground = backgroundSupported && !bgGranted
        if (available && (missing.isNotEmpty() || warnBackground)) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (granted.isEmpty()) "No Health Connect permissions granted" else "Insufficient access",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (missing.isNotEmpty()) {
                        Text(
                            "Not granted yet: ${missing.joinToString(", ") { it.label }}. " +
                                "Other signals continue to read normally.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (warnBackground) {
                        Text(
                            "Background read off: records sync when you open the app.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        if (available && cancelledCount >= 2 && granted.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Enable in Health Connect settings", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Android stops showing the permission prompt after two dismissals. " +
                            "Use Manage access to turn on the signals you want.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = ::openManageAccess) { Text("Manage access") }
                }
            }
        }

        Signal.entries.forEach { signal ->
            val ok = signal in granted
            val isSupported = signal in supported
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(signal.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text(
                        when {
                            !available -> "Unavailable"
                            !isSupported -> "Not supported on this Health Connect version"
                            ok -> "Granted"
                            else -> "Not granted"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (available && isSupported && !ok) {
                        OutlinedButton(
                            onClick = {
                                pendingSignalRequest = signal
                                launcher.launch(setOf(readPermission(signal)))
                            },
                            modifier = Modifier.padding(start = 8.dp),
                        ) { Text("Allow") }
                    }
                }
                Text(signal.why, style = MaterialTheme.typography.bodySmall)
            }
        }
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Reading in the background", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    when {
                        !available -> "Unavailable"
                        !backgroundSupported -> "Not supported on this Health Connect version"
                        bgGranted -> "Granted"
                        else -> "Background read off"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (available && backgroundSupported && !bgGranted) {
                    OutlinedButton(
                        onClick = {
                            pendingSignalRequest = null
                            launcher.launch(setOf(BACKGROUND_READ))
                        },
                        modifier = Modifier.padding(start = 8.dp),
                    ) { Text("Allow") }
                }
            }
            Text(
                "Picks up new records while the app is closed. Without it, they are read when you open the app.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        if (!available) Text("Health Connect is not available on this phone.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val nonSensitive = Signal.entries
                .filterNot { it == Signal.SEXUAL_ACTIVITY }
                .filter { it in supported }
                .map { readPermission(it) }
                .toSet()
            Button(
                onClick = {
                    pendingSignalRequest = null
                    launcher.launch(nonSensitive)
                },
                enabled = available,
            ) {
                Text("Allow core signals")
            }
            OutlinedButton(onClick = ::openManageAccess) { Text("Manage access") }
        }
        OutlinedButton(onClick = ::readNow, enabled = available && syncEnabled) { Text("Read now") }
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)

        Text("Source priority (optional)", style = MaterialTheme.typography.titleMedium)
        Text(
            "One package name per line, highest priority first, for overlapping steps, HRV, or SpO2 records. " +
                "Sleep sources are always kept side by side.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (discoveredOrigins.isNotEmpty()) {
            Text("Discovered sources (tap to promote to top priority)", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                discoveredOrigins.forEach { pkg ->
                    val currentList = priorityDraft.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    FilterChip(
                        selected = currentList.firstOrNull() == pkg,
                        onClick = {
                            val promoted = listOf(pkg) + currentList.filterNot { it == pkg }
                            priorityDraft = promoted.joinToString("\n")
                            display.setHcSourcePriority(promoted)
                            message = "Moved $pkg to top priority."
                        },
                        label = { Text(pkg) },
                    )
                }
            }
        }
        OutlinedTextField(
            value = priorityDraft,
            onValueChange = { priorityDraft = it },
            label = { Text("Package priority") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
        )
        OutlinedButton(
            onClick = {
                display.setHcSourcePriority(priorityDraft.lines())
                message = "Saved source priority."
            },
        ) { Text("Save priority") }
    }
}
