package app.guna.tracker.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import app.guna.tracker.GunaApp
import app.guna.tracker.MainActivity
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineClient
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.newEngineDispatcher
import app.guna.tracker.entry.Fixtures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How long each fake engine call takes, so that screens are still loading when back arrives. */
private const val CALL_MILLIS = 5L

private const val ROUNDS = 30

/** The start of the recent card's second line, which goes on to show filled values. */
private const val RECENT = "2026-01-02 08:10"

/** The app with a canned engine behind the real [EngineClient], and no background work. */
class NavigationTestApp : GunaApp() {
    override val engine: Engine = EngineClient(newEngineDispatcher(), ::answer)

    override fun scheduleBackgroundWork() = Unit

    override fun appOpened() = Unit

    private fun answer(request: String): String {
        Thread.sleep(CALL_MILLIS)
        val op = Json.parseToJsonElement(request).jsonObject.getValue("op").jsonPrimitive.content
        return when (op) {
            "engine.info" -> EngineFake.INFO
            "engine.open" -> EngineFake.OPEN
            "kinds.list" -> Fixtures.kinds
            "store.current" -> Fixtures.entries("entries", Fixtures.entry())
            "store.history" -> Fixtures.entries("versions", Fixtures.entry())
            "store.drafts" -> Fixtures.entries("entries", Fixtures.entry(id = "d1", source = "passive"))
            "store.draft_duplicates" -> Fixtures.ok("""{"duplicates":{}}""")
            "menu.warnings" -> Fixtures.ok("""{"warnings":[]}""")
            "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
            "food.recent_meals" -> Fixtures.ok("""{"meals":[]}""")
            "food.recent_items" -> Fixtures.ok("""{"items":[]}""")
            "habits.list" -> Fixtures.ok("""{"habits":[],"active_count":0,"soft_cap":12,"over_soft_cap":false}""")
            else -> Fixtures.error("unknown_op", op)
        }
    }
}

// A tall screen, so every tile and button is composed without scrolling the home grid.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = NavigationTestApp::class, qualifiers = "w411dp-h4000dp")
class NavigationStressTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private val app: GunaApp get() = rule.activity.application as GunaApp

    private val depth: Int
        get() = ViewModelProvider(rule.activity)[NavViewModel::class.java].stack.size

    private fun waitFor(text: String, substring: Boolean = false) {
        rule.waitUntil(10_000) {
            rule.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun tap(text: String, substring: Boolean = false) {
        waitFor(text, substring)
        rule.onAllNodes(hasText(text, substring = substring)).onFirst().performClick()
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    @Test
    fun openingScreensAndGoingBackQuicklyDoesNotCrash() {
        repeat(ROUNDS) { round ->
            // Every other pair of rounds leaves at once, while the screen is still loading.
            val settle = round % 4 < 2
            when (round % 3) {
                0 -> {
                    tap(RECENT, substring = true)
                    if (settle) {
                        tap("Edit")
                        if (round % 2 == 0) waitFor("Save")
                        back()
                        waitFor("History")
                    }
                }
                1 -> {
                    tap("Mood now")
                    if (settle) waitFor("Save")
                }
                else -> {
                    tap("Drafts", substring = true)
                    if (settle) waitFor("Dismiss")
                }
            }
            back()
            assertEquals("round $round", 1, depth)
        }
        // Let any load that was cut off finish.
        Thread.sleep(50 * CALL_MILLIS)
        rule.waitForIdle()
        waitFor("Recent entries")
        assertNull(app.crashLog.latest())
    }

    @Test
    fun twoBacksBeforeARedrawLeaveOnlyOneScreen() {
        tap(RECENT, substring = true)
        tap("Edit")
        assertEquals(3, depth)
        rule.runOnUiThread {
            rule.activity.onBackPressedDispatcher.onBackPressed()
            rule.activity.onBackPressedDispatcher.onBackPressed()
        }
        rule.waitForIdle()
        assertEquals(2, depth)
        assertNull(app.crashLog.latest())
    }

    @Test
    fun engineDetailsShowsCopiesAndClearsTheCrashRecord() {
        app.crashLog.record(IllegalStateException("synthetic failure"))

        tap("More")
        tap("Engine details")
        waitFor("Last crash")
        tap("Copy")

        val clipboard = rule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copied = clipboard.primaryClip?.getItemAt(0)?.text.toString()
        assertTrue("synthetic failure" in copied)

        tap("Clear")
        assertNull(app.crashLog.latest())
    }
}
