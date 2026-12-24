package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.DraftRow
import app.guna.tracker.entry.DraftsViewModel
import app.guna.tracker.entry.EXERCISE_EFFORTS
import app.guna.tracker.entry.SLEEP_KIND
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.describePayload
import app.guna.tracker.entry.editText
import app.guna.tracker.entry.formatSleepSummaryLines
import app.guna.tracker.entry.parseDraftTime
import app.guna.tracker.entry.sleepBoutsValidationError
import app.guna.tracker.entry.sleepDurationSummary
import app.guna.tracker.entry.wakeBoutsCountDisagreement
import app.guna.tracker.entry.zoneOfDraft
import app.guna.tracker.sleep.WAKE_BOUTS_KEY
import app.guna.tracker.sleep.describeBout
import app.guna.tracker.sleep.fromName
import app.guna.tracker.sleep.parseBouts
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

@Composable
fun DraftsScreen(
    model: DraftsViewModel,
    edit: (kind: String, entryId: String) -> Unit,
    onOpenGuide: (String) -> Unit = {},
) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Drafts", style = MaterialTheme.typography.headlineSmall)
                Text("Detected, not yet counted.")
                TextButton(onClick = { onOpenGuide("merge_a_watch_draft") }) {
                    Text("How drafts and merging work")
                }
                state.message?.let {
                    Text(it, color = MaterialTheme.colorScheme.primary)
                }
                if (state.conflictEntryId != null && state.rows.none { it.entry.entryId == state.conflictEntryId }) {
                    ConflictBanner(
                        message = state.error ?: "This record changed since you opened it.",
                        onReview = model::reviewUpdatedRecord,
                    )
                } else {
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                if (!state.loading && state.rows.isEmpty()) Text("No drafts.")
            }
        }
        items(state.rows, key = { it.entry.entryId }) { row ->
            Draft(
                row = row,
                model = model,
                reviewGeneration = state.reviewGeneration,
                isConflict = state.conflictEntryId == row.entry.entryId,
                edit = edit,
            )
        }
    }
}

