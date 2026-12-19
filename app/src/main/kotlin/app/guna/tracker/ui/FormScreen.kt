package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.EFFECT_CHECK_KIND
import app.guna.tracker.entry.FOOD_KIND
import app.guna.tracker.entry.FieldSpec
import app.guna.tracker.entry.FieldType
import app.guna.tracker.entry.FormState
import app.guna.tracker.entry.FormViewModel
import app.guna.tracker.entry.SPAN_CONFIDENCE
import app.guna.tracker.entry.SPAN_KEY
import app.guna.tracker.entry.SPAN_TYPICAL
import app.guna.tracker.entry.spanMode
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.humanise
import app.guna.tracker.entry.variationLines
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
    Triple("mind", "racing_object", "about_something") to "About something",
    Triple("mind", "racing_object", "about_nothing") to "About nothing in particular",
    Triple("mind", "racing_object", "unsure") to "Not sure",
)

/** The label shown on an option chip: its own label, or the value's id made readable. */
internal fun optionLabel(kind: String, field: String, value: String): String =
    optionLabels[Triple(kind, field, value)] ?: humanise(value)

@Composable
fun FormScreen(
    model: FormViewModel,
    done: () -> Unit,
    recap: () -> Unit,
    onOpenGuide: (String) -> Unit = {},
) {
    val state by model.state.collectAsState()
    LaunchedEffect(state.saved) { if (state.saved) done() }
    val kind = state.kind
    if (kind == null) {
        Message(state.loadError ?: "Loading...")
        return
    }
    val scroll = rememberScrollState()
    val missingNames = state.check?.missing.orEmpty().map { field ->
        fieldTitles[kind.id to field] ?: humanise(field)
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        Column(
            Modifier.weight(1f).verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(kind.label, style = MaterialTheme.typography.headlineSmall)
            if (state.readOnlyUnsupported) {
                Text(
                    "This meal uses a newer variations format. It is shown read-only so nothing " +
                        "is lost; a newer app version can edit it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
            if (state.pendingDraft != null && state.original == null) {
                Surface(
                    tonalElevation = 1.dp,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (state.pendingDrafts.size > 1) {
                                "Unsaved draft found (${state.pendingDrafts.size})"
                            } else {
                                "Unsaved draft found"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = model::resumeDraft) { Text("Resume") }
                        TextButton(onClick = model::discardDraft) { Text("Discard") }
                    }
                }
            }
            state.draftMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (kind.id == FOOD_KIND && state.original == null) {
                TextButton(onClick = recap) { Text("Recap a past meal or day") }
                TextButton(onClick = { onOpenGuide("repeat_and_vary_one_dish") }) {
                    Text("How repeating & varying works")
                }
            }
            // A new effect check first picks the exposure to rate; nothing is stored until Save.
            if (state.picksExposure) {
                ExposurePicker(model, state)
                return@Column
            }
            KindFields(model, state, kind)
            // An effect check says what it still needs itself: Mind or Body.
            if (state.check?.tooFew == true && kind.id != EFFECT_CHECK_KIND) {
                Text("Fill in at least ${kind.minFields}")
            }
            WhenControl(
                choice = state.choice,
                reference = state.reference,
                unchanged = state.original?.let { describeOccurred(it.occurred) },
                error = state.whenError,
                interval = state.interval,
                dayRange = state.dayRange,
                span = state.span,
                rolloverHour = state.rolloverHour,
                onChange = model::setWhen,
            )
            listOf("occurred", "precision").firstNotNullOfOrNull { state.engineErrors[it] }
                ?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.original == null && state.defaultBackfilled) {
                val isBack = state.backfilledOverride ?: true
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = isBack,
                        onClick = { model.setBackfilledOverride(true) },
                        label = { Text("Backfilled") },
                    )
                    FilterChip(
                        selected = !isBack,
                        onClick = { model.setBackfilledOverride(false) },
                        label = { Text("Logged right away") },
                    )
                }
            }
            if (state.spanned != null) SpanFields(model, state)
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        if (!state.picksExposure) {
            Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (kind.id == FOOD_KIND) {
                        variationLines(state.check?.payload ?: JsonObject(emptyMap())).forEach { line ->
                            Text(line, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (missingNames.isNotEmpty()) {
                        Text(
                            "Still needed: ${missingNames.joinToString()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        state.whenError?.let { msg ->
                            Text(
                                msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    Button(
                        onClick = model::save,
                        enabled = state.canSave,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(if (state.saving) "Saving..." else "Save")
                    }
                }
            }
        }
    }
}

/**
 * A span's own fields (ADR-008 §2): for `typical`, about how much a day and days off; for
 * every mode, how sure. All optional; nothing reminds him to extend it (hard rule 3).
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun SpanFields(model: FormViewModel, state: FormState) {
    val kind = state.kind ?: return
    val input = state.spanInput
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (kind.spanMode == SPAN_TYPICAL) {
            kind.spanAmountField?.let { unit ->
                Text(
                    "About how much a day (${humanise(unit).lowercase()})",
                    style = MaterialTheme.typography.titleSmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SpanNumber("Low", input.low, state.spanErrors["low"], Modifier.weight(1f)) { text ->
                        model.changeSpan { it.copy(low = text) }
                    }
                    SpanNumber("High", input.high, state.spanErrors["high"], Modifier.weight(1f)) { text ->
                        model.changeSpan { it.copy(high = text) }
                    }
                }
            }
            Text("Days off (if you know)", style = MaterialTheme.typography.titleSmall)
            SpanNumber("Days", input.daysOff, state.spanErrors["days_off"], Modifier.fillMaxWidth()) { text ->
                model.changeSpan { it.copy(daysOff = text) }
            }
        }
        Text("How sure", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SPAN_CONFIDENCE.forEach { option ->
                val on = input.confidence == option
                FilterChip(
                    selected = on,
                    onClick = { model.changeSpan { it.copy(confidence = if (on) null else option) } },
                    label = { Text(humanise(option)) },
                )
            }
        }
        state.engineErrors[SPAN_KEY]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun SpanNumber(
    label: String,
    value: String,
    error: String?,
    modifier: Modifier,
    onChange: (String) -> Unit,
) {
    Column(modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label) },
            singleLine = true,
            isError = error != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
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
                val addItem = {
                    val trimmed = draft.trim()
                    if (trimmed.isNotEmpty()) {
                        model.change(name) {
                            it.withValue(
                                name,
                                JsonArray((items + trimmed).map { text -> JsonPrimitive(text) }),
                            ).withText(name, "")
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { text -> model.change(name) { it.withText(name, text) } },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        isError = error != null,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { addItem() }),
                    )
                    TextButton(
                        enabled = draft.isNotBlank(),
                        onClick = addItem,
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
