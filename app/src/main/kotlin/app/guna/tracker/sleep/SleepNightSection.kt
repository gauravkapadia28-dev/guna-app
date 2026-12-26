package app.guna.tracker.sleep

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.ui.PickTime
import java.time.Instant
import java.time.ZoneId

/**
 * A sleep's three sources side by side (ADR-009 section 4): him, the phone, the watch. Nothing
 * is averaged. [saved] is called after the sleep has a new version, so the screen can reload.
 */
@Composable
fun SleepNightSection(model: SleepNightViewModel, saved: () -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    when (val current = state) {
        SleepNightState.Loading -> Text("Loading the sleep sources...")
        is SleepNightState.Failed -> Text(current.message)
        is SleepNightState.Ready -> {
            LaunchedEffect(current.saves) { if (current.saves > 0) saved() }
            Sources(current, model)
        }
    }
}

@Composable
private fun Sources(state: SleepNightState.Ready, model: SleepNightViewModel) {
    val zone = ZoneId.systemDefault()
    val night = state.night
    var picking by rememberSaveable { mutableStateOf<Int?>(null) }
    var pickingStart by rememberSaveable { mutableStateOf(true) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Sleep sources", style = MaterialTheme.typography.titleMedium)
        if (night.intervalAvailable) {
            night.agreement.mapNotNull { disagreeNote(it) }.forEach {
                Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        state.message?.let { Text(it) }

        SourceCard("You") {
            if (night.intervalAvailable) {
                SourceLines(night.entry, zone)
            } else {
                Text("Times unknown")
                Text("Awakenings: ${describeAwakenings(night.entry.awakenings)}")
                night.entry.bouts.forEach { Text("${describeBout(it, zone)} (${fromName(it.from)})") }
            }
            if (!night.entry.confirmed) Text("Not confirmed")
        }

        SourceCard("Phone") {
            if (!night.intervalAvailable) {
                Text(INTERVAL_UNKNOWN_TEXT)
                Text("Awakenings: ${describeAwakenings(night.phone.awakenings)}")
            } else {
                val reason = phoneReasonText(night.phone)
                if (reason != null) {
                    Text(reason)
                    Text("Awakenings: ${describeAwakenings(night.phone.awakenings)}")
                } else if (night.entry.version == null) {
                    Text("Awakenings: ${describeAwakenings(night.phone.awakenings)}")
                    Text("Read-only: sleep version unavailable.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    night.phone.bouts.forEach { Text("${describeBout(it, zone)} (${fromName(it.from)})") }
                } else {
                    Text("Awakenings: ${describeAwakenings(night.phone.awakenings)}")
                    Text("Not confirmed", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.proposed.isEmpty()) Text("All proposed wake times are dropped.")
                    state.proposed.forEachIndexed { index, bout ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                modifier = Modifier.heightIn(min = 48.dp),
                                enabled = !state.busy,
                                onClick = {
                                    pickingStart = true
                                    picking = index
                                },
                            ) { Text(clockText(bout.start, zone)) }
                            Text("to")
                            TextButton(
                                modifier = Modifier.heightIn(min = 48.dp),
                                enabled = !state.busy,
                                onClick = {
                                    pickingStart = false
                                    picking = index
                                },
                            ) { Text(clockText(bout.end, zone)) }
                            TextButton(
                                modifier = Modifier.heightIn(min = 48.dp),
                                enabled = !state.busy,
                                onClick = { model.drop(index) },
                            ) { Text("Drop") }
                        }
                    }
                    Button(
                        modifier = Modifier.heightIn(min = 48.dp),
                        enabled = !state.busy && state.proposed.isNotEmpty(),
                        onClick = model::useWakeTimes,
                    ) { Text("Use these wake times") }
                    if (!night.entry.confirmed) {
                        Text(
                            "This also confirms the sleep.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                night.phone.unknownMinutes?.takeIf { it > 0 }?.let {
                    Text("About ${it.toLong()} minutes had no phone record.")
                }
            }
        }

        SourceCard("Watch (Health Connect)") {
            val watch = night.healthConnect
            if (watch == null) {
                Text(NO_WATCH_TEXT)
            } else {
                SourceLines(watch, zone)
                if (!watch.confirmed) Text("Not confirmed")
            }
        }
    }
    val index = picking
    val bout = index?.let { state.proposed.getOrNull(it) }
    if (night.canUseWakeTimes && index != null && bout != null) {
        val at = if (pickingStart) bout.start else bout.end
        PickTime(
            at.atZone(zone).toLocalTime(),
            { picking = null },
        ) { time ->
            // The picked clock time keeps the date of the end it replaces.
            val moved: Instant = at.atZone(zone).toLocalDate().atTime(time).atZone(zone).toInstant()
            if (pickingStart) model.setStart(index, moved) else model.setEnd(index, moved)
        }
    }
}

@Composable
private fun SourceCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

@Composable
private fun SourceLines(source: SleepSource, zone: ZoneId) {
    Text(describeInterval(source.start, source.end, zone))
    Text("Awakenings: ${describeAwakenings(source.awakenings)}")
    source.bouts.forEach { Text("${describeBout(it, zone)} (${fromName(it.from)})") }
}
