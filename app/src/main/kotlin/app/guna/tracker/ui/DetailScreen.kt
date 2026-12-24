package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.DAY_SPAN
import app.guna.tracker.entry.DetailState
import app.guna.tracker.entry.DetailViewModel
import app.guna.tracker.entry.EntryVersion
import app.guna.tracker.entry.FOOD_AFTER_KIND
import app.guna.tracker.entry.FOOD_KIND
import app.guna.tracker.entry.SLEEP_KIND
import app.guna.tracker.entry.describeLogged
import app.guna.tracker.entry.describeOccurred
import app.guna.tracker.entry.describePayload
import app.guna.tracker.entry.firstFoodItem
import app.guna.tracker.entry.spanOf
import app.guna.tracker.entry.sparseFoodLabel
import app.guna.tracker.practice.PRACTICE_LINK_KINDS
import app.guna.tracker.similar.SIMILAR_TITLE
import app.guna.tracker.similar.hasSimilarView
import java.time.LocalDate
import java.time.ZoneId

@Composable
fun DetailScreen(
    model: DetailViewModel,
    edit: (kind: String) -> Unit,
    howDidItSit: () -> Unit,
    /** Opens "How strongly now?" for the entry shown; only offered on an exposure. */
    effectCheck: () -> Unit = {},
    /** Opens "Earlier times like this" for an exposure (ADR-010 section 3). */
    earlierTimes: () -> Unit = {},
    /** The sleep sources (ADR-009); shown for a sleep. [refresh] reloads this screen. */
    sleepSources: @Composable (refresh: () -> Unit) -> Unit = {},
    /** Linking, splitting and joining (ADR-015); shown for a sleep, also a removed one. */
    sleepActions: @Composable (refresh: () -> Unit) -> Unit = {},
    /** Linking a walk and a practice (ADR-016); shown for an exercise or a practice. */
    practiceLinks: @Composable (refresh: () -> Unit) -> Unit = {},
    /** Opens the descriptive spice/after-meal comparison for a dish (W2-4). */
    compareVariations: (String?) -> Unit = {},
) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }
    when (val current = state) {
        DetailState.Loading -> Message("Loading...")
        is DetailState.Failed -> Message(current.message)
        is DetailState.Ready ->
            Details(
                current,
                model::retract,
                howDidItSit,
                effectCheck,
                earlierTimes,
                SpanActions(model::endEarlier, model::notThisDay),
                { if (current.current.kind == SLEEP_KIND) sleepSources(model::refresh) },
                { if (current.current.kind == SLEEP_KIND) sleepActions(model::refresh) },
                { if (current.current.kind in PRACTICE_LINK_KINDS) practiceLinks(model::refresh) },
                model::answerHunch,
                model::fixMealRef,
                compareVariations,
            ) { edit(current.current.kind) }
    }
}

