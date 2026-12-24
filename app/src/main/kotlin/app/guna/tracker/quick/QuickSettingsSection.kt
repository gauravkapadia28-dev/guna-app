package app.guna.tracker.quick

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Settings for the one quiet notification; off until he turns it on. */
@Composable
fun QuickSettingsSection(model: QuickMarksViewModel) {
    val state by model.state.collectAsState()
    val blocked by model.blocked.collectAsState()
    val message by model.message.collectAsState()
    val context = LocalContext.current
    var confirmLocked by rememberSaveable { mutableStateOf(false) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.enable() else model.permissionDenied()
    }
    LaunchedEffect(Unit) { model.checkBlocked() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Quick recording", style = MaterialTheme.typography.titleMedium)
        Text(
            "One quiet notification that keeps a time. It never reminds you. Anyone holding the " +
                "phone may see it and, if you allow it, press Mark. Only a time is kept. Kept times " +
                "are not in backups or exports until you make them entries.",
            style = MaterialTheme.typography.bodySmall,
        )
        SwitchRow("Show the notification", state.enabled) { on ->
            if (!on) {
                model.disable()
            } else if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                askPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                model.enable()
            }
        }
        if (blocked) {
            Text("Android is blocking this notification. Allow it in the app's notification settings.")
            OutlinedButton(
                onClick = {
                    try {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                        )
                    } catch (e: ActivityNotFoundException) {
                        // No such screen on this phone; the words above still say what to do.
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Notification settings") }
        }
        SwitchRow("Allow marking while locked", state.allowLocked) { on ->
            if (on) confirmLocked = true else model.setAllowLocked(false)
        }
        Text(
            "Lets Mark and Undo work without unlocking, for anyone holding the phone.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (state.enabled && state.paused) {
            Text("You dismissed the notification.")
            OutlinedButton(onClick = model::showAgain, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Show again")
            }
        }
        if (state.trial) {
            OutlinedButton(onClick = model::endTrial, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("End the trial and delete test marks")
            }
        } else if (state.enabled) {
            OutlinedButton(onClick = model::startTrial, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Try it with test marks")
            }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }

    if (confirmLocked) {
        AlertDialog(
            onDismissRequest = { confirmLocked = false },
            title = { Text("Allow marking while locked?") },
            text = { Text("Anyone holding the phone could keep or undo a time without unlocking it.") },
            confirmButton = {
                TextButton(onClick = { model.setAllowLocked(true); confirmLocked = false }) { Text("Allow") }
            },
            dismissButton = { TextButton(onClick = { confirmLocked = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}
