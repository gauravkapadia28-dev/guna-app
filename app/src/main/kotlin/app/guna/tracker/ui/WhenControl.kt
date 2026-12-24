package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.DEFAULT_ROLLOVER_HOUR
import app.guna.tracker.entry.DayPart
import app.guna.tracker.entry.WhenChoice
import app.guna.tracker.entry.choiceLogicalDate
import app.guna.tracker.entry.humanise
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The "when" of an entry. [unchanged] describes the stored time when editing, else it is null.
 * [reference] is where the pickers start. [interval] is what "From – to" starts with, for
 * kinds that take one. [dateOnly] offers a day without a time, for meals.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WhenControl(
    choice: WhenChoice,
    reference: LocalDateTime?,
    unchanged: String?,
    error: String?,
    interval: WhenChoice.Interval? = null,
    dayRange: WhenChoice.DayRange? = null,
    span: WhenChoice.Span? = null,
    rolloverHour: Int = DEFAULT_ROLLOVER_HOUR,
    dateOnly: Boolean = false,
    onChange: (WhenChoice) -> Unit,
) {
    if (dayRange != null) {
        DayRangeControl(choice as? WhenChoice.DayRange ?: dayRange, error, onChange)
        return
    }
    val start = reference ?: LocalDateTime.now()
    val nowInstant = Instant.now()
    val zone = ZoneId.systemDefault()
    val date = when (choice) {
        is WhenChoice.Exact -> choice.at.toLocalDate()
        is WhenChoice.Around -> choice.at.toLocalDate()
        is WhenChoice.Part -> choice.date
        is WhenChoice.Interval -> choice.endDate
        is WhenChoice.Span -> choice.to
        is WhenChoice.DateOnly -> choice.date
        else -> start.toLocalDate()
    }
    val time = when (choice) {
        is WhenChoice.Exact -> choice.at.toLocalTime()
        is WhenChoice.Around -> choice.at.toLocalTime()
        else -> start.toLocalTime()
    }
    var pickDate by rememberSaveable { mutableStateOf(false) }
    var pickTime by rememberSaveable { mutableStateOf(false) }
    var pickFrom by rememberSaveable { mutableStateOf(false) }
    var pickTo by rememberSaveable { mutableStateOf(false) }
    val resolvedDay = choiceLogicalDate(choice, zone, nowInstant, rolloverHour)
    val nearMidnight = when (choice) {
        is WhenChoice.Exact -> choice.at.hour <= rolloverHour
        is WhenChoice.Around -> choice.at.hour <= rolloverHour
        WhenChoice.Now -> start.hour <= rolloverHour
        else -> false
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("When", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (unchanged == null) {
                Chip("Now", choice == WhenChoice.Now) { onChange(WhenChoice.Now) }
                Chip("15m ago", false) {
                    onChange(WhenChoice.Around(start.minusMinutes(15)))
                }
                Chip("1h ago", false) {
                    onChange(WhenChoice.Around(start.minusHours(1)))
                }
                Chip("Yesterday", false) {
                    val yesterday = start.toLocalDate().minusDays(1)
                    onChange(
                        if (dateOnly) {
                            WhenChoice.DateOnly(yesterday)
                        } else {
                            WhenChoice.Part(yesterday, DayPart.EVENING)
                        },
                    )
                }
            } else {
                Chip("Keep $unchanged", choice == WhenChoice.Unchanged) { onChange(WhenChoice.Unchanged) }
            }
            if (interval != null) {
                Chip("From – to", choice is WhenChoice.Interval) {
                    if (choice !is WhenChoice.Interval) onChange(interval)
                }
            }
            Chip("Exact", choice is WhenChoice.Exact) { onChange(WhenChoice.Exact(date.atTime(time))) }
            Chip("Within 30 minutes", choice is WhenChoice.Around) {
                onChange(WhenChoice.Around(date.atTime(time)))
            }
            Chip("Part of day", choice is WhenChoice.Part) {
                onChange(WhenChoice.Part(date, DayPart.MORNING))
            }
            if (dateOnly) {
                Chip("Date only", choice is WhenChoice.DateOnly) {
                    if (choice !is WhenChoice.DateOnly) onChange(WhenChoice.DateOnly(date))
                }
            }
            if (span != null) {
                Chip("Over several days", choice is WhenChoice.Span) {
                    if (choice !is WhenChoice.Span) onChange(span)
                }
            }
        }
        if (nearMidnight && resolvedDay != null) {
            Text(
                "Saves to day $resolvedDay (rollover ${"%02d:00".format(rolloverHour)})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (choice is WhenChoice.DateOnly) {
            OutlinedButton(onClick = { pickDate = true }) { Text(date.toString()) }
            Text(
                "Saved for this day, with no time. You can add the time later.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (choice is WhenChoice.Span) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickFrom = true }) { Text("From ${choice.from}") }
                OutlinedButton(onClick = { pickTo = true }) { Text("To ${choice.to}") }
            }
        }
        if (choice is WhenChoice.Exact || choice is WhenChoice.Around || choice is WhenChoice.Part) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickDate = true }) { Text(date.toString()) }
                if (choice !is WhenChoice.Part) {
                    OutlinedButton(onClick = { pickTime = true }) {
                        Text("%02d:%02d".format(time.hour, time.minute))
                    }
                }
            }
        }
        if (choice is WhenChoice.Interval) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickDate = true }) { Text("Ended ${choice.endDate}") }
                OutlinedButton(onClick = { pickFrom = true }) { Text("From ${clockText(choice.from)}") }
                OutlinedButton(onClick = { pickTo = true }) { Text("To ${clockText(choice.to)}") }
                Chip("Times are approximate", choice.approximate) {
                    onChange(choice.copy(approximate = !choice.approximate))
                }
            }
        }
        if (choice is WhenChoice.Interval && choice.ends() == null) Text("Set both times to save")
        if (choice is WhenChoice.Part) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DayPart.entries.forEach { part ->
                    Chip(humanise(part.name.lowercase()), choice.part == part) {
                        onChange(choice.copy(part = part))
                    }
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }

    fun withDate(newDate: LocalDate) = when (choice) {
        is WhenChoice.Exact -> WhenChoice.Exact(newDate.atTime(time))
        is WhenChoice.Around -> WhenChoice.Around(newDate.atTime(time))
        is WhenChoice.Part -> choice.copy(date = newDate)
        is WhenChoice.Interval -> choice.copy(endDate = newDate)
        is WhenChoice.DateOnly -> choice.copy(date = newDate)
        else -> choice
    }
    if (pickDate) {
        PickDate(date, { pickDate = false }) { onChange(withDate(it)) }
    }
    if (pickTime) {
        PickTime(time, { pickTime = false }) {
            onChange(
                if (choice is WhenChoice.Around) {
                    WhenChoice.Around(date.atTime(it))
                } else {
                    WhenChoice.Exact(date.atTime(it))
                },
            )
        }
    }
    if (choice is WhenChoice.Interval && pickFrom) {
        PickTime(choice.from ?: time, { pickFrom = false }) { onChange(choice.copy(from = it)) }
    }
    if (choice is WhenChoice.Interval && pickTo) {
        PickTime(choice.to ?: time, { pickTo = false }) { onChange(choice.copy(to = it)) }
    }
    if (choice is WhenChoice.Span && pickFrom) {
        PickDate(choice.from, { pickFrom = false }) { onChange(choice.copy(from = it)) }
    }
    if (choice is WhenChoice.Span && pickTo) {
        PickDate(choice.to, { pickTo = false }) { onChange(choice.copy(to = it)) }
    }
}

