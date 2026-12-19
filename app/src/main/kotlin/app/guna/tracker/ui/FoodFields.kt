package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.FoodLevel
import app.guna.tracker.entry.FoodVariation
import app.guna.tracker.entry.FormState
import app.guna.tracker.entry.FormViewModel
import app.guna.tracker.entry.KindSpec
import app.guna.tracker.entry.VARIATION_OPTIONS
import app.guna.tracker.entry.foodFields
import app.guna.tracker.entry.foodItemKeys
import app.guna.tracker.entry.foodVariationFor
import app.guna.tracker.entry.foodVariations
import app.guna.tracker.entry.humanise
import app.guna.tracker.entry.suggestions
import app.guna.tracker.entry.variationLines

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
        if (field.name == "items") {
            FoodItemsEditor(model, state)
        } else {
            Field(model, state, kind.id, field)
        }
    }
}

/** Items with per-dish pungency controls, whole-meal scope and a readable summary. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FoodItemsEditor(model: FormViewModel, state: FormState) {
    val input = state.input
    val items = input.list("items")
    val keys = foodItemKeys(input).takeIf { it.size == items.size } ?: (1..items.size).map { "K$it" }
    val error = state.engineErrors["items"] ?: state.check?.invalid?.get("items")
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Items *", style = MaterialTheme.typography.titleSmall)
        items.forEachIndexed { index, item ->
            val key = keys[index]
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                InputChip(
                    selected = false,
                    onClick = { model.removeFoodItem(index) },
                    label = { Text("$item  ×") },
                )
                VariationChips(
                    itemKey = key,
                    current = foodVariationFor(input, key),
                    onPick = { variation -> model.setFoodVariation(key, variation) },
                )
            }
        }
        if (items.map { it.trim().lowercase() }.distinct().size > 1) {
            Text("Whole meal", style = MaterialTheme.typography.titleSmall)
            VariationChips(
                itemKey = null,
                current = foodVariationFor(input, null),
                onPick = { variation -> model.setFoodVariation(null, variation) },
            )
        }
        val draft = input.texts["items"].orEmpty()
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = draft,
                onValueChange = { text -> model.change("items") { it.withText("items", text) } },
                modifier = Modifier.weight(1f),
                singleLine = true,
                isError = error != null,
                label = { Text("Add an item") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { model.addFoodItem(draft) }),
            )
            TextButton(enabled = draft.isNotBlank(), onClick = { model.addFoodItem(draft) }) {
                Text("Add")
            }
        }
        val lines = variationLines(items, keys, foodVariations(input))
        if (lines.isNotEmpty()) {
            Text("This time", style = MaterialTheme.typography.titleSmall)
            lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            suggestions(state.foodItems, items, draft).forEach { item ->
                SuggestionChip(onClick = { model.addFoodItem(item) }, label = { Text(item) })
            }
        }
    }
}

/** Five-option pungency row: tapping the selected option clears it back to unknown. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun VariationChips(
    itemKey: String?,
    current: FoodVariation?,
    onPick: (FoodVariation?) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        VARIATION_OPTIONS.forEach { (category, label) ->
            val on = current?.category == category
            FilterChip(
                selected = on,
                onClick = {
                    onPick(
                        when {
                            on -> null
                            category == "spicy" -> FoodVariation(itemKey, absolute = "spicy")
                            else -> FoodVariation(itemKey, comparison = category)
                        },
                    )
                },
                label = { Text(label) },
            )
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
