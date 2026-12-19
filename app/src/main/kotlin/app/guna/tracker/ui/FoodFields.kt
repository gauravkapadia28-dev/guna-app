package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.FoodLevel
import app.guna.tracker.entry.FormState
import app.guna.tracker.entry.FormViewModel
import app.guna.tracker.entry.KindSpec
import app.guna.tracker.entry.foodFields
import app.guna.tracker.entry.humanise
import app.guna.tracker.entry.suggestions
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** The food form: a level switch, optional recent complete meals, then that level's fields. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun FoodFields(model: FormViewModel, state: FormState, kind: KindSpec) {
    FoodLevelSwitch(state.level, model::setLevel)
    if (state.original == null && state.recentMeals.isNotEmpty()) {
        Text("Recent meals (items & portion only)", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.recentMeals.forEach { meal ->
                val label = "${meal.items.joinToString(" + ")} · ${humanise(meal.portion).lowercase()}"
                SuggestionChip(
                    onClick = { model.applyMeal(meal) },
                    label = { Text(label) },
                )
            }
        }
    }
    foodFields(kind, state.level, state.input).forEach { field ->
        Field(model, state, kind.id, field)
        if (field.name == "items") {
            val picked = state.input.list("items")
            val typed = state.input.texts["items"].orEmpty()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                suggestions(state.foodItems, picked, typed).forEach { item ->
                    SuggestionChip(
                        onClick = {
                            val next = JsonArray((picked + item).map { JsonPrimitive(it) })
                            model.change("items") {
                                it.withValue("items", next).withText("items", "")
                            }
                        },
                        label = { Text(item) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FoodLevelSwitch(selected: FoodLevel, pick: (FoodLevel) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        FoodLevel.entries.forEachIndexed { index, level ->
            SegmentedButton(
                selected = selected == level,
                onClick = { pick(level) },
                shape = SegmentedButtonDefaults.itemShape(index, FoodLevel.entries.size),
                icon = {},
            ) {
                Text(humanise(level.name.lowercase()))
            }
        }
    }
}
