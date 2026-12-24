package app.guna.tracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.HomeState
import app.guna.tracker.entry.HomeViewModel
import app.guna.tracker.entry.RecordRoute
import app.guna.tracker.entry.filterRoutes
import app.guna.tracker.entry.recordRoutes
import java.time.LocalDate

/**
 * The record picker: a searchable list of every kind, for a new entry today or on [date]. Opening
 * it, typing and leaving write nothing; a chosen kind calls [open] and [keepWords] saves nothing.
 */
@Composable
fun RecordPickerScreen(
    model: HomeViewModel,
    date: LocalDate?,
    open: (kind: String) -> Unit,
    keepWords: (String) -> Unit,
) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    when (val current = state) {
        HomeState.Loading -> Message("Starting engine...")
        is HomeState.Blocked -> Message("The engine could not start.\n\n${current.message}")
        is HomeState.Ready -> PickerContent(
            routes = remember(current.tiles) { recordRoutes(current.tiles) },
            date = date,
            open = open,
            keepWords = keepWords,
        )
    }
}

@Composable
private fun PickerContent(
    routes: List<RecordRoute>,
    date: LocalDate?,
    open: (kind: String) -> Unit,
    keepWords: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var showPrivate by rememberSaveable { mutableStateOf(false) }
    val shown = filterRoutes(routes, query, showPrivate)
    val groups = shown.groupBy { it.group }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            Text(
                if (date == null) "Record something" else "Add an entry for $date",
                style = MaterialTheme.typography.headlineSmall,
            )
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("What happened?") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotBlank()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(
                        onClick = { keepWords(query) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text("Keep my words") }
                    Text(
                        "Save as a note: opens a note with your words. Nothing is saved yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (shown.isEmpty()) {
            item {
                Text("No match. Keep my words opens a note with what you typed.")
            }
        }
        groups.forEach { (group, rows) ->
            item(key = "heading-$group") {
                Text(
                    group,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            items(rows, key = { it.kind }) { route -> RouteRow(route, open) }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable { showPrivate = !showPrivate },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Private entries", modifier = Modifier.weight(1f))
                Text(if (showPrivate) "Hide" else "Show", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** One picker row: a tappable route, or an explanatory line that can't be opened. */
@Composable
private fun RouteRow(route: RecordRoute, open: (kind: String) -> Unit) {
    val note = route.note
    if (note != null) {
        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp)) {
            Text(route.label)
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        Text(
            route.label,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable { open(route.kind) }
                .padding(vertical = 12.dp),
        )
    }
}
