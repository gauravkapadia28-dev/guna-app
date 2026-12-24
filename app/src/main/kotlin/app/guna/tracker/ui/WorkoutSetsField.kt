package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.LOAD_UNITS
import app.guna.tracker.entry.MAX_SETS
import app.guna.tracker.entry.SetRow
import app.guna.tracker.entry.addSet
import app.guna.tracker.entry.sameAgain
import app.guna.tracker.entry.setProblem

/** The sets of a workout: one button until used, then a block for each set. */
@Composable
internal fun WorkoutSetsField(rows: List<SetRow>, change: (List<SetRow>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (rows.isEmpty()) {
            OutlinedButton(onClick = { change(addSet(rows)) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Add sets")
            }
            return@Column
        }
        rows.forEachIndexed { index, row ->
            SetBlock(
                number = index + 1,
                row = row,
                edit = { next -> change(rows.mapIndexed { i, old -> if (i == index) next else old }) },
                remove = { change(rows.filterIndexed { i, _ -> i != index }) },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                enabled = rows.size < MAX_SETS,
                onClick = { change(addSet(rows)) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Add set")
            }
            OutlinedButton(
                enabled = rows.size < MAX_SETS,
                onClick = { change(sameAgain(rows)) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Same again")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun SetBlock(number: Int, row: SetRow, edit: (SetRow) -> Unit, remove: () -> Unit) {
    val problem = setProblem(row)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Set $number", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(
                onClick = remove,
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Remove set $number" },
            ) {
                Text("Remove")
            }
        }
        SetText("Movement", row.exercise, KeyboardType.Text) { edit(row.copy(exercise = it)) }
        SetText("Reps", row.reps, KeyboardType.Number) { edit(row.copy(reps = it)) }
        SetText("Load", row.load, KeyboardType.Decimal) { edit(row.copy(load = it)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LOAD_UNITS.forEach { unit ->
                FilterChip(
                    selected = row.unit == unit,
                    onClick = { edit(row.copy(unit = if (row.unit == unit) "" else unit)) },
                    label = { Text(unit) },
                    modifier = Modifier.heightIn(min = 48.dp)
                        .semantics { contentDescription = "Set $number load in $unit" },
                )
            }
        }
        SetText("Seconds", row.seconds, KeyboardType.Number) { edit(row.copy(seconds = it)) }
        SetText("Rest after, seconds", row.rest, KeyboardType.Number) { edit(row.copy(rest = it)) }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun SetText(label: String, value: String, keyboard: KeyboardType, change: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = change,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth(),
    )
}
