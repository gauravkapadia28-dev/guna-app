package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.FormInput
import app.guna.tracker.entry.humanise
import app.guna.tracker.intake.FOOD_PORTION_OPTIONS
import app.guna.tracker.intake.IntakeProposalUi
import app.guna.tracker.intake.IntakeSettingsViewModel
import app.guna.tracker.intake.IntakeState
import app.guna.tracker.intake.IntakeViewModel
import app.guna.tracker.intake.describeProposalLines
import app.guna.tracker.intake.describeProposalLink
import app.guna.tracker.intake.describeResolvedTime
import app.guna.tracker.intake.describeResolvedTimeLocal
import app.guna.tracker.intake.evidenceSlice
import app.guna.tracker.intake.intakeKindLabel
import app.guna.tracker.intake.proposalToFormInput

/** First opt-in explanation: who receives text, what remains, retention and rotation. */
const val INTAKE_OPT_IN_TEXT =
    "AI intake is off by default. When you enable it and press Send, only the text you " +
        "typed and the fixed public entry schema are sent to the separately installed helper " +
        "and the processor it is configured for. Entry ids, clocks, time zone, linked " +
        "targets, private names, history, location, sensor data and scores stay on this " +
        "phone. Text already transmitted cannot be recalled; the provider's retention " +
        "exceptions apply, and rotating processors can increase the number of parties " +
        "involved. No helper installed means AI intake stays off. You can always save a " +
        "note or use the manual forms locally."

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IntakeScreen(
    model: IntakeViewModel,
    onOpenInEditor: (kind: String, preset: FormInput) -> Unit = { _, _ -> },
) {
    val state by model.state.collectAsState()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("AI intake", style = MaterialTheme.typography.headlineSmall)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                if (state.enabled) "AI intake on" else "AI intake off (default)",
                style = MaterialTheme.typography.titleSmall,
            )
            Switch(
                checked = state.enabled,
                onCheckedChange = { on -> if (on) model.requestEnable() else model.disable() },
            )
        }
        Text(
            if (state.enabled) {
                "Only a payload you preview is sent, and only when you press Send."
            } else {
                "Local only: nothing is sent. Manual entry and Save as note always work offline."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!state.helperAvailable) {
            Text(
                "Local only: no intake helper is installed, so sending stays unavailable. " +
                    "Save as note and manual forms still work.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.committedCount?.let { count ->
            Text("Saved $count reviewed entry(s).", style = MaterialTheme.typography.bodyMedium)
        }
        OutlinedTextField(
            value = state.text,
            onValueChange = model::setText,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Write once (no conversation history)") },
            minLines = 3,
            enabled = !state.sending && state.proposals.isEmpty(),
        )
        if (state.sensitiveHints.isNotEmpty()) {
            Text(
                "Sensitive text (${state.sensitiveHints.joinToString()}): " +
                    "defaults to manual handling; nothing is selected automatically.",
                color = MaterialTheme.colorScheme.secondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (state.proposals.isEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = model::saveAsNote,
                    enabled = state.text.isNotBlank() && !state.sending,
                ) {
                    Text("Save as note")
                }
                Button(
                    onClick = model::buildPreview,
                    enabled = state.text.isNotBlank() && !state.sending && state.enabled,
                ) { Text("Preview outbound payload") }
            }
            state.preview?.let { preview -> PreviewCard(state, preview, model) }
        } else {
            ReviewSection(state, model, onOpenInEditor)
        }
    }
    if (state.showOptIn) {
        IntakeOptInDialog(onAccept = model::acknowledgeOptIn, onDecline = model::declineOptIn)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewSection(
    state: IntakeState,
    model: IntakeViewModel,
    onOpenInEditor: (kind: String, preset: FormInput) -> Unit,
) {
    Text("Review entries (nothing is selected by default)", style = MaterialTheme.typography.titleSmall)
    state.proposals.forEach { proposal ->
        val portionOverride = state.portionOverrides[proposal.tempId]
        ProposalCard(
            proposal = proposal,
            allProposals = state.proposals,
            selected = proposal.tempId in state.selected,
            selectable = state.isSelectable(proposal),
            portionOverride = portionOverride,
            sourceText = state.text,
            toggle = model::toggleSelected,
            onPickPortion = { portion -> model.setProposalPortion(proposal.tempId, portion) },
            onOpenInEditor = {
                onOpenInEditor(proposal.kind, proposalToFormInput(proposal, portionOverride))
            },
        )
    }
    if (state.unassigned.isNotEmpty()) {
        Text(
            "Unassigned text: " + state.unassigned.joinToString(" | "),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = model::commitSelected,
            enabled = state.selected.isNotEmpty() && state.enabled,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text("Save selected (${state.selected.size})")
        }
        OutlinedButton(
            onClick = model::dismissReview,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("Dismiss") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PreviewCard(state: IntakeState, preview: String, model: IntakeViewModel) {
    var showPayload by rememberSaveable { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("What will be sent", style = MaterialTheme.typography.titleSmall)
            Text("Your text", style = MaterialTheme.typography.bodySmall)
            Surface(tonalElevation = 1.dp, shape = MaterialTheme.shapes.small) {
                Text(
                    state.text,
                    modifier = Modifier.padding(8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                "Destination: ${state.destination}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                if (state.helperAvailable && state.enabled) {
                    "Sending goes only to this helper when you press Send. Nothing else leaves the phone."
                } else {
                    "Local only: nothing can be sent right now. Save as note still works offline."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { showPayload = !showPayload }) {
                Text(if (showPayload) "Hide exact complete payload" else "Show exact complete payload")
            }
            if (showPayload) {
                Surface(tonalElevation = 1.dp, shape = MaterialTheme.shapes.small) {
                    Text(
                        preview,
                        modifier = Modifier.padding(8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = model::send,
                    enabled = state.enabled && state.helperAvailable && !state.sending,
                ) { Text(if (state.sending) "Waiting..." else "Send") }
                OutlinedButton(
                    onClick = if (state.sending) model::cancelSend else model::cancelPreview,
                ) { Text("Cancel") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProposalCard(
    proposal: IntakeProposalUi,
    allProposals: List<IntakeProposalUi>,
    selected: Boolean,
    selectable: Boolean,
    portionOverride: String?,
    sourceText: String,
    toggle: (String) -> Unit,
    onPickPortion: (String?) -> Unit,
    onOpenInEditor: () -> Unit,
) {
    var showTechnical by rememberSaveable(proposal.tempId) { mutableStateOf(false) }
    val byId = allProposals.associateBy { it.tempId }
    val missingAfterOverride = if (proposal.kind == "food" && portionOverride != null) {
        proposal.missingFields - "portion"
    } else {
        proposal.missingFields
    }
    val lines = describeProposalLines(proposal, allProposals, portionOverride)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(intakeKindLabel(proposal.kind), style = MaterialTheme.typography.titleSmall)
                if (proposal.eventStatus != "completed" && proposal.eventStatus.isNotBlank()) {
                    Text(
                        humanise(proposal.eventStatus),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            lines.forEach { line ->
                Text(line, style = MaterialTheme.typography.bodyMedium)
            }
            proposal.spans.forEach { span ->
                val evidence = evidenceSlice(sourceText, span.start, span.end) ?: span.text
                Text(
                    "From: \u201c$evidence\u201d",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            proposal.resolvedTime?.let { time ->
                Text(
                    "When: ${describeResolvedTimeLocal(time)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (proposal.dependencies.isNotEmpty()) {
                val labels = proposal.dependencies.map { depId ->
                    byId[depId]?.let { describeProposalLink(it) } ?: "another entry"
                }
                Text(
                    "Linked to: ${labels.joinToString()} (select it too)",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (proposal.uncertainFields.isNotEmpty()) {
                Text(
                    "Unsure about: ${proposal.uncertainFields.joinToString { humanise(it) }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (missingAfterOverride.isNotEmpty()) {
                Text(
                    "Missing: ${missingAfterOverride.joinToString { humanise(it) }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (
                proposal.kind == "food" &&
                proposal.committable &&
                !proposal.requiresLocalConfirmation &&
                "portion" in proposal.missingFields
            ) {
                Text("Choose portion", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FOOD_PORTION_OPTIONS.forEach { (value, label) ->
                        val picked = portionOverride == value
                        FilterChip(
                            selected = picked,
                            onClick = { onPickPortion(if (picked) null else value) },
                            label = { Text(label) },
                        )
                    }
                }
            }
            when {
                proposal.requiresLocalConfirmation -> Text(
                    "Confirm this manually in its own form; intake never saves it.",
                    style = MaterialTheme.typography.bodySmall,
                )
                !proposal.committable -> Text(
                    "${humanise(proposal.eventStatus)} statements are not saved.",
                    style = MaterialTheme.typography.bodySmall,
                )
                !selectable -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = false,
                            enabled = false,
                            onClick = {},
                            label = { Text("Needs details") },
                        )
                        TextButton(
                            onClick = onOpenInEditor,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Open in editor") }
                    }
                }
                else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selected,
                        onClick = { toggle(proposal.tempId) },
                        label = { Text(if (selected) "Selected" else "Select") },
                    )
                    TextButton(
                        onClick = onOpenInEditor,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Open in editor") }
                }
            }
            if (proposal.requiresLocalConfirmation) {
                TextButton(
                    onClick = onOpenInEditor,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Open in editor") }
            }
            TextButton(
                onClick = { showTechnical = !showTechnical },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (showTechnical) "Hide technical details" else "Technical details")
            }
            if (showTechnical) {
                Surface(tonalElevation = 1.dp, shape = MaterialTheme.shapes.small) {
                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "Temp id: ${proposal.tempId}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                        )
                        proposal.resolvedTime?.let { time ->
                            Text(
                                "UTC: ${describeResolvedTime(time)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        if (proposal.dependencies.isNotEmpty()) {
                            Text(
                                "Refs: ${proposal.dependencies.joinToString { "\$temp:$it" }}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        Text(
                            proposal.payload.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun IntakeOptInDialog(onAccept: () -> Unit, onDecline: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDecline,
        title = { Text("Turn on AI intake?") },
        text = { Text(INTAKE_OPT_IN_TEXT) },
        confirmButton = { TextButton(onClick = onAccept) { Text("I understand, turn on") } },
        dismissButton = { TextButton(onClick = onDecline) { Text("Keep off") } },
    )
}

@Composable
fun IntakeSettingsSection(model: IntakeSettingsViewModel) {
    val state by model.state.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("AI intake (off by default)", style = MaterialTheme.typography.titleSmall)
            Switch(
                checked = state.enabled,
                onCheckedChange = { on -> if (on) model.requestEnable() else model.disable() },
            )
        }
        Text(
            if (state.enabled) {
                "On. Nothing is sent until you preview and press Send; the off switch here clears it."
            } else {
                "Off. Manual entry, save as note, and all recording stay local and need no helper."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (state.showOptIn) {
        IntakeOptInDialog(onAccept = model::acknowledge, onDecline = model::decline)
    }
}
