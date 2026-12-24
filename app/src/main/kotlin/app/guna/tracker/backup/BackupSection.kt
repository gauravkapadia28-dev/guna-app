package app.guna.tracker.backup

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val SHOWN = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")

private fun shown(at: Instant): String = SHOWN.format(at.atZone(ZoneId.systemDefault()))

/** What is newest in a backup. A meal without a time shows only its day, never a clock time. */
internal fun newestText(entry: Instant?, date: LocalDate?): String {
    val meal = date?.let { "Newest meal without a time: $it." }
    return listOfNotNull(entry?.let { "Newest entry: ${shown(it)}." }, meal)
        .joinToString(" ").ifEmpty { "No entries." }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackupSection(model: BackupViewModel, preferences: BackupPreferences) {
    val context = LocalContext.current.applicationContext
    val state by model.state.collectAsState()
    var folder by remember { mutableStateOf(preferences.folderUri) }
    var schedule by remember { mutableStateOf(preferences.schedule) }
    var problem by remember { mutableStateOf<String?>(null) }
    // Plain `remember`, so a passphrase never goes into saved instance state.
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var restorePassphrase by remember { mutableStateOf("") }
    var changing by remember { mutableStateOf(false) }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                preferences.folderUri = uri
                folder = uri
                problem = null
                model.refresh()
            } catch (e: SecurityException) {
                problem = "That folder can't be kept. Pick another one."
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Backup", style = MaterialTheme.typography.titleMedium)
        Text("Encrypted copies of everything in the app, kept in a folder on this phone.")
        state.message?.let { Text(it) }
        problem?.let { Text(it) }
        preferences.error?.let { Text("The last automatic backup failed: $it") }

        Button(
            enabled = !state.busy,
            onClick = {
                try {
                    pickFolder.launch(null)
                } catch (e: ActivityNotFoundException) {
                    problem = "This phone has no folder picker."
                }
            },
        ) { Text(if (folder == null) "Pick a backup folder" else "Change the folder") }

        if (!state.hasKey || changing) {
            PassphraseInput("Backup passphrase", first) { first = it }
            PassphraseInput("Backup passphrase again", second) { second = it }
            Button(
                enabled = !state.busy,
                onClick = {
                    if (model.setPassphrase(first, second)) {
                        first = ""
                        second = ""
                        changing = false
                    }
                },
            ) { Text("Set backup passphrase") }
        } else {
            TextButton(enabled = !state.busy, onClick = { changing = true }) {
                Text("Change the passphrase (older backups keep the old one)")
            }
        }

        Button(
            enabled = !state.busy && folder != null && state.hasKey,
            onClick = model::backUpNow,
        ) { Text("Back up now") }

        Text("Automatic backups", style = MaterialTheme.typography.titleSmall)
        Text(
            "Runs silently in the background (no network, battery not low). Uses the same folder and keeps the newest $KEEP_NEWEST.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BackupSchedule.entries.forEach { option ->
                FilterChip(
                    selected = schedule == option,
                    onClick = {
                        schedule = option
                        preferences.schedule = option
                        scheduleBackup(context, option)
                    },
                    label = { Text(option.label) },
                )
            }
        }

        val preview = state.preview
        val asking = state.asking
        if (preview != null) {
            Text("Restore from backup", style = MaterialTheme.typography.titleSmall)
            Text(
                "It holds ${preview.entries} entries, ${preview.drafts} drafts and " +
                    "${preview.signals} sensed records. " +
                    newestText(preview.newestEntry, preview.newestDate),
            )
            Text("Restoring replaces what is in the app now. The current data is backed up first.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !state.busy, onClick = model::restore) { Text("Replace") }
                TextButton(enabled = !state.busy, onClick = model::cancelRestore) { Text("Cancel") }
            }
        } else if (asking != null) {
            PassphraseInput("Passphrase of that backup", restorePassphrase) { restorePassphrase = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !state.busy && restorePassphrase.isNotEmpty(),
                    onClick = {
                        model.open(asking, restorePassphrase)
                        restorePassphrase = ""
                    },
                ) { Text("Open") }
                TextButton(enabled = !state.busy, onClick = model::cancelRestore) { Text("Cancel") }
            }
        } else if (state.files.isNotEmpty()) {
            Text("Restore from backup", style = MaterialTheme.typography.titleSmall)
            Text("The newest $KEEP_NEWEST are kept, plus those you mark.")
            state.files.forEach { file ->
                Text(shown(file.taken) + if (file.kept) " (kept)" else "")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !state.busy, onClick = { model.open(file.name) }) {
                        Text("Restore")
                    }
                    TextButton(enabled = !state.busy, onClick = { model.setKept(file.name, !file.kept) }) {
                        Text(if (file.kept) "Stop keeping" else "Keep")
                    }
                }
            }
        }
    }
}

@Composable
private fun PassphraseInput(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = change,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
}
