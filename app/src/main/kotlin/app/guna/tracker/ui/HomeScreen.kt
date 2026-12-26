package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.HomeState
import app.guna.tracker.entry.HomeViewModel

private const val DEFAULT_HOME_RECENT = 5

@Composable
fun HomeScreen(
    model: HomeViewModel,
    open: (Screen) -> Unit,
    today: @Composable () -> Unit = {},
    warnings: @Composable () -> Unit = {},
    forecast: @Composable () -> Unit = {},
    keptTimes: Boolean = false,
) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    when (val current = state) {
        HomeState.Loading -> Message("Starting engine...")
        is HomeState.Blocked -> Message("The engine could not start.\n\n${current.message}")
        is HomeState.Ready -> HomeContent(
            current = current,
            open = open,
            today = today,
            warnings = warnings,
            forecast = forecast,
            onSaveTilePrefs = model::saveTilePrefs,
            keptTimes = keptTimes,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeContent(
    current: HomeState.Ready,
    open: (Screen) -> Unit,
    today: @Composable () -> Unit = {},
    warnings: @Composable () -> Unit = {},
    forecast: @Composable () -> Unit = {},
    onSaveTilePrefs: (pinned: List<String>, hidden: List<String>, order: List<String>) -> Unit =
        { _, _, _ -> },
    keptTimes: Boolean = false,
) {
    val columns = homeColumns(
        LocalConfiguration.current.screenWidthDp,
        LocalDensity.current.fontScale,
    )
    var showAgni by remember { mutableStateOf(false) }
    var showGuna by remember { mutableStateOf(false) }
    var shownKshaya by remember { mutableStateOf<String?>(null) }
    var readingsRevealed by rememberSaveable { mutableStateOf(false) }
    var manageTiles by remember { mutableStateOf(false) }
    var showAllRecent by rememberSaveable { mutableStateOf(false) }
    var showMoreLinks by rememberSaveable { mutableStateOf(false) }

    val agni = current.agni
    val guna = current.guna
    val showReadings = readingsRevealed || current.hasCheckInToday
    val displayedTiles = current.homeTiles()
    val visibleRecent = if (showAllRecent) current.recent else current.recent.take(DEFAULT_HOME_RECENT)

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(
                Modifier.padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Today", style = MaterialTheme.typography.headlineSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (current.draftCount > 0) {
                            TextButton(
                                onClick = { open(Screen.Drafts) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Drafts (${current.draftCount})")
                            }
                        }
                        OutlinedButton(
                            onClick = { open(Screen.Suggestions) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Suggestions")
                        }
                    }
                }
                current.message?.let { Text(it) }
                // Safety warnings stay visible even before check-in (hard rule 5).
                warnings()
                FilledTonalButton(
                    onClick = { open(Screen.RecordPicker) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text("Record something")
                }
                if (keptTimes) {
                    TextButton(
                        onClick = { open(Screen.QuickMarks) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text("Kept times") }
                }
                // Compact single header row keeps everyday shortcuts and + Note tight.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Shortcuts", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { open(Screen.RecordPicker) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            Text("All (${current.tiles.size + 1})")
                        }
                        TextButton(
                            onClick = { open(Screen.Form("note")) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            Text("+ Note")
                        }
                    }
                }
            }
        }
        items(displayedTiles) { tile ->
            FilledTonalButton(
                onClick = { open(Screen.Form(tile.kind)) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                shape = MaterialTheme.shapes.medium,
            ) {
                Text(tile.label, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                today()

                TodaySoFarCard(current = current, open = open)

                // Readings & Forecast stay collapsed below recording until evening check-in.
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Readings & Forecast", style = MaterialTheme.typography.titleSmall)
                            if (!current.hasCheckInToday) {
                                TextButton(onClick = { readingsRevealed = !readingsRevealed }) {
                                    Text(if (readingsRevealed) "Hide" else "Reveal")
                                }
                            }
                        }
                        if (!showReadings) {
                            Text(
                                "Hidden until you save today's check-in, or tap Reveal to view now.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            agni?.let { line ->
                                TextButton(onClick = { showAgni = true }) { Text(line.text) }
                            }
                            guna?.let { line ->
                                TextButton(onClick = { showGuna = true }) { Text(line.text) }
                                line.candidates?.let { candidates ->
                                    TextButton(onClick = { showGuna = true }) { Text(candidates) }
                                }
                            }
                            current.kshaya.forEach { line ->
                                TextButton(onClick = { shownKshaya = line.dosha }) { Text(line.text) }
                            }
                            forecast()
                        }
                    }
                }

                if (showAgni && agni != null) {
                    AlertDialog(
                        onDismissRequest = { showAgni = false },
                        title = { Text("Digestion signs") },
                        text = {
                            Column {
                                Text("Used: ${agni.used.joinToString().ifEmpty { "none" }}")
                                Text("Missing: ${agni.missing.joinToString().ifEmpty { "none" }}")
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showAgni = false }) { Text("Close") }
                        },
                    )
                }
                if (showGuna && guna != null) {
                    AlertDialog(
                        onDismissRequest = { showGuna = false },
                        title = { Text("Mind signs") },
                        text = {
                            Column {
                                Text("Used: ${guna.used.joinToString().ifEmpty { "none" }}")
                                Text("Missing: ${guna.missing.joinToString().ifEmpty { "none" }}")
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showGuna = false }) { Text("Close") }
                        },
                    )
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
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Recent entries", style = MaterialTheme.typography.titleMedium)
                if (current.recent.size > DEFAULT_HOME_RECENT) {
                    TextButton(onClick = { showAllRecent = !showAllRecent }) {
                        Text(if (showAllRecent) "Show 5" else "Show all (${current.recent.size})")
                    }
                }
            }
        }
        items(visibleRecent, span = { GridItemSpan(maxLineSpan) }) { row ->
            Card(onClick = { open(Screen.Detail(row.entryId)) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(row.label)
                    Text(
                        row.detail,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(vertical = 8.dp)) {
                TextButton(onClick = { showMoreLinks = !showMoreLinks }) {
                    Text(if (showMoreLinks) "Hide links" else "More")
                }
                if (showMoreLinks) {
                    FlowRow {
                        TextButton(onClick = { open(Screen.Habits) }) { Text("Habits") }
                        TextButton(onClick = { open(Screen.WeeklyReview) }) { Text("Weekly review") }
                        TextButton(onClick = { open(Screen.Pulse) }) { Text("Pulse") }
                        TextButton(onClick = { open(Screen.Patterns) }) { Text("Patterns") }
                        TextButton(onClick = { open(Screen.HypothesisLab) }) { Text("Hypothesis Lab") }
                        TextButton(onClick = { open(Screen.Calendar) }) { Text("Calendar") }
                        TextButton(onClick = { open(Screen.Drafts) }) { Text("Drafts") }
                        TextButton(onClick = { open(Screen.HealthPermissions) }) { Text("Health Connect") }
                        TextButton(onClick = { open(Screen.PhoneSignals) }) { Text("Phone signals") }
                        TextButton(onClick = { open(Screen.Claims) }) { Text("What the data says") }
                        TextButton(onClick = { open(Screen.Comparisons) }) { Text("Comparisons") }
                        TextButton(onClick = { open(Screen.HunchResults) }) { Text("Your hunches") }
                        TextButton(onClick = { open(Screen.Settings) }) { Text("Settings") }
                        TextButton(onClick = { manageTiles = true }) { Text("Manage tiles") }
                        TextButton(onClick = { open(Screen.Guide()) }) { Text("Guide") }
                        TextButton(onClick = { open(Screen.Intake) }) { Text("AI intake") }
                        TextButton(onClick = { open(Screen.EngineDetails) }) { Text("Engine details") }
                        TextButton(onClick = { open(Screen.HealthConnectCheck) }) { Text("Health Connect check") }
                    }
                }
            }
        }
    }

    if (manageTiles) {
        ManageTilesDialog(
            tiles = current.tiles,
            initialPinned = current.pinnedKinds,
            initialHidden = current.hiddenKinds,
            initialOrder = current.orderedKinds,
            onDismiss = { manageTiles = false },
            onSave = { pinned, hidden, order ->
                manageTiles = false
                onSaveTilePrefs(pinned, hidden, order)
            },
        )
    }
}

