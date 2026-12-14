package app.guna.tracker.hunch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** The hunch form (ADR-010 section 4). The date schedules nothing: no reminder, ever. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HunchFormScreen(model: HunchFormViewModel, done: () -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(state.saved) { if (state.saved) done() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Hunch", style = MaterialTheme.typography.headlineSmall)
        Text("What do you expect? *", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HunchTarget.entries.forEach { target ->
                FilterChip(
                    selected = state.target == target,
                    onClick = { model.setTarget(target) },
                    label = { Text(target.label) },
                )
            }
        }
        state.fieldErrors["target"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        Text("How sure (0–100%)? *", style = MaterialTheme.typography.titleSmall)
        Text(state.confidence?.let { "$it%" } ?: "Not set")
        Slider(
            value = (state.confidence ?: 50).toFloat(),
            onValueChange = { model.setConfidence(it.roundToInt()) },
            valueRange = 0f..100f,
            steps = 100 / CONFIDENCE_STEP - 1,
        )
        state.fieldErrors["confidence"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        Text("Check by", style = MaterialTheme.typography.titleSmall)
        Text("${state.checkBy} (in ${state.checkByDays} days)")
        Slider(
            value = state.checkByDays.toFloat(),
            onValueChange = { model.setCheckByDays(it.roundToInt()) },
            valueRange = MIN_CHECK_DAYS.toFloat()..MAX_CHECK_DAYS.toFloat(),
            steps = MAX_CHECK_DAYS - MIN_CHECK_DAYS - 1,
        )
        Text(
            "Nothing reminds you on this date. You'll see the result when you open your hunches.",
            style = MaterialTheme.typography.bodySmall,
        )
        state.fieldErrors["check_by"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        Text("In your words", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = state.text,
            onValueChange = model::setText,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Optional") },
        )
        state.fieldErrors["text"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = model::save, enabled = state.canSave, modifier = Modifier.fillMaxWidth()) {
            Text("Save")
        }
    }
}

/** "Your hunches": each one's score, then how his Brier score compares, then calibration. */
@Composable
fun HunchResultsScreen(model: HunchResultsViewModel, open: (entryId: String) -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(model) { model.refresh() }
    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text("Your hunches", style = MaterialTheme.typography.titleLarge) }
        when (val current = state) {
            HunchResultsState.Loading -> item { Text("Loading...") }
            HunchResultsState.Empty -> item { Text("No hunches yet.") }
            is HunchResultsState.Failed -> item { Text(current.message) }
            is HunchResultsState.Shown -> {
                current.data.last10?.let { summary ->
                    item { SummaryBlock("Last 10 scored", summary) }
                }
                current.data.all?.let { summary ->
                    item { SummaryBlock("All scored", summary) }
                }
                if (current.data.calibration.isNotEmpty()) {
                    item { Text("Calibration", style = MaterialTheme.typography.titleMedium) }
                    items(current.data.calibration) { Text(bandLine(it)) }
                }
                item { Text("Hunches", style = MaterialTheme.typography.titleMedium) }
                items(current.data.hunches.sortedByDescending { it.checkBy ?: "" }) { row ->
                    Card(onClick = { open(row.entryId) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(rowTitle(row))
                            Text(scoreText(row), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryBlock(title: String, summary: ScoreSummary) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        summaryLines(summary).forEach { Text(it) }
    }
}
