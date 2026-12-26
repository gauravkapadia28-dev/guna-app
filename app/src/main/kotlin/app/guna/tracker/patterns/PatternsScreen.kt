package app.guna.tracker.patterns

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.guna.tracker.habits.HabitDayState
import app.guna.tracker.ui.DisplayPreferences
import java.time.LocalDate
import kotlin.math.sqrt

/**
 * Patterns screen (`I15`): centered ternary plot of logged mind-sign balance over 90 days,
 * multi-month neutral 4-state habit dot strips, and "Last time I…" rare-event markers.
 * Exploratory visual only — never alters engine guṇa readings (ADR-012).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PatternsScreen(model: PatternsViewModel, display: DisplayPreferences? = null) {
    val state by model.state.collectAsState()
    val dataDarkUntil = display?.dataDarkUntil?.collectAsState()?.value
    val dataDarkActive = dataDarkUntil != null && !LocalDate.now().isAfter(dataDarkUntil)
    LaunchedEffect(Unit) { model.refresh() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Patterns", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Relative share of logged mind signs over the last 90 days. Unlogged days stay blank. " +
                "This view does not replace the engine's reading (ADR-012).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Centered ternary plot.
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Mind-sign balance (90d)", style = MaterialTheme.typography.titleSmall)
                    FilterChip(
                        selected = state.centered,
                        onClick = { model.setCentered(!state.centered) },
                        label = { Text(if (state.centered) "Centered" else "Absolute") },
                    )
                }
                val plotted = model.plottedPoints(state)
                val overlayHabit = state.habits.firstOrNull { it.habitId == state.overlayHabitId }
                val overlayDoneDates = overlayHabit?.summary?.dailyStates
                    ?.filter { it.status == "done" }
                    ?.map { it.date }
                    ?.toSet()
                    .orEmpty()

                if (plotted.isEmpty()) {
                    Text(
                        "Log mind signs on a few days to see them plotted here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    TernaryCanvas(
                        points = plotted,
                        overlayDoneDates = overlayDoneDates,
                        hasOverlay = overlayHabit != null,
                        showTrail7d = state.showTrail7d,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Steady / clear", style = MaterialTheme.typography.labelSmall)
                        Text("Heavy / resting", style = MaterialTheme.typography.labelSmall)
                        Text("Driven / restless", style = MaterialTheme.typography.labelSmall)
                    }
                    val missing = (90 - plotted.size).coerceAtLeast(0)
                    Text(
                        "n = ${plotted.size} days · $missing days missing/unlogged" +
                            if (state.centered) " · shifted around your 90d median" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // At most 1 overlay chip active at a time (None | 7-day trail | one habit).
                Text("Optional overlay (one at a time)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = state.showTrail7d,
                        onClick = model::toggleTrail7d,
                        label = { Text("7-day trail") },
                    )
                    state.habits.take(5).forEach { habit ->
                        FilterChip(
                            selected = state.overlayHabitId == habit.habitId,
                            onClick = { model.toggleOverlayHabit(habit.habitId) },
                            label = { Text(habit.label) },
                        )
                    }
                }

                // Tap recent day chips to inspect details cleanly.
                if (state.points.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.points.takeLast(5).reversed().forEach { pt ->
                            FilterChip(
                                selected = state.selectedDay?.date == pt.date,
                                onClick = {
                                    model.selectDay(if (state.selectedDay?.date == pt.date) null else pt)
                                },
                                label = { Text(pt.date.toString().takeLast(5)) },
                            )
                        }
                    }
                }
                state.selectedDay?.let { pt ->
                    val notePart = pt.note?.let { "\nNote: $it" }.orEmpty()
                    val physNote = if (dataDarkActive) "\n(Biometric views paused)" else ""
                    Text(
                        "${pt.date}: mood ${pt.mood ?: "—"}, energy ${pt.energy ?: "—"} · " +
                            "steady %.1f, driven %.1f, heavy %.1f".format(pt.steady, pt.driven, pt.heavy) +
                            notePart + physNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // "Last time I..." rare-event markers.
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Last time I…", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RARE_EVENT_OPTIONS.forEach { opt ->
                        FilterChip(
                            selected = state.rareEventKind == opt.kind,
                            onClick = {
                                model.selectRareEvent(if (state.rareEventKind == opt.kind) null else opt.kind)
                            },
                            label = { Text(opt.label) },
                        )
                    }
                }
                state.lastSeenText?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Multi-month neutral 4-state habit dot strips.
        if (state.habits.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Habit strips (last 90 days)", style = MaterialTheme.typography.titleSmall)
                    val markerSet = state.rareEventDates.map { it.toString() }.toSet()
                    state.habits.forEach { habit ->
                        val s = habit.summary ?: return@forEach
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(habit.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${s.done} done · ${s.skipped} skipped · ${s.notDone} not done · ${s.unknown} unlogged",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            DotStrip90(s.dailyStates, markerSet)
                        }
                    }
                    if (state.rareEventKind != null) {
                        TextButton(onClick = { model.selectRareEvent(null) }) {
                            Text("Clear event markers")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TernaryCanvas(
    points: List<Pair<TernaryDayPoint, TernaryCoords>>,
    overlayDoneDates: Set<String>,
    hasOverlay: Boolean,
    showTrail7d: Boolean,
) {
    val outline = MaterialTheme.colorScheme.outline
    val dotMain = MaterialTheme.colorScheme.primary
    val dotAlt = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val dotOverlay = MaterialTheme.colorScheme.secondary
    val trailColor = MaterialTheme.colorScheme.tertiary

    Canvas(Modifier.fillMaxWidth().height(210.dp)) {
        val hFactor = (sqrt(3.0) / 2.0).toFloat()
        val pad = 20.dp.toPx()
        val availW = size.width - pad * 2f
        val availH = size.height - pad * 2f
        val side = minOf(availW, availH / hFactor)
        val left = (size.width - side) / 2f
        val bottom = size.height - pad
        val top = bottom - side * hFactor

        val tri = Path().apply {
            moveTo(left, bottom)
            lineTo(left + side, bottom)
            lineTo(left + side / 2f, top)
            close()
        }
        drawPath(tri, color = outline, style = Stroke(width = 1.5.dp.toPx()))

        // Subtle center crosshair at (1/3, 1/3, 1/3).
        val cx = left + 0.5f * side
        val cy = bottom - (hFactor / 3f) * side
        drawCircle(outline.copy(alpha = 0.4f), radius = 3.dp.toPx(), center = Offset(cx, cy), style = Stroke(1.dp.toPx()))

        if (showTrail7d && points.size >= 2) {
            val trail = points.takeLast(7)
            val path = Path()
            trail.forEachIndexed { idx, (_, c) ->
                val px = left + c.x * side
                val py = bottom - c.y * side
                if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, color = trailColor.copy(alpha = 0.7f), style = Stroke(width = 2.dp.toPx()))
        }

        points.forEach { (day, c) ->
            val px = left + c.x * side
            val py = bottom - c.y * side
            val inOverlay = hasOverlay && day.date.toString() in overlayDoneDates
            val color = when {
                !hasOverlay -> dotMain
                inOverlay -> dotOverlay
                else -> dotAlt
            }
            val r = if (inOverlay) 5.dp.toPx() else 3.5.dp.toPx()
            drawCircle(color, radius = r, center = Offset(px, py))
        }
    }
}

@Composable
private fun DotStrip90(days: List<HabitDayState>, markers: Set<String>) {
    val done = MaterialTheme.colorScheme.primary
    val skipped = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)
    val notDone = MaterialTheme.colorScheme.outline
    val unknown = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    val marker = MaterialTheme.colorScheme.secondary

    Canvas(Modifier.fillMaxWidth().height(20.dp)) {
        if (days.isEmpty()) return@Canvas
        val gap = 1.dp.toPx()
        val w = ((size.width - gap * (days.size - 1)) / days.size).coerceAtLeast(1.5.dp.toPx())
        days.forEachIndexed { idx, d ->
            val x = idx * (w + gap)
            when (d.status) {
                "done" -> drawRoundRect(done, Offset(x, 4f), Size(w, 10.dp.toPx()), CornerRadius(1.dp.toPx()))
                "skipped" -> drawRoundRect(skipped, Offset(x, 4f), Size(w, 10.dp.toPx()), CornerRadius(1.dp.toPx()))
                "not_done" -> drawRoundRect(notDone, Offset(x, 4f), Size(w, 10.dp.toPx()), CornerRadius(1.dp.toPx()), style = Stroke(1.dp.toPx()))
                else -> drawRoundRect(unknown, Offset(x, 6f), Size(w, 6.dp.toPx()), CornerRadius(1.dp.toPx()), style = Stroke(0.75.dp.toPx()))
            }
            if (d.date in markers) {
                drawLine(marker, Offset(x + w / 2f, 0f), Offset(x + w / 2f, size.height), strokeWidth = 1.5.dp.toPx())
            }
        }
    }
}
