package app.guna.tracker.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.habits.habitCountText
import app.guna.tracker.ui.Screen

private val REVIEW_STEPS = listOf("Noticing", "Understanding", "Next week")

/** Pull-only weekly self-review (`I16`): zero notifications, zero pop-ups (hard rule 3). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WeeklyReviewScreen(model: WeeklyReviewViewModel, open: (Screen) -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Weekly review", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Open whenever you like — no reminders or scores.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            REVIEW_STEPS.forEachIndexed { idx, label ->
                FilterChip(
                    selected = state.step == idx,
                    onClick = { model.setStep(idx) },
                    label = { Text(label) },
                )
            }
        }

        if (state.loading) {
            Text("Loading last 7 days...")
            return@Column
        }

        when (state.step) {
            0 -> Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Noticing (last 7 days)", style = MaterialTheme.typography.titleMedium)
                    Text("${state.loggedDays} of 7 days with entries (${state.totalEntries} total entries)")
                    Text("Rolling 28-day rate: ${state.observedDays28} of 28 days with entries")
                    Text("${state.unloggedDays} day(s) unlogged (kept as unknown, not failure)")
                    Text("${state.skippedCount} skipped habit item(s)")
                    state.sleepTimingNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (state.draftCount > 0) {
                        Text("${state.draftCount} draft(s) waiting if you want to review them.")
                        OutlinedButton(onClick = { open(Screen.Drafts) }) { Text("Open drafts") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { model.setStep(1) }) { Text("Next") }
                    }
                }
            }
            1 -> Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Understanding", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Compare felt notes beside your rolling trends or test one question at a time.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.activeComparisons > 0) {
                        Text("${state.activeComparisons} active comparison(s) running.")
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { open(Screen.Pulse) }) { Text("Pulse baselines") }
                        OutlinedButton(onClick = { open(Screen.Patterns) }) { Text("Patterns") }
                        OutlinedButton(onClick = { open(Screen.HypothesisLab) }) { Text("Hypothesis Lab") }
                        OutlinedButton(onClick = { open(Screen.Comparisons) }) { Text("Comparisons") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { model.setStep(0) }) { Text("Back") }
                        Button(onClick = { model.setStep(2) }) { Text("Next") }
                    }
                }
            }
            else -> Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Next week", style = MaterialTheme.typography.titleMedium)
                    if (state.habits.isNotEmpty()) {
                        state.habits.forEach { habit ->
                            Text(
                                "${habit.label}: ${habitCountText(habit)}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    OutlinedButton(onClick = { open(Screen.Habits) }) { Text("Keep, adjust, or archive habits") }
                    OutlinedTextField(
                        value = state.noteText,
                        onValueChange = model::setNoteText,
                        label = { Text("Optional one-line note") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    state.error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (state.noteSaved) {
                        Text(
                            "Note saved.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { model.setStep(1) }) { Text("Back") }
                        Button(
                            onClick = model::saveReflectionNote,
                            enabled = state.noteText.isNotBlank() && !state.savingNote,
                        ) { Text(if (state.savingNote) "Saving..." else "Save note") }
                    }
                }
            }
        }
    }
}
