package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.FoodLevel
import app.guna.tracker.entry.FoodVariation
import app.guna.tracker.entry.FormState
import app.guna.tracker.entry.FormViewModel
import app.guna.tracker.entry.KindSpec
import app.guna.tracker.entry.VARIATION_ABSOLUTE_OPTIONS
import app.guna.tracker.entry.VARIATION_COMPARISON_OPTIONS
import app.guna.tracker.entry.foodFields
import app.guna.tracker.entry.foodItemKeys
import app.guna.tracker.entry.foodVariationFor
import app.guna.tracker.entry.hasAmbiguousFoodSeparator
import app.guna.tracker.entry.hasUnsupportedVariations
import app.guna.tracker.entry.humanise
import app.guna.tracker.entry.parseFoodItems
import app.guna.tracker.entry.suggestions

/**
 * The food form: level switch, optional recent meals, compact items list, portion directly
 * below items so required input stays above the fold, then collapsed whole-meal variation and
 * remaining level fields (de06204 #5).
 */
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
    val fields = foodFields(kind, state.level, state.input)
    val itemsField = fields.firstOrNull { it.name == "items" }
    val portionField = fields.firstOrNull { it.name == "portion" }
    if (itemsField != null) {
        FoodItemsList(model, state)
    }
    if (portionField != null) {
        Field(model, state, kind.id, portionField)
    }
    if (itemsField != null) {
        FoodAddAndWholeMeal(model, state)
    }
    fields.filterNot { it.name == "items" || it.name == "portion" }.forEach { field ->
        Field(model, state, kind.id, field)
    }
}

