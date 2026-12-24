package app.guna.tracker.quick

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The zone a mark was made in, or the phone's if that name is no longer known. */
fun markZone(mark: Mark): ZoneId = runCatching { ZoneId.of(mark.zone) }.getOrDefault(ZoneId.systemDefault())

fun markDate(mark: Mark): LocalDate = mark.at.atZone(markZone(mark)).toLocalDate()

/** Date and time as he saw them; a test mark shows the second. */
fun markTime(mark: Mark): String = DateTimeFormatter
    .ofPattern(if (mark.trial) "EEE d MMM yyyy, HH:mm:ss" else "EEE d MMM yyyy, HH:mm", Locale.ENGLISH)
    .format(mark.at.atZone(markZone(mark)))

fun markDetail(mark: Mark): String? = when {
    mark.trial -> if (mark.whileLocked) "Test · phone locked" else "Test · phone unlocked"
    mark.whileLocked -> "kept while locked"
    else -> null
}

/** Kept times, newest first. [sayWhat] opens the record picker for one of them. */
@Composable
fun QuickMarksScreen(model: QuickMarksViewModel, sayWhat: (Mark) -> Unit) {
    val state by model.state.collectAsState()
    val message by model.message.collectAsState()
    var discarding by rememberSaveable { mutableStateOf<String?>(null) }

    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text("Kept times", style = MaterialTheme.typography.headlineSmall) }
        message?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        if (state.marks.isEmpty()) item { Text("No kept times.") }
        items(state.marks.sortedByDescending { it.at }, key = { it.id }) { mark ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(markTime(mark))
                    markDetail(mark)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!mark.trial) {
                            TextButton(
                                onClick = { sayWhat(mark) },
                                modifier = Modifier.heightIn(min = 48.dp)
                                    .semantics { contentDescription = "Say what ${markTime(mark)} was" },
                            ) { Text("Say what it was") }
                        }
                        TextButton(
                            onClick = { discarding = mark.id },
                            modifier = Modifier.heightIn(min = 48.dp)
                                .semantics { contentDescription = "Discard ${markTime(mark)}" },
                        ) { Text("Discard") }
                    }
                }
            }
        }
    }

    discarding?.let { id ->
        AlertDialog(
            onDismissRequest = { discarding = null },
            title = { Text("Discard this time?") },
            text = { Text("It can't be brought back.") },
            confirmButton = {
                TextButton(onClick = { model.discard(id); discarding = null }) { Text("Discard") }
            },
            dismissButton = { TextButton(onClick = { discarding = null }) { Text("Cancel") } },
        )
    }
}
