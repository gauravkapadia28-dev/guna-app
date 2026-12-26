package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.EFFECT_CHECK_KIND
import app.guna.tracker.entry.FOOD_AFTER_KIND
import app.guna.tracker.entry.FOOD_KIND
import app.guna.tracker.entry.FieldSpec
import app.guna.tracker.entry.FieldType
import app.guna.tracker.entry.FormState
import app.guna.tracker.entry.FormViewModel
import app.guna.tracker.entry.KindSpec
import app.guna.tracker.entry.MEDICINE_KIND
import app.guna.tracker.entry.bowelFieldHidden
import app.guna.tracker.entry.flag
import app.guna.tracker.entry.humanise
import app.guna.tracker.entry.substanceFields
import app.guna.tracker.entry.withBristol
import app.guna.tracker.entry.withFlag
import app.guna.tracker.entry.SLEEP_KIND
import app.guna.tracker.practice.EXERCISE_ENTRY
import app.guna.tracker.sleep.SLEEP_LINKS
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** The Bristol stool scale, types 1 to 7. */
private val bristolTypes = listOf(
    "Separate hard lumps",
    "Lumpy sausage",
    "Sausage with cracks",
    "Smooth soft sausage",
    "Soft blobs",
    "Mushy",
    "Watery",
)

/** The two ends of each craving slider: the negative end, then the positive one. */
private val cravingEnds = mapOf(
    "warm_cool" to ("Warm" to "Cool"),
    "heavy_light" to ("Heavy" to "Light"),
    "oily_dry" to ("Oily" to "Dry"),
    "still_moving" to ("Still" to "Moving"),
    "company_solitude" to ("Company" to "Solitude"),
)

/** The fields of one kind: hand-made layouts where a tap should do, the generic ones elsewhere. */
@Composable
fun KindFields(model: FormViewModel, state: FormState, kind: KindSpec) {
    if (kind.id == MEDICINE_KIND) {
        MedicineFields(model, state, kind)
        return
    }
    if (kind.id == FOOD_KIND) {
        FoodFields(model, state, kind)
        return
    }
    // The meal a `food_after` is about is set when the form is opened; show its name for context.
    if (kind.id == FOOD_AFTER_KIND) {
        state.mealLabel?.let { label ->
            Text("Meal: $label", style = MaterialTheme.typography.titleSmall)
        }
        kind.fields.filter { it.name != "meal" }.forEach { Field(model, state, kind.id, it) }
        return
    }
    if (kind.id == EFFECT_CHECK_KIND) {
        EffectCheckFields(model, state)
        return
    }
    if (kind.id == "substance") {
        SubstanceFields(model, state, kind)
        return
    }
    if (kind.id == "body_signs") {
        Text("0 none, 3 strong", style = MaterialTheme.typography.bodySmall)
    }
    val attempt = kind.id == "bowel" && state.input.flag("attempt")
    val (flags, others) = kind.fields
        .filterNot { bowelFieldHidden(kind.id, it.name, state.input) }
        // Set and shown on the detail screen (ADR-015, ADR-016); an edit here carries them along.
        .filterNot { kind.id == SLEEP_KIND && it.name in SLEEP_LINKS }
        .filterNot { it.name == EXERCISE_ENTRY }
        .partition { it.type == FieldType.BOOL }
    if (attempt) {
        Text("Nothing passed, so there is no form to pick.", style = MaterialTheme.typography.bodySmall)
    }
    others.forEach { field ->
        when {
            kind.id == "bowel" && field.name == "bristol" -> BristolTiles(model, state)
            kind.id == "body_signs" && field.segmented && field.min == 0.0 ->
                CompactScale(model, state, field)
            kind.id == "cravings" && field.name in cravingEnds -> BipolarSlider(model, state, field)
            else -> Field(model, state, kind.id, field)
        }
    }
    if (flags.isNotEmpty()) Flags(model, state, flags)
}

