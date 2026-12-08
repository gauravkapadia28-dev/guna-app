package app.guna.tracker.settings

import app.guna.tracker.engine.EngineFake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SourcePreferenceViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun answer(chosen: String) =
        """{"v":1,"id":"1","ok":true,"result":{"source_preference":"$chosen",""" +
            """"source_preference_options":[{"value":"both_by_data","label":"Both"},""" +
            """{"value":"classical_only","label":"Classical"}],"source_preference_help":"Help"}}"""

    @Test
    fun showsTheChoiceAndSavesANewOne() {
        val engine = EngineFake(
            mapOf(
                "settings.get" to answer("both_by_data"),
                "settings.set" to answer("classical_only"),
            ),
        )
        val model = SourcePreferenceViewModel(engine) { true }
        assertEquals("both_by_data", model.state.value.chosen)
        assertEquals(listOf("Both", "Classical"), model.state.value.options.map { it.label })

        model.choose("classical_only")

        assertEquals("classical_only", model.state.value.chosen)
        assertEquals("""{"source_preference":"classical_only"}""", engine.calls.last().second.toString())
    }
}
