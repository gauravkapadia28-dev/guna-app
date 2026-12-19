package app.guna.tracker.today

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import app.guna.tracker.entry.MemoryUnsavedDraftStore
import app.guna.tracker.entry.TodayDraft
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModelTest {
    private val zone = { ZoneId.of("UTC") }
    private val clock = { Instant.parse("2026-01-05T19:00:00Z") }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun fake(vararg extra: Pair<String, String>) = EngineFake(
        mapOf(
            "settings.get" to Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[]}}"""),
            "store.current" to Fixtures.entries("entries"),
            "store.drafts" to Fixtures.entries("entries"),
            "habits.list" to Fixtures.ok("""{"habits":[],"active_count":0,"soft_cap":12,"over_soft_cap":false}"""),
            "store.record" to Fixtures.ok(Fixtures.entry()),
            *extra,
        ),
    )

    @Test
    fun partialMoodPairBlocksSaveUntilBothPickedOrCleared() {
        val model = TodayViewModel(fake(), zone = zone, clock = clock)
        model.refresh()
        model.setMood(1)
        assertTrue(model.state.value.partialMoodPair)
        assertFalse(model.state.value.canSaveCheckIn)

        model.setEnergy(2)
        assertFalse(model.state.value.partialMoodPair)
        assertTrue(model.state.value.canSaveCheckIn)

        model.setMood(1) // re-tap clears
        assertTrue(model.state.value.partialMoodPair)
    }

    @Test
    fun prefillCalmHighlightsZeroesAndDoesNotAutoSave() {
        val engine = fake()
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.refresh()
        model.prefillCalm()

        assertEquals(0, model.state.value.wanting)
        assertEquals(0, model.state.value.irritation)
        assertEquals(0, model.state.value.inertia)
        assertTrue(model.state.value.prefilledCalm)
        assertTrue(engine.calls.none { it.first == "store.record" })

        model.saveCheckIn()
        val call = engine.calls.first { it.first == "store.record" }.second
        assertEquals(JsonPrimitive("mind"), call["kind"])
        assertEquals(JsonPrimitive(false), call["backfilled"])
    }

    @Test
    fun morningSaveMergesIntoDraftAndRevealsWatchSleep() {
        val draft = Fixtures.entry(
            id = "d-sleep",
            kind = "sleep",
            payload = """{"awakenings":1}""",
            start = "2026-01-04T23:00:00Z",
            end = "2026-01-05T06:30:00Z",
            source = "draft",
        )
        val engine = fake(
            "store.drafts" to Fixtures.entries("entries", draft),
            "store.confirm_draft" to Fixtures.ok("""{"entry_id":"d-sleep"}"""),
            "store.edit" to Fixtures.ok("""{"entry_id":"d-sleep"}"""),
        )
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.refresh()
        assertFalse(model.state.value.watchSleepRevealed)
        assertEquals("d-sleep", model.state.value.morningSleepDraft?.entryId)

        model.setMorningQuality(4)
        model.saveMorning()

        assertTrue(model.state.value.morningSaved)
        assertTrue(model.state.value.watchSleepRevealed)
        assertTrue(engine.calls.any { it.first == "store.confirm_draft" })
        assertTrue(engine.calls.any { it.first == "store.edit" })
        // Morning restedness stays distinct from evening check-in.
        assertFalse(model.state.value.hasCheckInToday)
    }

    @Test
    fun noteAloneDoesNotFlipEveningCheckInFlag() {
        val engine = fake()
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.refresh()
        model.setNoteText("Quiet evening.")
        model.saveCheckIn()

        assertFalse(model.state.value.hasCheckInToday)
        assertEquals("note", (engine.calls.first { it.first == "store.record" }.second["kind"] as JsonPrimitive).content)
        assertEquals(1, model.state.value.lastSavedPieces.size)
        assertFalse(model.state.value.checkInExpanded)
    }

    @Test
    fun undoSavedPieceRefusesWhenEntryChangedSinceSave() {
        val staleHistory = Fixtures.entry(
            id = "e-1",
            kind = "phase_rating",
            payload = """{"phase":1}""",
            version = 2,
        )
        val engine = fake(
            "store.history" to Fixtures.entries("versions", staleHistory),
        )
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.refresh()
        model.undoSavedPiece(SavedPiece("e-1", version = 1, kind = "phase_rating", summary = "Phase +1", timeText = "now"))
        assertTrue(engine.calls.none { it.first == "store.retract" })
        assertTrue(model.state.value.error?.contains("changed") == true)
    }

    @Test
    fun unsavedCheckInIsOfferedOnReopenAndCanBeDiscarded() {
        val store = MemoryUnsavedDraftStore()
        val engine = fake()
        val model = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        model.refresh()
        model.setPhase(2)
        model.setMood(1)
        assertEquals(2, store.loadToday()?.phase)
        assertEquals(1, store.loadToday()?.mood)

        val reopened = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        reopened.refresh()
        assertEquals(2, reopened.state.value.pendingDraft?.phase)
        assertEquals(1, reopened.state.value.pendingDraft?.mood)
        assertNull(reopened.state.value.phase)

        reopened.discardDraft()
        assertNull(store.loadToday())
        assertNull(reopened.state.value.pendingDraft)
    }

    @Test
    fun resumedDraftFillsTheFormAndSavesThroughTheOrdinaryPath() {
        val store = MemoryUnsavedDraftStore()
        store.saveToday(TodayDraft(noteText = "Synthetic note"))
        val engine = fake()
        val model = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        model.refresh()
        assertNotNull(model.state.value.pendingDraft)
        model.setCheckInExpanded(false)

        model.resumeDraft()
        assertEquals("Synthetic note", model.state.value.noteText)
        assertTrue(model.state.value.checkInExpanded)
        assertNull(model.state.value.pendingDraft)

        model.saveCheckIn()
        assertNull(store.loadToday())
        assertEquals("note", recordedKind(engine))
    }

    private fun recordedKind(engine: EngineFake): String =
        (engine.calls.first { it.first == "store.record" }.second["kind"] as JsonPrimitive).content
}
