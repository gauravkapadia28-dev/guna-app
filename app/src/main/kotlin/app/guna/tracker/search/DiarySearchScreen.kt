package app.guna.tracker.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.humanise
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.distinctUntilChanged

private val COMMON_EXCLUDABLE_KINDS = listOf(
    "food",
    "note",
    "substance",
    "mood_moment",
    "sleep",
    "body_signs",
    "medicine",
)

/**
 * Private local diary search screen (C2), completely separate from the offline Guide search.
 * Preserves query, sort, filters, day filter, and scroll position when opening Detail/History
 * and returning. Hides all snippets and sensitive descriptions while Private mode is enabled.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun DiarySearchScreen(
    model: DiarySearchViewModel,
    onOpenEntry: (String) -> Unit,
    onBack: () -> Unit,
) {
    val state by model.state.collectAsState()
    var pickDay by rememberSaveable { mutableStateOf(false) }
    var showExcludeKinds by rememberSaveable { mutableStateOf(false) }

    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = state.scrollIndex,
        initialFirstVisibleItemScrollOffset = state.scrollOffset,
    )
    DisposableEffect(model) {
        model.onShown()
        onDispose { model.onHidden() }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (index, offset) -> model.updateScroll(index, offset) }
    }
    LaunchedEffect(state.loading, state.restoreScroll) {
        if (!state.loading && state.restoreScroll) {
            listState.scrollToItem(state.scrollIndex, state.scrollOffset)
            model.onScrollRestored()
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "header") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(
                        onClick = onBack,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("← Back")
                    }
                }
                Text("Search diary", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "On-device search of your recorded entries. Separate from Guide help.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item(key = "query") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = model::setQuery,
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 2,
                    label = { Text("Search meals, notes, types, or date") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { model.search(resetScroll = true) }),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { model.search(resetScroll = true) },
                        enabled = !state.loading && !state.staleInstance,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Search")
                    }
                    if (state.query.isNotEmpty()) {
                        TextButton(
                            onClick = model::clearQuery,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Clear")
                        }
                    }
                }
            }
        }

        item(key = "sort") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Sort", style = MaterialTheme.typography.titleSmall)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = state.sort == DIARY_SEARCH_SORT_OCCURRED,
                        onClick = { model.setSort(DIARY_SEARCH_SORT_OCCURRED) },
                        label = { Text("Occurred") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = state.sort == DIARY_SEARCH_SORT_RECENTLY_CHANGED,
                        onClick = { model.setSort(DIARY_SEARCH_SORT_RECENTLY_CHANGED) },
                        label = { Text("Recently changed") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        item(key = "filters") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Filters", style = MaterialTheme.typography.titleSmall)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = state.privateMode,
                        onClick = { model.setPrivateMode(!state.privateMode) },
                        label = { Text("Private mode") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = state.includeDrafts,
                        onClick = { model.setIncludeDrafts(!state.includeDrafts) },
                        label = { Text("Drafts") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = state.includePassive,
                        onClick = { model.setIncludePassive(!state.includePassive) },
                        label = { Text("Passive") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = state.includeRetracted,
                        onClick = { model.setIncludeRetracted(!state.includeRetracted) },
                        label = { Text("Retracted") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = state.dayFilter != null,
                        onClick = { pickDay = true },
                        label = { Text(state.dayFilter?.let { "Day: $it" } ?: "Filter by day") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    if (state.dayFilter != null) {
                        TextButton(
                            onClick = { model.setDayFilter(null) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Clear day")
                        }
                    }
                    FilterChip(
                        selected = state.excludeKinds.isNotEmpty() || showExcludeKinds,
                        onClick = { showExcludeKinds = !showExcludeKinds },
                        label = {
                            Text(
                                if (state.excludeKinds.isEmpty()) {
                                    "Hide types"
                                } else {
                                    "Hiding ${state.excludeKinds.size}"
                                },
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
                if (showExcludeKinds) {
                    val choices = (COMMON_EXCLUDABLE_KINDS + state.excludeKinds).distinct().sorted()
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        choices.forEach { kind ->
                            val excluded = kind in state.excludeKinds
                            FilterChip(
                                selected = excluded,
                                onClick = { model.toggleExcludeKind(kind) },
                                label = { Text("Hide ${humanise(kind)}") },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                }
                if (state.privateMode) {
                    Text(
                        "Private mode is on — entry details and snippets are hidden.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (state.staleInstance) {
            item(key = "stale") {
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("Database changed or restored", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Cached results were cleared for privacy. Reload to search your current diary.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = model::reloadAfterStale,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Reload search")
                        }
                    }
                }
            }
        } else if (state.error != null) {
            item(key = "error") {
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            state.error.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(
                            onClick = { model.search() },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Try again")
                        }
                    }
                }
            }
        } else if (state.loading) {
            item(key = "loading") {
                Text(
                    "Searching diary...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        } else if (state.results.isEmpty()) {
            item(key = "empty") {
                val emptyText = when {
                    state.privateMode && state.submittedQuery.isNotBlank() ->
                        "No matching entries by type or date. Content search is paused in private mode."
                    state.submittedQuery.isNotBlank() || state.dayFilter != null ->
                        "No entries match this search."
                    else ->
                        "No diary entries to show with these filters."
                }
                Text(
                    emptyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        } else {
            item(key = "count") {
                val summary = if (state.total > state.results.size) {
                    "Showing ${state.results.size} of ${state.total} entries"
                } else if (state.total == 1) {
                    "1 entry"
                } else {
                    "${state.total} entries"
                }
                Text(
                    summary,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(state.results, key = { it.entryId }) { item ->
                DiarySearchResultCard(
                    item = item,
                    privateMode = state.privateMode,
                    onClick = { onOpenEntry(item.entryId) },
                )
            }
        }

        item(key = "bottom_spacer") {
            Column(Modifier.padding(bottom = 16.dp)) {}
        }
    }

    if (pickDay) {
        SearchDayPickerDialog(
            initial = state.dayFilter ?: LocalDate.now(),
            onDismiss = { pickDay = false },
            onPick = { picked ->
                pickDay = false
                model.setDayFilter(picked)
            },
        )
    }
}

@Composable
private fun DiarySearchResultCard(
    item: DiarySearchResult,
    privateMode: Boolean,
    onClick: () -> Unit,
) {
    if (privateMode) {
        Card(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics { contentDescription = "Private entry" },
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text("Private entry", style = MaterialTheme.typography.titleMedium)
                Text(
                    describeOccurred(item.occurred),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    val badges = buildList {
        if (!item.confirmed) add("Draft")
        if (item.retracted) add("Retracted")
        if (item.source == "passive") add("Passive")
    }
    val meta = buildString {
        append(describeOccurred(item.occurred, item.kind))
        if (badges.isNotEmpty()) {
            append(" · ")
            append(badges.joinToString(" · "))
        }
    }
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(humanise(item.kind), style = MaterialTheme.typography.titleMedium)
            Text(
                meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!item.snippet.isNullOrBlank()) {
                Text(
                    item.snippet,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchDayPickerDialog(
    initial: LocalDate,
    onDismiss: () -> Unit,
    onPick: (LocalDate) -> Unit,
) {
    val pickerState = rememberDatePickerState(
        initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    pickerState.selectedDateMillis?.let { millis ->
                        onPick(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate())
                    } ?: onDismiss()
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("OK")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
        },
    ) {
        DatePicker(pickerState)
    }
}
