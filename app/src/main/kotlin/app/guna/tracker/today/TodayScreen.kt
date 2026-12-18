package app.guna.tracker.today

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import app.guna.tracker.habits.HabitItem
import app.guna.tracker.habits.habitCountText

/**
 * Embedded daily check-in card for Home (`I7`). Designed for one-handed evening check-in
 * in 3 to 5 taps, with optional morning rested rating gated before watch sleep data.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TodaySection(
    model: TodayViewModel,
    hapticsEnabled: Boolean = false,
    animationsEnabled: Boolean = true,
    onOpenHabits: () -> Unit = {},
    onOpenCalendar: () -> Unit = {},
) {
    val state by model.state.collectAsState()
    val haptic = LocalHapticFeedback.current
    fun tap() {
        if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.showFreshStart) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                ),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "${state.daysSinceLastLog} days paused — ready to log today or backfill from Calendar.",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        "Log today (tiny version counts). Unlogged days stay unknown, not zero.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = onOpenCalendar) { Text("Open Calendar") }
                }
            }
        }

        // Optional morning rested card (subjective first; watch sleep hidden until rated or revealed).
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (state.morningSaved) "Morning check saved" else "Morning (optional)",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    TextButton(onClick = model::toggleMorningExpanded) {
                        Text(if (state.morningCollapsed) "Show" else "Hide")
                    }
                }
                if (!state.morningCollapsed) {
                    if (!state.morningSaved) {
                        Text(
                            "How rested do you feel?",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        ScaleRow(
                            values = (1..5).toList(),
                            selected = state.morningQuality,
                            onSelect = {
                                tap()
                                model.setMorningQuality(it)
                            },
                        )
                        if (state.morningQuality != null) {
                            Button(
                                onClick = {
                                    tap()
                                    model.saveMorning()
                                },
                                enabled = !state.savingMorning,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(if (state.savingMorning) "Saving..." else "Save morning")
                            }
                        }
                    }
                    val draft = state.morningSleepDraft
                    if (draft != null) {
                        if (state.watchSleepRevealed || state.morningSaved) {
                            Text(
                                "Watch sleep record: ${draft.summary}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            TextButton(onClick = model::revealWatchSleep) {
                                Text("Reveal last night")
                            }
                        }
                    }
                }
            }
        }

        // Evening anchor check-in.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Today's check-in", style = MaterialTheme.typography.titleMedium)
                        Text(
                            state.todayLogicalDay.toString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.hasCheckInToday) {
                        Text(
                            "Logged today",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                state.message?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state.error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }

                Text("Phase (−4 low to +4 high)", style = MaterialTheme.typography.labelLarge)
                ScaleRow(
                    values = (-4..4).toList(),
                    selected = state.phase,
                    signed = true,
                    onSelect = {
                        tap()
                        model.setPhase(it)
                    },
                )

                Text("Mood (−3 to +3)", style = MaterialTheme.typography.labelLarge)
                ScaleRow(
                    values = (-3..3).toList(),
                    selected = state.mood,
                    signed = true,
                    onSelect = {
                        tap()
                        model.setMood(it)
                    },
                )

                Text("Energy (−3 to +3)", style = MaterialTheme.typography.labelLarge)
                ScaleRow(
                    values = (-3..3).toList(),
                    selected = state.energy,
                    signed = true,
                    onSelect = {
                        tap()
                        model.setEnergy(it)
                    },
                )
                if (state.partialMoodPair) {
                    Text(
                        "Pick both mood and energy to save this pair, or tap again to clear.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Core mind triad reaching sattva / rajas / tamas in engine gunas.py.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Mind signs (0 to 3)", style = MaterialTheme.typography.labelLarge)
                    FilterChip(
                        selected = state.prefilledCalm,
                        onClick = {
                            tap()
                            model.prefillCalm()
                        },
                        label = { Text("Prefill 0 (calm/steady)") },
                    )
                }
                LabeledScale("Wanting", (0..3).toList(), state.wanting, state.prefilledCalm) {
                    tap()
                    model.setWanting(it)
                }
                LabeledScale("Irritation", (0..3).toList(), state.irritation, state.prefilledCalm) {
                    tap()
                    model.setIrritation(it)
                }
                LabeledScale("Inertia", (0..3).toList(), state.inertia, state.prefilledCalm) {
                    tap()
                    model.setInertia(it)
                }

                // Expandable "More signs" drawer (persisted locally).
                TextButton(onClick = model::toggleMoreSigns) {
                    Text(if (state.moreSignsExpanded) "Fewer signs" else "More signs")
                }
                val moreContent: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LabeledScale("Mind racing", (0..3).toList(), state.racing) {
                            tap()
                            model.setRacing(it)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RACING_OBJECT_OPTIONS.forEach { (value, label) ->
                                FilterChip(
                                    selected = state.racingObject == value,
                                    onClick = {
                                        tap()
                                        model.setRacingObject(value)
                                    },
                                    label = { Text(label) },
                                )
                            }
                        }
                        LabeledScale("Mental fog", (0..3).toList(), state.fog) {
                            tap()
                            model.setFog(it)
                        }
                        LabeledScale("Slow start", (0..3).toList(), state.slowStart) {
                            tap()
                            model.setSlowStart(it)
                        }
                        LabeledScale("Warm / cool (−3 to +3)", (-3..3).toList(), state.thermal, signed = true) {
                            tap()
                            model.setThermal(it)
                        }
                        LabeledScale("Dryness", (0..3).toList(), state.dryness) {
                            tap()
                            model.setDryness(it)
                        }
                        LabeledScale("Thirst", (0..3).toList(), state.thirst) {
                            tap()
                            model.setThirst(it)
                        }
                        LabeledScale("Heaviness", (0..3).toList(), state.heaviness) {
                            tap()
                            model.setHeaviness(it)
                        }
                    }
                }
                if (animationsEnabled) {
                    AnimatedVisibility(visible = state.moreSignsExpanded) { moreContent() }
                } else if (state.moreSignsExpanded) {
                    moreContent()
                }

                // Active habits (4-state pills with rolling rates).
                if (state.habits.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Practices", style = MaterialTheme.typography.labelLarge)
                        TextButton(onClick = onOpenHabits) { Text("Manage") }
                    }
                    state.habits.forEach { habit ->
                        HabitCheckRow(
                            habit = habit,
                            busy = state.busyHabitId == habit.habitId,
                            onSelect = { status ->
                                tap()
                                model.logHabit(habit, status)
                            },
                        )
                    }
                } else {
                    TextButton(onClick = onOpenHabits) { Text("+ Track a practice or habit") }
                }

                // Optional note drawer (never required).
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = model::toggleNote) {
                        Text(if (state.noteExpanded) "Hide note" else "+ Note")
                    }
                    Button(
                        onClick = {
                            tap()
                            model.saveCheckIn()
                        },
                        enabled = state.canSaveCheckIn,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (state.savingCheckIn) "Saving..." else "Save check-in")
                    }
                }
                if (state.noteExpanded) {
                    OutlinedTextField(
                        value = state.noteText,
                        onValueChange = model::setNoteText,
                        label = { Text("Optional note") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                    )
                }
            }
        }
    }
}

@Composable
private fun LabeledScale(
    label: String,
    values: List<Int>,
    selected: Int?,
    highlightZero: Boolean = false,
    signed: Boolean = false,
    onSelect: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        ScaleRow(values, selected, highlightZero, signed, onSelect)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScaleRow(
    values: List<Int>,
    selected: Int?,
    highlightZero: Boolean = false,
    signed: Boolean = false,
    onSelect: (Int) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        values.forEach { value ->
            val isSelected = selected == value
            val text = if (signed && value > 0) "+$value" else value.toString()
            val border = if (highlightZero && value == 0 && isSelected) {
                BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            } else {
                null
            }
            if (isSelected) {
                Button(
                    onClick = { onSelect(value) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    border = border,
                    modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp),
                ) { Text(text) }
            } else {
                OutlinedButton(
                    onClick = { onSelect(value) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp),
                ) { Text(text) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HabitCheckRow(
    habit: HabitItem,
    busy: Boolean,
    onSelect: (String) -> Unit,
) {
    val today = habit.summary?.todayStatus ?: "unknown"
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        tonalElevation = 1.dp,
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(habit.label, style = MaterialTheme.typography.bodyMedium)
            Text(
                habitCountText(habit),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = today == "done",
                    enabled = !busy,
                    onClick = { onSelect("done") },
                    label = { Text("Done") },
                )
                FilterChip(
                    selected = today == "skipped",
                    enabled = !busy,
                    onClick = { onSelect("skipped") },
                    label = { Text("Skipped") },
                )
                FilterChip(
                    selected = today == "not_done",
                    enabled = !busy,
                    onClick = { onSelect("not_done") },
                    label = { Text("Not done") },
                )
            }
        }
    }
}
