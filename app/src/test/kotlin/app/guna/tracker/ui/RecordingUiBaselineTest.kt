package app.guna.tracker.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import app.guna.tracker.GunaApp
import app.guna.tracker.MainActivity
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineClient
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.newEngineDispatcher
import app.guna.tracker.entry.Fixtures
import app.guna.tracker.entry.FormDraft
import app.guna.tracker.entry.PrefsUnsavedDraftStore
import app.guna.tracker.intake.IntakeTransport
import app.guna.tracker.intake.IntakeTransportResult
import app.guna.tracker.intake.PrefsIntakeSettings
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    val gapDays: Long = 0L,
    val foodEdit: Boolean = false,
    val twoServings: Boolean = false,
    val draftRecovery: Boolean = false,
    val intakeReview: Boolean = false,
    val saveError: Boolean = false,
)

/** Synthetic helper used only by the baseline test app to reach the real review UI. */
class BaselineIntakeTransport : IntakeTransport {
    override val destination = "Synthetic test helper (local fake)"
    override val installed = true
    override suspend fun send(payload: String): IntakeTransportResult =
        IntakeTransportResult.Ok("""{"synthetic":"response"}""")
}

/**
 * App under baseline tests: a canned engine behind the real [EngineClient], no background
 * work, and the scenario applied before the activity starts so the first frame is stable.
 */
open class BaselineTestApp : GunaApp() {
    protected open val scenario: BaselineScenario get() = BaselineScenario()

    override val engine: Engine = EngineClient(newEngineDispatcher(), ::answer)

    override fun scheduleBackgroundWork() = Unit

    override fun appOpened() = Unit

    override fun onCreate() {
        super.onCreate()
        if (scenario.fontScale != 1f) {
            registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
                override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                    val cfg = Configuration(activity.resources.configuration).apply {
                        fontScale = scenario.fontScale
                    }
                    @Suppress("DEPRECATION")
                    activity.resources.updateConfiguration(cfg, activity.resources.displayMetrics)
                }
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            })
        }
    }

    override fun attachBaseContext(base: Context) {
        val cfg = Configuration(base.resources.configuration).apply {
            fontScale = scenario.fontScale
        }
        val scaledBase = if (scenario.fontScale != 1f) {
            base.createConfigurationContext(cfg)
        } else {
            base
        }
        super.attachBaseContext(scaledBase)
        RuntimeEnvironment.setFontScale(scenario.fontScale)
        PreferenceDisplayStore(this).setThemeMode(scenario.theme)
        if (scenario.draftRecovery) {
            PrefsUnsavedDraftStore(this).saveForm(
                FormDraft(
                    kindId = "note",
                    values = emptyMap(),
                    texts = mapOf("text" to "Synthetic recovered note"),
                ),
            )
        }
        if (scenario.intakeReview) {
            PrefsIntakeSettings(this).apply {
                optInAcknowledged = true
                enabled = true
            }
        }
    }

    override val intakeTransport: IntakeTransport
        get() = if (scenario.intakeReview) BaselineIntakeTransport() else super.intakeTransport

    private fun answer(request: String): String {
        val op = Json.parseToJsonElement(request).jsonObject.getValue("op").jsonPrimitive.content
        return when (op) {
            "engine.info" -> EngineFake.INFO
            "engine.open" -> EngineFake.OPEN
            "kinds.list" -> Fixtures.kinds
            "guide.list" -> Fixtures.ok(File("../data/guide/guide.json").readText())
            "intake.schema" -> Fixtures.ok(
                File("../engine/src/guna_engine/data/public_extraction_schema.json").readText(),
            )
            "intake.hints" -> Fixtures.ok("""{"hints":[]}""")
            "intake.validate" -> Fixtures.ok(
                """
                {"db_id":"db-synthetic","proposals":[
                  {"temp_id":"m1","kind":"food","payload":{"items":["dal"],"portion":"usual"},
                   "event_status":"completed","committable":true,
                   "requires_local_confirmation":false,"ready_to_commit":true,
                   "uncertain_fields":[],"missing_fields":[],"unresolved_refs":[],
                   "spans":[{"start":15,"end":18,"text":"dal"}],
                   "resolved_time":{"precision":"part_of_day","start":"2026-01-05T12:00:00Z",
                                    "end":"2026-01-05T16:00:00Z","tz":"UTC"}},
                  {"temp_id":"a1","kind":"food_after","payload":{"meal":"${'$'}temp:m1","effects":["heavy"]},
                   "event_status":"completed","committable":true,
                   "requires_local_confirmation":false,"ready_to_commit":false,
                   "uncertain_fields":[],"missing_fields":[],"unresolved_refs":["meal"],
                   "spans":[{"start":0,"end":8,"text":"At lunch"}],
                   "resolved_time":{"precision":"part_of_day","start":"2026-01-05T12:00:00Z",
                                    "end":"2026-01-05T16:00:00Z","tz":"UTC"}},
                  {"temp_id":"m2","kind":"food","payload":{"items":["dal"]},
                   "event_status":"completed","committable":true,
                   "requires_local_confirmation":false,"ready_to_commit":false,
                   "uncertain_fields":[],"missing_fields":["portion"],"unresolved_refs":[],
                   "spans":[],"resolved_time":{"precision":"part_of_day",
                    "start":"2026-01-05T12:00:00Z","end":"2026-01-05T16:00:00Z","tz":"UTC"}}
                ],"unassigned_fragments":[],"sensitive_hints":[]}
                """.trimIndent(),
            )
            "store.record" -> if (scenario.saveError) {
                Fixtures.error("invalid_payload", "synthetic validation error", "text")
            } else {
                Fixtures.ok(Fixtures.entry())
            }
            "store.current" -> when {
                scenario.foodEdit || scenario.twoServings -> Fixtures.entries("entries", foodEntry())
                scenario.recent || scenario.gapDays > 0L -> {
                    val at = if (scenario.gapDays > 0L) {
                        Instant.now().minus(scenario.gapDays, ChronoUnit.DAYS).toString()
                    } else {
                        "2026-01-02T08:10:00Z"
                    }
                    Fixtures.entries(
                        "entries",
                        Fixtures.entry(
                            kind = "food",
                            start = at,
                            end = at,
                            payload = """{"items":["Dish 1"],"portion":"usual"}""",
                        ),
                    )
                }
                else -> Fixtures.entries("entries")
            }
            "store.history" -> if (scenario.foodEdit || scenario.twoServings) {
                Fixtures.entries("versions", foodEntry())
            } else {
                Fixtures.entries("versions")
            }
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

    private fun foodEntry(): String = if (scenario.twoServings) {
        Fixtures.entry(
            id = "f2",
            kind = "food",
            payload = """{"items":["Dal","Dal","Roasted vegetable sambar with curry leaves and tamarind"],""" +
                """"portion":"usual","item_keys":["K1","K2","K3"],""" +
                """"variations":{"version":1,"observations":[{"item_key":"K2","dimension":"pungency",""" +
                """"comparison":"more","scope":"item"}]}}""",
        )
    } else {
        Fixtures.entry(
            id = "f1",
            kind = "food",
            payload = """{"items":["Dish 1","Dish 2"],"portion":"usual","item_keys":["K1","K2"],""" +
                """"variations":{"version":1,"observations":[{"item_key":"K2","dimension":"pungency",""" +
                """"comparison":"more","scope":"item"}]}}""",
        )
    }
}

class LightBaselineApp : BaselineTestApp()

class DarkLargeBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(
        theme = ThemeMode.DARK,
        fontScale = 1.3f,
        recent = true,
        gapDays = 5L,
    )
}

class ManyHabitsBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(habits = 12)
}

class FoodEditBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(foodEdit = true)
}

class FoodTwoServingsBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(twoServings = true)
}

class DraftRecoveryBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(draftRecovery = true)
}

class IntakeReviewBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(intakeReview = true)
}

class ErrorFormBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(saveError = true)
}

/**
 * Synthetic phone-size Compose/Robolectric baseline harness (`W0-3`, de06204 #5). Renders the real
 * app screens at 360 x 800 dp and asserts visible controls, real font scale, tap outcomes, and
 * layout stability; writes PNG screenshots only when `GUNA_SCREENSHOTS_DIR` or `-Dguna.screenshotsDir` is set.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class RecordingUiBaselineTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun waitForText(text: String, substring: Boolean = false) {
        rule.waitUntil(10_000) {
            rule.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun tapText(text: String, substring: Boolean = false) {
        waitForText(text, substring)
        rule.onAllNodes(hasText(text, substring = substring)).onFirst().performClick()
        rule.waitForIdle()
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
    fun homePlacesShortcutsAndInlinePhaseMoodAboveFoldWithoutDuplicates() {
        waitForText("Shortcuts")
        rule.onNodeWithText("Shortcuts").assertIsDisplayed()
        rule.onAllNodesWithText("+ Note").onFirst().assertIsDisplayed()
        rule.onNodeWithText("Food").assertIsDisplayed()
        // Default shortcuts no longer duplicate inline Phase/Mood scales.
        assertTrue(rule.onAllNodesWithText("Phase today").fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithText("Mood now").fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithText("Manage tiles").fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithText("How recording works").fetchSemanticsNodes().isEmpty())
        waitForText("Phase: Not set")
        rule.onNodeWithText("Phase: Not set").assertIsDisplayed()
        rule.onNodeWithText("Mood: Not set").assertIsDisplayed()
        rule.onNodeWithText("Save").assertIsDisplayed().assertIsNotEnabled()
        saveShot("home_light_360")
    }

    @Test
    @Config(application = DarkLargeBaselineApp::class, qualifiers = "w360dp-h800dp-xxhdpi")
    fun homeDarkModeLargeFontAfterGapKeepsInlineRatingVisible() {
        waitForText("Shortcuts")
        val actualScale = rule.activity.resources.configuration.fontScale
        assertEquals(1.3f, actualScale, 0.01f)
        assertEquals(1.3f, rule.density.fontScale, 0.01f)
        rule.onNodeWithText("Today is ready").assertIsDisplayed()
        rule.onNodeWithText("Phase: Not set").assertIsDisplayed()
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

    @Test
    @Config(application = FoodEditBaselineApp::class)
    fun foodEditShowsPortionAboveFoldSingleSummaryAndExpandsSelectedRow() {
        waitForText("Shortcuts")
        rule.onNode(hasScrollAction())
            .performScrollToNode(hasText("2026-01-02 08:10", substring = true))
        tapText("2026-01-02 08:10", substring = true)
        waitForText("History")
        tapText("Edit")
        waitForText("Items *")
        // Portion * is visible without scrolling.
        rule.onNodeWithText("Portion *").assertIsDisplayed()
        // Exception summary appears exactly once (not 3 times).
        assertEquals(
            1,
            rule.onAllNodesWithText("Dish 2 · spicier than usual").fetchSemanticsNodes().size,
        )
        // Duplicate/Remove hidden on unselected rows.
        assertTrue(rule.onAllNodesWithText("Duplicate serving").fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithText("Remove").fetchSemanticsNodes().isEmpty())
        // Whole-meal variation collapsed by default.
        rule.onNodeWithText("Whole-meal variation").performScrollTo().assertIsDisplayed()
        // Tapping Dish 2 reveals named spiciness controls, Duplicate serving and Remove.
        rule.onNodeWithText("Dish 2 •").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Spiciness vs usual").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("More spicy").assertIsDisplayed()
        rule.onNodeWithText("Spicy").assertIsDisplayed()
        rule.onNodeWithText("Duplicate serving").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Remove").assertIsDisplayed()
        rule.onAllNodesWithText("Save").onFirst().assertIsDisplayed()
        saveShot("food_edit_360")
    }

    @Test
    @Config(application = FoodTwoServingsBaselineApp::class)
    fun foodTwoIdenticalServingsAndLongLabelStayClearAndActionable() {
        waitForText("Shortcuts")
        rule.onNode(hasScrollAction())
            .performScrollToNode(hasText("2026-01-02 08:10", substring = true))
        tapText("2026-01-02 08:10", substring = true)
        waitForText("History")
        tapText("Edit")
        waitForText("Items *")
        rule.onNodeWithText("Dal #1").assertIsDisplayed()
        rule.onNodeWithText("Dal #2 •").assertIsDisplayed()
        rule.onNodeWithText("Portion *").assertIsDisplayed()
        rule.onNodeWithText("Dal #2 •").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Spiciness vs usual").assertIsDisplayed()
        rule.onNodeWithText("Duplicate serving").assertIsDisplayed()
        rule.onNodeWithText("Remove").assertIsDisplayed()
        assertEquals(
            1,
            rule.onAllNodesWithText("Dal · spicier than usual").fetchSemanticsNodes().size,
        )
        saveShot("food_two_servings_360")
    }

    @Test
    @Config(application = DraftRecoveryBaselineApp::class)
    fun draftRecoveryOffersResumeAndDiscardWithoutOverwriting() {
        waitForText("Shortcuts")
        rule.onAllNodesWithText("+ Note").onFirst().performClick()
        waitForText("Unsaved draft found")
        rule.onNodeWithText("Resume").assertIsDisplayed()
        rule.onNodeWithText("Discard").assertIsDisplayed()
        saveShot("draft_recovery_360")
    }

    @Test
    @Config(application = IntakeReviewBaselineApp::class)
    fun intakePreviewAndReviewShowHumanReadableEntriesAndHideRepeatSend() {
        waitForText("Shortcuts")
        tapText("More")
        tapText("AI intake (off by default)")
        waitForText("AI intake")
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("At lunch I had dal.")
        tapText("Preview outbound payload")
        waitForText("What will be sent")
        rule.onNodeWithText("Synthetic test helper", substring = true).performScrollTo()
            .assertIsDisplayed()
        rule.onNodeWithText("Show exact complete payload").performScrollTo().performClick()
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasText("At lunch I had dal.", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        rule.onAllNodes(hasText("At lunch I had dal.", substring = true)).onFirst()
            .performScrollTo()
        saveShot("intake_preview_360")
        tapText("Hide exact complete payload")
        tapText("Send")
        waitForText("Review entries", substring = true)
        // Repeat Send is hidden during review.
        assertTrue(rule.onAllNodesWithText("Send").fetchSemanticsNodes().isEmpty())
        // Raw JSON, $temp: refs and UTC 'Z' timestamps are hidden behind Technical details.
        assertTrue(
            rule.onAllNodesWithText("\$temp:", substring = true).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            rule.onAllNodesWithText("{\"items\"", substring = true).fetchSemanticsNodes().isEmpty(),
        )
        rule.onAllNodesWithText("Food", substring = false).onFirst().assertIsDisplayed()
        rule.onAllNodesWithText("Linked to:", substring = true).onFirst().performScrollTo()
            .assertIsDisplayed()
        rule.onAllNodesWithText("When:", substring = true).onFirst().performScrollTo()
            .assertIsDisplayed()
        // Inline missing portion correction enables selection without a second model request.
        rule.onNodeWithText("Missing: Portion").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Small").performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Missing: Portion").fetchSemanticsNodes().isEmpty())
        saveShot("intake_review_360")
    }

    @Test
    @Config(application = LightBaselineApp::class)
    fun guidePageBackReturnsToListAndLeavesTheHelpScreenOnNextBack() {
        waitForText("Shortcuts")
        tapText("More")
        tapText("Guide")
        waitForText("Bundled offline help", substring = true)
        tapText("Record the minimum")
        waitForText("All guide pages", substring = true)
        rule.onNodeWithText("Where").assertIsDisplayed()
        saveShot("guide_page_360")
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        waitForText("Bundled offline help", substring = true)
        assertTrue(
            rule.onAllNodesWithText("All guide pages", substring = true)
                .fetchSemanticsNodes().isEmpty(),
        )
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        waitForText("Daily & review")
        assertFalse(
            rule.onAllNodesWithText("Bundled offline help", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    @Config(application = LightBaselineApp::class)
    fun todayCheckInKeepsHeaderSaveAndPhasePositionStableOnSelection() {
        waitForText("Phase: Not set")
        val beforeTop = rule.onNodeWithText("Phase: Not set").fetchSemanticsNode().boundsInRoot.top
        rule.onNodeWithContentDescription("Decrease Phase").performClick()
        waitForText("Phase: 0")
        val afterTop = rule.onNodeWithText("Phase: 0").fetchSemanticsNode().boundsInRoot.top
        // Selecting Phase 0 must NOT jump the first rating vertically.
        assertEquals(beforeTop, afterTop, 2f)
        assertTrue(rule.onAllNodesWithText("Phase: Not set").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("Mood: Not set").assertIsDisplayed()
        rule.onAllNodesWithText("Save").onFirst().assertIsDisplayed().assertIsEnabled()
        saveShot("today_zero_360")
    }

    @Test
    @Config(application = LightBaselineApp::class)
    fun todaySavedStateShowsSummaryEditAndUndo() {
        waitForText("Phase: Not set")
        rule.onNodeWithContentDescription("Decrease Phase").performClick()
        waitForText("Phase: 0")
        rule.onAllNodesWithText("Save").onFirst().performClick()
        waitForText("Phase 0")
        rule.onAllNodesWithText("Edit").onFirst().assertIsDisplayed()
        rule.onAllNodesWithText("Undo").onFirst().assertIsDisplayed()
        saveShot("today_saved_360")
    }

    @Test
    @Config(application = LightBaselineApp::class)
    fun todayNoteKeyboardUpKeepsHeaderSaveReachable() {
        waitForText("Phase: Not set")
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Large buttons"))
        // The last "+ Note" belongs to the inline Check-in card (first is on Shortcuts).
        rule.onAllNodesWithText("+ Note").onLast().performClick()
        rule.waitForIdle()
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Quick evening note")
        rule.waitForIdle()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Check-in"))
        rule.onAllNodesWithText("Save").onFirst().assertIsDisplayed().assertIsEnabled()
        saveShot("today_keyboard_360")
    }

    @Test
    @Config(application = ErrorFormBaselineApp::class)
    fun formErrorStateIsVisibleAbovePersistentSave() {
        waitForText("Shortcuts")
        rule.onAllNodesWithText("+ Note").onFirst().performClick()
        waitForText("Text *")
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Synthetic note")
        rule.onAllNodesWithText("Save").onFirst().performClick()
        waitForText("synthetic validation error")
        rule.onAllNodesWithText("synthetic validation error").onFirst().assertIsDisplayed()
        rule.onAllNodesWithText("Save").onFirst().assertIsDisplayed()
        saveShot("form_error_360")
    }
}
