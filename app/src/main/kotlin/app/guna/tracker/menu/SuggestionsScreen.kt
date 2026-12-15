package app.guna.tracker.menu

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import app.guna.tracker.ui.Message

/** The small label beside a member's name (design: what each item is for). */
internal fun roleLabel(role: String): String = when (role) {
    "anchor" -> "Main"
    "support" -> "Support"
    "compensator" -> "Balances"
    else -> role
}

/** How a logged member reads back. */
internal fun loggedLabel(status: String): String =
    if (status == STATUS_DONE) "done" else "not done"

/** The G1 watch (hard rule 5): a week of watching for signs of a high. */
internal fun watchLine(days: Int): String =
    "Afterwards, watch for signs of a high for $days days."

/** A dependency line, e.g. "Needs: a dry morning (not in the rains)". */
internal fun needsLine(dependency: Dependency): String =
    "Needs: ${dependency.needs}" + (dependency.note?.let { " ($it)" } ?: "")

@Composable
fun SuggestionsScreen(model: SuggestionsViewModel, warnings: WarningsViewModel) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    when (val current = state) {
        SuggestionsState.Loading -> Message("Starting engine...")
        is SuggestionsState.Failed -> Message("Suggestions aren't available: ${current.message}")
        is SuggestionsState.Ready -> MenuContent(current, warnings) { id, status ->
            model.log(id, status)
            warnings.refresh()
        }
    }
}

@Composable
private fun MenuContent(
    state: SuggestionsState.Ready,
    warnings: WarningsViewModel,
    log: (String, String) -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Suggestions", style = MaterialTheme.typography.headlineSmall)
        state.menu.stateText?.let { Text(it) }
        if (state.menu.sets.isEmpty()) {
            Text("Nothing to suggest right now.")
            if (state.menu.missing.isNotEmpty()) {
                Text(
                    state.menu.missing.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        state.menu.sets.forEach { set -> SetCard(set, state.logged, log) }
        HeldBackList(state.menu.heldBack)
        WarningsSection(warnings)
    }
}

/** Measures held back while a doṣa reads low: collapsed until tapped. */
@Composable
private fun HeldBackList(heldBack: List<HeldBack>) {
    if (heldBack.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }) {
        Text("Held back today (${heldBack.size})")
    }
    if (open) {
        heldBack.forEach { row ->
            Text("${row.label}: ${row.reason}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SetCard(set: MenuSet, logged: Map<String, String>, log: (String, String) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            set.members.forEach { member -> MemberBlock(member, logged[member.id], log) }
            set.purityText?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun MemberBlock(member: Member, logged: String?, log: (String, String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(member.english, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(8.dp))
            Text(roleLabel(member.role), style = MaterialTheme.typography.labelMedium)
        }
        member.stepText?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        member.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (member.sources.isNotEmpty()) {
            var open by remember(member.id) { mutableStateOf(false) }
            TextButton(onClick = { open = !open }) { Text("Sources") }
            if (open) {
                member.sources.forEach { SourceLine(it) }
            }
        }
        member.dependencies.forEach {
            Text(needsLine(it), style = MaterialTheme.typography.bodySmall)
        }
        member.watchDays?.let { Text(watchLine(it), style = MaterialTheme.typography.bodySmall) }
        if (logged == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { log(member.id, STATUS_DONE) }) { Text("Did it") }
                FilledTonalButton(onClick = { log(member.id, STATUS_NOT_DONE) }) { Text("Didn't") }
            }
        } else {
            Text("Logged: ${loggedLabel(logged)}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SourceLine(source: Source) {
    when (source) {
        is Source.Classical -> Text(
            listOf(source.text, source.verse).filter { it.isNotBlank() }.joinToString(" "),
            style = MaterialTheme.typography.bodySmall,
        )
        is Source.Study -> {
            val uriHandler = LocalUriHandler.current
            Text(
                source.study,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { uriHandler.openUri(source.url) },
            )
        }
    }
}
