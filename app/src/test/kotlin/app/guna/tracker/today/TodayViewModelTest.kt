package app.guna.tracker.today

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import app.guna.tracker.entry.Fixtures
import app.guna.tracker.entry.MemoryUnsavedDraftStore
import app.guna.tracker.entry.TodayDraft
import app.guna.tracker.habits.HabitItem
import app.guna.tracker.habits.HabitSummaryUi
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject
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
    fun morningSaveMergesIntoDraftAtomicallyAndRevealsWatchSleep() {
        val draft = Fixtures.entry(
            id = "d-sleep",
            kind = "sleep",
            payload = """{"awakenings":1}""",
            start = "2026-01-04T23:00:00Z",
            end = "2026-01-05T06:30:00Z",
            source = "draft",
            confirmed = false,
        )
        val engine = fake(
            "store.drafts" to Fixtures.entries("entries", draft),
            "store.history" to Fixtures.entries("versions", draft),
            "store.confirm_draft" to Fixtures.ok("""{"entry_id":"d-sleep","version":2}"""),
        )
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.refresh()
        assertFalse(model.state.value.watchSleepRevealed)
        assertEquals("d-sleep", model.state.value.morningSleepDraft?.entryId)

        model.setMorningQuality(4)
        model.saveMorning()

        assertTrue(model.state.value.morningSaved)
        assertTrue(model.state.value.watchSleepRevealed)
        val confirm = engine.calls.single { it.first == "store.confirm_draft" }.second
        assertEquals("""{"awakenings":1,"quality":4}""", confirm["payload"].toString())
        assertTrue(engine.calls.none { it.first == "store.edit" })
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
    fun undoSavedPieceSendsExpectedVersionAndRefusesConflict() {
        val engine = fake(
            "store.retract" to Fixtures.error("conflict", "stale version"),
        )
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.refresh()
        model.undoSavedPiece(SavedPiece("e-1", version = 1, kind = "phase_rating", summary = "Phase +1", timeText = "now"))
        val args = engine.calls.single { it.first == "store.retract" }.second
        assertEquals(JsonPrimitive(1), args["expected_version"])
        assertTrue(model.state.value.error?.contains("changed") == true)
    }

    @Test
    fun firstKeystrokeDoesNotOverwritePendingDraftBeforeResumeOrDiscard() {
        val store = MemoryUnsavedDraftStore()
        store.saveToday(TodayDraft(logicalDay = "2026-01-04", phase = -2, noteText = "Yesterday"))
        val engine = fake()
        val model = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        model.refresh()
        model.setPhase(1)
        assertEquals(-2, store.loadToday()?.phase)
        assertEquals("Yesterday", store.loadToday()?.noteText)
        assertNotNull(model.state.value.pendingDraft)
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

    @Test
    fun partialFailureKeepsOnlyUnsavedFieldsAndResumeDoesNotDuplicate() {
        val store = MemoryUnsavedDraftStore()
        val responses = mapOf(
            "settings.get" to Fixtures.ok(
                """{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[]}}""",
            ),
            "store.current" to Fixtures.entries("entries"),
            "store.drafts" to Fixtures.entries("entries"),
            "habits.list" to Fixtures.ok(
                """{"habits":[],"active_count":0,"soft_cap":12,"over_soft_cap":false}""",
            ),
            "store.record" to Fixtures.ok(Fixtures.entry()),
        )
        val first = object : Engine {
            val calls = mutableListOf<Pair<String, JsonObject>>()
            private var records = 0

            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                if (op == "store.record") {
                    records++
                    if (records == 2) return parseResponse(Fixtures.error("internal", "disk full"))
                }
                return parseResponse(responses[op] ?: error("no canned answer for $op"))
            }
        }
        val model = TodayViewModel(first, zone = zone, clock = clock, draftStore = store)
        model.refresh()
        model.setPhase(1)
        model.setMood(1)
        model.setEnergy(2)
        model.setNoteText("Evening note")
        model.saveCheckIn()

        assertTrue(model.state.value.error?.contains("disk full") == true)
        assertTrue(model.state.value.lastSavedPieces.any { it.kind == "phase_rating" })
        val pending = store.loadToday()
        assertNull(pending?.phase)
        assertEquals(1, pending?.mood)
        assertEquals(2, pending?.energy)
        assertEquals("Evening note", pending?.noteText)

        // Process death between the partial save and retry: only unsaved fields are offered.
        val second = fake()
        val reopened = TodayViewModel(second, zone = zone, clock = clock, draftStore = store)
        reopened.refresh()
        assertNotNull(reopened.state.value.pendingDraft)
        reopened.resumeDraft()
        reopened.saveCheckIn()

        val kinds = second.calls.filter { it.first == "store.record" }
            .map { (it.second["kind"] as JsonPrimitive).content }
        assertEquals(listOf("mood_moment", "note"), kinds)
        assertNull(store.loadToday())
    }

    @Test
    fun confirmedWatchSleepQualityIsStrippedFromPendingDraftAfterCrash() {
        val store = MemoryUnsavedDraftStore()
        store.saveToday(
            TodayDraft(logicalDay = "2026-01-05", morningQuality = 4, noteText = "Kept note"),
        )
        val savedSleep = Fixtures.entry(
            id = "s1",
            kind = "sleep",
            payload = """{"quality":4}""",
            start = "2026-01-04T23:00:00Z",
            end = "2026-01-05T06:30:00Z",
        )
        val engine = fake("store.current" to Fixtures.entries("entries", savedSleep))
        val model = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        model.refresh()

        assertTrue(model.state.value.morningSaved)
        val pending = model.state.value.pendingDraft
        assertNull(pending?.morningQuality)
        assertEquals("Kept note", pending?.noteText)
        model.saveMorning()
        assertTrue(engine.calls.none { it.first == "store.record" || it.first == "store.confirm_draft" })
    }

    @Test
    fun habitUndoPassesItsExpectedVersion() {
        val entry = Fixtures.entry(
            id = "h-entry",
            version = 2,
            kind = "measure_log",
            payload = """{"measure_id":"habit:h1","status":"done"}""",
            start = "2026-01-05T18:00:00Z",
        )
        val engine = fake(
            "store.current" to Fixtures.entries("entries", entry),
            "store.retract" to Fixtures.ok(Fixtures.entry(id = "h-entry", version = 3, kind = "measure_log")),
        )
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.refresh()
        val habit = HabitItem(
            habitId = "h1",
            label = "Walk",
            measureId = null,
            status = "active",
            cadence = "daily",
            targetPerWeek = 7,
            skipReservesPerWeek = 0,
            cue = null,
            firstAction = null,
            obstaclePlan = null,
            summary = HabitSummaryUi(
                days = 1, done = 1, notDone = 0, skipped = 0, unknown = 0,
                weekDone = 1, weekTarget = 7, reserveSkipsUsed = 0, reserveSkipsTotal = 0,
                todayStatus = "done", dailyStates = emptyList(),
            ),
        )
        model.logHabit(habit, "done")
        val args = engine.calls.single { it.first == "store.retract" }.second
        assertEquals("h-entry", (args["entry_id"] as JsonPrimitive).content)
        assertEquals(JsonPrimitive(2), args["expected_version"])
    }
}