@Composable
private fun BristolTiles(model: FormViewModel, state: FormState) {
    val selected = (state.input.values["bristol"] as? JsonPrimitive)?.intOrNull
    Column {
        BristolList(selected) { picked ->
            model.change("bristol") {
                it.withBristol(picked)
            }
        }
        state.engineErrors["bristol"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

/** The seven types, one chip each; [pick] gets null when the chosen one is tapped again. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BristolList(selected: Int?, pick: (Int?) -> Unit) {
    Column {
        Text("Bristol type", style = MaterialTheme.typography.titleSmall)
        bristolTypes.forEachIndexed { index, words ->
            val type = index + 1
            FilterChip(
                selected = selected == type,
                onClick = { pick(if (selected == type) null else type) },
                label = { Text("$type   $words") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            )
        }
    }
}

/** One row of a grid: the name, then a segment for each value. */
@Composable
private fun CompactScale(model: FormViewModel, state: FormState, field: FieldSpec) {
    val name = field.name
    val options = (field.min!!.toInt()..field.max!!.toInt()).toList()
    val selected = (state.input.values[name] as? JsonPrimitive)?.intOrNull
    Column {
        CompactScaleRow(humanise(name), options, selected) { picked ->
            model.change(name) {
                it.withValue(name, picked?.let { value -> JsonPrimitive(value) })
            }
        }
        state.engineErrors[name]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun CompactScaleRow(label: String, options: List<Int>, selected: Int?, pick: (Int?) -> Unit) {
    // The name's column grows with the font, so a word isn't broken in the middle.
    val labelWidth = 96.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(labelWidth), style = MaterialTheme.typography.titleSmall)
        ScaleButtons(options, selected, Modifier.weight(1f), pick)
    }
}

/** A slider between two words. It counts only once touched; Clear takes it out again. */
@Composable
private fun BipolarSlider(model: FormViewModel, state: FormState, field: FieldSpec) {
    val name = field.name
    val (low, high) = cravingEnds.getValue(name)
    val min = field.min?.toFloat() ?: -2f
    val max = field.max?.toFloat() ?: 2f
    val value = (state.input.values[name] as? JsonPrimitive)?.intOrNull
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(low, style = MaterialTheme.typography.titleSmall)
            Text(value?.toString() ?: "not set", style = MaterialTheme.typography.bodySmall)
            Text(high, style = MaterialTheme.typography.titleSmall)
        }
        Slider(
            value = value?.toFloat() ?: 0f,
            onValueChange = { moved ->
                model.change(name) { it.withValue(name, JsonPrimitive(moved.roundToInt())) }
            },
            // A tap on the middle of an unset slider moves nothing, but still means 0.
            onValueChangeFinished = {
                model.change(name) {
                    if (name in it.values) it else it.withValue(name, JsonPrimitive(0))
                }
            },
            valueRange = min..max,
            steps = (max - min).toInt() - 1,
        )
        if (value != null) {
            TextButton(onClick = { model.change(name) { it.withValue(name, null) } }) {
                Text("Clear")
            }
        }
        state.engineErrors[name]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

/** Yes-only flags side by side; an unpicked flag is left out of the entry. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun Flags(model: FormViewModel, state: FormState, flags: List<FieldSpec>) {
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            flags.forEach { field ->
                val name = field.name
                val on = (state.input.values[name] as? JsonPrimitive)?.booleanOrNull == true
                FilterChip(
                    selected = on,
                    onClick = {
                        model.change(name) {
                            it.withFlag(name, !on)
                        }
                    },
                    label = { Text(humanise(name)) },
                )
            }
        }
        flags.mapNotNull { state.engineErrors[it.name] }.forEach {
            Text(it, color = MaterialTheme.colorScheme.error)
        }
    }
}

/** Pick a medicine of the pack; amount and unit arrive filled in from its first dose. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun MedicineFields(model: FormViewModel, state: FormState, kind: KindSpec) {
    val picked = state.input.texts["medicine_id"].orEmpty()
    state.medicinesError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (state.medicines.isEmpty() && state.original == null) {
        if (state.medicinesError == null) {
            Text("Logging a medicine needs your personal pack. It has no medicines on this phone yet.")
        }
        return
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        state.medicines.forEach { medicine ->
            FilterChip(
                selected = picked == medicine.id,
                onClick = { model.pickMedicine(medicine) },
                label = { Text(medicine.name) },
            )
        }
    }
    if (picked.isNotEmpty() && state.medicines.none { it.id == picked }) Text("Medicine: $picked")
    state.engineErrors["medicine_id"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    val fields = kind.fields.associateBy { it.name }
    val notTaken = (state.input.values["taken"] as? JsonPrimitive)?.booleanOrNull == false
    FilterChip(
        selected = notTaken,
        onClick = { model.setNotTaken(!notTaken) },
        label = { Text("Not taken") },
    )
    // A skipped dose records why, not an amount; the engine reads taken=false as a logged zero.
    val shown = if (notTaken) {
        listOfNotNull(fields["skip_reason"])
    } else {
        listOfNotNull(fields["amount"], fields["unit"])
    }
    shown.forEach { Field(model, state, kind.id, it) }
}

/** The substance form: only the fields of the picked substance. */
@Composable
private fun SubstanceFields(model: FormViewModel, state: FormState, kind: KindSpec) {
    substanceFields(kind, state.input).forEach { Field(model, state, kind.id, it) }
}
