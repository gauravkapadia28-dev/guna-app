package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.DayPart
import app.guna.tracker.entry.RecapRow
import app.guna.tracker.entry.RecapViewModel
import app.guna.tracker.entry.hasAmbiguousFoodSeparator
import app.guna.tracker.entry.humanise
import app.guna.tracker.entry.parseFoodItems
import java.time.LocalTime

/** A past day's meals, one card each, with sticky Save all above the keyboard (A2/A3-1). */
@Composable
fun RecapScreen(model: RecapViewModel, done: () -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(state.saved) { if (state.saved) done() }
    var pickDate by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().imePadding()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Recap meals", style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = { pickDate = true }) { Text(state.date.toString()) }
            state.rows.forEach { row ->
                key(row.id) {
                    Meal(
                        row = row,
                        portions = state.portions,
                        future = row.id in state.future,
                        duplicate = row.id in state.duplicates,
                        change = model::setRow,
                        remove = { model.removeRow(row.id) },
                    )
                }
            }
            TextButton(onClick = model::addRow) { Text("Add another") }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = model::save,
                enabled = state.canSave,
                modifier = Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 48.dp),
            ) {
                Text("Save all")
            }
        }
    }
    if (pickDate) {
        PickDate(state.date, { pickDate = false }, model::setDate)
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun Meal(
    row: RecapRow,
    portions: List<String>,
    future: Boolean,
    duplicate: Boolean,
    change: (RecapRow) -> Unit,
    remove: () -> Unit,
) {
    var pickTime by rememberSaveable { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val ambiguous = hasAmbiguousFoodSeparator(row.items)
            val parsedItems = parseFoodItems(row.items, keepAsOne = row.keepAsOne)
            OutlinedTextField(
                value = row.items,
                onValueChange = { change(row.copy(items = it)) },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 4,
                label = { Text("Items, separated by commas") },
            )
            if (ambiguous && parsedItems.isNotEmpty()) {
                val previewLabel = if (parsedItems.size > 1) {
                    "Will save ${parsedItems.size} items: ${parsedItems.joinToString(" · ")}"
                } else {
                    "Will save 1 item: ${parsedItems.single()}"
                }
                Text(
                    previewLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = row.keepAsOne,
                        onClick = { change(row.copy(keepAsOne = !row.keepAsOne)) },
                        label = { Text(if (row.keepAsOne) "Split items" else "Keep as one") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DayPart.entries.forEach { part ->
                    FilterChip(
                        selected = row.part == part,
                        onClick = { change(row.copy(part = part, time = null)) },
                        label = { Text(humanise(part.name.lowercase())) },
                    )
                }
                FilterChip(
                    selected = row.time != null,
                    onClick = { pickTime = true },
                    label = {
                        Text(row.time?.let { "Around %02d:%02d".format(it.hour, it.minute) } ?: "Time")
                    },
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                portions.forEach { portion ->
                    FilterChip(
                        selected = row.portion == portion,
                        onClick = { change(row.copy(portion = portion)) },
                        label = { Text(humanise(portion)) },
                    )
                }
            }
            if (duplicate) {
                Text(
                    "Possible duplicate: a meal with these items is already recorded on this day.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
            if (future) Text("That time is in the future", color = MaterialTheme.colorScheme.error)
            TextButton(onClick = remove) { Text("Remove") }
        }
    }
    if (pickTime) {
        PickTime(row.time ?: LocalTime.NOON, { pickTime = false }) {
            change(row.copy(time = it, part = null))
        }
    }
}
