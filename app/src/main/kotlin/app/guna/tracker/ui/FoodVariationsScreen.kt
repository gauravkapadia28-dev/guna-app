package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.DishVariations
import app.guna.tracker.entry.FoodVariationsState
import app.guna.tracker.entry.FoodVariationsViewModel

/** Descriptive spice and after-meal comparison (W2-4). Counts only; no causality or scores. */
@Composable
fun FoodVariationsScreen(model: FoodVariationsViewModel, openEntry: (String) -> Unit = {}) {
    val state by model.state.collectAsState()
    when {
        state.loading -> Message("Loading...")
        state.error != null -> Message(state.error.orEmpty())
        else -> Content(state, openEntry)
    }
}

@Composable
private fun Content(state: FoodVariationsState, openEntry: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Similar meals & spice", style = MaterialTheme.typography.headlineSmall)
        state.dish?.let { Text("Showing $it", style = MaterialTheme.typography.titleSmall) }
        if (state.note.isNotBlank()) {
            Text(
                state.note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.dishes.isEmpty()) {
            Text("No meals with a spice observation yet.")
        }
        state.dishes.forEach { dish -> DishCard(dish, state, openEntry) }
        if (state.mixedMeals.isNotEmpty()) {
            Note(
                "Mixed meals labelled only as a whole meal are excluded from per-dish counts: " +
                    state.mixedMeals.joinToString { state.mealLabels[it] ?: "Whole meal" },
            )
        }
        if (state.conflicting.isNotEmpty()) {
            Note(
                "Excluded meals with conflicting labels for a repeated dish: " +
                    state.conflicting.joinToString { state.mealLabels[it] ?: "Meal" },
            )
        }
        if (state.unclearLinks.isNotEmpty()) {
            Note(
                "${state.unclearLinks.size} after-meal link(s) cannot be matched to a live meal " +
                    "(legacy or broken link); fix them from the entry's detail screen.",
            )
        }
    }
}

@Composable
private fun DishCard(
    dish: DishVariations,
    state: FoodVariationsState,
    openEntry: (String) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(dish.dish, style = MaterialTheme.typography.titleMedium)
            Text(
                "${dish.labelledMeals} labelled meal(s)" +
                    if (dish.sparse) " · sparse, showing matching entries only" else "",
                style = MaterialTheme.typography.bodySmall,
            )
            dish.groups.forEach { group -> Text(group.describe()) }
            if (dish.sparse) {
                dish.groups.flatMap { it.entryIds }.distinct().forEach { id ->
                    TextButton(onClick = { openEntry(id) }) {
                        Text(state.mealLabels[id] ?: "Open meal")
                    }
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
