package app.guna.tracker.practice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** On a walk: the practices it counts as. On a practice: the walk it was (ADR-016). */
@Composable
fun PracticeLinksSection(model: PracticeLinksViewModel, saved: () -> Unit, open: (String) -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    LaunchedEffect(state.saves) { if (state.saves > 0) saved() }
    val entry = state.entry ?: return

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        state.message?.let {
            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (state.practices.isNotEmpty()) {
            Title("Counts as a practice")
            state.practices.forEach { practice ->
                practice.existing?.let { log ->
                    Choice(practice.label) { open(log.entryId) }
                    Unlink("Unlink ${practice.label}", !state.busy) { model.unlink(log) }
                }
            }
        }
        if (state.choices.isNotEmpty()) {
            Title("Count as a practice")
            Text(
                "Marks it done that day. The walk stays one entry and counts once.",
                style = MaterialTheme.typography.bodySmall,
            )
            state.choices.forEach { choice ->
                val text = if (choice.existing != null) "${choice.label} · already marked done" else choice.label
                Choice(text, !state.busy) { model.countAs(choice) }
            }
        }
        if (EXERCISE_ENTRY in entry.payload) {
            Title("This practice was")
            state.exercise?.let { walk -> Choice(describeExercise(walk)) { open(walk.entryId) } }
            Unlink("Unlink this exercise", !state.busy) { model.unlink(entry) }
        }
        if (state.exercises.isNotEmpty()) {
            Title("Was it one of these?")
            Text("Or leave it separate. It counts either way.", style = MaterialTheme.typography.bodySmall)
            state.exercises.forEach { walk ->
                Choice(describeExercise(walk), !state.busy) { model.link(walk) }
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(text, style = MaterialTheme.typography.titleSmall)

@Composable
private fun Unlink(description: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
    ) { Text("Unlink") }
}

@Composable
private fun Choice(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(text, Modifier.fillMaxWidth())
    }
}