/** The day-range control of a stay: two dates, each with an optional part of day. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DayRangeControl(
    range: WhenChoice.DayRange,
    error: String?,
    onChange: (WhenChoice) -> Unit,
) {
    var pickFrom by rememberSaveable { mutableStateOf(false) }
    var pickTo by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("When", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pickFrom = true }) { Text("From ${range.startDate}") }
            OutlinedButton(onClick = { pickTo = true }) { Text("To ${range.endDate}") }
        }
        Text("Arrived", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Not sure", range.arrival == null) { onChange(range.copy(arrival = null)) }
            DayPart.entries.forEach { part ->
                Chip(humanise(part.name.lowercase()), range.arrival == part) {
                    onChange(range.copy(arrival = part))
                }
            }
        }
        Text("Left", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Not sure", range.departure == null) { onChange(range.copy(departure = null)) }
            DayPart.entries.forEach { part ->
                Chip(humanise(part.name.lowercase()), range.departure == part) {
                    onChange(range.copy(departure = part))
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    if (pickFrom) {
        PickDate(range.startDate, { pickFrom = false }) { onChange(range.copy(startDate = it)) }
    }
    if (pickTo) {
        PickDate(range.endDate, { pickTo = false }) { onChange(range.copy(endDate = it)) }
    }
}

private fun clockText(time: LocalTime?): String =
    time?.let { "%02d:%02d".format(it.hour, it.minute) } ?: "–"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(label) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PickDate(initial: LocalDate, close: () -> Unit, picked: (LocalDate) -> Unit) {
    // The picker speaks in UTC midnights.
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
    )
    DatePickerDialog(
        onDismissRequest = close,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let {
                    picked(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate())
                }
                close()
            }) {
                Text("OK")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    ) {
        DatePicker(state)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PickTime(initial: LocalTime, close: () -> Unit, picked: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)
    AlertDialog(
        onDismissRequest = close,
        confirmButton = {
            TextButton(onClick = {
                picked(LocalTime.of(state.hour, state.minute))
                close()
            }) {
                Text("OK")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
        text = { TimePicker(state) },
    )
}
