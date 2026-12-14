package app.guna.tracker.comparison

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate

/** The form that sets up a randomised comparison (ADR-004 §2). It never reminds or notifies. */
@Composable
fun ComparisonSetupScreen(model: ComparisonSetupViewModel, started: (String) -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(state.startedId) { state.startedId?.let(started) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("New comparison", style = MaterialTheme.typography.headlineSmall)
        Text(COMPARISON_SETUP_EXPLANATION, style = MaterialTheme.typography.bodyMedium)
        if (state.loading) {
            Text("Loading...")
        } else {
            state.loadError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            ArmsSection(state, model::toggleArm)
            UnitSection(state, model::setUnit, model::setBlockDays)
            WashoutSection(state, model::setWashoutHours)
            OutcomesSection(state, model::setOutcomeRole, model::setOutcomeBetter)
            LengthSection(state, model::setTargetBlocks, model::setStart)
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = model::start, enabled = state.canStart) { Text("Start") }
        }
    }
}

@Composable
private fun ArmsSection(state: ComparisonSetupState, toggle: (String) -> Unit) {
    Text("Measures to compare", style = MaterialTheme.typography.titleMedium)
    state.fieldErrors["arms"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    state.groups.forEach { group ->
        Text(group.mechanism, style = MaterialTheme.typography.labelLarge)
        group.measures.forEach { measure ->
            Row(
                Modifier.fillMaxWidth().clickable(enabled = !measure.inAnotherComparison) {
                    toggle(measure.id)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = measure.id in state.arms,
                    onCheckedChange = null,
                    enabled = !measure.inAnotherComparison,
                )
                Text(
                    if (measure.inAnotherComparison) {
                        "${measure.english} (in another comparison)"
                    } else {
                        measure.english
                    },
                )
            }
        }
    }
}

@Composable
private fun UnitSection(
    state: ComparisonSetupState,
    setUnit: (String) -> Unit,
    setBlockDays: (Int) -> Unit,
) {
    Text("Unit", style = MaterialTheme.typography.titleMedium)
    state.fieldErrors["unit"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    ChoiceRow("Days", state.unitType == UNIT_DAY) { setUnit(UNIT_DAY) }
    ChoiceRow("Blocks", state.unitType == UNIT_BLOCK) { setUnit(UNIT_BLOCK) }
    if (state.unitType == UNIT_BLOCK) {
        OutlinedTextField(
            value = state.blockDays.toString(),
            onValueChange = { text -> text.toIntOrNull()?.let(setBlockDays) },
            label = { Text("Days per block (2–7)") },
            singleLine = true,
        )
    }
}

@Composable
private fun WashoutSection(state: ComparisonSetupState, setHours: (Int) -> Unit) {
    Text("Washout", style = MaterialTheme.typography.titleMedium)
    washoutSuggestion(state)?.let { Text(it) }
    washoutBasisText(state)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (state.armsUnlearned.isNotEmpty()) {
        Text(
            "Not learned yet: " + unlearnedNames(state).joinToString(", "),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    state.washoutError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    state.fieldErrors["washout_hours"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    OutlinedTextField(
        value = state.washoutHours.toString(),
        onValueChange = { text -> text.toIntOrNull()?.let(setHours) },
        label = { Text("Hours (0–72)") },
        singleLine = true,
    )
}

@Composable
private fun OutcomesSection(
    state: ComparisonSetupState,
    setRole: (OutcomeRow, String?) -> Unit,
    setBetter: (OutcomeRow, String) -> Unit,
) {
    Text("Outcomes", style = MaterialTheme.typography.titleMedium)
    Text("One primary, up to three secondary.", style = MaterialTheme.typography.bodySmall)
    state.outcomes.forEach { choice ->
        Text(choice.row.label, style = MaterialTheme.typography.labelLarge)
        ChoiceRow("Primary", choice.role == ROLE_PRIMARY) { setRole(choice.row, ROLE_PRIMARY) }
        ChoiceRow("Secondary", choice.role == ROLE_SECONDARY) {
            setRole(choice.row, ROLE_SECONDARY)
        }
        ChoiceRow("Not this one", choice.role == null) { setRole(choice.row, null) }
        if (choice.role != null && choice.row.better == null) {
            Text(
                "Which way is better for this comparison?",
                style = MaterialTheme.typography.bodySmall,
            )
            ChoiceRow("Higher", choice.better == BETTER_HIGHER) {
                setBetter(choice.row, BETTER_HIGHER)
            }
            ChoiceRow("Lower", choice.better == BETTER_LOWER) {
                setBetter(choice.row, BETTER_LOWER)
            }
        }
    }
    state.fieldErrors.entries.firstOrNull { it.key.startsWith("outcomes") }?.let {
        Text(it.value, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun LengthSection(
    state: ComparisonSetupState,
    setBlocks: (Int) -> Unit,
    setStart: (LocalDate) -> Unit,
) {
    Text("Length", style = MaterialTheme.typography.titleMedium)
    state.fieldErrors["target_blocks"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    OutlinedTextField(
        value = state.targetBlocks.toString(),
        onValueChange = { text -> text.toIntOrNull()?.let(setBlocks) },
        label = { Text("Target blocks (6–60)") },
        singleLine = true,
    )
    state.fieldErrors["start"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    OutlinedTextField(
        value = state.start?.toString().orEmpty(),
        onValueChange = { text ->
            runCatching { LocalDate.parse(text) }.getOrNull()?.let(setStart)
        },
        label = { Text("Start (YYYY-MM-DD)") },
        singleLine = true,
    )
    Text("Time zone: ${state.tz}", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label)
    }
}
