package app.guna.tracker

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import app.guna.tracker.ui.AppScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Health Connect opens the app with these to ask why it wants each permission.
        val explainHealth = intent?.action in setOf(
            "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE",
            "android.intent.action.VIEW_PERMISSION_USAGE",
        )
        setContent {
            MaterialTheme {
                AppScreen(explainHealth)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as GunaApp).collectHealthSoon()
    }
}
