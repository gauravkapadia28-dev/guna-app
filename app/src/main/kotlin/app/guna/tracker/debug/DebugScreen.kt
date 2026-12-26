package app.guna.tracker.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.guna.tracker.GunaApp
import app.guna.tracker.analysis.lastAnalysisReport
import app.guna.tracker.analysis.lastTriggerRuns

/**
 * The last crash, engine versions and the latest entries; a blocking error screen if the
 * engine can't start.
 */
@Composable
fun DebugScreen() {
    val app = LocalContext.current.applicationContext as GunaApp
    val model: DebugViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                DebugViewModel(
                    app.engine,
                    { lastAnalysisReport(app) },
                    app.crashLog,
                    triggerRuns = { lastTriggerRuns(app) },
                ) {
                    app.startup.await()
                }
            }
        },
    )
    val state by model.state.collectAsState()
    val crash by model.crash.collectAsState()
    LaunchedEffect(Unit) { model.refreshCrash() }
    Column(Modifier.fillMaxSize()) {
        crash?.let { CrashRecord(it, model::clearCrash) }
        when (val current = state) {
            DebugState.Loading -> Centered("Starting engine...")
            is DebugState.Blocked -> Centered("The engine could not start.\n\n${current.message}")
            is DebugState.Ready -> Details(current)
        }
    }
}

@Composable
private fun CrashRecord(record: String, clear: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp)) {
        Text("Last crash", style = MaterialTheme.typography.titleMedium)
        Text(
            record,
            maxLines = 10,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
        )
        Row {
            TextButton(onClick = { clipboard.setText(AnnotatedString(record)) }) { Text("Copy") }
            TextButton(onClick = clear) { Text("Clear") }
        }
    }
}

@Composable
private fun Centered(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Details(state: DebugState.Ready) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text("Engine ${state.info.engine}", style = MaterialTheme.typography.titleMedium)
            Text("Python ${state.info.python}")
            Text("numpy ${state.info.numpy ?: "not loaded"}")
            Text(
                "Background analysis",
                Modifier.padding(top = 16.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(state.analysis ?: "No analysis run yet")
            Text(state.backlogByPriority ?: "Backlog by priority: unknown")
            Text(
                "Triggers",
                Modifier.padding(top = 16.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            if (state.triggers.isEmpty()) Text("No trigger runs yet")
            state.triggers.forEach { Text(it) }
            Text(
                "Latest entries",
                Modifier.padding(top = 16.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            state.entriesError?.let { Text("Could not read entries ($it)") }
            if (state.entriesError == null && state.entries.isEmpty()) Text("No entries yet")
        }
        items(state.entries) { Text("${it.occurred}  ${it.kind}  (${it.source})") }
    }
}
