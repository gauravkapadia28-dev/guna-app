package app.guna.tracker.habits

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/**
 * Active & archived habits manager (`I9`). Soft cap of 12 with non-blocking notice;
 * archive never deletes history; G2/G3 measures are excluded from the picker (hard rule 5).
 */
@Composable
fun HabitsScreen(model: HabitsViewModel) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("Habits", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "${state.activeCount} active (soft cap ${state.softCap}). Counts are rolling — no streaks reset to zero.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(onClick = model::startNew, enabled = !state.busy) { Text("Add") }
        }

        if (state.overSoftCap) {
            Card(Modifier.fillMaxWidth()) {
                Text(
                    "You have more than ${state.softCap} active habits. Archiving older ones keeps " +
                        "the daily check-in quick without losing history.",
                    Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        state.message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        state.error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Switch(checked = state.showArchived, onCheckedChange = model::setShowArchived)
            Text("Show archived", style = MaterialTheme.typography.bodyMedium)
        }

        if (state.loading) {
            Text("Loading habits...")
        } else if (state.habits.isEmpty()) {
            Text(
                "No habits yet. Add one you want to notice daily or a few times a week.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            state.habits.forEach { habit ->
                HabitCard(
                    habit = habit,
                    busy = state.busy,
                    onEdit = { model.startEdit(habit) },
                    onArchive = { model.archive(habit.habitId) },
                    onRestore = { model.restore(habit) },
                )
            }
        }
    }

    state.editing?.let { draft ->
        HabitEditorDialog(
            draft = draft,
            measures = state.safeMeasures,
            busy = state.busy,
            error = state.error,
            onChange = model::updateDraft,
            onDismiss = model::cancelEdit,
            onSave = model::saveDraft,
        )
    }
}

@Composable
private fun HabitCard(
    habit: HabitItem,
    busy: Boolean,
    onEdit: () -> Unit,
    onArchive: () -> Unit,
    onRestore: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(habit.label, style = MaterialTheme.typography.titleMedium)
                if (habit.isArchived) {
                    Text(
                        "Archived",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                habitCountText(habit),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            habit.summary?.let { s ->
                Text(
                    "Last ${s.days} days: ${s.done} done · ${s.skipped} skipped · ${s.notDone} not done · ${s.unknown} unlogged",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HabitMiniGrid(s.dailyStates)
            }
            if (habit.skipReservesPerWeek > 0) {
                val used = habit.summary?.reserveSkipsUsed ?: 0
                Text(
                    "Skip reserves this week: $used of ${habit.skipReservesPerWeek}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            listOfNotNull(
                habit.cue?.let { "When: $it" },
                habit.firstAction?.let { "First step: $it" },
                habit.obstaclePlan?.let { "If stuck: $it" },
            ).forEach { line ->
                Text(line, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !busy, onClick = onEdit) { Text("Edit") }
                if (habit.isArchived) {
                    OutlinedButton(enabled = !busy, onClick = onRestore) { Text("Restore") }
                } else {
                    TextButton(enabled = !busy, onClick = onArchive) { Text("Archive") }
                }
            }
        }
    }
}

/** Calm 4-state cell strip (done filled, skipped hatched/dim, not done muted outline, unknown hollow). */
@Composable
private fun HabitMiniGrid(days: List<HabitDayState>) {
    val doneColor = MaterialTheme.colorScheme.primary
    val skippedColor = MaterialTheme.colorScheme.tertiary
    val notDoneColor = MaterialTheme.colorScheme.outline
    val unknownColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        if (days.isEmpty()) return@Canvas
        val gap = 3.dp.toPx()
        val cellW = ((size.width - gap * (days.size - 1)) / days.size).coerceAtLeast(3.dp.toPx())
        val cellH = 12.dp.toPx()
        days.forEachIndexed { index, d ->
            val x = index * (cellW + gap)
            when (d.status) {
                "done" -> drawRoundRect(
                    color = doneColor,
                    topLeft = Offset(x, 2f),
                    size = Size(cellW, cellH),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                )
                "skipped" -> drawRoundRect(
                    color = skippedColor.copy(alpha = 0.55f),
                    topLeft = Offset(x, 2f),
                    size = Size(cellW, cellH),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                )
                "not_done" -> drawRoundRect(
                    color = notDoneColor,
                    topLeft = Offset(x, 2f),
                    size = Size(cellW, cellH),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = Stroke(width = 1.5.dp.toPx()),
                )
                else -> drawRoundRect(
                    color = unknownColor.copy(alpha = 0.5f),
                    topLeft = Offset(x, 4f),
                    size = Size(cellW, cellH - 4f),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HabitEditorDialog(
    draft: HabitDraft,
    measures: List<SafeMeasureOption>,
    busy: Boolean,
    error: String?,
    onChange: ((HabitDraft) -> HabitDraft) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (draft.habitId == null) "New habit" else "Edit habit") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = draft.label,
                    onValueChange = { text -> onChange { it.copy(label = text) } },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Cadence", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = draft.cadence == "daily",
                        onClick = { onChange { it.copy(cadence = "daily") } },
                        label = { Text("Daily") },
                    )
                    FilterChip(
                        selected = draft.cadence == "per_week",
                        onClick = { onChange { it.copy(cadence = "per_week") } },
                        label = { Text("X per week") },
                    )
                }
                if (draft.cadence == "per_week") {
                    Text("Target per week: ${draft.targetPerWeek}", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (1..7).forEach { count ->
                            FilterChip(
                                selected = draft.targetPerWeek == count,
                                onClick = { onChange { it.copy(targetPerWeek = count) } },
                                label = { Text(count.toString()) },
                            )
                        }
                    }
                }
                Text("Skip reserves per week (0 to 2)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (0..MAX_RESERVE_SKIPS).forEach { count ->
                        FilterChip(
                            selected = draft.skipReservesPerWeek == count,
                            onClick = { onChange { it.copy(skipReservesPerWeek = count) } },
                            label = { Text(count.toString()) },
                        )
                    }
                }
                if (measures.isNotEmpty()) {
                    Text("Link to safe measure (optional; G2/G3 excluded)", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = draft.measureId == null,
                            onClick = { onChange { it.copy(measureId = null) } },
                            label = { Text("None") },
                        )
                        measures.take(12).forEach { m ->
                            FilterChip(
                                selected = draft.measureId == m.id,
                                onClick = { onChange { it.copy(measureId = m.id) } },
                                label = { Text(m.label) },
                            )
                        }
                    }
                }
                Text("If–then plan (optional)", style = MaterialTheme.typography.labelMedium)
                Text(
                    "Take 10 seconds to picture the cue and your first small step.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = draft.cue,
                    onValueChange = { text -> onChange { it.copy(cue = text) } },
                    label = { Text("Cue (when/where)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.firstAction,
                    onValueChange = { text -> onChange { it.copy(firstAction = text) } },
                    label = { Text("First small step") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.obstaclePlan,
                    onValueChange = { text -> onChange { it.copy(obstaclePlan = text) } },
                    label = { Text("If an obstacle shows up...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
        confirmButton = {
            Button(onClick = onSave, enabled = !busy) { Text("Save") }
        },
    )
}
