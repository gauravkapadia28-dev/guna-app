package app.guna.tracker

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hard rule 1: no network, and Android never copies the app's data anywhere. */
class ManifestPrivacyTest {
    // Unit tests run from the app folder.
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    @Test
    fun noInternetPermission() {
        assertFalse("android.permission.INTERNET" in manifest)
    }

    @Test
    fun androidBackupStaysOff() {
        assertTrue("android:allowBackup=\"false\"" in manifest)
        assertTrue("android:dataExtractionRules=\"@xml/data_extraction_rules\"" in manifest)
    }

    @Test
    fun noForegroundServicePermission() {
        // ADR-004 section 5: background analysis runs as WorkManager jobs, never a foreground
        // service. The only mention allowed is the line that removes WorkManager's declaration.
        val declarations = Regex("<uses-permission[^>]*>").findAll(manifest).map { it.value }
        val foreground = declarations.filter { "FOREGROUND_SERVICE" in it }.toList()
        assertTrue(foreground.all { "tools:node=\"remove\"" in it })
        assertFalse("<service" in manifest)
    }
}
