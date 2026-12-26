package app.guna.tracker.calendar

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.humanise
import app.guna.tracker.ui.PickDate
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * The month grid and its day sheet (ADR-008 §8). A day with nothing known is a plain cell:
 * no "0", no "none", no streaks or counts of missing days (hard rule 3).
 */
@Composable
fun CalendarScreen(
    model: CalendarViewModel,
    openEntry: (String) -> Unit,
    addForDay: (LocalDate) -> Unit,
) {
    val state by model.state.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(Unit) { model.refresh() }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) model.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = model::previous) { Text("‹ Previous") }
            Text(
                "${state.month.month.getDisplayName(TextStyle.FULL, Locale.getDefault())} ${state.month.year}",
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
            )
            TextButton(onClick = model::next) { Text("Next ›") }
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val days = state.days
        if (days == null && state.error == null) Text("Loading...")
        if (days != null) MonthGrid(days, model::open)
    }
    state.sheet?.let { sheet ->
        DaySheetView(
            sheet = sheet,
            error = state.sheetError,
            savingMeal = state.savingMeal,
            canUndo = state.savedMeal != null,
            mealMessage = state.mealMessage,
            model = model,
            openEntry = openEntry,
            addForDay = addForDay,
        )
    }
}

@Composable
private fun MonthGrid(days: List<CalendarDay>, open: (LocalDate) -> Unit) {
    val first = days.firstOrNull()?.date ?: return
    // Monday first; blank cells before the 1st.
    val lead = first.dayOfWeek.value - DayOfWeek.MONDAY.value
    val cells: List<CalendarDay?> = List(lead) { null } + days
    Row(Modifier.fillMaxWidth()) {
        DayOfWeek.values().forEach {
            Text(
                it.getDisplayName(TextStyle.SHORT, Locale.getDefault()),
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
    cells.chunked(7).forEach { week ->
        Row(Modifier.fillMaxWidth()) {
            week.forEach { day ->
                Box(Modifier.weight(1f)) { if (day != null) DayCell(day, open) }
            }
            repeat(7 - week.size) { Box(Modifier.weight(1f)) {} }
        }
    }
}

@Composable
private fun DayCell(day: CalendarDay, open: (LocalDate) -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { open(day.date) }.padding(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text("${day.date.dayOfMonth}", style = MaterialTheme.typography.labelMedium)
        cellBars(day).forEach { bar ->
            Box(
                Modifier.fillMaxWidth()
                    .padding(end = if (bar.broken) 12.dp else 0.dp)
                    .background(
                        if (bar.broken) {
                            MaterialTheme.colorScheme.surfaceVariant
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                    ),
            ) {
                Text(
                    bar.label ?: " ",
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            }
        }
        cellMarks(day).forEach {
            Text(it, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        day.continuations.groupBy { humanise(it.kind) }.forEach { (label, items) ->
            val description = items.joinToString("; ") { continuationDescription(it) }
            Text(
                "↳ $label",
                modifier = Modifier.semantics { contentDescription = description },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if ((day.drafts ?: 0) > 0) {
            Box(
                Modifier.size(8.dp)
                    .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), CircleShape)
                    .semantics { contentDescription = "draft" },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DaySheetView(
    sheet: DaySheet,
    error: String?,
    savingMeal: Boolean,
    canUndo: Boolean,
    mealMessage: String?,
    model: CalendarViewModel,
    openEntry: (String) -> Unit,
    addForDay: (LocalDate) -> Unit,
) {
    var endingSpan by remember { mutableStateOf<CalendarSpan?>(null) }
    ModalBottomSheet(onDismissRequest = model::closeSheet) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(sheet.date.toString(), style = MaterialTheme.typography.titleMedium)
            sheet.entries.forEach { entry ->
                Card(onClick = { openEntry(entry.entryId) }, modifier = Modifier.fillMaxWidth()) {
                    Text(entryLabel(entry), Modifier.padding(12.dp))
                }
            }
            sheet.continuations.forEach { cont ->
                Card(
                    onClick = { openEntry(cont.entryId) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Column(
                        Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(continuationLabel(cont))
                        cont.occurred?.let { occurred ->
                            Text(
                                describeOccurred(occurred, cont.kind),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            sheet.drafts?.takeIf { it > 0 }?.let { Text("Drafts to confirm: $it") }
            sheet.spans.forEach { span ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { openEntry(span.entryId) }) {
                            Text("${humanise(span.kind)}: ${span.first} to ${span.last}")
                        }
                        if (span.excepted) Text("Not this day")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (span.last > span.first) {
                                OutlinedButton(onClick = { endingSpan = span }) { Text("End earlier") }
                            }
                            if (!span.excepted) {
                                OutlinedButton(onClick = { model.notThisDay(span.entryId) }) {
                                    Text("Not this day")
                                }
                            }
                        }
                    }
                }
            }
            sheet.stays.forEach { stay ->
                Card(onClick = { openEntry(stay.entryId) }, modifier = Modifier.fillMaxWidth()) {
                    val land = stay.land?.let { " (${humanise(it)})" }.orEmpty()
                    Text("Stay$land: ${stay.first} to ${stay.last}", Modifier.padding(12.dp))
                }
            }
            if (
                sheet.entries.isEmpty() &&
                sheet.continuations.isEmpty() &&
                sheet.spans.isEmpty() &&
                sheet.stays.isEmpty()
            ) {
                Text("Nothing logged for this day")
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            mealMessage?.let { Text(it) }
            if (canUndo) {
                TextButton(
                    onClick = model::undoSavedMeal,
                    enabled = !savingMeal,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Undo") }
            }
            if (!sheet.date.isAfter(LocalDate.now())) {
                OutlinedButton(
                    onClick = model::saveMealForDay,
                    enabled = !savingMeal,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(if (savingMeal) "Saving..." else "Save meal for ${sheet.date}") }
            }
            TextButton(onClick = { addForDay(sheet.date) }) { Text("Add an entry for this day") }
        }
    }
    endingSpan?.let { span ->
        PickDate(span.last.minusDays(1), { endingSpan = null }) { model.endEarlier(span.entryId, it) }
    }
}
