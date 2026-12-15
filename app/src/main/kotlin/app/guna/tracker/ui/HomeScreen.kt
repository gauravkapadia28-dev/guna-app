package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.HomeState
import app.guna.tracker.entry.HomeViewModel

/** Picks the kind of a new entry for [date] (from the calendar's day sheet). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddForDayScreen(model: HomeViewModel, date: java.time.LocalDate, pick: (String) -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    when (val current = state) {
        HomeState.Loading -> Message("Starting engine...")
        is HomeState.Blocked -> Message("The engine could not start.\n\n${current.message}")
        is HomeState.Ready -> Column(
            Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Add an entry for $date", style = MaterialTheme.typography.headlineSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                current.tiles.forEach { tile ->
                    // A tap only opens the form; nothing is stored until Save.
                    FilledTonalButton(onClick = { pick(tile.kind) }) { Text(tile.label) }
                }
            }
        }
    }
}

@Composable
fun HomeScreen(model: HomeViewModel, open: (Screen) -> Unit, warnings: @Composable () -> Unit = {}) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    when (val current = state) {
        HomeState.Loading -> Message("Starting engine...")
        is HomeState.Blocked -> Message("The engine could not start.\n\n${current.message}")
        is HomeState.Ready -> HomeContent(current, open, warnings)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeContent(
    current: HomeState.Ready,
    open: (Screen) -> Unit,
    warnings: @Composable () -> Unit = {},
) {
    val columns = homeColumns(
        LocalConfiguration.current.screenWidthDp,
        LocalDensity.current.fontScale,
    )
    var showAgni by remember { mutableStateOf(false) }
    var showGuna by remember { mutableStateOf(false) }
    var shownKshaya by remember { mutableStateOf<String?>(null) }
    val agni = current.agni
    val guna = current.guna
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(top = 16.dp)) {
                FilledTonalButton(
                    onClick = { open(Screen.Suggestions) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    Text("Suggestions")
                }
                Text("Log", style = MaterialTheme.typography.headlineSmall)
                current.message?.let { Text(it) }
                warnings()
                agni?.let { line ->
                    TextButton(onClick = { showAgni = true }) { Text(line.text) }
                }
                if (showAgni) {
                    agni?.let { line ->
                        AlertDialog(
                            onDismissRequest = { showAgni = false },
                            title = { Text("Digestion signs") },
                            text = {
                                Column {
                                    Text("Used: ${line.used.joinToString().ifEmpty { "none" }}")
                                    Text("Missing: ${line.missing.joinToString().ifEmpty { "none" }}")
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { showAgni = false }) { Text("Close") }
                            },
                        )
                    }
                }
                guna?.let { line ->
                    TextButton(onClick = { showGuna = true }) { Text(line.text) }
                    line.candidates?.let { candidates ->
                        TextButton(onClick = { showGuna = true }) { Text(candidates) }
                    }
                }
                if (showGuna) {
                    guna?.let { line ->
                        AlertDialog(
                            onDismissRequest = { showGuna = false },
                            title = { Text("Mind signs") },
                            text = {
                                Column {
                                    Text("Used: ${line.used.joinToString().ifEmpty { "none" }}")
                                    Text("Missing: ${line.missing.joinToString().ifEmpty { "none" }}")
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { showGuna = false }) { Text("Close") }
                            },
                        )
                    }
                }
                current.kshaya.forEach { line ->
                    TextButton(onClick = { shownKshaya = line.dosha }) { Text(line.text) }
                }
                current.kshaya.firstOrNull { it.dosha == shownKshaya }?.let { line ->
                    AlertDialog(
                        onDismissRequest = { shownKshaya = null },
                        title = { Text("Running-low signs") },
                        text = {
                            Column {
                                Text("Known: ${line.known.joinToString().ifEmpty { "none" }}")
                                Text("Missing: ${line.missing.joinToString().ifEmpty { "none" }}")
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { shownKshaya = null }) { Text("Close") }
                        },
                    )
                }
                if (current.draftCount > 0) {
                    TextButton(onClick = { open(Screen.Drafts) }) {
                        Text("Drafts (${current.draftCount})")
                    }
                }
            }
        }
        items(current.tiles) { tile ->
            FilledTonalButton(
                // A tap only opens the form; nothing is stored until Save.
                onClick = { open(Screen.Form(tile.kind)) },
                // A minimum, not a fixed height: a long label makes its tile taller.
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                shape = MaterialTheme.shapes.medium,
            ) {
                Text(tile.label, textAlign = TextAlign.Center)
            }
        }
        item {
            // A hunch has its own form: the generic one can't set its date.
            FilledTonalButton(
                onClick = { open(Screen.HunchForm) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                shape = MaterialTheme.shapes.medium,
            ) {
                Text("Hunch", textAlign = TextAlign.Center)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(
                "Recent entries",
                Modifier.padding(top = 16.dp),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        items(current.recent, span = { GridItemSpan(maxLineSpan) }) { row ->
            Card(onClick = { open(Screen.Detail(row.entryId)) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(row.label)
                    Text(
                        row.detail,
                        style = MaterialTheme.typography.bodySmall,
                        // A long note shouldn't turn one card into a page.
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            FlowRow {
                TextButton(onClick = { open(Screen.Calendar) }) { Text("Calendar") }
                TextButton(onClick = { open(Screen.Drafts) }) { Text("Drafts") }
                TextButton(onClick = { open(Screen.HealthPermissions) }) { Text("Health Connect") }
                TextButton(onClick = { open(Screen.PhoneSignals) }) { Text("Phone signals") }
                TextButton(onClick = { open(Screen.Claims) }) { Text("What the data says") }
                TextButton(onClick = { open(Screen.Comparisons) }) { Text("Comparisons") }
                TextButton(onClick = { open(Screen.HunchResults) }) { Text("Your hunches") }
                TextButton(onClick = { open(Screen.Settings) }) { Text("Settings") }
                TextButton(onClick = { open(Screen.EngineDetails) }) { Text("Engine details") }
                TextButton(onClick = { open(Screen.HealthConnectCheck) }) { Text("Health Connect check") }
            }
        }
    }
}

@Composable
fun Message(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}
