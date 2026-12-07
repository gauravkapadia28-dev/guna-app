package app.guna.tracker.phone

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import app.guna.tracker.GunaApp
import kotlinx.coroutines.launch

private val SIGNALS = listOf(
    "Screen on and off" to "Shows when your day starts and ends. Needs usage access.",
    "App use" to "Minutes per kind of app, never app names. Needs usage access.",
    "Media" to "Minutes of audio and video. Needs usage access.",
    "Air pressure" to "Weather changes, from the barometer. Needs no permission.",
    "Calendar" to "How many events and busy minutes, never titles. Needs calendar access.",
    "Calls" to "How many calls and minutes, never numbers or names. Needs call-log access.",
)

/** What each phone signal is for, and the buttons that switch its access on. */
@Composable
fun PhoneSignalsScreen() {
    val context = LocalContext.current
    val app = context.applicationContext as GunaApp
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }

    fun readNow() {
        scope.launch {
            message = "Reading..."
            val statuses = app.collect()
            message = statuses?.let { all ->
                PhoneSignal.entries.joinToString("\n") {
                    "${it.kind.replace('_', ' ')}: ${all[it.kind]?.replace('_', ' ')}"
                }
            } ?: "Could not read the phone signals."
        }
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { readNow() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Phone signals", style = MaterialTheme.typography.titleLarge)
        Text(
            "Everything stays on this phone. Each one is optional: without it you can still " +
                "log by hand.",
        )
        SIGNALS.forEach { (label, why) ->
            Column {
                Text(label, style = MaterialTheme.typography.titleMedium)
                Text(why)
            }
        }
        Button(onClick = {
            try {
                context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (e: ActivityNotFoundException) {
                message = "Open Settings and search for usage access."
            }
        }) { Text("Open usage access settings") }
        Button(onClick = { launcher.launch(arrayOf(Manifest.permission.READ_CALENDAR)) }) {
            Text("Allow calendar")
        }
        Button(onClick = { launcher.launch(arrayOf(Manifest.permission.READ_CALL_LOG)) }) {
            Text("Allow call log")
        }
        OutlinedButton(onClick = ::readNow) { Text("Read now") }
        Text(message)
    }
}
