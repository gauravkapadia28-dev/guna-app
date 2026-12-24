package app.guna.tracker

import app.guna.tracker.widget.ALLOWED_WIDGET_EDITOR_KINDS
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Launcher long-press shortcuts only open a form; they never save, and never carry private kinds. */
class LauncherShortcutsTest {
    // Unit tests run from the app folder.
    private val xmlFile = File("src/main/res/xml/shortcuts.xml")
    private val manifest = File("src/main/AndroidManifest.xml").readText()
    private val kindsFile = File("../data/kinds/entry_kinds.json")

    private val shortcuts: List<Element> by lazy {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
        val nodes = doc.getElementsByTagName("shortcut")
        (0 until nodes.length).map { nodes.item(it) as Element }
    }

    /** The EXTRA_OPEN_KIND value each shortcut carries. */
    private fun kindOf(shortcut: Element): String {
        val intent = shortcut.getElementsByTagName("intent").item(0) as Element
        val extras = intent.getElementsByTagName("extra")
        assertEquals("one extra per shortcut", 1, extras.length)
        val extra = extras.item(0) as Element
        assertEquals("app.guna.tracker.EXTRA_OPEN_KIND", extra.getAttribute("android:name"))
        return extra.getAttribute("android:value")
    }

    private val kinds: List<String> = shortcuts.map { kindOf(it) }

    @Test
    fun exactlyTheFourEverydayKinds() {
        assertEquals(listOf("food", "sleep", "note", "mood_moment"), kinds)
    }

    @Test
    fun atMostFourShortcuts() {
        assertTrue(shortcuts.size <= 4)
    }

    @Test
    fun noPrivateMedicineOrSubstanceKinds() {
        val forbidden = setOf("libido", "sexual_activity", "medicine_dose", "substance", "medicine")
        assertTrue(kinds.none { it in forbidden })
    }

    @Test
    fun everyKindExistsInEntryKinds() {
        val ids = Json.parseToJsonElement(kindsFile.readText()).jsonObject["kinds"]!!.jsonArray
            .map { it.jsonObject["id"]!!.jsonPrimitive.content }
            .toSet()
        kinds.forEach { assertTrue("$it is not an entry kind", it in ids) }
    }

    @Test
    fun everyKindIsAcceptedByMainActivity() {
        kinds.forEach { assertTrue("$it is not in the MainActivity allow-list", it in ALLOWED_WIDGET_EDITOR_KINDS) }
    }

    @Test
    fun intentsTargetTheAppAndMainActivity() {
        shortcuts.forEach { s ->
            val intent = s.getElementsByTagName("intent").item(0) as Element
            assertEquals("app.guna.tracker", intent.getAttribute("android:targetPackage"))
            assertEquals("app.guna.tracker.MainActivity", intent.getAttribute("android:targetClass"))
        }
    }

    @Test
    fun manifestReferencesShortcutsFile() {
        assertTrue("<meta-data" in manifest && "android:name=\"android.app.shortcuts\"" in manifest)
        assertTrue("android:resource=\"@xml/shortcuts\"" in manifest)
    }

    @Test
    fun labelsAreStringResources() {
        shortcuts.forEach { s ->
            val label = s.getAttribute("android:shortcutShortLabel")
            assertTrue("label must be a string resource: $label", label.startsWith("@string/"))
        }
    }
}
