package app.guna.tracker.quick

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import app.guna.tracker.entry.FormViewModel
import app.guna.tracker.entry.WhenChoice
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QuickMarkFormTest {
    private val zone = ZoneId.of("UTC")
    private val at = Instant.parse("2030-01-02T03:04:05.678Z")
    private val clock = { Instant.parse("2030-01-04T12:00:00Z") }
    private val engine = EngineFake(
        mapOf(
            "kinds.list" to Fixtures.kinds,
            "settings.get" to Fixtures.error("unknown_op", "no settings"),
            "store.record" to Fixtures.ok(Fixtures.entry()),
        ),
    )

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun form() = FormViewModel(engine, "note", null, { zone }, clock, markedAt = at, markId = "m1")

    @Test
    fun aKeptTimeIsTheStartingTime() {
        assertEquals(
            WhenChoice.Exact(LocalDateTime.parse("2030-01-02T03:04:05")),
            form().state.value.choice,
        )
    }

    @Test
    fun aKeptTimeDoesNotFillAnIntervalKind() {
        val model = FormViewModel(engine, "sleep", null, { zone }, clock, markedAt = at, markId = "m1")
        val state = model.state.value
        assertEquals(WhenChoice.Interval(LocalDate.parse("2030-01-04")), state.choice)
        assertFalse(state.canSave)
        model.save()
        assertEquals(0, engine.calls.count { it.first == "store.record" })
    }

    @Test
    fun savingUsesThatExactInstant() {
        val model = form()
        model.change("text") { it.withText("text", "Example") }
        model.save()
        val occurred = engine.calls.first { it.first == "store.record" }.second.getValue("occurred").jsonObject
        assertEquals(JsonPrimitive("2030-01-02T03:04:05Z"), occurred["start"])
        assertEquals(JsonPrimitive("exact"), occurred["precision"])
        assertEquals(true, model.state.value.saved)
    }
}
