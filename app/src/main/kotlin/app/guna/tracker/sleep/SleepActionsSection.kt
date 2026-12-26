package app.guna.tracker.sleep

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.ui.PickTime
import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val clockTime: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/**
 * What he can do with a sleep or a restedness rating (ADR-015). Shown on the detail screen, also
 * for a removed entry, so the undo of the action that removed it stays in reach.
 */
@Composable
fun SleepActionsSection(model: SleepActionsViewModel, saved: () -> Unit, open: (String) -> Unit) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    LaunchedEffect(state.saves) { if (state.saves > 0) saved() }
    val entry = state.entry
    if (state.loading || (entry == null && state.message == null)) return
    var linking by remember { mutableStateOf<EntryVersion?>(null) }
    var joining by remember { mutableStateOf<EntryVersion?>(null) }
    var splitting by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        state.message?.let {
            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (state.canUndo) {
            OutlinedButton(onClick = model::undo, enabled = !state.busy) { Text("Undo") }
        }
        if (entry != null) {
            state.linkedTo?.let { sleep ->
                Text("This rating is about", style = MaterialTheme.typography.titleSmall)
                Choice(describeSleepChoice(sleep) + if (sleep.retracted) " · removed" else "") {
                    open(sleep.entryId)
                }
                if (!entry.retracted) {
                    TextButton(onClick = model::unlink, enabled = !state.busy) { Text("Unlink") }
                }
            }
            if (state.ratings.isNotEmpty()) {
                Text("Your ratings of this sleep", style = MaterialTheme.typography.titleSmall)
                state.ratings.forEach { rating ->
                    Choice("Restedness ${restedness(rating)}/5") { open(rating.entryId) }
                }
            }
            if (state.linkChoices.isNotEmpty()) {
                Text("Link to a recorded sleep", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Or leave it separate. It counts either way.",
                    style = MaterialTheme.typography.bodySmall,
                )
                state.linkChoices.forEach { Choice(describeSleepChoice(it), !state.busy) { linking = it } }
            }
            if (isSleepSession(entry) && !entry.retracted) {
                OutlinedButton(onClick = { splitting = true }, enabled = !state.busy) {
                    Text("Split into two sleeps")
                }
                if (state.joinChoices.isNotEmpty()) {
                    Text("Join with a sleep close by", style = MaterialTheme.typography.titleSmall)
                    state.joinChoices.forEach { Choice(describeSleepChoice(it), !state.busy) { joining = it } }
                }
            }
        }
    }

    linking?.let { sleep ->
        Ask(
            title = "Link this rating?",
            text = "Attach your ${entry?.let(::restedness)}/5 restedness rating to this sleep? " +
                "Nothing is copied to other sessions.\n\n${describeSleepChoice(sleep)}",
            yes = if (sleep.confirmed) "Link" else "Link and confirm",
            no = "Leave separate",
            close = { linking = null },
        ) { model.link(sleep) }
    }
    joining?.let { other ->
        val gap = entry?.let { gapBetween(it.occurred, other.occurred) } ?: Duration.ZERO
        val between = if (gap.isZero) {
            "The later record is removed and stays in history."
        } else {
            "The ${minutesText(gap)} between them is recorded as awake. If you don't know what " +
                "happened then, leave them apart. The later record is removed and stays in history."
        }
        Ask(
            title = "Join these sleeps?",
            text = "${describeSleepChoice(other)}\n\n$between",
            yes = if (gap.isZero) "Join" else "I was awake, join",
            no = "Leave apart",
            close = { joining = null },
        ) { model.join(other) }
    }
    if (splitting && entry != null) {
        SplitDialog(entry, { splitting = false }) { wake, asleep ->
            model.split(wake, asleep, zoneOf(entry))
        }
    }
}

private fun minutesText(gap: Duration): String =
    if (gap.toHours() > 0) "${gap.toHours()} h ${(gap.toMinutes() % 60).toInt()} min" else "${gap.toMinutes()} min"

private fun zoneOf(entry: EntryVersion): ZoneId =
    runCatching { ZoneId.of(entry.occurred.tz) }.getOrDefault(ZoneId.systemDefault())

@Composable
private fun Choice(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(text, Modifier.fillMaxWidth())
    }
}

@Composable
private fun Ask(
    title: String,
    text: String,
    yes: String,
    no: String,
    close: () -> Unit,
    confirmed: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        confirmButton = {
            TextButton(onClick = {
                close()
                confirmed()
            }) { Text(yes) }
        },
        dismissButton = { TextButton(onClick = close) { Text(no) } },
        title = { Text(title) },
        text = { Text(text) },
    )
}

/** Two clock times inside the sleep. Both start unset: nothing is suggested. */
@Composable
private fun SplitDialog(
    entry: EntryVersion,
    close: () -> Unit,
    split: (wake: LocalTime, asleep: LocalTime) -> Unit,
) {
    var wake by remember { mutableStateOf<LocalTime?>(null) }
    var asleep by remember { mutableStateOf<LocalTime?>(null) }
    var picking by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        confirmButton = {
            TextButton(
                enabled = wake != null && asleep != null,
                onClick = {
                    close()
                    split(wake!!, asleep!!)
                },
            ) { Text(if (entry.confirmed) "Split" else "Split and confirm") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
        title = { Text("Split into two sleeps") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(describeOccurred(entry.occurred, entry.kind))
                OutlinedButton(onClick = { picking = "wake" }) {
                    Text("Woke up at ${wake?.format(clockTime) ?: "…"}")
                }
                OutlinedButton(onClick = { picking = "asleep" }) {
                    Text("Asleep again at ${asleep?.format(clockTime) ?: "…"}")
                }
                Text(
                    "A restedness rating stays with the first sleep. A count of awakenings is " +
                        "left unknown on both, unless it was zero.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
    )
    picking?.let { which ->
        val middle = entry.occurred.start
            .plus(Duration.between(entry.occurred.start, entry.occurred.end).dividedBy(2))
            .atZone(zoneOf(entry)).toLocalTime()
        PickTime((if (which == "wake") wake else asleep) ?: wake ?: middle, { picking = null }) {
            if (which == "wake") wake = it else asleep = it
        }
    }
}
