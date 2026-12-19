package app.guna.tracker.guide

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GuideViewModelTest {
    private val guideJson: String by lazy { File("../engine/src/guna_engine/data/guide.json").readText() }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun engine() = EngineFake(mapOf("guide.list" to Fixtures.ok(guideJson)))

    @Test
    fun loadsTheBundledOfflineGuideAndSearchesByIntent() {
        val model = GuideViewModel(engine())
        val state = model.state.value
        assertEquals(false, state.loading)
        assertTrue(state.pages.size >= 10)
        assertTrue(state.pages.any { it.id == "repeat_and_vary_one_dish" })

        model.setQuery("spicier dish")
        assertTrue(model.state.value.results.first().id == "repeat_and_vary_one_dish")
        model.setQuery("watch draft")
        assertTrue(model.state.value.results.take(2).any { it.id == "merge_a_watch_draft" })
        model.setQuery("zzzz-no-match")
        assertTrue(model.state.value.results.isEmpty())
        model.setQuery("")
        assertEquals(state.pages.size, model.state.value.results.size)
    }

    @Test
    fun opensAPageDirectlyAndCanReturnToTheList() {
        val model = GuideViewModel(engine(), initialPageId = "merge_a_watch_draft")
        val page = model.state.value.selected
        assertTrue(page != null && page.id == "merge_a_watch_draft")
        assertTrue(page!!.tapPath.isNotEmpty())
        assertTrue(page.exampleKind == "sleep")
        assertTrue(page.relatedPermissions.isNotEmpty())

        model.select("privacy_exceptions_and_retention")
        assertEquals("privacy_exceptions_and_retention", model.state.value.selected?.id)
        model.backToList()
        assertNull(model.state.value.selected)
    }

    @Test
    fun aFailedGuideReadShowsAnErrorWithoutCrashing() {
        val engine = EngineFake(mapOf("guide.list" to Fixtures.error("internal", "missing")))
        val model = GuideViewModel(engine)
        assertTrue(model.state.value.error.orEmpty().contains("could not be read"))
        assertTrue(model.state.value.pages.isEmpty())
    }
}
