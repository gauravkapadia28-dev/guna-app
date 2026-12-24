package app.guna.tracker.medicines

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.string
import java.time.LocalDate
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

// Synthetic medicine records only: the names and numbers mean nothing.
@OptIn(ExperimentalCoroutinesApi::class)
class MedicinesViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun ok(result: String) = """{"v":1,"id":"1","ok":true,"result":$result}"""

    private fun failed(message: String) =
        """{"v":1,"id":"1","ok":false,"error":{"code":"invalid_args","message":"$message"}}"""

    private val syntheticA =
        """{"id":"test-a","name":"Synthetic A","classes":["other"],"doses":[{"amount":2,"unit":"tablet","usual_time":"08:00"}]}"""

    private fun model(engine: EngineFake, day: LocalDate = LocalDate.of(2030, 3, 1)) =
        MedicinesViewModel(engine) { day }

    private fun listing(vararg items: String) = ok("""{"items":[${items.joinToString(",")}]}""")

    @Test
    fun theListShowsTheMedicinesInTheProfile() {
        val engine = EngineFake(mapOf("pack.medicines" to listing(syntheticA)))

        val model = model(engine)

        assertEquals(listOf("Synthetic A"), model.state.value.medicines.map { it.string("name") })
    }

    @Test
    fun anAddSendsOnlyWhatWasTyped() {
        val engine = EngineFake(
            mapOf(
                "pack.medicines" to listing(),
                "medicine.save" to ok("""{"outcome":"added","medicine":{}}"""),
            ),
        )
        val model = model(engine)

        model.startAdd()
        model.editForm { it.copy(name = "Synthetic E") }
        model.editForm { it.copy(classes = setOf("other")) }
        model.saveForm()

        val sent = engine.calls.last { it.first == "medicine.save" }
        assertEquals("""{"name":"Synthetic E","classes":["other"]}""", sent.second["medicine"].toString())
        assertEquals(null, model.state.value.form)
        assertEquals("Saved.", model.state.value.message)
    }

    @Test
    fun anEditKeepsTheDoseDetailsTheFormDoesNotShow() {
        val engine = EngineFake(
            mapOf(
                "pack.medicines" to listing(syntheticA),
                "medicine.save" to ok("""{"outcome":"updated","medicine":{}}"""),
            ),
        )
        val model = model(engine)

        model.startEdit("test-a")
        model.editForm { it.copy(amount = "3") }
        model.saveForm()

        val sent = engine.calls.last { it.first == "medicine.save" }.second["medicine"].toString()
        assertTrue(sent.contains("\"id\":\"test-a\""))
        assertTrue(sent.contains("\"usual_time\":\"08:00\""))
        assertTrue(sent.contains("\"amount\":3.0"))
        assertTrue(!sent.contains("curve") && !sent.contains("started"))
    }

    @Test
    fun aPartialCurveIsRefusedBeforeTheEngineIsCalled() {
        val engine = EngineFake(mapOf("pack.medicines" to listing()))
        val model = model(engine)

        model.startAdd()
        model.editForm { it.copy(name = "Synthetic F", classes = setOf("other"), onset = "10") }
        model.saveForm()

        assertEquals(1, engine.calls.size)
        assertEquals(
            "Give onset, peak and duration in whole minutes, or leave all three empty.",
            model.state.value.message,
        )
        assertTrue(model.state.value.form != null)
    }

    @Test
    fun anEngineRefusalIsShownAndKeepsTheForm() {
        val engine = EngineFake(
            mapOf(
                "pack.medicines" to listing(),
                "medicine.save" to failed("ended: is before started"),
            ),
        )
        val model = model(engine)

        model.startAdd()
        model.editForm { it.copy(name = "Synthetic G", classes = setOf("other"), started = "2030-02-01", ended = "2030-01-01") }
        model.saveForm()

        assertEquals("Not saved: ended: is before started", model.state.value.message)
        assertTrue(model.state.value.form != null)
    }

    @Test
    fun stopSendsTheTypedLastDayAndNothingIsDeleted() {
        val engine = EngineFake(
            mapOf(
                "pack.medicines" to listing(syntheticA),
                "medicine.stop" to ok("""{"outcome":"updated","medicine":{}}"""),
            ),
        )
        val model = model(engine)

        model.startStop("test-a")
        assertEquals("2030-03-01", model.state.value.lastDay)
        model.confirmStop()

        val sent = engine.calls.last { it.first == "medicine.stop" }
        assertEquals("""{"id":"test-a","ended":"2030-03-01"}""", sent.second.toString())
        assertEquals(null, model.state.value.stoppingId)
    }

    @Test
    fun aMalformedLastDayIsRefusedBeforeTheEngineIsCalled() {
        val engine = EngineFake(mapOf("pack.medicines" to listing(syntheticA)))
        val model = model(engine)

        model.startStop("test-a")
        model.changeLastDay("2030-3-1")
        model.confirmStop()

        assertEquals(1, engine.calls.size)
        assertEquals("The last day must be YYYY-MM-DD.", model.state.value.message)
    }

    @Test
    fun theChoiceCyclesThroughTheOptionsThenNone() {
        assertEquals("a", nextOf(listOf("a", "b"), null))
        assertEquals("b", nextOf(listOf("a", "b"), "a"))
        assertEquals(null, nextOf(listOf("a", "b"), "b"))
    }
}
