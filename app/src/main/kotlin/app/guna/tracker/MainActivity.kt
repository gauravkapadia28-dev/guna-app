package app.guna.tracker

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.guna.tracker.ui.AppScreen
import app.guna.tracker.ui.GunaTheme
import app.guna.tracker.widget.EXTRA_OPEN_TODAY

class MainActivity : ComponentActivity() {
    private var openToday by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Health Connect opens the app with these to ask why it wants each permission.
        val explainHealth = intent?.action in setOf(
            "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE",
            "android.intent.action.VIEW_PERMISSION_USAGE",
        )
        openToday = intent?.getBooleanExtra(EXTRA_OPEN_TODAY, false) == true
        val display = (application as GunaApp).displayPreferences
        setContent {
            val themeMode by display.themeMode.collectAsState()
            GunaTheme(themeMode) {
                AppScreen(explainHealth = explainHealth, openToday = openToday) {
                    openToday = false
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_TODAY, false)) {
            openToday = true
        }
    }

    override fun onStart() {
        super.onStart()
        (application as GunaApp).appOpened()
    }
}
