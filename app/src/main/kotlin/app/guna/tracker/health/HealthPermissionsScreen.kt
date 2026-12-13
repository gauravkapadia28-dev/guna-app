package app.guna.tracker.health

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import app.guna.tracker.GunaApp
import kotlinx.coroutines.launch

/** What each Health Connect permission is for, and the button that asks for them. */
@Composable
fun HealthPermissionsScreen() {
    val context = LocalContext.current
    val app = context.applicationContext as GunaApp
    val available = remember { HealthConnectSource(context).available() }
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }

    fun readNow() {
        scope.launch {
            message = "Reading..."
            val statuses = app.collectHealth()
            val health = statuses?.entries?.joinToString("\n") { "${it.key.label}: ${it.value.replace('_', ' ')}" }
                ?: "Could not read Health Connect."
            message = health + "\n" + samsungLine(app.collectSkinTemp())
        }
    }

    val launcher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract(),
    ) { readNow() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Health Connect", style = MaterialTheme.typography.titleLarge)
        Text(
            "All read-only, and everything stays on this phone. Each permission is optional: " +
                "without it you can still log by hand.",
        )
        Signal.entries.forEach {
            Column {
                Text(it.label, style = MaterialTheme.typography.titleMedium)
                Text(it.why)
            }
        }
        Column {
            Text("Reading in the background", style = MaterialTheme.typography.titleMedium)
            Text("Picks up new records while the app is closed. Without it, they are read when you open the app.")
        }
        if (!available) Text("Health Connect is not available on this phone.")
        Button(onClick = { launcher.launch(COLLECTOR_PERMISSIONS) }, enabled = available) { Text("Allow access") }
        OutlinedButton(onClick = ::readNow, enabled = available) { Text("Read now") }
        Column {
            Text("Samsung Health", style = MaterialTheme.typography.titleMedium)
            Text(
                "Optional, read-only: skin temperature, which Samsung Health keeps to itself. It needs " +
                    "Samsung Health's developer mode with Data Read turned on.",
            )
        }
        OutlinedButton(
            onClick = {
                val activity = context.findActivity() ?: return@OutlinedButton
                scope.launch {
                    message = "Reading..."
                    message = samsungLine(app.allowSkinTemp(activity))
                }
            },
        ) { Text("Samsung Health skin temperature") }
        Text(message)
    }
}

private fun samsungLine(status: String) = "Samsung Health skin temperature: ${status.replace('_', ' ')}"

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