/** Today's visible entries, newest first; plain words, no counters of missed things. */
@Composable
private fun TodaySoFarCard(current: HomeState.Ready, open: (Screen) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Today so far", style = MaterialTheme.typography.titleSmall)
                TextButton(
                    onClick = { open(Screen.Calendar) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Open day") }
            }
            if (current.todaySoFar.isEmpty()) {
                Text(
                    "Nothing recorded yet today.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                current.todaySoFar.forEach { row ->
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { open(Screen.Detail(row.entryId)) }
                            .padding(vertical = 4.dp),
                    ) {
                        Text(row.label)
                        Text(
                            row.detail,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (current.todayMore > 0) {
                    Text(
                        "${current.todayMore} more today. Open day lists them all.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ManageTilesDialog(
    tiles: List<app.guna.tracker.entry.Tile>,
    initialPinned: List<String>,
    initialHidden: List<String>,
    initialOrder: List<String>,
    onDismiss: () -> Unit,
    onSave: (pinned: List<String>, hidden: List<String>, order: List<String>) -> Unit,
) {
    var pinned by remember { mutableStateOf(initialPinned.toSet()) }
    var hidden by remember { mutableStateOf(initialHidden.toSet()) }
    var order by remember {
        mutableStateOf(
            if (initialOrder.isNotEmpty()) {
                (initialOrder + tiles.map { it.kind }).distinct()
            } else {
                tiles.map { it.kind }
            },
        )
    }
    val byId = tiles.associateBy { it.kind }
    val orderedTiles = order.mapNotNull { byId[it] }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Manage tiles") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "Pin and reorder shortcuts on Home, or hide kinds from the shortcut row (still in Record something).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                orderedTiles.forEachIndexed { idx, tile ->
                    val isPinned = tile.kind in pinned
                    val isHidden = tile.kind in hidden
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(tile.label, Modifier.weight(1f))
                        TextButton(
                            enabled = idx > 0,
                            onClick = {
                                val mutable = order.toMutableList()
                                val prev = mutable[idx - 1]
                                mutable[idx - 1] = mutable[idx]
                                mutable[idx] = prev
                                order = mutable
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) { Text("↑") }
                        TextButton(
                            enabled = idx < orderedTiles.lastIndex,
                            onClick = {
                                val mutable = order.toMutableList()
                                val next = mutable[idx + 1]
                                mutable[idx + 1] = mutable[idx]
                                mutable[idx] = next
                                order = mutable
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) { Text("↓") }
                        FilterChip(
                            selected = isPinned,
                            onClick = {
                                if (isPinned) {
                                    pinned = pinned - tile.kind
                                } else {
                                    pinned = pinned + tile.kind
                                    hidden = hidden - tile.kind
                                }
                            },
                            label = { Text("Pin") },
                        )
                        Checkbox(
                            checked = !isHidden,
                            onCheckedChange = { shown ->
                                if (shown) {
                                    hidden = hidden - tile.kind
                                } else {
                                    hidden = hidden + tile.kind
                                    pinned = pinned - tile.kind
                                }
                            },
                        )
                    }
                }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onSave(emptyList(), emptyList(), emptyList()) }) {
                    Text("Reset defaults")
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(pinned.toList(), hidden.toList(), order) }) {
                Text("Save")
            }
        },
    )
}

@Composable
fun Message(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}
