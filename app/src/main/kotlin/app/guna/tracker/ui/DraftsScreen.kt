package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import kotlinx.serialization.json.JsonObject
import app.guna.tracker.entry.DraftRow
import app.guna.tracker.entry.DraftsViewModel
import app.guna.tracker.entry.EXERCISE_EFFORTS
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.describePayload
import app.guna.tracker.entry.editText

@Composable
fun DraftsScreen(
    model: DraftsViewModel,
    edit: (kind: String, entryId: String) -> Unit,
    onOpenGuide: (String) -> Unit = {},
) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(Modifier.padding(top = 16.dp)) {
                Text("Drafts", style = MaterialTheme.typography.headlineSmall)
                Text("Detected, not yet counted.")
                TextButton(onClick = { onOpenGuide("merge_a_watch_draft") }) {
                    Text("How drafts and merging work")
                }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!state.loading && state.rows.isEmpty()) Text("No drafts.")
            }
        }
        items(state.rows, key = { it.entry.entryId }) { row -> Draft(row, model, edit) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Draft(row: DraftRow, model: DraftsViewModel, edit: (String, String) -> Unit) {
    val entry = row.entry
    var timing by rememberSaveable { mutableStateOf(false) }
    var start by rememberSaveable(entry.version) { mutableStateOf(editText(entry, entry.occurred.start)) }
    var end by rememberSaveable(entry.version) { mutableStateOf(editText(entry, entry.occurred.end)) }
    val asksEffort = entry.draftIncomplete && entry.kind == "exercise"
    var effort by rememberSaveable(entry.version) { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(row.label, style = MaterialTheme.typography.titleMedium)
            Text(describeOccurred(entry.occurred))
            val displayedPayload = if (asksEffort) JsonObject(entry.payload - "intensity") else entry.payload
            describePayload(displayedPayload).forEach { Text(it) }
            if (asksEffort) {
                if (entry.payload.containsKey("intensity")) {
                    Text(
                        "Effort: not confirmed yet (placeholder from an older import is ignored).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("Effort for this session (asked once)", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EXERCISE_EFFORTS.forEach { (value, label) ->
                        FilterChip(
                            selected = effort == value,
                            onClick = { effort = value },
                            label = { Text(label) },
                        )
                    }
                }
            }
            if (timing) {
                OutlinedTextField(start, { start = it }, label = { Text("Start") }, singleLine = true)
                OutlinedTextField(end, { end = it }, label = { Text("End") }, singleLine = true)
            }
            row.duplicates.forEach { duplicate ->
                Text("Possible duplicate of your entry at ${duplicate.description}")
                TextButton(onClick = { model.merge(entry.entryId, duplicate.entryId) }) {
                    Text("Merge into it")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !asksEffort || effort != null,
                    onClick = {
                        if (timing) {
                            model.confirm(entry, start, end, effort)
                        } else {
                            model.confirm(entry, effort = effort)
                        }
                    },
                ) { Text("Confirm") }
                TextButton(onClick = { model.dismiss(entry.entryId) }) { Text("Dismiss") }
            }
            Row {
                TextButton(onClick = { timing = !timing }) { Text("Change time") }
                TextButton(onClick = { edit(entry.kind, entry.entryId) }) { Text("Change details") }
            }
        }
    }
}
