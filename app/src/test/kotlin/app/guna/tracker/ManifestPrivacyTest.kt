package app.guna.tracker

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hard rule 1: no network, and Android never copies the app's data anywhere. */
class ManifestPrivacyTest {
    // Unit tests run from the app folder.
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    /** Every `<uses-permission ...>` tag in the source manifest. */
    private val permissionDeclarations: List<String> =
        Regex("<uses-permission[^>]*>").findAll(manifest).map { it.value }.toList()

    /**
     * Passes only when every declaration naming [permission] removes it. A permission declared
     * without `tools:node="remove"` would be requested by the app (hard rule 1).
     */
    private fun assertOnlyRemoved(permission: String) {
        val declarations = permissionDeclarations.filter { permission in it }
        assertTrue(
            "android.permission.$permission is requested; only a tools:node=\"remove\" is allowed",
            declarations.all { "tools:node=\"remove\"" in it },
        )
    }

    @Test
    fun noInternetPermission() {
        assertOnlyRemoved("INTERNET")
    }

    @Test
    fun noAccessNetworkStatePermission() {
        // WorkManager's manifest declares it; no work request uses a network constraint.
        assertOnlyRemoved("ACCESS_NETWORK_STATE")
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
        assertOnlyRemoved("FOREGROUND_SERVICE")
        assertFalse("<service" in manifest)
    }
}
