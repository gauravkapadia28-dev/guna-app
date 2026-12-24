package app.guna.tracker.settings

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Far above any real pack; it stops a wrongly picked file from filling memory. */
private const val MAX_PACK_BYTES = 5 * 1024 * 1024

// Many file managers don't label a .json file as JSON.
private val PACK_TYPES = arrayOf("application/json", "application/octet-stream", "text/plain")

@Composable
fun SettingsScreen(
    model: SettingsViewModel,
    onOpenMedicines: () -> Unit = {},
    sources: @Composable () -> Unit = {},
    backup: @Composable () -> Unit = {},
) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val state by model.state.collectAsState()
    // Plain `remember`, so a passphrase never goes into saved instance state.
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var noPicker by remember { mutableStateOf(false) }

    val pickPack = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importPack { readPack(resolver, uri) }
    }
    val pickTarget = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null) {
            model.cancelExport()
        } else {
            model.export(
                write = { write(resolver, uri, it) },
                discard = { discard(resolver, uri) },
            )
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.titleLarge)
        state.message?.let { Text(it) }
        if (noPicker) Text("This phone has no file picker.")

        sources()

        Text("Medicines", style = MaterialTheme.typography.titleMedium)
        Text("Add, change or stop the medicines in your profile.")
        Button(enabled = !state.busy, onClick = onOpenMedicines) { Text("Manage medicines") }

        Text("Personal pack", style = MaterialTheme.typography.titleMedium)
        Text("Reads the file you pick into the app. No copy of the file is kept.")
        Button(
            enabled = !state.busy,
            onClick = {
                try {
                    pickPack.launch(PACK_TYPES)
                } catch (e: ActivityNotFoundException) {
                    noPicker = true
                }
            },
        ) { Text("Import personal pack") }

        Text("Export", style = MaterialTheme.typography.titleMedium)
        Text(
            "Saves everything, encrypted, where you choose. The passphrase is not stored: " +
                "without it the file cannot be opened.",
        )
        PassphraseField("Passphrase", first) { first = it }
        PassphraseField("Passphrase again", second) { second = it }
        Button(
            enabled = !state.busy,
            onClick = {
                if (model.preparePassphrase(first, second)) {
                    first = ""
                    second = ""
                    try {
                        pickTarget.launch("guna-export-${LocalDate.now()}.gunaexp")
                    } catch (e: ActivityNotFoundException) {
                        model.cancelExport()
                        noPicker = true
                    }
                }
            },
        ) { Text("Export my data") }

        backup()
    }
}

@Composable
private fun PassphraseField(label: String, value: String, change: (String) -> Unit) {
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

private suspend fun readPack(resolver: ContentResolver, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
    val input = resolver.openInputStream(uri) ?: throw IOException("The file could not be opened")
    input.use {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = it.read(buffer)
            if (count < 0) break
            out.write(buffer, 0, count)
            if (out.size() > MAX_PACK_BYTES) throw IOException("The file is too large")
        }
        out.toByteArray()
    }
}

private suspend fun write(resolver: ContentResolver, uri: Uri, bytes: ByteArray) {
    withContext(Dispatchers.IO) {
        val output = resolver.openOutputStream(uri, "wt")
            ?: throw IOException("The file could not be opened")
        output.use { it.write(bytes) }
    }
}

private suspend fun discard(resolver: ContentResolver, uri: Uri) {
    withContext(Dispatchers.IO) { DocumentsContract.deleteDocument(resolver, uri) }
}
