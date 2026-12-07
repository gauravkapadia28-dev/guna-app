package app.guna.tracker

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hard rule 3: the app never prompts for input, so it uses no notification or alarm API. */
class NoPromptApiTest {
    private val banned = listOf(
        "NotificationManager",
        "NotificationCompat",
        "NotificationChannel",
        "Notification.Builder",
        "POST_NOTIFICATIONS",
        "AlarmManager",
        "AlarmClock",
        "SCHEDULE_EXACT_ALARM",
        "USE_EXACT_ALARM",
    )

    @Test
    fun mainSourcesUseNoNotificationOrAlarmApi() {
        // Unit tests run from the app folder.
        val sources = File("src/main").walk()
            .filter { it.isFile && it.extension in setOf("kt", "java", "xml") }
            .toList()
        assertTrue("no sources found", sources.any { it.name == "MainActivity.kt" })

        val hits = sources.flatMap { file ->
            val text = file.readText()
            banned.filter { it in text }.map { "${file.name}: $it" }
        }
        assertEquals(emptyList<String>(), hits)
    }
}
