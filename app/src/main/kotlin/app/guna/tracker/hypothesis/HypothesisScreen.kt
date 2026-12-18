package app.guna.tracker.hypothesis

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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp

/**
 * Manual user-initiated hypothesis view (`I17`). Never generates an automatic correlation feed.
 * Enforces n >= 15 paired days, flat-variance suppression, untruncated axes, and raw dot plots.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HypothesisScreen(model: HypothesisViewModel) {
    val state by model.state.collectAsState()
    LaunchedEffect(Unit) { model.refresh() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Hypothesis Lab", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Pick one trigger and one outcome to inspect paired raw days. Minimum 15 paired days required.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Text("Trigger", style = MaterialTheme.typography.labelLarge)
        if (state.habits.isEmpty()) {
            Text(
                "Add a habit or log a measure first to test it as a trigger.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.habits.forEach { habit ->
                    FilterChip(
                        selected = state.selectedTrigger == habit.logKey,
                        onClick = { model.selectTrigger(habit.logKey) },
                        label = { Text(habit.label) },
                    )
                }
            }
        }

        Text("Outcome", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HYPOTHESIS_OUTCOMES.forEach { opt ->
                FilterChip(
                    selected = state.selectedOutcome == opt,
                    onClick = { model.selectOutcome(opt) },
                    label = { Text(opt.label) },
                )
            }
        }

        Text("Timing", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.lagDays == 0,
                onClick = { model.setLagDays(0) },
                label = { Text("Same day (lag 0)") },
            )
            FilterChip(
                selected = state.lagDays == 1,
                onClick = { model.setLagDays(1) },
                label = { Text("Next day (lag 1)") },
            )
        }

        Button(
            onClick = model::compare,
            enabled = state.selectedTrigger != null && !state.comparing,
        ) {
            Text(if (state.comparing) "Comparing..." else "Compare")
        }

        state.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        state.result?.let { res ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(res.summary, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "n = ${res.nWith + res.nWithout} paired days (${res.nWith} with, ${res.nWithout} without) · " +
                            "untruncated axis ${res.scaleMin} to ${res.scaleMax}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (res.status == "shown" && res.points.isNotEmpty()) {
                        UntruncatedStripPlot(res)
                    }
                }
            }
        }
    }
}

@Composable
private fun UntruncatedStripPlot(res: HypothesisResult) {
    val withColor = MaterialTheme.colorScheme.primary
    val withoutColor = MaterialTheme.colorScheme.onSurfaceVariant
    val axisColor = MaterialTheme.colorScheme.outlineVariant
    val min = res.scaleMin
    val max = res.scaleMax
    val span = (max - min).coerceAtLeast(1e-6)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("With trigger (top) · Without (bottom)", style = MaterialTheme.typography.labelSmall)
        }
        Canvas(Modifier.fillMaxWidth().height(90.dp)) {
            val yTop = size.height * 0.3f
            val yBot = size.height * 0.72f
            fun xOf(v: Double) = 12f + (((v - min) / span).toFloat().coerceIn(0f, 1f)) * (size.width - 24f)
            fun drawStats(vals: List<Double>, y: Float, color: androidx.compose.ui.graphics.Color) {
                if (vals.isEmpty()) return
                val sorted = vals.sorted()
                val q25 = sorted[(sorted.size - 1) / 4]
                val med = sorted[sorted.size / 2]
                val q75 = sorted[((sorted.size - 1) * 3) / 4]
                drawLine(color.copy(alpha = 0.45f), Offset(xOf(q25), y), Offset(xOf(q75), y), strokeWidth = 6.dp.toPx())
                drawLine(color, Offset(xOf(med), y - 10.dp.toPx()), Offset(xOf(med), y + 10.dp.toPx()), strokeWidth = 2.dp.toPx())
            }
            drawLine(axisColor, Offset(8f, yTop), Offset(size.width - 8f, yTop), strokeWidth = 1.5f)
            drawLine(axisColor, Offset(8f, yBot), Offset(size.width - 8f, yBot), strokeWidth = 1.5f)
            drawStats(res.points.filter { it.trigger }.map { it.value }, yTop, withColor)
            drawStats(res.points.filter { !it.trigger }.map { it.value }, yBot, withoutColor)
            res.points.forEachIndexed { idx, pt ->
                val x = xOf(pt.value)
                val jitter = ((idx % 5) - 2) * 3.5f
                val y = (if (pt.trigger) yTop else yBot) + jitter
                drawCircle(
                    color = (if (pt.trigger) withColor else withoutColor).copy(alpha = 0.75f),
                    radius = 4.dp.toPx(),
                    center = Offset(x, y),
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(min.toString(), style = MaterialTheme.typography.labelSmall)
            Text(max.toString(), style = MaterialTheme.typography.labelSmall)
        }
    }
}
