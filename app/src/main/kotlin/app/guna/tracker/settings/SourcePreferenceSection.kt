package app.guna.tracker.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun SourcePreferenceSection(model: SourcePreferenceViewModel) {
    val state by model.state.collectAsState()
    Column {
        Text("Where suggestions come from", style = MaterialTheme.typography.titleMedium)
        state.message?.let { Text(it) }
        state.options.forEach { option ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(selected = option.value == state.chosen) { model.choose(option.value) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = option.value == state.chosen, onClick = null)
                Text(option.label, Modifier.padding(start = 8.dp))
            }
        }
        Text(state.help, style = MaterialTheme.typography.bodySmall)
    }
}
