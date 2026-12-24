package app.guna.tracker.medicines

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.guna.tracker.engine.string
import kotlinx.serialization.json.JsonObject

/** Medicines: add, edit and stop. Stopping sets a last day; nothing is deleted. */
@Composable
fun MedicinesScreen(model: MedicinesViewModel) {
    val state by model.state.collectAsState()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Medicines", style = MaterialTheme.typography.titleLarge)
        Text(
            "Kept on this phone only. Stopping a medicine sets its last day; nothing is deleted, " +
                "and earlier versions are kept.",
        )
        state.message?.let { Text(it) }
        val form = state.form
        if (form == null) {
            Button(enabled = !state.busy, onClick = model::startAdd) { Text("Add medicine") }
            if (state.medicines.isEmpty()) Text("No medicines yet.")
            state.medicines.forEach { MedicineEntry(it, state, model) }
        } else {
            MedicineFormFields(form, state.busy, model)
        }
    }
}

@Composable
private fun MedicineEntry(record: JsonObject, state: MedicinesState, model: MedicinesViewModel) {
    val id = record.string("id") ?: return
    val ended = record.string("ended")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(record.string("name") ?: id, style = MaterialTheme.typography.titleMedium)
        Text(
            when {
                ended != null -> "Last day $ended"
                record.string("started") != null -> "In use from ${record.string("started")}"
                else -> "In use"
            },
        )
        if (state.stoppingId == id) {
            OutlinedTextField(
                value = state.lastDay,
                onValueChange = model::changeLastDay,
                label = { Text("Last day (YYYY-MM-DD)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !state.busy, onClick = model::confirmStop) { Text("Stop") }
                TextButton(onClick = model::cancelStop) { Text("Cancel") }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !state.busy, onClick = { model.startEdit(id) }) { Text("Edit") }
                if (ended == null) {
                    TextButton(enabled = !state.busy, onClick = { model.startStop(id) }) { Text("Stop") }
                }
            }
        }
    }
}

@Composable
private fun MedicineFormFields(form: MedicineForm, busy: Boolean, model: MedicinesViewModel) {
    Text(if (form.id == null) "New medicine" else "Edit medicine", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
        value = form.name,
        onValueChange = { text -> model.editForm { it.copy(name = text) } },
        label = { Text("Name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Text("Classes (choose at least one)")
    ChoiceChips(MEDICINE_CLASSES, { it in form.classes }) { choice ->
        model.editForm { f ->
            f.copy(classes = if (choice in f.classes) f.classes - choice else f.classes + choice)
        }
    }
    Text("Form (optional)")
    ChoiceChips(MEDICINE_FORMS, { it == form.form }) { choice ->
        model.editForm { f -> f.copy(form = if (f.form == choice) null else choice) }
    }
    Text("Usual dose (optional)")
    OutlinedTextField(
        value = form.amount,
        onValueChange = { text -> model.editForm { it.copy(amount = text) } },
        label = { Text("Amount") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = form.unit,
        onValueChange = { text -> model.editForm { it.copy(unit = text) } },
        label = { Text("Unit") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Text("Timing curve, minutes after a dose (all three, or none)")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CurveField("Onset", form.onset) { text -> model.editForm { it.copy(onset = text) } }
        CurveField("Peak", form.peak) { text -> model.editForm { it.copy(peak = text) } }
        CurveField("Duration", form.duration) { text -> model.editForm { it.copy(duration = text) } }
    }
    Text("Known effects (tap to choose; each needs a signal and a direction)")
    form.effects.forEachIndexed { index, row ->
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { model.changeEffect(index) { it.copy(signal = nextOf(EFFECT_SIGNALS, it.signal)) } }) {
                Text("Signal: ${row.signal ?: "not set"}")
            }
            TextButton(onClick = { model.changeEffect(index) { it.copy(direction = nextOf(EFFECT_DIRECTIONS, it.direction)) } }) {
                Text("Direction: ${row.direction ?: "not set"}")
            }
            TextButton(onClick = { model.changeEffect(index) { it.copy(size = nextOf(EFFECT_SIZES, it.size)) } }) {
                Text("Size: ${row.size ?: "none"}")
            }
            TextButton(onClick = { model.removeEffect(index) }) { Text("Remove") }
        }
    }
    TextButton(onClick = model::addEffect) { Text("Add effect") }
    OutlinedTextField(
        value = form.started,
        onValueChange = { text -> model.editForm { it.copy(started = text) } },
        label = { Text("Start date (YYYY-MM-DD, optional)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = form.ended,
        onValueChange = { text -> model.editForm { it.copy(ended = text) } },
        label = { Text("Last day (YYYY-MM-DD, optional)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = !busy, onClick = model::saveForm) { Text("Save") }
        TextButton(onClick = model::cancelForm) { Text("Cancel") }
    }
}

@Composable
private fun RowScope.CurveField(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = change,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.weight(1f),
    )
}

@Composable
private fun ChoiceChips(options: List<String>, selected: (String) -> Boolean, onPick: (String) -> Unit) {
    options.chunked(3).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { option ->
                FilterChip(
                    selected = selected(option),
                    onClick = { onPick(option) },
                    label = { Text(option) },
                )
            }
        }
    }
}
