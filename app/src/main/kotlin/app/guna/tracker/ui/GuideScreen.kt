package app.guna.tracker.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.guide.GuidePage
import app.guna.tracker.guide.GuideState
import app.guna.tracker.guide.GuideViewModel

/** Searchable offline guide (W4-3): bundled pages, local search, no remote service or AI. */
@Composable
fun GuideScreen(model: GuideViewModel, close: () -> Unit = {}) {
    val state by model.state.collectAsState()
    // System Back inside a guide page returns to the list first; Back on the list leaves help.
    BackHandler(enabled = state.selected != null) { model.backToList() }
    when {
        state.loading -> Message("Loading guide...")
        state.error != null -> Message(state.error.orEmpty())
        state.selected != null -> PageDetail(state.selected!!, model::backToList)
        else -> GuideList(state, model::setQuery, model::select)
    }
}

@Composable
private fun GuideList(state: GuideState, setQuery: (String) -> Unit, select: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Guide", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Bundled offline help. Nothing here calls a service or a model.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = state.query,
            onValueChange = setQuery,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Search: record, spice, watch, undo, privacy") },
        )
        if (state.results.isEmpty()) {
            Text("No matching guide page.")
        }
        state.results.forEach { page ->
            Card(onClick = { select(page.id) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(page.title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${page.destinationLabel} · minimum: ${page.minimumAnswers}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                    )
                }
            }
        }
    }
}

@Composable
private fun PageDetail(page: GuidePage, back: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(onClick = back) { Text("← All guide pages") }
        Text(page.title, style = MaterialTheme.typography.headlineSmall)
        Section("Where", page.destinationLabel)
        Section("Tap path", page.tapPath.joinToString(" → "))
        Section("Minimum answers", page.minimumAnswers)
        Section(
            "Synthetic example",
            "${page.exampleKind}: ${page.examplePayload}",
        )
        Section("What gets saved", page.getsSaved)
        Section("What stays unknown", page.staysUnknown)
        Section("How to repair it", page.howToRepair)
        Section("Retention and retraction", page.retention)
        Section("Privacy", page.privacyNotes)
        if (page.relatedFields.isNotEmpty()) {
            Section("Related fields", page.relatedFields.joinToString())
        }
    }
}

@Composable
private fun Section(title: String, body: String) {
    if (body.isBlank()) return
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(body, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Contextual guide links for Today, forms, drafts and privacy settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GuideLinksSection(openGuide: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Guide", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { openGuide("record_the_minimum") }) {
                Text("Record the minimum")
            }
            TextButton(onClick = { openGuide("repeat_and_vary_one_dish") }) {
                Text("Repeat & vary a dish")
            }
            TextButton(onClick = { openGuide("merge_a_watch_draft") }) {
                Text("Merge a Watch draft")
            }
            TextButton(onClick = { openGuide("inspect_intake_payload") }) {
                Text("What AI intake sends")
            }
            TextButton(onClick = { openGuide("privacy_exceptions_and_retention") }) {
                Text("Privacy & retention")
            }
        }
    }
}
