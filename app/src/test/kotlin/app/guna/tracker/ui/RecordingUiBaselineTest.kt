package app.guna.tracker.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    val foodEdit: Boolean = false,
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

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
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
                scenario.foodEdit -> Fixtures.entries("entries", foodEntry())
                scenario.recent -> Fixtures.entries(
                    "entries",
                    Fixtures.entry(
                        kind = "food",
                        payload = """{"items":["Dish 1"],"portion":"usual"}""",
                    ),
                )
                else -> Fixtures.entries("entries")
            }
            "store.history" -> if (scenario.foodEdit) {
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

    private fun foodEntry(): String = Fixtures.entry(
        id = "f1",
        kind = "food",
        payload = """{"items":["Dish 1","Dish 2"],"portion":"usual","item_keys":["K1","K2"],""" +
            """"variations":{"version":1,"observations":[{"item_key":"K2","dimension":"pungency",""" +
            """"comparison":"more","scope":"item"}]}}""",
    )
}

class LightBaselineApp : BaselineTestApp()

class DarkLargeBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(theme = ThemeMode.DARK, fontScale = 1.3f, recent = true)
}

class ManyHabitsBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(habits = 12)
}

class FoodEditBaselineApp : BaselineTestApp() {
    override val scenario = BaselineScenario(foodEdit = true)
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

    @Test
    @Config(application = FoodEditBaselineApp::class)
    fun foodEditShowsVariationDetailsSeparateRemoveAndSave() {
        waitForText("Shortcuts")
        rule.onNode(hasScrollAction())
            .performScrollToNode(hasText("2026-01-02 08:10", substring = true))
        tapText("2026-01-02 08:10", substring = true)
        waitForText("History")
        tapText("Edit")
        waitForText("Items *")
        rule.onAllNodesWithText("Dish 2 · spicier than usual").onFirst().performScrollTo()
            .assertIsDisplayed()
        rule.onAllNodesWithText("Remove").onLast().performScrollTo().assertIsDisplayed()
        rule.onAllNodesWithText("Duplicate serving").onLast().performScrollTo()
            .assertIsDisplayed()
        rule.onNodeWithText("Whole meal").performScrollTo().assertIsDisplayed()
        rule.onAllNodesWithText("Save").onFirst().assertIsDisplayed()
        saveShot("food_edit_360")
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
    fun intakePreviewAndReviewShowTextDestinationEvidenceTimeAndDependencies() {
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
        waitForText("Review proposals", substring = true)
        waitForText("Evidence", substring = true)
        rule.onAllNodesWithText("Evidence", substring = true).onFirst().performScrollTo()
            .assertIsDisplayed()
        rule.onAllNodesWithText("Resolved:", substring = true).onFirst().performScrollTo()
            .assertIsDisplayed()
        rule.onNodeWithText("Depends on:", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Not selectable").performScrollTo().assertIsDisplayed()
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
    fun todayCheckInKeepsHeaderSaveReachableAndDistinguishesExplicitZero() {
        waitForText("Phase: Not set")
        rule.onNodeWithContentDescription("Decrease Phase").performClick()
        waitForText("Phase: 0")
        assertTrue(
            rule.onAllNodesWithText("Phase: Not set").fetchSemanticsNodes().isEmpty(),
        )
        rule.onAllNodesWithText("Save").onFirst().assertIsDisplayed()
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
