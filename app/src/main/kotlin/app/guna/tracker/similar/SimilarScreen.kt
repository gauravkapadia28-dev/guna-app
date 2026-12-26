package app.guna.tracker.similar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.describeOccurred

/** The earlier times he did the same thing and what followed each; it only shows, never advises. */
@Composable
fun SimilarScreen(model: SimilarViewModel) {
    val state by model.state.collectAsState()
    LaunchedEffect(model) { model.refresh() }
    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text(SIMILAR_TITLE, style = MaterialTheme.typography.titleLarge) }
        when (val current = state) {
            SimilarState.Loading -> item { Text("Loading...") }
            is SimilarState.Failed -> item { Text(current.message) }
            is SimilarState.Shown -> {
                item { CurrentCard(current) }
                current.note?.let { note -> item { Text(note) } }
                if (current.groups.isEmpty()) item { Text(NO_EARLIER) }
                current.groups.forEach { group ->
                    item { Text(group.heading, style = MaterialTheme.typography.titleMedium) }
                    items(group.rows) { row -> RowCard(row) }
                }
            }
        }
    }
}

@Composable
private fun CurrentCard(shown: SimilarState.Shown) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(THIS_TIME_HEADING, style = MaterialTheme.typography.titleMedium)
            currentLines(shown).forEach { Text(it) }
        }
    }
}

@Composable
private fun RowCard(row: SimilarExposure) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(describeOccurred(row.occurred), style = MaterialTheme.typography.titleSmall)
            rowLines(row).forEach { Text(it) }
        }
    }
}
