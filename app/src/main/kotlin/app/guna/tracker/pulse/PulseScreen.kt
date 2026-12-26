package app.guna.tracker.pulse

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.guna.tracker.ui.DisplayPreferences
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val reportDateTime: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val reportTimeOnly: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private fun formatRating(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString() else String.format(Locale.ROOT, "%.1f", value)

internal fun formatMainSleepSummary(felt: FeltDayPoint): String {
    val restTxt = felt.sleepQuality?.let { "Rested ${formatRating(it)}/5" } ?: "Restedness unreported"
    val awkTxt = felt.awakenings?.toInt()?.let { " · awk $it" }.orEmpty()
    return "$restTxt$awkTxt"
}

private fun formatOtherSleepTime(report: OtherSleepReport): String? {
    if (report.start.isBlank() || report.end.isBlank()) return null
    val start = runCatching { Instant.parse(report.start) }.getOrNull() ?: return null
    val end = runCatching { Instant.parse(report.end) }.getOrNull() ?: return null
    val zone = runCatching { ZoneId.of(report.tz) }.getOrDefault(ZoneId.of("UTC"))
    val startZ = start.atZone(zone)
    val endZ = end.atZone(zone)
    val endFmt = if (endZ.toLocalDate() == startZ.toLocalDate()) reportTimeOnly else reportDateTime
    return when (report.precision) {
        "within_30min" -> if (Duration.between(start, end) > Duration.ofMinutes(30)) {
            "around ${reportDateTime.format(startZ)} to ${endFmt.format(endZ)}"
        } else {
            val mid = start.plusMillis((end.toEpochMilli() - start.toEpochMilli()) / 2)
            "around ${reportDateTime.format(mid.atZone(zone))}"
        }
        "exact" -> if (end == start) {
            "at ${reportDateTime.format(startZ)}"
        } else {
            "${reportDateTime.format(startZ)} to ${endFmt.format(endZ)}"
        }
        else -> null
    }
}

internal fun formatOtherSleepLabel(report: OtherSleepReport): String {
    val parts = mutableListOf<String>()
    when {
        report.nap == true -> {
            parts += "Nap"
            report.quality?.let { parts += "${formatRating(it)}/5" }
        }
        report.precision == "part_of_day" -> {
            parts += "Night"
            parts += report.quality?.let { "rested ${formatRating(it)}/5" } ?: "restedness unreported"
        }
        else -> {
            parts += "Separate report"
            parts += report.quality?.let { "${formatRating(it)}/5" } ?: "restedness unreported"
        }
    }
    report.awakenings?.let { parts += "awk $it" }
    formatOtherSleepTime(report)?.let { parts += it }
    return parts.joinToString(" · ")
}

/**
 * Honest rolling biometric baselines (`I14`). No single-night grading, no SpO2 alerts,
 * no watch->guna mapping, hollow gaps for missing nights, artifact exclusion without deletion,
 * and 7/14-day Data-Dark pause.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PulseScreen(
    model: PulseViewModel,
    display: DisplayPreferences,
    onOpenEntry: (String) -> Unit = {},
) {
    val state by model.state.collectAsState()
    val dataDarkUntil by display.dataDarkUntil.collectAsState()
    val today = remember { LocalDate.now() }
    val paused = dataDarkUntil != null && !today.isAfter(dataDarkUntil)
    var showRoughStages by remember { mutableStateOf(false) }

    LaunchedEffect(paused) {
        if (!paused) model.refresh()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Pulse", style = MaterialTheme.typography.headlineSmall)
        if (paused) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Biometric views paused", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Paused until $dataDarkUntil. Background data keeps collecting calmly " +
                            "while views stay hidden.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = { display.setDataDarkUntil(null) }) {
                        Text("Resume views now")
                    }
                }
            }
            return@Column
        }

        Text(
            "Compared against your own rolling baseline (median and middle half). No single-night grades.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BASELINE_WINDOWS.forEach { w ->
                FilterChip(
                    selected = state.windowDays == w,
                    onClick = { model.setWindow(w) },
                    label = { Text("${w}d") },
                )
            }
            TextButton(onClick = { display.setDataDarkUntil(today.plusDays(7)) }) {
                Text("Pause 7d")
            }
            TextButton(onClick = { display.setDataDarkUntil(today.plusDays(14)) }) {
                Text("Pause 14d")
            }
        }

        state.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        val data = state.data
        if (state.loading && data == null) {
            Text("Loading baselines...")
            return@Column
        }
        if (data == null) {
            Text("No baseline records yet.")
            return@Column
        }

        BaselineCard(
            title = "Sleep duration (hours)",
            points = data.sleepHours,
            unit = "h",
            note = "Gaps stay hollow; unlogged nights are never zero.",
            onTapDate = model::selectDate,
        )
        BaselineCard(
            title = "Night heart rate low (bpm)",
            points = data.nightHrLow,
            unit = "bpm",
            note = "Raw nightly lows beside your ${data.windowDays}-day median band.",
            onTapDate = model::selectDate,
        )
        BaselineCard(
            title = "HRV RMSSD (ms)",
            points = data.hrvRmssd,
            unit = "ms",
            note = "Kept separate from mind readings.",
            onTapDate = model::selectDate,
        )
        BaselineCard(
            title = "Skin temperature (Δ°C vs 14d median)",
            points = data.skinTempDelta,
            unit = "°C",
            note = data.skinTempNote,
            onTapDate = model::selectDate,
        )
        BaselineCard(
            title = "SpO2 (%)",
            points = data.spo2Percent,
            unit = "%",
            note = data.spo2Note,
            onTapDate = model::selectDate,
        )

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Felt state side by side", style = MaterialTheme.typography.titleSmall)
                Text(
                    data.mappingNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val recentFelt = data.felt.takeLast(7).reversed()
                recentFelt.forEachIndexed { idx, f ->
                    if (idx > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    val moodTxt = f.mood?.toInt()?.let { "mood $it" } ?: "mood —"
                    val energyTxt = f.energy?.toInt()?.let { "energy $it" } ?: "energy —"
                    val mainId = f.sleepEntryId
                    val headerText = when {
                        mainId != null -> "${f.date}: $moodTxt · $energyTxt"
                        f.sleepQuality != null || f.awakenings != null -> {
                            val restTxt = f.sleepQuality?.let { "rested ${formatRating(it)}/5" } ?: "rested —"
                            val awkTxt = f.awakenings?.toInt()?.let { " · awk $it" }.orEmpty()
                            "${f.date}: $restTxt$awkTxt · $moodTxt · $energyTxt"
                        }
                        f.otherSleepReports.isNotEmpty() -> "${f.date}: no main night · $moodTxt · $energyTxt"
                        else -> "${f.date}: rested — · $moodTxt · $energyTxt"
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(headerText, style = MaterialTheme.typography.bodySmall)
                        if (mainId != null) {
                            FeltEntryLinkRow(
                                label = "Main night: ${formatMainSleepSummary(f)}",
                                onClick = { onOpenEntry(mainId) },
                            )
                        }
                        f.otherSleepReports.forEach { report ->
                            FeltEntryLinkRow(
                                label = formatOtherSleepLabel(report),
                                onClick = { onOpenEntry(report.entryId) },
                            )
                        }
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Rough estimates", style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { showRoughStages = !showRoughStages }) {
                        Text(if (showRoughStages) "Hide" else "Show")
                    }
                }
                if (showRoughStages) {
                    Text(
                        "Consumer watch sleep stages and awakenings are rough estimates and vary " +
                            "across nights. See individual Sleep entries to compare phone, watch, and your notes side by side.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    state.selectedDate?.let { date ->
        val d = state.data
        val existingExcluded = listOfNotNull(
            d?.sleepHours,
            d?.nightHrLow,
            d?.hrvRmssd,
            d?.skinTempDelta,
            d?.spo2Percent,
        ).any { series -> series.firstOrNull { it.date == date }?.excluded == true }
        ArtifactFlagDialog(
            date = date,
            isExcluded = existingExcluded,
            busy = state.busy,
            onDismiss = { model.selectDate(null) },
            onExclude = { reason -> model.setFlag(date, true, reason) },
            onRestore = { model.setFlag(date, false, "other") },
        )
    }
}

@Composable
private fun FeltEntryLinkRow(
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "Open",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BaselineCard(
    title: String,
    points: List<BaselinePoint>,
    unit: String,
    note: String,
    onTapDate: (String) -> Unit,
) {
    val latest = points.lastOrNull { it.value != null }
    val excludedCount = points.count { it.excluded }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    latest?.value?.let { String.format(Locale.ROOT, "%.1f %s", it, unit) } ?: "No data",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            BaselineChart(points)
            Text(
                note + if (excludedCount > 0) " ($excludedCount night(s) excluded from median.)" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Compact date chips for recent nights to exclude/restore noisy artifacts (1 tap).
            val flaggable = points.takeLast(5).filter { it.value != null || it.excluded }
            if (flaggable.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    flaggable.forEach { pt ->
                        FilterChip(
                            selected = pt.excluded,
                            onClick = { onTapDate(pt.date) },
                            label = {
                                Text(pt.date.takeLast(5) + if (pt.excluded) " (excl.)" else "")
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BaselineChart(points: List<BaselinePoint>) {
    val bandColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    val medianColor = MaterialTheme.colorScheme.primary
    val dotColor = MaterialTheme.colorScheme.onSurface
    val hollowColor = MaterialTheme.colorScheme.outline

    val values = points.flatMap { listOfNotNull(it.value, it.q25, it.q75, it.median) }
    if (values.isEmpty()) {
        Text(
            "No points in this window yet.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val rawMin = values.minOrNull() ?: 0.0
    val rawMax = values.maxOrNull() ?: 1.0
    val pad = ((rawMax - rawMin) * 0.15).coerceAtLeast(0.5)
    val lo = rawMin - pad
    val hi = rawMax + pad
    val span = (hi - lo).coerceAtLeast(1e-6)

    Canvas(Modifier.fillMaxWidth().height(92.dp)) {
        if (points.size < 2) return@Canvas
        val stepX = size.width / (points.size - 1)
        fun yOf(v: Double) = (size.height - ((v - lo) / span) * size.height).toFloat()
            .coerceIn(4f, size.height - 4f)

        // IQR band where known.
        val upper = Path()
        val lowerPts = mutableListOf<Offset>()
        var started = false
        points.forEachIndexed { idx, pt ->
            val q25 = pt.q25
            val q75 = pt.q75
            if (q25 != null && q75 != null) {
                val x = idx * stepX
                if (!started) {
                    upper.moveTo(x, yOf(q75))
                    started = true
                } else {
                    upper.lineTo(x, yOf(q75))
                }
                lowerPts += Offset(x, yOf(q25))
            }
        }
        if (lowerPts.size >= 2) {
            lowerPts.asReversed().forEach { upper.lineTo(it.x, it.y) }
            upper.close()
            drawPath(upper, color = bandColor)
        }

        // Median line.
        val medPath = Path()
        var medStarted = false
        points.forEachIndexed { idx, pt ->
            val m = pt.median ?: return@forEachIndexed
            val x = idx * stepX
            if (!medStarted) {
                medPath.moveTo(x, yOf(m))
                medStarted = true
            } else {
                medPath.lineTo(x, yOf(m))
            }
        }
        if (medStarted) drawPath(medPath, color = medianColor, style = Stroke(width = 2.dp.toPx()))

        // Raw dots (solid), excluded artifacts (hollow outline), missing gaps (small hollow baseline ring).
        points.forEachIndexed { idx, pt ->
            val x = idx * stepX
            val v = pt.value
            if (v == null) {
                drawCircle(hollowColor.copy(alpha = 0.45f), radius = 2.5.dp.toPx(), center = Offset(x, size.height - 6f), style = Stroke(1.dp.toPx()))
            } else if (pt.excluded) {
                drawCircle(hollowColor, radius = 4.dp.toPx(), center = Offset(x, yOf(v)), style = Stroke(1.5.dp.toPx()))
            } else {
                drawCircle(dotColor, radius = 3.2.dp.toPx(), center = Offset(x, yOf(v)))
            }
        }
    }
}

@Composable
private fun ArtifactFlagDialog(
    date: String,
    isExcluded: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onExclude: (String) -> Unit,
    onRestore: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Night $date") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (isExcluded) {
                        "This night is excluded from your rolling baseline. Raw data is kept untouched."
                    } else {
                        "Exclude a noisy night from baseline medians without deleting raw data."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!isExcluded) {
                    ARTIFACT_REASONS.forEach { (key, label) ->
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { onExclude(key) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Exclude: $label") }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            if (isExcluded) {
                Button(enabled = !busy, onClick = onRestore) { Text("Include again") }
            }
        },
    )
}
