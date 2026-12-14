package app.guna.tracker.comparison

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** His comparisons as cards: arms, unit, status and, for active ones, today's arm. */
@Composable
fun ComparisonsScreen(model: ComparisonsViewModel, open: (String) -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(model) { model.refresh() }
    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text("Comparisons", style = MaterialTheme.typography.titleLarge) }
        when (val current = state) {
            ComparisonsState.Loading -> item { Text("Loading...") }
            ComparisonsState.Empty -> item { Text(NO_COMPARISONS) }
            is ComparisonsState.Failed -> item { Text(current.message) }
            is ComparisonsState.Shown -> items(current.rows) { row -> ComparisonCard(row, open) }
        }
    }
}

@Composable
private fun ComparisonCard(row: ComparisonRow, open: (String) -> Unit) {
    Card(onClick = { open(row.id) }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.armsText)
            Text("${row.unitText} \u00b7 ${row.status}", style = MaterialTheme.typography.bodySmall)
            row.todayText?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/**
 * One comparison: the spec in plain words, the schedule and the result, with Stop and Add blocks
 * on an active one. It shows the engine's own message when an action is refused, and it never
 * notifies or reminds (hard rule 3).
 */
@Composable
fun ComparisonDetailScreen(model: ComparisonDetailViewModel) {
    val state by model.state.collectAsState()
    val message by model.message.collectAsState()
    LaunchedEffect(model) { model.refresh() }
    var confirmStop by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var chosen by remember { mutableFloatStateOf(1f) }

    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text("Comparison", style = MaterialTheme.typography.titleLarge) }
        when (val current = state) {
            ComparisonDetailState.Loading -> item { Text("Loading...") }
            is ComparisonDetailState.Failed -> item { Text(current.message) }
            is ComparisonDetailState.Shown -> {
                val detail = current.detail
                if (detail.specText.isNotEmpty()) item { Text(detail.specText) }
                if (detail.scheduleText.isNotEmpty()) {
                    item { Text(detail.scheduleText, style = MaterialTheme.typography.bodySmall) }
                }
                items(detail.plainWords) { line -> Text(line) }
                items(detail.outcomeLines) { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall)
                }
                detail.unknownText?.let {
                    item { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                if (detail.active) {
                    item {
                        Row {
                            TextButton(onClick = { confirmStop = true }) { Text("Stop") }
                            TextButton(onClick = { picking = true }) { Text("Add blocks") }
                        }
                    }
                }
            }
        }
        message?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Stop this comparison?") },
            text = { Text("The schedule stays as drawn; no further units are assigned.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmStop = false
                        model.stop()
                    },
                ) { Text("Stop") }
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }) { Text("Keep going") }
            },
        )
    }

    if (picking) {
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text("Add blocks") },
            text = {
                Column {
                    Text("${chosen.roundToInt()} block(s)")
                    Slider(
                        value = chosen,
                        onValueChange = { chosen = it },
                        valueRange = 1f..10f,
                        steps = 8,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        picking = false
                        model.extend(chosen.roundToInt())
                    },
                ) { Text("Add") }
            },
            dismissButton = {
                TextButton(onClick = { picking = false }) { Text("Cancel") }
            },
        )
    }
}