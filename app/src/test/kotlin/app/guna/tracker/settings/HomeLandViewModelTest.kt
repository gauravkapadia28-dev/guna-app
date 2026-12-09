package app.guna.tracker.settings

import app.guna.tracker.engine.EngineFake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeLandViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun answer(chosen: String?) =
        """{"v":1,"id":"1","ok":true,"result":{"source_preference":"both_by_data",""" +
            """"home_land":${chosen?.let { "\"$it\"" } ?: "null"},""" +
            """"home_land_options":[{"value":"dry","label":"Dry"},{"value":"marshy","label":"Marshy"}],""" +
            """"home_land_help":"Help"}}"""

    @Test
    fun unsetStaysUnknownUntilHeChooses() {
        val engine = EngineFake(mapOf("settings.get" to answer(null), "settings.set" to answer("marshy")))
        val model = HomeLandViewModel(engine) { true }
        assertNull(model.state.value.chosen)
        assertEquals(listOf("Dry", "Marshy"), model.state.value.options.map { it.label })

        model.choose("marshy")

        assertEquals("marshy", model.state.value.chosen)
        assertEquals("""{"home_land":"marshy"}""", engine.calls.last().second.toString())
    }

    @Test
    fun showsAnEngineError() {
        val engine = EngineFake(
            mapOf("settings.get" to """{"v":1,"id":"1","ok":false,"error":{"code":"x","message":"Nope","detail":null}}"""),
        )
        val model = HomeLandViewModel(engine) { true }
        assertEquals("Nope", model.state.value.message)
    }
}
