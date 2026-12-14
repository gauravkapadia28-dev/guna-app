package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.FormState
import app.guna.tracker.entry.FormViewModel
import app.guna.tracker.entry.RATING_WORDS
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The add list's first step for an effect check: the exposures of the last 24 hours, newest
 * first. Nothing is stored by a tap; the form and its Save come next (ADR-010 §1).
 */
@Composable
fun ExposurePicker(model: FormViewModel, state: FormState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("What are you rating? (last 24 hours)", style = MaterialTheme.typography.titleSmall)
        state.exposuresError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (state.exposures.isEmpty() && state.exposuresError == null) {
            Text("Nothing to rate: no substance, measure, food, exercise or dose in the last 24 hours.")
        }
        state.exposures.forEach { choice ->
            Card(onClick = { model.pickExposure(choice) }, modifier = Modifier.fillMaxWidth()) {
                Text(choice.label, Modifier.padding(12.dp))
            }
        }
    }
}

/** Mind and Body as four chips each, and "Wearing off"; every one is optional. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun EffectCheckFields(model: FormViewModel, state: FormState) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                state.exposureName?.let { "Rating: $it" } ?: "Rating an earlier entry",
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
            )
            if (state.original == null) {
                TextButton(onClick = model::changeExposure) { Text("Change") }
            }
        }
        listOf("mind" to "Mind", "body" to "Body").forEach { (name, title) ->
            val selected = (state.input.values[name] as? JsonPrimitive)?.intOrNull
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RATING_WORDS.forEachIndexed { value, words ->
                        FilterChip(
                            selected = selected == value,
                            // Tapping the chosen chip again leaves the rating unknown.
                            onClick = {
                                model.change(name) {
                                    it.withValue(name, if (selected == value) null else JsonPrimitive(value))
                                }
                            },
                            label = { Text(words) },
                        )
                    }
                }
                state.engineErrors[name]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
        val wearingOff = (state.input.values["wearing_off"] as? JsonPrimitive)?.booleanOrNull == true
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Wearing off", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Switch(
                checked = wearingOff,
                onCheckedChange = { on ->
                    model.change("wearing_off") {
                        it.withValue("wearing_off", if (on) JsonPrimitive(true) else null)
                    }
                },
            )
        }
        state.engineErrors["exposure"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (state.needsRating) Text("Set Mind or Body to save", style = MaterialTheme.typography.bodySmall)
    }
}
