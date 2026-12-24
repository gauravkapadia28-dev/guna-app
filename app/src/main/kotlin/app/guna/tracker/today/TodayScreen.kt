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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.guna.tracker.habits.HabitItem
import app.guna.tracker.habits.habitCountText
import kotlin.math.roundToInt

/**
 * Embedded daily recording area for Home: quiet optional morning restedness, compact evening
 * check-in with single-line discrete scales (plus large-target toggle), quiet saved summary with
 * Edit / Undo, and a separate immediate-save practices section.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TodaySection(
    model: TodayViewModel,
    hapticsEnabled: Boolean = false,
    animationsEnabled: Boolean = true,
    onOpenHabits: () -> Unit = {},
    onOpenCalendar: () -> Unit = {},
    onOpenRecap: () -> Unit = {},
    onEditEntry: (String) -> Unit = {},
    onOpenGuide: (String) -> Unit = {},
    onOpenEntry: (String) -> Unit = {},
) {
    val state by model.state.collectAsState()
    val haptic = LocalHapticFeedback.current
    var largeButtons by rememberSaveable { mutableStateOf(false) }
    var mindExpanded by rememberSaveable { mutableStateOf(false) }

    fun tap() {
        if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    Column(
        modifier = Modifier.imePadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // After a gap keep one compact row with Earlier and Recap (no missed-day tallies).
        if (state.showFreshStart) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Today is ready",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onOpenCalendar,
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) { Text("Earlier") }
                    TextButton(
                        onClick = onOpenRecap,
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) { Text("Recap") }
                }
            }
        }

        // Quick timed sparse meal ("I ate now", ADR-014 M1/M2).
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Quick meal",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            tap()
                            model.ateNow()
                        },
                        enabled = !state.savingMeal,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (state.savingMeal) "Saving..." else "I ate now")
                    }
                }
                if (state.hasPendingAteNow) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            state.pendingAteNowAt?.let { "Unfinished meal tap ($it)" }
                                ?: "Unfinished meal tap ready to retry",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { model.discardPendingAteNow() },
                            enabled = !state.savingMeal,
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text("Discard") }
                    }
                }
                state.lastSavedMeal?.let { savedMeal ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (savedMeal.canUndo) "Meal saved" else "Meal updated (v${savedMeal.currentVersion})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { onOpenEntry(savedMeal.entryId) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text("Add details") }
                        if (savedMeal.canUndo) {
                            TextButton(
                                onClick = {
                                    tap()
                                    model.undoSavedMeal()
                                },
                                enabled = !state.undoingMeal,
                                modifier = Modifier.heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) { Text("Undo") }
                        }
                    }
                }
            }
        }

        // Optional morning restedness: secondary compact row when collapsed (de06204 #5).
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(horizontal = 12.dp, vertical = if (state.morningCollapsed) 2.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            state.morningSaved -> "Morning restedness recorded"
                            state.morningCollapsed -> "Morning restedness"
                            else -> "Morning restedness (last night)"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = model::toggleMorningExpanded,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            when {
                                !state.morningCollapsed -> "Hide"
                                state.morningSaved -> "Show"
                                else -> "Rate"
                            },
                        )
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
                    } else {
                        state.lastMorningSaved?.let { saved ->
                            SavedPieceRow(
                                piece = saved,
                                onEdit = { onEditEntry(saved.entryId) },
                                onUndo = { model.undoSavedPiece(saved) },
                            )
                        }
                    }
                    val candidates = state.morningSleepCandidates
                    if (candidates.isNotEmpty()) {
                        if (state.watchSleepRevealed || state.morningSaved) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                candidates.forEach { candidate ->
                                    SleepDraftCandidateRow(
                                        candidate = candidate,
                                        onOpen = { onEditEntry(candidate.entryId) },
                                    )
                                }
                            }
                        } else {
                            TextButton(
                                onClick = model::revealWatchSleep,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Reveal last night")
                            }
                        }
                    }
                }
            }
        }

        // Check-in card: persistent Save in header so selecting a value never jumps the layout.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Check-in", style = MaterialTheme.typography.titleMedium)
                        Text(
                            state.todayLogicalDay.toString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.checkInExpanded) {
                        Button(
                            onClick = {
                                tap()
                                model.saveCheckIn()
                            },
                            enabled = state.canSaveCheckIn,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(if (state.savingCheckIn) "Saving..." else "Save")
                        }
                    } else if (state.lastSavedPieces.isNotEmpty()) {
                        TextButton(
                            onClick = { model.setCheckInExpanded(true) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Add another")
                        }
                    } else if (state.hasCheckInToday) {
                        Text(
                            "Entry recorded",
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
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                if (state.pendingDraft != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (state.pendingDrafts.size > 1) {
                                    "Unsaved draft (${state.pendingDrafts.size})"
                                } else {
                                    "Unsaved draft available"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = model::resumeDraft,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Resume") }
                            TextButton(
                                onClick = model::discardDraft,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Discard") }
                        }
                    }
                }

                if (state.lastSavedPieces.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        state.lastSavedPieces.forEach { piece ->
                            SavedPieceRow(
                                piece = piece,
                                onEdit = { onEditEntry(piece.entryId) },
                                onUndo = { model.undoSavedPiece(piece) },
                            )
                        }
                    }
                }

                if (state.checkInExpanded) {
                    CoreScale(
                        label = "Phase",
                        min = -4,
                        max = 4,
                        lowLabel = "Low",
                        highLabel = "High",
                        selected = state.phase,
                        signed = true,
                        largeButtons = largeButtons,
                        onSelect = {
                            tap()
                            model.setPhase(it)
                        },
                        onClear = model::clearPhase,
                    )

                    CoreScale(
                        label = "Mood",
                        min = -3,
                        max = 3,
                        lowLabel = "Low",
                        highLabel = "High",
                        selected = state.mood,
                        signed = true,
                        largeButtons = largeButtons,
                        onSelect = {
                            tap()
                            model.setMood(it)
                        },
                        onClear = model::clearMoodPair,
                    )

                    CoreScale(
                        label = "Energy",
                        min = -3,
                        max = 3,
                        lowLabel = "Drained",
                        highLabel = "Full",
                        selected = state.energy,
                        signed = true,
                        largeButtons = largeButtons,
                        onSelect = {
                            tap()
                            model.setEnergy(it)
                        },
                        onClear = model::clearMoodPair,
                    )

                    // Expandable mind triad (entered count remains visible when collapsed).
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { mindExpanded = !mindExpanded }) {
                            val suffix = if (state.mindTriadCount > 0) " (${state.mindTriadCount})" else ""
                            Text(if (mindExpanded) "Hide mind$suffix" else "Mind signs$suffix")
                        }
                        if (mindExpanded) {
                            FilterChip(
                                selected = state.prefilledCalm,
                                onClick = {
                                    tap()
                                    model.prefillCalm()
                                },
                                label = { Text("Prefill 0 (calm)") },
                            )
                        }
                    }
                    val mindContent: @Composable () -> Unit = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        }
                    }
                    if (animationsEnabled) {
                        AnimatedVisibility(visible = mindExpanded) { mindContent() }
                    } else if (mindExpanded) {
                        mindContent()
                    }

                    // Expandable "More signs" drawer (persisted locally) with entered-answer count.
                    TextButton(onClick = model::toggleMoreSigns) {
                        val suffix = if (state.moreSignsCount > 0) " (${state.moreSignsCount})" else ""
                        Text(if (state.moreSignsExpanded) "Fewer signs$suffix" else "More signs$suffix")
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

                    // Optional note placed above Save so Save stays reachable above the keyboard.
                    if (state.noteExpanded) {
                        OutlinedTextField(
                            value = state.noteText,
                            onValueChange = model::setNoteText,
                            label = { Text("Note (saved on its own if no scales picked)") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                        )
                    }

                    // Outstanding pair requirement sits right beside Save with a direct Clear action.
                    if (state.partialMoodPair) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Pick both mood and energy, or clear.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = model::clearMoodPair) { Text("Clear pair") }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = model::toggleNote,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(if (state.noteExpanded) "Hide note" else "+ Note")
                        }
                        TextButton(
                            onClick = { largeButtons = !largeButtons },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(if (largeButtons) "Compact scales" else "Large buttons")
                        }
                    }
                }
            }
        }

        // Separate immediate-save area for practices so they never block or expand check-in.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Practices", style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = onOpenHabits) { Text("Manage") }
                }
                if (state.habits.isEmpty()) {
                    TextButton(onClick = onOpenHabits) { Text("+ Track a practice or habit") }
                } else {
                    state.habits.forEach { habit ->
                        HabitCheckRow(
                            habit = habit,
                            busy = habit.habitId in state.busyHabitIds,
                            onSelect = { status ->
                                tap()
                                model.logHabit(habit, status)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SleepDraftCandidateRow(
    candidate: SleepDraftPreview,
    onOpen: () -> Unit,
) {
    val originLabel = if (candidate.sourceOrigin.isNullOrBlank()) {
        "Received from Health Connect"
    } else {
        "Received from ${candidate.sourceOrigin}"
    }
    val statusLabel = if (candidate.confirmed) "Confirmed" else "Not confirmed"
    val details = buildList {
        add(originLabel)
        add(candidate.summary)
        if (candidate.nap == true) add("Marked nap")
        add(statusLabel)
    }.joinToString(" · ")
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onOpen,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Review last night's sleep")
            }
        }
    }
}

@Composable
private fun SavedPieceRow(
    piece: SavedPiece,
    onEdit: () -> Unit,
    onUndo: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(piece.summary, style = MaterialTheme.typography.bodySmall)
            Text(
                piece.timeText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onEdit) { Text("Edit") }
        TextButton(onClick = onUndo) { Text("Undo") }
    }
}

/**
 * Single-line discrete scale with named endpoints, live value or "Not set", explicit Clear,
 * accessible fine +/- buttons, and optional expanded large-button grid. Never shows a selected 0
 * until the user explicitly touches it.
 */
