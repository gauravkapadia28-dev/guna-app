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
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import app.guna.tracker.entry.SLEEP_KIND
import app.guna.tracker.entry.SPAN_CONFIDENCE
import app.guna.tracker.entry.SPAN_KEY
import app.guna.tracker.entry.SPAN_TYPICAL
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.explicitAwakeningsOrNull
import app.guna.tracker.entry.formatBoutTime
import app.guna.tracker.entry.formatSleepSummaryLines
import app.guna.tracker.entry.humanise
import app.guna.tracker.entry.occurred
import app.guna.tracker.entry.parseBoutTime
import app.guna.tracker.entry.setRows
import app.guna.tracker.entry.sleepDurationSummary
import app.guna.tracker.entry.spanMode
import app.guna.tracker.entry.variationLines
import app.guna.tracker.entry.wakeBoutsCountDisagreement
import app.guna.tracker.entry.wakeBoutsOrNull
import app.guna.tracker.entry.withSetRows
import app.guna.tracker.sleep.Bout
import app.guna.tracker.sleep.fromName
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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
    ("stay" to "land") to "Land (leave empty if you're not sure)",
    ("bowel" to "bristol_2") to "A second form, if it changed",
    ("bowel" to "after") to "Afterwards you felt",
    ("exercise" to "intensity") to "Effort",
    ("exercise" to "distance_km") to "Distance in km (optional)",
    ("exercise" to "felt_after") to "Afterwards you felt",
    ("ac_fan" to "setting_c") to "Setting in °C",
    ("ac_fan" to "use") to "How it ran",
    ("ac_fan" to "felt") to "How it felt",
    ("company" to "wanted") to "What you wanted",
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
    Triple("substance", "strength_unit", "percent") to "%",
    Triple("substance", "strength_unit", "mg_each") to "mg each",
    Triple("substance", "strength_unit", "mg_per_ml") to "mg per ml",
    Triple("substance", "strength_unit", "mg_per_g") to "mg per g",
)

/** The label shown on an option chip: its own label, or the value's id made readable. */
internal fun optionLabel(kind: String, field: String, value: String): String =
    optionLabels[Triple(kind, field, value)] ?: humanise(value)

