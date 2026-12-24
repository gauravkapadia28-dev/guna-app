package app.guna.tracker

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.guna.tracker.quick.EXTRA_OPEN_QUICK_MARKS
import app.guna.tracker.ui.AppScreen
import app.guna.tracker.ui.GunaTheme
import app.guna.tracker.widget.ALLOWED_WIDGET_EDITOR_KINDS
import app.guna.tracker.widget.EXTRA_OPEN_KIND
import app.guna.tracker.widget.EXTRA_OPEN_TODAY

class MainActivity : ComponentActivity() {
    private var openToday by mutableStateOf(false)
    private var openKind by mutableStateOf<String?>(null)
    private var openQuickMarks by mutableStateOf(false)

    private fun consumeWidgetExtras(target: Intent?) {
        if (target == null) return
        if (target.getBooleanExtra(EXTRA_OPEN_TODAY, false)) {
            openToday = true
            target.removeExtra(EXTRA_OPEN_TODAY)
        }
        if (target.getBooleanExtra(EXTRA_OPEN_QUICK_MARKS, false)) {
            openQuickMarks = true
            target.removeExtra(EXTRA_OPEN_QUICK_MARKS)
        }
        val kind = target.getStringExtra(EXTRA_OPEN_KIND)
        if (kind != null) {
            if (kind in ALLOWED_WIDGET_EDITOR_KINDS) {
                openKind = kind
            }
            target.removeExtra(EXTRA_OPEN_KIND)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Health Connect opens the app with these to ask why it wants each permission.
        val explainHealth = intent?.action in setOf(
            "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE",
            "android.intent.action.VIEW_PERMISSION_USAGE",
        )
        consumeWidgetExtras(intent)
        val display = (application as GunaApp).displayPreferences
        setContent {
            val themeMode by display.themeMode.collectAsState()
            GunaTheme(themeMode) {
                AppScreen(
                    explainHealth = explainHealth,
                    openToday = openToday,
                    openKind = openKind,
                    onTodayOpened = { openToday = false },
                    onKindOpened = { openKind = null },
                    openQuickMarks = openQuickMarks,
                    onQuickMarksOpened = { openQuickMarks = false },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeWidgetExtras(intent)
    }

    override fun onStart() {
        super.onStart()
        (application as GunaApp).appOpened()
    }
}
