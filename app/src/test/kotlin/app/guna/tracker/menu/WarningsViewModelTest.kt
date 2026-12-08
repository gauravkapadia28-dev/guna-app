package app.guna.tracker.menu

import app.guna.tracker.engine.EngineFake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WarningsViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun engine(envelope: String) = EngineFake(mapOf("menu.warnings" to envelope))

    private fun ok(result: String) = """{"v":1,"id":"1","ok":true,"result":$result}"""

    @Test
    fun showsTheWarningTexts() {
        val model = WarningsViewModel(
            engine(ok("""{"warnings":[{"text":"First"},{"text":"Second"}],"watches":[]}""")),
        ) { true }

        model.refresh()

        assertEquals(listOf("First", "Second"), model.state.value)
    }

    @Test
    fun anErrorShowsNothing() {
        val error = """{"v":1,"id":"1","ok":false,"error":{"code":"internal","message":"x"}}"""
        val model = WarningsViewModel(engine(error)) { true }

        model.refresh()

        assertTrue(model.state.value.isEmpty())
    }

    @Test
    fun asksNothingBeforeTheEngineIsReady() {
        val fake = engine(ok("""{"warnings":[]}"""))

        WarningsViewModel(fake) { false }.refresh()

        assertTrue(fake.calls.isEmpty())
    }
}
