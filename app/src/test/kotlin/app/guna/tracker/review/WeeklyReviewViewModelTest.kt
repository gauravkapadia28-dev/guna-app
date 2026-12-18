package app.guna.tracker.review

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WeeklyReviewViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun summarizesWeekCountsAndSavesOptionalReflectionNote() {
        val engine = EngineFake(
            mapOf(
                "settings.get" to Fixtures.ok("""{"rollover_hour":3}"""),
                "store.current" to Fixtures.entries(
                    "entries",
                    Fixtures.entry(id = "e1", kind = "measure_log", payload = """{"measure_id":"m1","status":"skipped"}""", start = "2026-01-04T10:00:00Z"),
                    Fixtures.entry(id = "e2", kind = "sleep", payload = """{"quality":4}""", start = "2026-01-04T23:00:00Z", end = "2026-01-05T06:00:00Z"),
                ),
                "store.drafts" to Fixtures.entries("entries", Fixtures.entry(id = "d1", source = "draft")),
                "comparison.list" to Fixtures.ok("""{"comparisons":[{"comparison_id":"c1"}]}"""),
                "habits.list" to Fixtures.ok("""{"habits":[],"active_count":0,"soft_cap":12,"over_soft_cap":false}"""),
                "store.record" to Fixtures.ok(Fixtures.entry(id = "n1", kind = "note")),
            ),
        )
        val model = WeeklyReviewViewModel(engine, zone = { ZoneId.of("UTC") }, clock = { Instant.parse("2026-01-05T12:00:00Z") })
        model.refresh()

        val s = model.state.value
        assertEquals(1, s.skippedCount)
        assertEquals(1, s.draftCount)
        assertEquals(1, s.activeComparisons)
        assertTrue(s.sleepTimingNote?.contains("7.0–7.0 h") == true)

        model.setNoteText("Calm week")
        model.saveReflectionNote()
        val call = engine.calls.first { it.first == "store.record" }.second
        assertEquals(JsonPrimitive("note"), call["kind"])
        assertEquals(JsonPrimitive(false), call["backfilled"])
        assertTrue(model.state.value.noteSaved)
    }
}
