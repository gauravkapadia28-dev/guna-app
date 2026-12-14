package app.guna.tracker.sleep

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The "Wake bouts" settings: merge gap and margin (ADR-009 section 2). */
@Composable
fun WakeBoutSection(model: WakeBoutSettingsViewModel) {
    val state by model.state.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Wake bouts", style = MaterialTheme.typography.titleMedium)
        Stepper(
            "Merge gaps up to ${state.mergeMinutes} minutes",
            state.mergeMinutes in (MERGE_MIN + 1)..MERGE_MAX,
            state.mergeMinutes in MERGE_MIN until MERGE_MAX,
            { model.setMergeMinutes(state.mergeMinutes - 1) },
            { model.setMergeMinutes(state.mergeMinutes + 1) },
        )
        Stepper(
            "Add margin after waking: ${state.marginMinutes} minutes",
            state.marginMinutes in (MARGIN_MIN + 1)..MARGIN_MAX,
            state.marginMinutes in MARGIN_MIN until MARGIN_MAX,
            { model.setMarginMinutes(state.marginMinutes - 1) },
            { model.setMarginMinutes(state.marginMinutes + 1) },
        )
        Text(
            "Used when the phone's activity is read as short wakes in a sleep.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun Stepper(
    label: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    decrease: () -> Unit,
    increase: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f))
        OutlinedButton(onClick = decrease, enabled = canDecrease) { Text("-") }
        OutlinedButton(onClick = increase, enabled = canIncrease) { Text("+") }
    }
}
