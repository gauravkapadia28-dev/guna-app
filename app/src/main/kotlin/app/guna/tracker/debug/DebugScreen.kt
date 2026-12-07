package app.guna.tracker.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.guna.tracker.GunaApp
import app.guna.tracker.analysis.lastAnalysisReport

/** Engine versions and the latest entries; a blocking error screen if the engine can't start. */
@Composable
fun DebugScreen() {
    val app = LocalContext.current.applicationContext as GunaApp
    val model: DebugViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                DebugViewModel(app.engine, { app.startup.await() }) { lastAnalysisReport(app) }
            }
        },
    )
    val state by model.state.collectAsState()
    when (val current = state) {
        DebugState.Loading -> Centered("Starting engine...")
        is DebugState.Blocked -> Centered("The engine could not start.\n\n${current.message}")
        is DebugState.Ready -> Details(current)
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
