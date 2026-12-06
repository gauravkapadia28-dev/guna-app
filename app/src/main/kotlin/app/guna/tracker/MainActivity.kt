package app.guna.tracker

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(this))
        }
        setContent {
            MaterialTheme {
                DebugScreen()
            }
        }
    }
}

/** Debug screen: proves the engine runs on the phone by showing `guna_engine.ping()`. */
@Composable
private fun DebugScreen() {
    val status by produceState("Starting engine...") {
        value = withContext(Dispatchers.Default) {
            try {
                val ping = Python.getInstance().getModule("guna_engine").callAttr("ping").asMap()
                val engine = ping.entries.firstOrNull { it.key.toString() == "engine" }?.value?.toString()
                val ok = ping.entries.firstOrNull { it.key.toString() == "ok" }?.value?.toBoolean() ?: false
                describeEngine(engine, ok)
            } catch (e: Exception) {
                "Engine error: ${e.message}"
            }
        }
    }
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(status, style = MaterialTheme.typography.titleMedium)
    }
}
