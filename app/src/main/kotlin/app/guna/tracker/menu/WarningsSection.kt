package app.guna.tracker.menu

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

@Composable
fun WarningsSection(model: WarningsViewModel) {
    val warnings by model.state.collectAsState()
    val activity = LocalContext.current as? ComponentActivity
    // Reads on each return to the app; adding the observer also replays the current resume.
    DisposableEffect(activity, model) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) model.refresh()
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }
    if (warnings.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        warnings.forEach { text ->
            Card(Modifier.fillMaxWidth()) { Text(text, Modifier.padding(12.dp)) }
        }
        Text(
            "From the old texts and our reading of them, not yet checked on you.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