@Composable
private fun CoreScale(
    label: String,
    min: Int,
    max: Int,
    lowLabel: String,
    highLabel: String,
    selected: Int?,
    signed: Boolean,
    largeButtons: Boolean,
    onSelect: (Int) -> Unit,
    onClear: () -> Unit,
) {
    fun fmt(value: Int): String = if (signed && value > 0) "+$value" else value.toString()

    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (selected != null) "$label: ${fmt(selected)}" else "$label: Not set",
                style = MaterialTheme.typography.labelLarge,
            )
            if (selected != null) {
                TextButton(
                    onClick = onClear,
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) { Text("Clear") }
            }
        }
        if (largeButtons) {
            ScaleRow((min..max).toList(), selected, signed = signed, onSelect = onSelect)
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val next = (selected?.minus(1) ?: 0).coerceIn(min, max)
                        if (selected == null || next != selected) onSelect(next)
                    },
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .widthIn(min = 48.dp)
                        .semantics { contentDescription = "Decrease $label" },
                ) { Text("−") }
                Slider(
                    value = (selected ?: 0).toFloat(),
                    onValueChange = { raw ->
                        val v = raw.roundToInt().coerceIn(min, max)
                        if (v != selected) onSelect(v)
                    },
                    valueRange = min.toFloat()..max.toFloat(),
                    steps = (max - min - 1).coerceAtLeast(0),
                    colors = if (selected == null) {
                        SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                            activeTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                            inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                            activeTickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            inactiveTickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        )
                    } else {
                        SliderDefaults.colors()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .semantics {
                            contentDescription = "$label scale from $lowLabel to $highLabel"
                        },
                )
                OutlinedButton(
                    onClick = {
                        val next = (selected?.plus(1) ?: 0).coerceIn(min, max)
                        if (selected == null || next != selected) onSelect(next)
                    },
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .widthIn(min = 48.dp)
                        .semantics { contentDescription = "Increase $label" },
                ) { Text("+") }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(lowLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(highLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
