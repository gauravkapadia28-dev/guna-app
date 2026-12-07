package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.DetailState
import app.guna.tracker.entry.DetailViewModel
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.FOOD_KIND
import app.guna.tracker.entry.describeLogged
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.describePayload
import java.time.ZoneId

@Composable
fun DetailScreen(model: DetailViewModel, edit: (kind: String) -> Unit, howDidItSit: () -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    when (val current = state) {
        DetailState.Loading -> Message("Loading...")
        is DetailState.Failed -> Message(current.message)
        is DetailState.Ready ->
            Details(current, model::retract, howDidItSit) { edit(current.current.kind) }
    }
}

@Composable
private fun Details(
    state: DetailState.Ready,
    retract: () -> Unit,
    howDidItSit: () -> Unit,
    edit: () -> Unit,
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(state.label, style = MaterialTheme.typography.headlineSmall)
        if (state.current.retracted) Text("Retracted")
        Version(state.current, state.medicineNames, state.mealNames)
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (!state.current.retracted) {
            if (state.current.kind == FOOD_KIND) {
                Button(onClick = howDidItSit) { Text("How did it sit?") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.editable) Button(onClick = edit) { Text("Edit") }
                OutlinedButton(onClick = { confirming = true }) { Text("Retract") }
            }
        }
        Text(
            "History",
            Modifier.padding(top = 16.dp),
            style = MaterialTheme.typography.titleMedium,
        )
        state.versions.asReversed().forEach {
            HorizontalDivider()
            Text("Version ${it.version}" + if (it.retracted) " (retraction)" else "")
            Version(it, state.medicineNames, state.mealNames)
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    retract()
                }) {
                    Text("Retract")
                }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
            title = { Text("Retract this entry?") },
            text = { Text("It stops counting. Its history is kept.") },
        )
    }
}

@Composable
private fun Version(
    version: EntryVersion,
    medicineNames: Map<String, String>,
    mealNames: Map<String, String>,
) {
    Column {
        describePayload(version.payload, medicineNames, mealNames).forEach { Text(it) }
        Text("Happened: ${describeOccurred(version.occurred)}")
        Text("Logged: ${describeLogged(version.loggedAt, ZoneId.systemDefault())}")
    }
}