@Composable
private fun ConflictBanner(message: String, onReview: () -> Unit) {
    Surface(
        tonalElevation = 2.dp,
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
            TextButton(onClick = onReview) { Text("Review updated record") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Draft(
    row: DraftRow,
    model: DraftsViewModel,
    reviewGeneration: Int,
    isConflict: Boolean,
    edit: (String, String) -> Unit,
) {
    val entry = row.entry
    val isSleep = entry.kind == SLEEP_KIND
    val zone = zoneOfDraft(entry)
    // Key on entryId + reviewGeneration (NOT entry.version) so a concurrent version bump never
    // wipes the user's unsaved edits; edits only reset when the user explicitly reviews updated data.
    var timing by rememberSaveable(entry.entryId) { mutableStateOf(false) }
    var start by rememberSaveable(entry.entryId, reviewGeneration) {
        mutableStateOf(editText(entry, entry.occurred.start))
    }
    var end by rememberSaveable(entry.entryId, reviewGeneration) {
        mutableStateOf(editText(entry, entry.occurred.end))
    }
    val asksEffort = entry.draftIncomplete && entry.kind == "exercise"
    var effort by rememberSaveable(entry.entryId, reviewGeneration) { mutableStateOf<String?>(null) }

    val candidateStart = if (timing) parseDraftTime(entry, start, entry.occurred.start) else entry.occurred.start
    val candidateEnd = if (timing) parseDraftTime(entry, end, entry.occurred.end) else entry.occurred.end
    val candidateOccurred = if (candidateStart != null && candidateEnd != null) {
        entry.occurred.copy(start = candidateStart, end = candidateEnd)
    } else {
        null
    }
    val sleepRawBouts = if (isSleep) entry.payload[WAKE_BOUTS_KEY] as? JsonArray else null
    val sleepBouts = sleepRawBouts?.let { parseBouts(it) }
    val excludedError = if (isSleep && candidateOccurred != null) {
        sleepBoutsValidationError(candidateOccurred.start, candidateOccurred.end, sleepBouts, zone)
    } else {
        null
    }
    val timeChanged = candidateStart != entry.occurred.start || candidateEnd != entry.occurred.end

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.label, style = MaterialTheme.typography.titleMedium)
            Text(describeOccurred(entry.occurred, entry.kind))
            if (isSleep) {
                if (entry.occurred.precision == "within_30min") {
                    Text(
                        "Approximate range (within 30 min) — kept approximate unless changed in details.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val displayedPayload = JsonObject(entry.payload - WAKE_BOUTS_KEY)
                describePayload(displayedPayload).forEach { Text(it) }
                if (sleepRawBouts != null) {
                    if (sleepBouts.isNullOrEmpty()) {
                        Text("Awake periods: none confirmed", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("In bed awake periods:", style = MaterialTheme.typography.bodySmall)
                        sleepBouts.forEach { bout ->
                            Text(
                                "• ${describeBout(bout, zone)} (${fromName(bout.from)})",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                val explicitCount = (entry.payload["awakenings"] as? JsonPrimitive)
                    ?.takeIf { !it.isString }
                    ?.intOrNull
                wakeBoutsCountDisagreement(explicitCount, sleepBouts)?.let { note ->
                    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                }
                val summaryOccurred = candidateOccurred ?: entry.occurred
                val summary = sleepDurationSummary(summaryOccurred, entry.payload)
                formatSleepSummaryLines(summary).forEach { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall)
                }
            } else {
                val displayedPayload = if (asksEffort) JsonObject(entry.payload - "intensity") else entry.payload
                describePayload(displayedPayload).forEach { Text(it) }
            }
            if (asksEffort) {
                if (entry.payload.containsKey("intensity")) {
                    Text(
                        "Effort: not confirmed yet (placeholder from an older import is ignored).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("Effort for this session (asked once)", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EXERCISE_EFFORTS.forEach { (value, label) ->
                        FilterChip(
                            selected = effort == value,
                            onClick = { effort = value },
                            label = { Text(label) },
                        )
                    }
                }
            }
            if (timing) {
                OutlinedTextField(start, { start = it }, label = { Text("Start") }, singleLine = true)
                OutlinedTextField(end, { end = it }, label = { Text("End") }, singleLine = true)
            }
            excludedError?.let {
                Text(
                    "Cannot save yet: $it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (isConflict) {
                ConflictBanner(
                    message = "This record changed since you opened it. Your edits are kept below.",
                    onReview = model::reviewUpdatedRecord,
                )
            }
            row.duplicates.forEach { duplicate ->
                Text("Possible duplicate of your entry at ${duplicate.description}")
                TextButton(
                    onClick = {
                        model.merge(entry.entryId, duplicate.entryId, entry.version, duplicate.version)
                    },
                ) {
                    Text("Merge into it")
                }
            }
            if (isSleep) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (timing) {
                        OutlinedButton(
                            enabled = excludedError == null && timeChanged,
                            onClick = { model.saveDraftChanges(entry, start, end) },
                        ) { Text("Save draft changes") }
                    }
                    Button(
                        enabled = excludedError == null,
                        onClick = {
                            if (timing) {
                                model.confirm(entry, start, end)
                            } else {
                                model.confirm(entry)
                            }
                        },
                    ) { Text("Confirm sleep") }
                    TextButton(onClick = { model.dismiss(entry.entryId, entry.version) }) { Text("Dismiss") }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !asksEffort || effort != null,
                        onClick = {
                            if (timing) {
                                model.confirm(entry, start, end, effort)
                            } else {
                                model.confirm(entry, effort = effort)
                            }
                        },
                    ) { Text("Confirm") }
                    TextButton(onClick = { model.dismiss(entry.entryId, entry.version) }) { Text("Dismiss") }
                }
            }
            Row {
                TextButton(onClick = { timing = !timing }) { Text("Change time") }
                TextButton(onClick = { edit(entry.kind, entry.entryId) }) { Text("Change details") }
            }
        }
    }
}