/**
 * Compact dish rows. Tapping a dish expands its spiciness controls, Duplicate serving, and Remove
 * (hidden on unselected rows to keep Portion visible above the fold). The single concise
 * exception summary renders once above Save in FormScreen (de06204 #5).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FoodItemsList(model: FormViewModel, state: FormState) {
    val input = state.input
    val items = input.list("items")
    val keys = foodItemKeys(input).takeIf { it.size == items.size } ?: (1..items.size).map { "K$it" }
    val unsupported = hasUnsupportedVariations(input)
    var expandedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val duplicateNames = items.groupingBy { it.trim().lowercase() }.eachCount().filterValues { it > 1 }.keys
    val seenCounts = mutableMapOf<String, Int>()
    val error = state.engineErrors["items"] ?: state.check?.invalid?.get("items")

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Items *", style = MaterialTheme.typography.titleSmall)
        if (unsupported) {
            Text(
                "This meal uses a newer variations format and is kept read-only so nothing is lost.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        items.forEachIndexed { index, item ->
            val key = keys[index]
            val currentVar = foodVariationFor(input, key)
            val expanded = expandedKey == key
            val normalized = item.trim().lowercase()
            val occurrence = if (normalized in duplicateNames) {
                val n = (seenCounts[normalized] ?: 0) + 1
                seenCounts[normalized] = n
                " #$n"
            } else {
                ""
            }
            val label = if (currentVar != null) "$item$occurrence •" else "$item$occurrence"
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.small,
                tonalElevation = if (expanded) 1.dp else 0.dp,
            ) {
                Column(
                    Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        InputChip(
                            selected = expanded || currentVar != null,
                            onClick = { expandedKey = if (expanded) null else key },
                            label = { Text(label) },
                            modifier = Modifier.weight(1f, fill = false).heightIn(min = 48.dp),
                        )
                        if (!unsupported && !expanded) {
                            TextButton(
                                onClick = { expandedKey = key },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(if (currentVar != null) "Edit" else "Options")
                            }
                        }
                    }
                    if (!unsupported && expanded) {
                        VariationChips(
                            itemKey = key,
                            current = currentVar,
                            onPick = { variation -> model.setFoodVariation(key, variation) },
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (index > 0) {
                                TextButton(
                                    onClick = { model.moveFoodItem(index, index - 1) },
                                    modifier = Modifier.heightIn(min = 48.dp).semantics {
                                        contentDescription = "Move $item$occurrence up"
                                    },
                                ) {
                                    Text("Move up")
                                }
                            }
                            if (index < items.lastIndex) {
                                TextButton(
                                    onClick = { model.moveFoodItem(index, index + 1) },
                                    modifier = Modifier.heightIn(min = 48.dp).semantics {
                                        contentDescription = "Move $item$occurrence down"
                                    },
                                ) {
                                    Text("Move down")
                                }
                            }
                            TextButton(
                                onClick = { model.duplicateFoodItem(index) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Duplicate serving")
                            }
                            TextButton(
                                onClick = { model.removeFoodItem(index) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Remove")
                            }
                        }
                    }
                }
            }
        }
        state.lastRemovedFood?.let { (_, removedName) ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Removed $removedName", style = MaterialTheme.typography.bodySmall)
                TextButton(
                    onClick = model::undoRemoveFoodItem,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Undo") }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FoodAddAndWholeMeal(model: FormViewModel, state: FormState) {
    val input = state.input
    val items = input.list("items")
    val unsupported = hasUnsupportedVariations(input)
    val error = state.engineErrors["items"] ?: state.check?.invalid?.get("items")
    var wholeMealExpanded by rememberSaveable { mutableStateOf(false) }

    if (!unsupported) {
        val draft = input.texts["items"].orEmpty()
        val ambiguous = hasAmbiguousFoodSeparator(draft)
        val previewItems = if (ambiguous) parseFoodItems(draft, keepAsOne = false) else emptyList()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { text -> model.change("items") { it.withText("items", text) } },
                    modifier = Modifier.weight(1f),
                    maxLines = 4,
                    isError = error != null,
                    label = { Text("Add an item") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { model.addFoodItems(draft) }),
                )
                TextButton(
                    enabled = draft.isNotBlank(),
                    onClick = { model.addFoodItems(draft) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(if (previewItems.size > 1) "Add ${previewItems.size}" else "Add")
                }
            }
            if (ambiguous && previewItems.isNotEmpty()) {
                val previewLabel = if (previewItems.size > 1) {
                    "Will add ${previewItems.size} items: ${previewItems.joinToString(" · ")}"
                } else {
                    "Will add: ${previewItems.single()}"
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        previewLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = { model.addFoodItems(draft, keepAsOne = true) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Keep as one")
                        }
                    }
                }
            }
            val mealScopeVar = foodVariationFor(input, null)
            if (items.map { it.trim().lowercase() }.distinct().size > 1 || mealScopeVar != null) {
                TextButton(
                    onClick = { wholeMealExpanded = !wholeMealExpanded },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        when {
                            wholeMealExpanded -> "Hide whole-meal variation"
                            mealScopeVar != null -> "Whole-meal variation •"
                            else -> "Whole-meal variation"
                        },
                    )
                }
                if (wholeMealExpanded) {
                    VariationChips(
                        itemKey = null,
                        current = mealScopeVar,
                        onPick = { variation -> model.setFoodVariation(null, variation) },
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                suggestions(state.foodItems, items, draft).forEach { item ->
                    SuggestionChip(onClick = { model.addFoodItem(item) }, label = { Text(item) })
                }
            }
        }
    }
}

/**
 * Named spiciness comparison (`Less spicy`, `Usual spice`, `More spicy`) separated clearly from
 * the distinct absolute choice (`Spicy`). Tapping the selected option clears it back to unknown.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun VariationChips(
    itemKey: String?,
    current: FoodVariation?,
    onPick: (FoodVariation?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "Spiciness vs usual",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VARIATION_COMPARISON_OPTIONS.forEach { (category, label) ->
                val on = current?.category == category
                FilterChip(
                    selected = on,
                    onClick = {
                        onPick(if (on) null else FoodVariation(itemKey, comparison = category))
                    },
                    label = { Text(label) },
                )
            }
        }
        Text(
            "Absolute",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VARIATION_ABSOLUTE_OPTIONS.forEach { (category, label) ->
                val on = current?.category == category
                FilterChip(
                    selected = on,
                    onClick = {
                        onPick(if (on) null else FoodVariation(itemKey, absolute = category))
                    },
                    label = { Text(label) },
                )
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
