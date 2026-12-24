package app.guna.tracker

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hard rule 3: the app never prompts for input. It uses no alarm API anywhere, and notification
 * APIs only for the one quiet control he turns on himself, in the quick/ package.
 */
class NoPromptApiTest {
    private val notificationWords = listOf(
        "NotificationManager",
        "NotificationCompat",
        "NotificationChannel",
        "Notification.Builder",
        "POST_NOTIFICATIONS",
    )
    private val alarmWords = listOf(
        "AlarmManager",
        "AlarmClock",
        "SCHEDULE_EXACT_ALARM",
        "USE_EXACT_ALARM",
    )

    // Unit tests run from the app folder.
    private val sources = File("src/main").walk()
        .filter { it.isFile && it.extension in setOf("kt", "java", "xml") }
        .toList()

    private val quickSources = sources.filter { "/tracker/quick/" in it.invariantSeparatorsPath }

    private fun hits(files: List<File>, words: List<String>): List<String> = files.flatMap { file ->
        val text = file.readText()
        words.filter { it in text }.map { "${file.name}: $it" }
    }

    @Test
    fun mainSourcesUseNoAlarmApi() {
        assertTrue("no sources found", sources.any { it.name == "MainActivity.kt" })
        assertEquals(emptyList<String>(), hits(sources, alarmWords))
    }

    @Test
    fun onlyQuickRecordingUsesNotificationApis() {
        val others = sources - quickSources.toSet()
        val manifest = listOf("AndroidManifest.xml: POST_NOTIFICATIONS")
        assertEquals(manifest, hits(others, notificationWords))
    }

    @Test
    fun quickRecordingSchedulesAndAlertsNothing() {
        assertTrue("no quick sources found", quickSources.any { it.name == "QuickMarkReceiver.kt" })
        val banned = listOf(
            "WorkManager",
            "AlarmManager",
            "BOOT_COMPLETED",
            "setSound",
            "FullScreenIntent",
            "IMPORTANCE_HIGH",
            "IMPORTANCE_DEFAULT",
        )
        assertEquals(emptyList<String>(), hits(quickSources, banned))
        val receiver = quickSources.filter { it.name == "QuickMarkReceiver.kt" }
        assertEquals(emptyList<String>(), hits(receiver, listOf("startActivity")))
    }

    @Test
    fun quickReceiverIsNotExported() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val receivers = Regex("<receiver[^>]*>").findAll(manifest).map { it.value }
        val quick = receivers.single { ".quick.QuickMarkReceiver" in it }
        assertTrue("android:exported=\"false\"" in quick)
    }
}
