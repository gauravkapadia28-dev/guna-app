package app.guna.tracker.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import app.guna.tracker.GunaApp
import app.guna.tracker.MainActivity
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineClient
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.newEngineDispatcher
import app.guna.tracker.entry.Fixtures
import java.io.File
import java.io.FileOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Synthetic data a phone-size baseline render starts from. */
data class BaselineScenario(
    val theme: ThemeMode = ThemeMode.LIGHT,
    val fontScale: Float = 1f,
    val habits: Int = 0,
    val recent: Boolean = false,
)

/**
 * App under baseline tests: a canned engine behind the real [EngineClient], no background
 * work, and the scenario applied before the activity starts so the first frame is stable.
 */
open class BaselineTestApp : GunaApp() {
    protected open val scenario: BaselineScenario get() = BaselineScenario()

    override val engine: Engine = EngineClient(newEngineDispatcher(), ::answer)

    override fun scheduleBackgroundWork() = Unit

    override fun appOpened() = Unit

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        RuntimeEnvironment.setFontScale(scenario.fontScale)
        PreferenceDisplayStore(this).setThemeMode(scenario.theme)
    }

    private fun answer(request: String): String {
        val op = Json.parseToJsonElement(request).jsonObject.getValue("op").jsonPrimitive.content
        return when (op) {
            "engine.info" -> EngineFake.INFO
            "engine.open" -> EngineFake.OPEN
            "kinds.list" -> Fixtures.kinds
            "store.current" -> if (scenario.recent) {
                Fixtures.entries(
                    "entries",
                    Fixtures.entry(
                        kind = "food",
                        payload = """{"items":["Dish 1"],"portion":"usual"}""",
                    ),
                )
            } else {
                Fixtures.entries("entries")
            }
            "store.history" -> Fixtures.entries("versions")
            "store.drafts" -> Fixtures.entries("entries")
            "store.draft_duplicates" -> Fixtures.ok("""{"duplicates":{}}""")
            "menu.warnings" -> Fixtures.ok("""{"warnings":[]}""")
            "settings.get" -> Fixtures.ok(
                """{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""",
            )
            "food.recent_meals" -> Fixtures.ok("""{"meals":[]}""")
            "food.recent_items" -> Fixtures.ok("""{"items":[]}""")
            "habits.list" -> Fixtures.ok(
                """{"habits":[${habitsJson()}],"active_count":${scenario.habits},""" +
                    """"soft_cap":12,"over_soft_cap":false}""",
            )
            else -> Fixtures.error("unknown_op", op)
        }
    }

    private fun habitsJson(): String = (1..scenario.habits).joinToString(",") { i ->
        """{"habit_id":"h$i","label":"Practice $i","status":"active","cadence":"daily",""" +
            """"skip_reserves_per_week":0,"summary":{"days":28,"done":2,"not_done":0,""" +
            """"skipped":0,"unknown":26,"week_done":1,"week_target":7,"reserve_skips_used":0,""" +
            """"reserve_skips_total":0,"today_status":"unknown","daily_states":[]}}"""
    }
}

class LightBaselineApp : BaselineTestApp()

class DarkLargeBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(theme = ThemeMode.DARK, fontScale = 1.3f, recent = true)
}

class ManyHabitsBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(habits = 12)
}

/**
 * Synthetic phone-size Compose/Robolectric baseline harness (`W0-3`). Renders the real
 * Home screen at 360 dp and always asserts core layout & privacy invariants; writes PNG
 * screenshots only when `GUNA_SCREENSHOTS_DIR` or `-Dguna.screenshotsDir` is set.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class RecordingUiBaselineTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun waitForText(text: String) {
        rule.waitUntil(10_000) {
            rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun saveShot(name: String) {
        val dir = System.getenv("GUNA_SCREENSHOTS_DIR")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("guna.screenshotsDir")?.takeIf { it.isNotBlank() }
            ?: return
        val view: View = rule.activity.window.decorView
        val folder = File(dir).apply { mkdirs() }
        if (view.width <= 0 || view.height <= 0) return
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        FileOutputStream(File(folder, "$name.png")).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    @Test
    @Config(application = LightBaselineApp::class)
    fun homePlacesShortcutsAndNoteAboveCollapsedReadings() {
        waitForText("Shortcuts")
        rule.onNodeWithText("Shortcuts").assertIsDisplayed()
        rule.onAllNodesWithText("+ Note").onFirst().assertIsDisplayed()
        rule.onNodeWithText("Food").assertIsDisplayed()
        waitForText("Phase: Not set")
        saveShot("home_light_360")
    }

    @Test
    @Config(application = DarkLargeBaselineApp::class)
    fun homeDarkModeAndLargeFontStayReadable() {
        waitForText("Shortcuts")
        rule.onNodeWithText("Shortcuts").assertIsDisplayed()
        rule.onAllNodesWithText("+ Note").onFirst().assertIsDisplayed()
        rule.onNodeWithText("Food").assertIsDisplayed()
        saveShot("home_dark_largefont_360")
    }

    @Test
    @Config(application = ManyHabitsBaselineApp::class)
    fun manyHabitsDoNotPushShortcutsAway() {
        waitForText("Shortcuts")
        rule.onNodeWithText("Shortcuts").assertIsDisplayed()
        rule.onNodeWithText("Food").assertIsDisplayed()
        assertTrue(
            rule.onAllNodesWithText("streak", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().isEmpty(),
        )
        saveShot("home_many_habits_360")
    }
}