@Composable
fun FormScreen(
    model: FormViewModel,
    /** Called after a save, with the entry's day when that is an earlier one. */
    done: (LocalDate?) -> Unit,
    recap: () -> Unit,
    onOpenGuide: (String) -> Unit = {},
) {
    val state by model.state.collectAsState()
    LaunchedEffect(state.saved) { if (state.saved) done(model.savedEarlierDay()) }
    val kind = state.formKind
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
            if (state.conflict) {
                Surface(
                    tonalElevation = 2.dp,
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            state.error ?: "This sleep changed since you opened it. Your edits are kept below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        TextButton(onClick = model::reviewUpdatedRecord) {
                            Text("Review updated record")
                        }
                    }
                }
            }
            if (kind.id == SLEEP_KIND) {
                SleepWatchComparison(state)
            }
            KindFields(model, state, kind)
            // An effect check says what it still needs itself: Mind or Body.
            if (state.check?.tooFew == true && kind.id != EFFECT_CHECK_KIND) {
                Text("Fill in at least ${kind.minFields}")
            }
            WhenControl(
                choice = state.choice,
                reference = state.reference,
                unchanged = state.original?.let { describeOccurred(it.occurred, it.kind) },
                error = state.whenError,
                interval = state.interval,
                dayRange = state.dayRange,
                span = state.span,
                rolloverHour = state.rolloverHour,
                dateOnly = state.offersDateOnly,
                onChange = model::setWhen,
            )
            if (kind.id == SLEEP_KIND) {
                SleepDurationPreview(state)
            }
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
            if (!state.conflict) {
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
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
                    if (state.emptyNewMeal) {
                        Text(
                            "Fill in anything you know. The rest can stay blank.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (missingNames.isNotEmpty()) {
                        Text(
                            "Still needed: ${missingNames.joinToString()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        (state.sleepBoutError ?: state.whenError)?.let { msg ->
                            Text(
                                msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    if (state.isUnconfirmedSleepDraft) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OutlinedButton(
                                onClick = model::save,
                                enabled = state.canSave,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text(if (state.saving) "Saving..." else "Save draft changes")
                            }
                            Button(
                                onClick = model::confirmSleepDraft,
                                enabled = state.canConfirmSleepDraft,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text(if (state.saving) "Saving..." else "Confirm sleep")
                            }
                        }
                    } else {
                        Button(
                            onClick = model::save,
                            enabled = state.canSave,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            val label = when {
                                state.saving -> "Saving..."
                                kind.id == SLEEP_KIND && state.original != null -> "Save changes"
                                else -> "Save"
                            }
                            Text(label)
                        }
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
            field.type == FieldType.SET_LIST -> WorkoutSetsField(input.setRows(name)) { rows ->
                model.change(name) { it.withSetRows(name, rows) }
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
            kind == SLEEP_KIND && name == "wake_bouts" -> SleepWakeBoutsEditor(model, state)
            else -> Text("Not editable here")
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun SleepWatchComparison(state: FormState) {
    val watch = state.retainedWatchVersion ?: return
    val watchLines = formatSleepSummaryLines(sleepDurationSummary(watch.occurred, watch.payload))
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Watch record (retained)", style = MaterialTheme.typography.titleSmall)
            Text(describeOccurred(watch.occurred, SLEEP_KIND), style = MaterialTheme.typography.bodySmall)
            watchLines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (state.original?.confirmed == false) {
                Text(
                    "Not confirmed yet. Saving draft changes keeps this as a draft.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SleepDurationPreview(state: FormState) {
    val activeZone = runCatching { ZoneId.of(state.zoneId) }.getOrDefault(ZoneId.systemDefault())
    val previewOccurred = occurred(state.choice, activeZone, Instant.now()) ?: state.original?.occurred
        ?: return
    val payload = state.check?.payload ?: JsonObject(emptyMap())
    val lines = formatSleepSummaryLines(sleepDurationSummary(previewOccurred, payload))
    if (lines.isEmpty()) return
    Surface(
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Sleep duration preview", style = MaterialTheme.typography.titleSmall)
            lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text(
                "In-bed awake periods are separate from estimated sleep.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SleepWakeBoutsEditor(model: FormViewModel, state: FormState) {
    val activeZone = runCatching { ZoneId.of(state.zoneId) }.getOrDefault(ZoneId.systemDefault())
    val range = occurred(state.choice, activeZone, Instant.now()) ?: state.original?.occurred
    val bouts = wakeBoutsOrNull(state.input)
    val explicitCount = explicitAwakeningsOrNull(state.input)
    var newStart by remember { mutableStateOf("") }
    var newEnd by remember { mutableStateOf("") }
    var inputError by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "In-bed awake periods are tracked separately from asleep time.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when {
            bouts == null -> Text(
                "Awake periods: unknown (not recorded)",
                style = MaterialTheme.typography.bodySmall,
            )
            bouts.isEmpty() -> Text(
                "Awake periods: none confirmed",
                style = MaterialTheme.typography.bodySmall,
            )
            else -> bouts.forEachIndexed { index, bout ->
                WakeBoutRow(
                    index = index,
                    bout = bout,
                    sleepStart = range?.start ?: bout.start,
                    sleepEnd = range?.end ?: bout.end,
                    zone = activeZone,
                    onUpdate = { start, end -> model.updateWakeBout(index, start, end) },
                    onRemove = { model.removeWakeBout(index) },
                )
            }
        }
        wakeBoutsCountDisagreement(explicitCount, bouts)?.let { note ->
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        state.sleepBoutError?.let { blocker ->
            Text(
                blocker,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (range != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = newStart,
                    onValueChange = {
                        newStart = it
                        inputError = null
                    },
                    label = { Text("Awake start") },
                    placeholder = { Text("02:00") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = newEnd,
                    onValueChange = {
                        newEnd = it
                        inputError = null
                    },
                    label = { Text("Awake end") },
                    placeholder = { Text("02:45") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        val parsedStart = parseBoutTime(newStart, range.start, range.end, activeZone)
                        val parsedEnd = parseBoutTime(newEnd, range.start, range.end, activeZone)
                        when {
                            parsedStart == null || parsedEnd == null ->
                                inputError = "Enter times as HH:mm (or yyyy-MM-dd HH:mm)"
                            !parsedEnd.isAfter(parsedStart) ->
                                inputError = "Awake end must be after start"
                            else -> {
                                model.addWakeBout(parsedStart, parsedEnd)
                                newStart = ""
                                newEnd = ""
                                inputError = null
                            }
                        }
                    },
                ) {
                    Text("Add")
                }
            }
            inputError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        } else {
            Text(
                "Pick the sleep start and end times above before adding awake periods.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = model::setWakeBoutsEmptyConfirmed) {
                Text("Confirm no awake periods")
            }
            if (bouts != null) {
                TextButton(onClick = model::clearWakeBoutsToUnknown) {
                    Text("Clear to unknown")
                }
            }
        }
    }
}

@Composable
private fun WakeBoutRow(
    index: Int,
    bout: Bout,
    sleepStart: Instant,
    sleepEnd: Instant,
    zone: ZoneId,
    onUpdate: (Instant, Instant) -> Unit,
    onRemove: () -> Unit,
) {
    var startText by remember(index, bout.start) {
        mutableStateOf(formatBoutTime(bout.start, sleepStart, sleepEnd, zone))
    }
    var endText by remember(index, bout.end) {
        mutableStateOf(formatBoutTime(bout.end, sleepStart, sleepEnd, zone))
    }
    var rowError by remember(index, bout.start, bout.end) { mutableStateOf<String?>(null) }
    val unchanged = startText.trim() == formatBoutTime(bout.start, sleepStart, sleepEnd, zone) &&
        endText.trim() == formatBoutTime(bout.end, sleepStart, sleepEnd, zone)

    Surface(
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Awake period (${fromName(bout.from)})",
                style = MaterialTheme.typography.labelMedium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = startText,
                    onValueChange = {
                        startText = it
                        rowError = null
                    },
                    label = { Text("Start") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = endText,
                    onValueChange = {
                        endText = it
                        rowError = null
                    },
                    label = { Text("End") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            rowError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    enabled = !unchanged,
                    onClick = {
                        val parsedStart = parseBoutTime(startText, sleepStart, sleepEnd, zone)
                        val parsedEnd = parseBoutTime(endText, sleepStart, sleepEnd, zone)
                        when {
                            parsedStart == null || parsedEnd == null ->
                                rowError = "Enter times as HH:mm (or yyyy-MM-dd HH:mm)"
                            !parsedEnd.isAfter(parsedStart) ->
                                rowError = "End must be after start"
                            else -> onUpdate(parsedStart, parsedEnd)
                        }
                    },
                ) {
                    Text("Update")
                }
                TextButton(onClick = onRemove) {
                    Text("Remove")
                }
            }
        }
    }
}
