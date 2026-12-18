package app.guna.tracker.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.entry.DEFAULT_ROLLOVER_HOUR
import app.guna.tracker.entry.MAX_ROLLOVER_HOUR
import app.guna.tracker.entry.MIN_ROLLOVER_HOUR
import app.guna.tracker.habits.parseRolloverHour
import app.guna.tracker.ui.DisplayPreferences
import app.guna.tracker.ui.ThemeMode
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Display, theme, accessibility toggles, discreet widget, and day rollover hour (`I12`, `P2`). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DisplaySettingsSection(
    display: DisplayPreferences,
    engine: Engine,
    ready: suspend () -> Boolean,
) {
    val themeMode by display.themeMode.collectAsState()
    val haptics by display.hapticsEnabled.collectAsState()
    val animations by display.animationsEnabled.collectAsState()
    val discreet by display.widgetDiscreetMode.collectAsState()
    val scope = rememberCoroutineScope()
    var rolloverHour by remember { mutableIntStateOf(DEFAULT_ROLLOVER_HOUR) }
    var rolloverStatus by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (!ready()) return@LaunchedEffect
        val answer = engine.call("settings.get")
        if (answer is EngineResult.Ok) {
            rolloverHour = parseRolloverHour(answer.result, DEFAULT_ROLLOVER_HOUR)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Display", style = MaterialTheme.typography.titleMedium)
        Text("Theme", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeMode.entries.forEach { mode ->
                FilterChip(
                    selected = themeMode == mode,
                    onClick = { display.setThemeMode(mode) },
                    label = { Text(mode.label) },
                )
            }
        }

        ToggleRow(
            label = "Haptic feedback on check-in taps",
            checked = haptics,
            onCheckedChange = display::setHapticsEnabled,
        )
        ToggleRow(
            label = "Subtle animations",
            checked = animations,
            onCheckedChange = display::setAnimationsEnabled,
        )
        ToggleRow(
            label = "Discreet widget (icons only, no labels)",
            checked = discreet,
            onCheckedChange = display::setWidgetDiscreetMode,
        )

        Text("Day rollover hour", style = MaterialTheme.typography.labelLarge)
        Text(
            "Hours before this count as the previous day (not backfilled).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (MIN_ROLLOVER_HOUR..MAX_ROLLOVER_HOUR).forEach { hour ->
                FilterChip(
                    selected = rolloverHour == hour,
                    onClick = {
                        scope.launch {
                            if (!ready()) return@launch
                            val args = buildJsonObject { put("rollover_hour", hour) }
                            when (val res = engine.call("settings.set", args)) {
                                is EngineResult.Ok -> {
                                    rolloverHour = hour
                                    rolloverStatus = "Saved: day rolls over at ${hour}:00."
                                }
                                is EngineResult.Err -> rolloverStatus = res.message
                            }
                        }
                    },
                    label = { Text("${hour}:00") },
                )
            }
        }
        rolloverStatus?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
