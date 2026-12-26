package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalDate

/** Calm hub reached from the `More` bottom-nav tab, keeping all existing tools 1-2 taps away. */
@Composable
fun MoreScreen(open: (Screen) -> Unit, backupError: String? = null) {
    val isSunday = LocalDate.now().dayOfWeek == DayOfWeek.SUNDAY
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("More", style = MaterialTheme.typography.headlineSmall)
        if (!backupError.isNullOrBlank()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Backup needs attention", style = MaterialTheme.typography.titleSmall)
                    Text(
                        backupError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { open(Screen.Settings) }) { Text("Open Settings") }
                }
            }
        }
        LinkGroup(
            "Daily & review",
            listOf(
                "Habits" to Screen.Habits,
                "Recap meals" to Screen.Recap,
                (if (isSunday) "Weekly review (ready)" else "Weekly review") to Screen.WeeklyReview,
                "Calendar" to Screen.Calendar,
                "Search diary" to Screen.DiarySearch,
                "Drafts" to Screen.Drafts,
                "Suggestions" to Screen.Suggestions,
                "Similar meals & spice" to Screen.FoodVariations(),
                "Guide" to Screen.Guide(),
                "AI intake (off by default)" to Screen.Intake,
            ),
            open,
        )
        LinkGroup(
            "Explore & test",
            listOf(
                "Hypothesis Lab" to Screen.HypothesisLab,
                "Comparisons" to Screen.Comparisons,
                "Your hunches" to Screen.HunchResults,
                "What the data says" to Screen.Claims,
            ),
            open,
        )
        LinkGroup(
            "Sources & setup",
            listOf(
                "Health Connect" to Screen.HealthPermissions,
                "Phone signals" to Screen.PhoneSignals,
                "Settings" to Screen.Settings,
                "Engine details" to Screen.EngineDetails,
                "Health Connect check" to Screen.HealthConnectCheck,
            ),
            open,
        )
    }
}

@Composable
private fun LinkGroup(
    title: String,
    items: List<Pair<String, Screen>>,
    open: (Screen) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
            items.forEach { (label, screen) ->
                TextButton(
                    onClick = { open(screen) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(label, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}