@Composable
private fun Details(
    state: DetailState.Ready,
    retract: () -> Unit,
    howDidItSit: () -> Unit,
    effectCheck: () -> Unit,
    earlierTimes: () -> Unit,
    spanActions: SpanActions,
    sleepSources: @Composable () -> Unit,
    sleepActions: @Composable () -> Unit,
    practiceLinks: @Composable () -> Unit,
    answerHunch: (Boolean) -> Unit,
    fixMeal: (String) -> Unit,
    compareVariations: (String?) -> Unit,
    edit: () -> Unit,
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    var pendingRelink by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
    var pickEnd by rememberSaveable { mutableStateOf(false) }
    var pickOff by rememberSaveable { mutableStateOf(false) }
    val isSpan = state.current.occurred.precision == DAY_SPAN
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(state.label, style = MaterialTheme.typography.headlineSmall)
        if (state.current.retracted) Text("Retracted")
        Version(state.current, state.medicineNames, state.mealNames, state.exposureNames)
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.mealProblem?.let { problem ->
            if (state.current.kind == FOOD_AFTER_KIND) {
                Text(problem, color = MaterialTheme.colorScheme.error)
                if (!state.current.retracted) {
                    state.mealChoices.forEach { choice ->
                        TextButton(onClick = { pendingRelink = choice.entryId to choice.description }) {
                            Text("Relink to ${choice.description}")
                        }
                    }
                }
            }
        }
        // Both read the entry themselves, so a new version starts them again.
        key(state.current.version) {
            if (!state.current.retracted) sleepSources()
            sleepActions()
            if (!state.current.retracted) practiceLinks()
        }
        state.answerNote?.let { Text(it) }
        if (state.answerDue) {
            // Shown only because he opened this hunch; nothing asks him to (hard rule 3).
            Text("Did it happen?", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { answerHunch(true) }) { Text("Yes") }
                Button(onClick = { answerHunch(false) }) { Text("No") }
            }
        }
        if (!state.current.retracted) {
            if (state.current.kind == FOOD_KIND) {
                if (state.canHowDidItSit) {
                    Button(onClick = howDidItSit) { Text("How did it sit?") }
                }
                OutlinedButton(onClick = { compareVariations(firstFoodItem(state.current)) }) {
                    Text("Similar meals & spice")
                }
            }
            if (state.canCheck) Button(onClick = effectCheck) { Text("How strongly now?") }
            if (hasSimilarView(state.current) && !isSpan) {
                OutlinedButton(onClick = earlierTimes) { Text(SIMILAR_TITLE) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.editable) Button(onClick = edit) { Text("Edit") }
                OutlinedButton(onClick = { confirming = true }) { Text("Retract") }
            }
            if (isSpan && state.editable) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pickEnd = true }) { Text("End earlier") }
                    OutlinedButton(onClick = { pickOff = true }) { Text("Not this day…") }
                }
            }
        }
        if (state.checks.isNotEmpty()) {
            Text(
                "Effect checks",
                Modifier.padding(top = 16.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            state.checks.forEach { Text(it.describe()) }
        }
        Text(
            "History",
            Modifier.padding(top = 16.dp),
            style = MaterialTheme.typography.titleMedium,
        )
        state.versions.asReversed().forEach {
            HorizontalDivider()
            Text("Version ${it.version}" + if (it.retracted) " (retraction)" else "")
            Version(it, state.medicineNames, state.mealNames, state.exposureNames)
        }
    }
    // Pickers start on the span's last day; the engine checks the day again.
    val lastDay = if (isSpan) spanLastDay(state) else null
    if (pickEnd && lastDay != null) {
        PickDate(lastDay.minusDays(1), { pickEnd = false }) { spanActions.endEarlier(it) }
    }
    if (pickOff && lastDay != null) {
        PickDate(lastDay, { pickOff = false }) { spanActions.notThisDay(it) }
    }
    pendingRelink?.let { (mealId, description) ->
        AlertDialog(
            onDismissRequest = { pendingRelink = null },
            confirmButton = {
                TextButton(onClick = {
                    pendingRelink = null
                    fixMeal(mealId)
                }) { Text("Relink") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRelink = null }) { Text("Cancel") }
            },
            title = { Text("Relink to this meal?") },
            text = { Text("This appends a new version linked to $description. The old link stays in history.") },
        )
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    retract()
                }) {
                    Text("Retract")
                }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
            title = { Text("Retract this entry?") },
            text = { Text("It stops counting. Its history is kept.") },
        )
    }
}

@Composable
private fun Version(
    version: EntryVersion,
    medicineNames: Map<String, String>,
    mealNames: Map<String, String>,
    exposureNames: Map<String, String>,
) {
    Column {
        describePayload(version.payload, medicineNames, mealNames, exposureNames).forEach { Text(it) }
        sparseFoodLabel(version)?.let {
            Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("Happened: ${describeOccurred(version.occurred, version.kind)}")
        Text("Logged: ${describeLogged(version.loggedAt, ZoneId.systemDefault())}")
        if (version.backfilled) {
            Text(
                "Backfilled",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** What the detail screen can do to a span (ADR-008 §4); each makes a new version. */
private class SpanActions(
    val endEarlier: (LocalDate) -> Unit,
    val notThisDay: (LocalDate) -> Unit,
)

private fun spanLastDay(state: DetailState.Ready): LocalDate =
    spanOf(state.current.occurred).to
