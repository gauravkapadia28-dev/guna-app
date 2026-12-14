package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.FOOD_KIND
import app.guna.tracker.entry.FieldSpec
import app.guna.tracker.entry.FieldType
import app.guna.tracker.entry.FormState
import app.guna.tracker.entry.FormViewModel
import app.guna.tracker.entry.STAY_KIND
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.humanise
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Words for the two ends of a scale, for the layouts tuned by hand. */
private val scaleEnds: Map<Pair<String, String>, Pair<String, String>> = mapOf(
    ("mood_moment" to "mood") to ("Low" to "High"),
    ("mood_moment" to "energy") to ("Drained" to "Full"),
    ("mood_moment" to "anxiety") to ("None" to "Strong"),
    ("phase_rating" to "phase") to ("Deep low" to "Very high"),
    ("sleep" to "quality") to ("Poor" to "Good"),
    ("libido" to "level") to ("None" to "Very high"),
    ("body_signs" to "thermal") to ("Chilled" to "Hot"),
    ("food" to "hunger_before") to ("None" to "Very hungry"),
    ("food" to "liking") to ("Not at all" to "Loved it"),
)

/** Headings that say more than the field's name. */
private val fieldTitles: Map<Pair<String, String>, String> = mapOf(
    ("food" to "previous_digested") to "Previous meal digested?",
    ("food" to "processing") to "How it was made",
    ("food" to "ingredient_tags") to "What is in it",
    ("food" to "since_last_meal") to "Time since the last meal",
    ("food" to "place") to "Where",
    ("food" to "company") to "With whom",
    ("food_after" to "effects") to "How did it sit?",
    ("exercise" to "minutes") to "Minutes (optional)",
    ("laughing" to "context") to "Where",
    ("daylight" to "minutes_outdoors") to "Minutes outdoors (optional)",
    ("company" to "with") to "With whom",
    ("stay" to "company") to "With whom",
)

/** Option labels that say more than the value's id, by kind, field and value. */
private val optionLabels: Map<Triple<String, String, String>, String> = mapOf(
    Triple("laughing", "context", "conversation") to "In conversation",
    Triple("laughing", "context", "watching_reading") to "Watching or reading",
    Triple("laughing", "context", "alone_thinking") to "On my own",
    Triple("laughing", "context", "other") to "Other",
)

/** The label shown on an option chip: its own label, or the value's id made readable. */
internal fun optionLabel(kind: String, field: String, value: String): String =
    optionLabels[Triple(kind, field, value)] ?: humanise(value)

@Composable
fun FormScreen(model: FormViewModel, done: () -> Unit, recap: () -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(state.saved) { if (state.saved) done() }
    val kind = state.kind
    if (kind == null) {
        Message(state.loadError ?: "Loading...")
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(kind.label, style = MaterialTheme.typography.headlineSmall)
        if (kind.id == FOOD_KIND && state.original == null) {
            TextButton(onClick = recap) { Text("Recap a past meal or day") }
        }
        KindFields(model, state, kind)
        if (state.check?.tooFew == true) Text("Fill in at least ${kind.minFields}")
        WhenControl(
            choice = state.choice,
            reference = state.reference,
            unchanged = state.original?.let { describeOccurred(it.occurred) },
            error = state.whenError,
            interval = state.interval,
            dayRange = kind.id == STAY_KIND,
            onChange = model::setWhen,
        )
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = model::save, enabled = state.canSave, modifier = Modifier.fillMaxWidth()) {
            Text("Save")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun Field(model: FormViewModel, state: FormState, kind: String, field: FieldSpec) {
    val name = field.name
    val input = state.input
    val error = state.engineErrors[name] ?: state.check?.invalid?.get(name)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            (fieldTitles[kind to name] ?: humanise(name)) + if (field.required) " *" else "",
            style = MaterialTheme.typography.titleSmall,
        )
        field.help?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        when {
            field.segmented -> {
                val options = (field.min!!.toInt()..field.max!!.toInt()).toList()
                val selected = (input.values[name] as? JsonPrimitive)?.intOrNull
                ScaleButtons(options, selected) { picked ->
                    model.change(name) {
                        it.withValue(name, picked?.let { value -> JsonPrimitive(value) })
                    }
                }
                scaleEnds[kind to name]?.let { (low, high) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(low, style = MaterialTheme.typography.bodySmall)
                        Text(high, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            field.typed -> OutlinedTextField(
                value = input.texts[name].orEmpty(),
                onValueChange = { text -> model.change(name) { it.withText(name, text) } },
                modifier = Modifier.fillMaxWidth(),
                isError = error != null,
                minLines = if (kind == "note") 5 else 1,
                singleLine = kind != "note",
                keyboardOptions = if (field.type == FieldType.STRING) {
                    KeyboardOptions.Default
                } else {
                    KeyboardOptions(keyboardType = KeyboardType.Decimal)
                },
            )
            field.type == FieldType.ENUM || field.type == FieldType.ENUM_LIST -> {
                val many = field.type == FieldType.ENUM_LIST
                val picked = if (many) {
                    input.list(name)
                } else {
                    listOfNotNull((input.values[name] as? JsonPrimitive)?.content)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    field.values.forEach { option ->
                        val on = option in picked
                        FilterChip(
                            selected = on,
                            onClick = {
                                val value = if (many) {
                                    val next = if (on) picked - option else picked + option
                                    JsonArray(next.map { JsonPrimitive(it) })
                                } else if (on) {
                                    null
                                } else {
                                    JsonPrimitive(option)
                                }
                                model.change(name) { it.withValue(name, value) }
                            },
                            label = { Text(optionLabel(kind, name, option)) },
                        )
                    }
                }
            }
            field.type == FieldType.STRING_LIST -> {
                val items = input.list(name)
                val draft = input.texts[name].orEmpty()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items.forEachIndexed { index, item ->
                        InputChip(
                            selected = false,
                            onClick = {
                                val rest = items.filterIndexed { i, _ -> i != index }
                                model.change(name) {
                                    it.withValue(name, JsonArray(rest.map { text -> JsonPrimitive(text) }))
                                }
                            },
                            label = { Text("$item  ×") },
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { text -> model.change(name) { it.withText(name, text) } },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        isError = error != null,
                    )
                    TextButton(
                        enabled = draft.isNotBlank(),
                        onClick = {
                            val next = items + draft.trim()
                            model.change(name) {
                                it.withValue(name, JsonArray(next.map { text -> JsonPrimitive(text) }))
                                    .withText(name, "")
                            }
                        },
                    ) {
                        Text("Add")
                    }
                }
            }
            else -> Text("Not editable here")
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
