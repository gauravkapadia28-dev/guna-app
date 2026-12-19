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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.guna.tracker.intake.IntakeProposalUi
import app.guna.tracker.intake.IntakeSettingsViewModel
import app.guna.tracker.intake.IntakeState
import app.guna.tracker.intake.IntakeViewModel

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
fun IntakeScreen(model: IntakeViewModel) {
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
                "Nothing is sent. Manual entry and Save as note always work offline."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!state.helperAvailable) {
            Text(
                "No intake helper is installed, so sending stays unavailable.",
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
            enabled = state.proposals.isEmpty(),
        )
        if (state.sensitiveHints.isNotEmpty()) {
            Text(
                "Sensitive text (${state.sensitiveHints.joinToString()}): " +
                    "defaults to manual handling; nothing is selected automatically.",
                color = MaterialTheme.colorScheme.secondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = model::saveAsNote, enabled = state.text.isNotBlank()) {
                Text("Save as note")
            }
            Button(
                onClick = model::buildPreview,
                enabled = state.text.isNotBlank() && !state.sending,
            ) { Text("Preview outbound payload") }
        }
        state.preview?.let { preview -> PreviewCard(state, preview, model) }
        if (state.proposals.isNotEmpty()) {
            ReviewSection(state, model)
        }
    }
    if (state.showOptIn) {
        IntakeOptInDialog(onAccept = model::acknowledgeOptIn, onDecline = model::declineOptIn)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewSection(state: IntakeState, model: IntakeViewModel) {
    Text("Review proposals (nothing is selected by default)", style = MaterialTheme.typography.titleSmall)
    state.proposals.forEach { proposal ->
        ProposalCard(proposal, proposal.tempId in state.selected, model::toggleSelected)
    }
    if (state.unassigned.isNotEmpty()) {
        Text(
            "Unassigned text: " + state.unassigned.joinToString(" | "),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = model::commitSelected, enabled = state.selected.isNotEmpty()) {
            Text("Save selected (${state.selected.size})")
        }
        OutlinedButton(onClick = model::dismissReview) { Text("Dismiss") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PreviewCard(state: IntakeState, preview: String, model: IntakeViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Exact outbound payload", style = MaterialTheme.typography.titleSmall)
            Text("Destination: ${state.destination}", style = MaterialTheme.typography.bodySmall)
            Surface(tonalElevation = 1.dp, shape = MaterialTheme.shapes.small) {
                Text(
                    preview,
                    modifier = Modifier.padding(8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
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

@Composable
private fun ProposalCard(proposal: IntakeProposalUi, selected: Boolean, toggle: (String) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(proposal.kind.replace('_', ' '), style = MaterialTheme.typography.titleSmall)
            Text(proposal.payload.toString(), style = MaterialTheme.typography.bodySmall)
            Text(
                "status: ${proposal.eventStatus}" +
                    (proposal.timePhrase?.let { " · time: $it" } ?: "") +
                    if (proposal.uncertainFields.isNotEmpty()) {
                        " · unsure: ${proposal.uncertainFields.joinToString()}"
                    } else {
                        ""
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (proposal.missingFields.isNotEmpty()) {
                Text(
                    "Missing: ${proposal.missingFields.joinToString()}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            when {
                proposal.requiresLocalConfirmation -> Text(
                    "Confirm this manually in its own form; intake never saves it.",
                    style = MaterialTheme.typography.bodySmall,
                )
                !proposal.committable -> Text(
                    "${proposal.eventStatus} statements are not saved.",
                    style = MaterialTheme.typography.bodySmall,
                )
                !proposal.selectable -> Text(
                    "Needs local review or an edit before it can be saved.",
                    style = MaterialTheme.typography.bodySmall,
                )
                else -> FilterChip(
                    selected = selected,
                    onClick = { toggle(proposal.tempId) },
                    label = { Text(if (selected) "Selected" else "Select") },
                )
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
