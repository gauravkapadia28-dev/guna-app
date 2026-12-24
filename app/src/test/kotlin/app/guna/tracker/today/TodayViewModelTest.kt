package app.guna.tracker.today

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import app.guna.tracker.entry.Fixtures
import app.guna.tracker.entry.MemoryPendingDiaryActionStore
import app.guna.tracker.entry.MemoryUnsavedDraftStore
import app.guna.tracker.entry.PendingDiaryAction
import app.guna.tracker.entry.TodayDraft
import app.guna.tracker.habits.HabitItem
import app.guna.tracker.habits.HabitSummaryUi
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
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
    fun morningSaveWithoutRevealingTwoDraftsRecordsStandaloneAndLeavesBothUntouched() {
        val night = Fixtures.entry(
            id = "hc-night",
            version = 1,
            kind = "sleep",
            payload = """{"awakenings":1}""",
            start = "2026-01-04T23:00:00Z",
            end = "2026-01-05T07:00:00Z",
            source = "draft",
            confirmed = false,
            sourceOrigin = "app.synthetic.watch",
        )
        val nap = Fixtures.entry(
            id = "hc-nap",
            version = 1,
            kind = "sleep",
            payload = """{"nap":true}""",
            start = "2026-01-05T13:00:00Z",
            end = "2026-01-05T14:00:00Z",
            source = "draft",
            confirmed = false,
            sourceOrigin = "app.synthetic.watch",
        )
        val engine = fake(
            // Return nap before night to verify stable ordering by occurred.start then entryId.
            "store.drafts" to Fixtures.entries("entries", nap, night),
            "store.record" to Fixtures.ok("""{"entry_id":"m-sleep","version":1}"""),
        )
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.refresh()
        assertFalse(model.state.value.watchSleepRevealed)
        assertEquals(listOf("hc-night", "hc-nap"), model.state.value.morningSleepCandidates.map { it.entryId })
        assertNull(model.state.value.morningSleepCandidates[0].nap)
        assertEquals(true, model.state.value.morningSleepCandidates[1].nap)
        assertTrue(model.state.value.morningSleepCandidates.all { !it.confirmed })

        // Save WITHOUT tapping Reveal.
        model.setMorningQuality(4)
        model.saveMorning()

        assertTrue(model.state.value.morningSaved)
        assertTrue(model.state.value.watchSleepRevealed)
        val records = engine.calls.filter { it.first == "store.record" }
        assertEquals(1, records.size)
        val rec = records.single().second
        assertEquals(JsonPrimitive("sleep"), rec["kind"])
        assertEquals("""{"quality":4}""", rec["payload"].toString())
        assertEquals(JsonPrimitive("manual"), rec["source"])
        assertEquals(JsonPrimitive(false), rec["backfilled"])
        val occurred = rec["occurred"] as JsonObject
        assertEquals(JsonPrimitive("part_of_day"), occurred["precision"])
        assertTrue(engine.calls.none { it.first == "store.confirm_draft" || it.first == "store.edit" })
        // Both drafts stay in morningSleepCandidates untouched.
        assertEquals(listOf("hc-night", "hc-nap"), model.state.value.morningSleepCandidates.map { it.entryId })
        assertTrue(model.state.value.morningSleepCandidates.all { !it.confirmed })
        assertTrue(model.state.value.message.orEmpty().contains("Separate from watch sleep records"))
        // Morning restedness stays distinct from evening check-in.
        assertFalse(model.state.value.hasCheckInToday)
    }

    @Test
    fun morningSaveWithNoSourceRecordsSingleStandaloneSleep() {
        val engine = fake(
            "store.record" to Fixtures.ok("""{"entry_id":"m-sleep-none","version":1}"""),
        )
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.refresh()
        assertTrue(model.state.value.morningSleepCandidates.isEmpty())

        model.setMorningQuality(4)
        model.saveMorning()

        val records = engine.calls.filter { it.first == "store.record" }
        assertEquals(1, records.size)
        assertEquals("""{"quality":4}""", records.single().second["payload"].toString())
        assertTrue(model.state.value.morningSaved)
        assertFalse(model.state.value.hasCheckInToday)
    }

    @Test
    fun overlappingWatchDraftsAreListedStablyAndNeitherIsConfirmedOnSave() {
        val sourceB = Fixtures.entry(
            id = "hc-b",
            version = 2,
            kind = "sleep",
            payload = """{"awakenings":2}""",
            start = "2026-01-04T23:10:00Z",
            end = "2026-01-05T07:05:00Z",
            source = "draft",
            confirmed = false,
            sourceOrigin = "app.synthetic.watchB",
        )
        val sourceA = Fixtures.entry(
            id = "hc-a",
            version = 1,
            kind = "sleep",
            payload = """{"awakenings":1}""",
            start = "2026-01-04T23:00:00Z",
            end = "2026-01-05T07:00:00Z",
            source = "draft",
            confirmed = false,
            sourceOrigin = "app.synthetic.watchA",
        )
        val engine = fake(
            "store.drafts" to Fixtures.entries("entries", sourceB, sourceA),
            "store.record" to Fixtures.ok("""{"entry_id":"m-overlap","version":1}"""),
        )
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.refresh()

        val candidates = model.state.value.morningSleepCandidates
        assertEquals(listOf("hc-a", "hc-b"), candidates.map { it.entryId })
        assertEquals(listOf(1, 2), candidates.map { it.version })
        assertEquals(listOf("app.synthetic.watchA", "app.synthetic.watchB"), candidates.map { it.sourceOrigin })

        model.setMorningQuality(3)
        model.saveMorning()

        assertEquals(1, engine.calls.count { it.first == "store.record" })
        assertTrue(engine.calls.none { it.first == "store.confirm_draft" || it.first == "store.edit" })
        assertEquals(listOf("hc-a", "hc-b"), model.state.value.morningSleepCandidates.map { it.entryId })
    }

    @Test
    fun separatelyRatedNapDoesNotHideUnfinishedMorningDraftOnRestart() {
        val store = MemoryUnsavedDraftStore()
        store.saveToday(
            TodayDraft(logicalDay = "2026-01-05", morningQuality = 2, noteText = "Still sleepy"),
        )
        val ratedNap = Fixtures.entry(
            id = "nap-rated",
            kind = "sleep",
            payload = """{"nap":true,"quality":2}""",
            start = "2026-01-05T13:00:00Z",
            end = "2026-01-05T14:00:00Z",
            source = "manual",
            confirmed = true,
        )
        val engine = fake("store.current" to Fixtures.entries("entries", ratedNap))
        val model = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        model.refresh()

        assertFalse(model.state.value.morningSaved)
        assertEquals(2, model.state.value.pendingDraft?.morningQuality)
        assertEquals("Still sleepy", model.state.value.pendingDraft?.noteText)
    }

    @Test
    fun unfinishedYesterdayMorningDraftSurvivesRolloverEvenWhenTodayIsSaved() {
        val store = MemoryUnsavedDraftStore()
        store.saveTodayDraft(
            TodayDraft(
                draftId = "yesterday-draft",
                logicalDay = "2026-01-04",
                morningQuality = 3,
                noteText = "Yesterday note",
            ),
        )
        val todaySaved = Fixtures.entry(
            id = "s-today",
            kind = "sleep",
            payload = """{"quality":5}""",
            start = "2026-01-04T21:00:00Z",
            end = "2026-01-05T05:00:00Z",
            source = "manual",
            confirmed = true,
        )
        val engine = fake(
            "store.current" to Fixtures.entries("entries", todaySaved),
            "store.record" to Fixtures.ok("""{"entry_id":"s-yesterday","version":1}"""),
        )
        val model = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        model.refresh()

        assertTrue(model.state.value.morningSaved)
        val pending = model.state.value.pendingDraft
        assertEquals("2026-01-04", pending?.logicalDay)
        assertEquals(3, pending?.morningQuality)

        model.resumeDraft(pending!!)
        assertEquals(java.time.LocalDate.of(2026, 1, 4), model.state.value.draftLogicalDay)
        assertFalse(model.state.value.morningSaved)
        assertFalse(model.state.value.morningCollapsed)
        assertEquals(3, model.state.value.morningQuality)

        model.saveMorning()
        val rec = engine.calls.single { it.first == "store.record" }.second
        assertEquals(JsonPrimitive("sleep"), rec["kind"])
        assertEquals("""{"quality":3}""", rec["payload"].toString())
        assertEquals(JsonPrimitive(true), rec["backfilled"])
        val occurred = rec["occurred"] as JsonObject
        assertEquals(JsonPrimitive("2026-01-03T21:00:00Z"), occurred["start"])
        assertEquals(JsonPrimitive("2026-01-04T05:00:00Z"), occurred["end"])
        assertEquals(JsonPrimitive("part_of_day"), occurred["precision"])
        // Unfinished check-in note from yesterday keeps its draftLogicalDay.
        assertEquals(java.time.LocalDate.of(2026, 1, 4), model.state.value.draftLogicalDay)
    }

    @Test
    fun confirmedNonNapWatchDraftCountsAsMorningSavedAndStripsMatchingScratchOnly() {
        val store = MemoryUnsavedDraftStore()
        store.saveTodayDraft(
            TodayDraft(
                draftId = "matching",
                logicalDay = "2026-01-05",
                morningQuality = 4,
                noteText = "Keep matching note",
            ),
        )
        store.saveTodayDraft(
            TodayDraft(
                draftId = "mismatch",
                logicalDay = "2026-01-05",
                morningQuality = 2,
                noteText = "Keep ambiguous note",
            ),
        )
        store.saveTodayDraft(
            TodayDraft(
                draftId = "dateless",
                logicalDay = null,
                morningQuality = 4,
                noteText = "Keep dateless note",
            ),
        )
        val confirmedWatch = Fixtures.entry(
            id = "hc-confirmed",
            version = 2,
            kind = "sleep",
            payload = """{"awakenings":1,"quality":4}""",
            start = "2026-01-04T23:00:00Z",
            end = "2026-01-05T06:30:00Z",
            source = "draft",
            confirmed = true,
        )
        val engine = fake("store.current" to Fixtures.entries("entries", confirmedWatch))
        val model = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        model.refresh()

        assertTrue(model.state.value.morningSaved)
        val byId = model.state.value.pendingDrafts.associateBy { it.draftId }
        assertNull(byId.getValue("matching").morningQuality)
        assertEquals("Keep matching note", byId.getValue("matching").noteText)
        assertEquals(2, byId.getValue("mismatch").morningQuality)
        assertEquals(4, byId.getValue("dateless").morningQuality)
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
        val drafts = store.loadTodayDrafts()
        assertEquals(2, drafts.size)
        val original = drafts.first { it.noteText == "Yesterday" }
        assertEquals(-2, original.phase)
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

    @Test
    fun undoStandaloneMorningRetractsWithoutTouchingWatchDraftsOrRevealState() {
        val draft = Fixtures.entry(
            id = "d-sleep",
            version = 1,
            kind = "sleep",
            payload = """{"awakenings":2}""",
            start = "2026-01-04T23:00:00Z",
            end = "2026-01-05T06:30:00Z",
            source = "draft",
            confirmed = false,
        )
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var retracted = false
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                val body = when (op) {
                    "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[]}}""")
                    "store.current" -> Fixtures.entries("entries")
                    "store.drafts" -> Fixtures.entries("entries", draft)
                    "habits.list" -> Fixtures.ok("""{"habits":[],"active_count":0,"soft_cap":12,"over_soft_cap":false}""")
                    "store.record" -> Fixtures.ok("""{"entry_id":"m-sleep","version":1}""")
                    "store.retract" -> {
                        if (retracted) {
                            Fixtures.error("conflict", "stale")
                        } else {
                            retracted = true
                            Fixtures.ok("""{"entry_id":"m-sleep","version":2}""")
                        }
                    }
                    else -> Fixtures.error("unknown_op", op)
                }
                return parseResponse(body)
            }
        }
        val model = TodayViewModel(dynamic, zone = zone, clock = clock)
        model.refresh()
        model.revealWatchSleep()
        assertTrue(model.state.value.watchSleepRevealed)
        model.setMorningQuality(4)
        model.saveMorning()

        val saved = model.state.value.lastMorningSaved!!
        assertEquals(SavedActionKind.CREATED, saved.actionKind)
        assertNull(saved.priorVersion)
        assertEquals(1, saved.version)

        model.undoSavedPiece(saved)
        val retractArgs = calls.single { it.first == "store.retract" }.second
        assertEquals(JsonPrimitive("m-sleep"), retractArgs["entry_id"])
        assertEquals(JsonPrimitive(1), retractArgs["expected_version"])
        assertTrue(calls.none { it.first == "store.confirm_draft" || it.first == "store.restore_version" })
        assertFalse(model.state.value.morningSaved)
        assertTrue(model.state.value.watchSleepRevealed)
        assertEquals(listOf("d-sleep"), model.state.value.morningSleepCandidates.map { it.entryId })
        assertTrue(model.state.value.message.orEmpty().contains("Undid Sleep restedness 4/5"))

        // Repeat undo hits conflict cleanly.
        model.undoSavedPiece(saved)
        assertTrue(model.state.value.error.orEmpty().contains("changed"))
    }

    @Test
    fun undoMorningConfirmedDraftActionKindRestoresPriorVersion() {
        val draft = Fixtures.entry(
            id = "d-sleep",
            version = 1,
            kind = "sleep",
            payload = """{"awakenings":2}""",
            start = "2026-01-04T23:00:00Z",
            end = "2026-01-05T06:30:00Z",
            source = "draft",
            confirmed = false,
        )
        val engine = fake(
            "store.drafts" to Fixtures.entries("entries", draft),
            "store.restore_version" to Fixtures.ok("""{"entry_id":"d-sleep","version":3,"confirmed":false}"""),
        )
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.refresh()
        model.undoSavedPiece(
            SavedPiece(
                entryId = "d-sleep",
                version = 2,
                kind = "sleep",
                summary = "Sleep restedness 4/5",
                timeText = "2026-01-04 23:00 to 2026-01-05 06:30",
                actionKind = SavedActionKind.CONFIRMED_DRAFT,
                priorVersion = 1,
            ),
        )
        val restoreArgs = engine.calls.single { it.first == "store.restore_version" }.second
        assertEquals(JsonPrimitive("d-sleep"), restoreArgs["entry_id"])
        assertEquals(JsonPrimitive(1), restoreArgs["to_version"])
        assertEquals(JsonPrimitive(2), restoreArgs["expected_version"])
        assertTrue(engine.calls.none { it.first == "store.retract" })
        assertTrue(model.state.value.message.orEmpty().contains("Watch sleep draft restored"))
    }

    @Test
    fun undoMorningEditedActionKindRestoresPriorEntryAndManualCreateRetracts() {
        // Real store.drafts() never returns confirmed=true entries; keep store.drafts unconfirmed only.
        val editEngine = fake(
            "store.restore_version" to Fixtures.ok("""{"entry_id":"c-sleep","version":4}"""),
        )
        val editModel = TodayViewModel(editEngine, zone = zone, clock = clock)
        editModel.refresh()
        editModel.undoSavedPiece(
            SavedPiece(
                entryId = "c-sleep",
                version = 3,
                kind = "sleep",
                summary = "Sleep restedness 5/5",
                timeText = "2026-01-04 23:00 to 2026-01-05 06:30",
                actionKind = SavedActionKind.EDITED,
                priorVersion = 2,
            ),
        )
        val restoreArgs = editEngine.calls.single { it.first == "store.restore_version" }.second
        assertEquals(JsonPrimitive(2), restoreArgs["to_version"])
        assertEquals(JsonPrimitive(3), restoreArgs["expected_version"])
        assertTrue(editEngine.calls.none { it.first == "store.retract" })

        val manualEngine = fake(
            "store.record" to Fixtures.ok("""{"entry_id":"m-sleep","version":1}"""),
            "store.retract" to Fixtures.ok("""{"entry_id":"m-sleep","version":2}"""),
        )
        val manualModel = TodayViewModel(manualEngine, zone = zone, clock = clock)
        manualModel.refresh()
        manualModel.setMorningQuality(3)
        manualModel.saveMorning()
        val manualSaved = manualModel.state.value.lastMorningSaved!!
        assertEquals(SavedActionKind.CREATED, manualSaved.actionKind)
        assertNull(manualSaved.priorVersion)
        manualModel.undoSavedPiece(manualSaved)
        val retractArgs = manualEngine.calls.single { it.first == "store.retract" }.second
        assertEquals(JsonPrimitive("m-sleep"), retractArgs["entry_id"])
        assertEquals(JsonPrimitive(1), retractArgs["expected_version"])
    }

    @Test
    fun savingPhaseOrMorningPreservesOldTodayNoteAndResumingKeepsNewEdits() {
        val store = MemoryUnsavedDraftStore()
        val engine = fake()

        // Leave an unfinished Today note A.
        val first = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        first.refresh()
        first.setNoteText("Old unfinished note")

        // Reopen, ignore banner, save morning quality and a new phase B.
        val second = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        second.refresh()
        assertEquals("Old unfinished note", second.state.value.pendingDraft?.noteText)
        second.setMorningQuality(4)
        second.saveMorning()
        assertEquals("Old unfinished note", store.loadTodayDrafts().single().noteText)

        second.setPhase(1)
        second.saveCheckIn()
        // Restart: old note A is still preserved.
        val third = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        third.refresh()
        assertEquals("Old unfinished note", third.state.value.pendingDraft?.noteText)

        // Start unsaved edit B, then resume A: B stays preserved as a separate pending draft.
        third.setNoteText("New unsaved edit B")
        third.resumeDraft()
        assertEquals("Old unfinished note", third.state.value.noteText)
        assertEquals("New unsaved edit B", third.state.value.pendingDraft?.noteText)
    }

    @Test
    fun staleDiscardRefusesToEraseConcurrentlyUpdatedDraft() {
        val store = MemoryUnsavedDraftStore()
        val original = store.saveTodayDraft(TodayDraft(draftId = "d-1", noteText = "v1"))
        val engine = fake()
        val model = TodayViewModel(engine, zone = zone, clock = clock, draftStore = store)
        model.refresh()
        assertEquals("v1", model.state.value.pendingDraft?.noteText)

        // Another session updates d-1 before Discard is tapped.
        store.saveTodayDraft(original.copy(noteText = "v2"))
        model.discardDraft()
        assertEquals("v2", store.loadTodayDrafts().single().noteText)
        assertTrue(model.state.value.message.orEmpty().contains("changed and was kept"))
    }

    @Test
    fun ateNowDispatchesSparseTimedMealAndPersistsBeforeDispatch() {
        val pending = MemoryPendingDiaryActionStore()
        val seenPendingAtDispatch = mutableListOf<PendingDiaryAction?>()
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return when (op) {
                    "engine.info" -> parseResponse(Fixtures.ok("""{"db_id":"db-1"}"""))
                    "diary.save_meal" -> {
                        seenPendingAtDispatch += pending.load(PENDING_ATE_NOW_KEY)
                        parseResponse(
                            Fixtures.ok(
                                """{"action_id":"${(args["action_id"] as JsonPrimitive).content}",""" +
                                    """"entry_id":"meal-1","version":1,"current_version":1,""" +
                                    """"time_shape":"exact","retracted":false,"replayed":false}""",
                            ),
                        )
                    }
                    else -> parseResponse(Fixtures.error("unknown_op", op))
                }
            }
        }
        val model = TodayViewModel(
            engine,
            zone = { ZoneId.of("America/New_York") },
            clock = { Instant.parse("2026-01-05T19:30:00Z") },
            pendingDiaryActions = pending,
        )
        model.ateNow()

        val saveCall = calls.single { it.first == "diary.save_meal" }.second
        assertEquals(JsonPrimitive("db-1"), saveCall["instance"])
        val actionId = (saveCall["action_id"] as JsonPrimitive).content
        assertTrue(actionId.startsWith("act-"))
        assertEquals(JsonPrimitive("ate"), saveCall["intent"])
        assertEquals(JsonObject(emptyMap()), saveCall["payload"])
        val occurred = saveCall["occurred"] as JsonObject
        assertEquals(JsonPrimitive("2026-01-05T19:30:00Z"), occurred["start"])
        assertEquals(JsonPrimitive("2026-01-05T19:30:00Z"), occurred["end"])
        assertEquals(JsonPrimitive("exact"), occurred["precision"])
        assertEquals(JsonPrimitive("America/New_York"), occurred["tz"])

        val persisted = seenPendingAtDispatch.single()
        assertNotNull(persisted)
        assertEquals(actionId, persisted?.actionId)
        assertEquals("db-1", persisted?.instance)
        assertEquals("2026-01-05T19:30:00Z", persisted?.occurredStart)

        assertNull(pending.load(PENDING_ATE_NOW_KEY))
        assertEquals(
            SavedMeal(entryId = "meal-1", version = 1, instance = "db-1", currentVersion = 1, canUndo = true),
            model.state.value.lastSavedMeal,
        )
        assertEquals("Meal saved", model.state.value.message)
        assertNull(model.state.value.error)
        assertFalse(model.state.value.savingMeal)
    }

    @Test
    fun ateNowDoubleTapDispatchesOnlyOnce() {
        val gate = CompletableDeferred<Unit>()
        var saveCalls = 0
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult = when (op) {
                "engine.info" -> parseResponse(Fixtures.ok("""{"db_id":"db-1"}"""))
                "diary.save_meal" -> {
                    saveCalls++
                    gate.await()
                    parseResponse(
                        Fixtures.ok(
                            """{"action_id":"${(args["action_id"] as JsonPrimitive).content}",""" +
                                """"entry_id":"meal-1","version":1,"current_version":1,""" +
                                """"time_shape":"exact","retracted":false,"replayed":false}""",
                        ),
                    )
                }
                else -> parseResponse(Fixtures.error("unknown_op", op))
            }
        }
        val model = TodayViewModel(engine, zone = zone, clock = clock)
        model.ateNow()
        assertTrue(model.state.value.savingMeal)
        model.ateNow() // ignored while first save is in flight
        assertEquals(1, saveCalls)

        gate.complete(Unit)
        assertFalse(model.state.value.savingMeal)
        assertEquals(1, saveCalls)
        assertEquals("meal-1", model.state.value.lastSavedMeal?.entryId)
    }

    @Test
    fun ateNowRetryAfterTransientErrorReusesExactActionIdAndTimestamp() {
        val pending = MemoryPendingDiaryActionStore()
        var now = Instant.parse("2026-01-05T19:00:00Z")
        val saveArgs = mutableListOf<JsonObject>()
        var fail = true
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult = when (op) {
                "engine.info" -> parseResponse(Fixtures.ok("""{"db_id":"db-1"}"""))
                "diary.save_meal" -> {
                    saveArgs += args
                    if (fail) {
                        fail = false
                        parseResponse(Fixtures.error("internal", "disk busy"))
                    } else {
                        parseResponse(
                            Fixtures.ok(
                                """{"action_id":"${(args["action_id"] as JsonPrimitive).content}",""" +
                                    """"entry_id":"meal-retry","version":1,"current_version":1,""" +
                                    """"time_shape":"exact","retracted":false,"replayed":true}""",
                            ),
                        )
                    }
                }
                else -> parseResponse(Fixtures.error("unknown_op", op))
            }
        }
        val model = TodayViewModel(
            engine,
            zone = zone,
            clock = { now },
            pendingDiaryActions = pending,
        )

        model.ateNow()
        assertEquals("Not saved: disk busy", model.state.value.error)
        assertNull(model.state.value.lastSavedMeal)
        val savedPending = pending.load(PENDING_ATE_NOW_KEY)
        assertNotNull(savedPending)

        // Clock advances before retry; must still reuse original action_id and timestamp.
        now = Instant.parse("2026-01-05T19:05:00Z")
        model.ateNow()

        assertEquals(2, saveArgs.size)
        assertEquals(saveArgs[0]["action_id"], saveArgs[1]["action_id"])
        assertEquals(saveArgs[0]["occurred"], saveArgs[1]["occurred"])
        assertEquals(saveArgs[0]["instance"], saveArgs[1]["instance"])
        assertNull(pending.load(PENDING_ATE_NOW_KEY))
        assertEquals("meal-retry", model.state.value.lastSavedMeal?.entryId)
        assertEquals("Meal saved", model.state.value.message)
        assertNull(model.state.value.error)
    }

    @Test
    fun ateNowWithRestoredDbIdRefusesToRetagStalePendingAction() {
        val pending = MemoryPendingDiaryActionStore()
        pending.save(
            PendingDiaryAction(
                actionKey = PENDING_ATE_NOW_KEY,
                instance = "db-old",
                actionId = "act-old",
                intent = "ate",
                occurredStart = "2026-01-05T18:00:00Z",
                occurredEnd = "2026-01-05T18:00:00Z",
                precision = "exact",
                tz = "UTC",
            ),
        )
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return when (op) {
                    "engine.info" -> parseResponse(Fixtures.ok("""{"db_id":"db-restored"}"""))
                    "diary.save_meal" -> parseResponse(
                        Fixtures.ok(
                            """{"action_id":"${(args["action_id"] as JsonPrimitive).content}",""" +
                                """"entry_id":"meal-fresh","version":1,"current_version":1,""" +
                                """"time_shape":"exact","retracted":false,"replayed":false}""",
                        ),
                    )
                    else -> parseResponse(Fixtures.error("unknown_op", op))
                }
            }
        }
        val model = TodayViewModel(
            engine,
            zone = zone,
            clock = clock,
            pendingDiaryActions = pending,
        )

        model.ateNow()
        assertTrue(calls.none { it.first == "diary.save_meal" })
        assertNull(pending.load(PENDING_ATE_NOW_KEY))
        assertEquals(
            "Database restored since last tap; tap again to log a new meal.",
            model.state.value.error,
        )

        // Fresh second tap creates a brand-new action_id for db-restored.
        model.ateNow()
        val saveCall = calls.single { it.first == "diary.save_meal" }.second
        assertEquals(JsonPrimitive("db-restored"), saveCall["instance"])
        assertTrue((saveCall["action_id"] as JsonPrimitive).content != "act-old")
        assertEquals("meal-fresh", model.state.value.lastSavedMeal?.entryId)
    }

    @Test
    fun ateNowClearsPendingOnStaleInstanceConflictFromServer() {
        val pending = MemoryPendingDiaryActionStore()
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult = when (op) {
                "engine.info" -> parseResponse(Fixtures.ok("""{"db_id":"db-1"}"""))
                "diary.save_meal" -> parseResponse(
                    """{"v":1,"id":"1","ok":false,"error":{"code":"conflict","message":"stale","detail":{"reason":"stale_instance"}}}""",
                )
                else -> parseResponse(Fixtures.error("unknown_op", op))
            }
        }
        val model = TodayViewModel(engine, zone = zone, clock = clock, pendingDiaryActions = pending)
        model.ateNow()

        assertNull(pending.load(PENDING_ATE_NOW_KEY))
        assertNull(model.state.value.lastSavedMeal)
        assertEquals(
            "Database restored since last tap; tap again to log a new meal.",
            model.state.value.error,
        )
    }

    @Test
    fun undoSavedMealDispatchesRetractMealWithExpectedVersionAndClearsOnSuccess() {
        val pending = MemoryPendingDiaryActionStore()
        val seenUndoPendingAtDispatch = mutableListOf<PendingDiaryAction?>()
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return when (op) {
                    "engine.info" -> parseResponse(Fixtures.ok("""{"db_id":"db-1"}"""))
                    "diary.save_meal" -> parseResponse(
                        Fixtures.ok(
                            """{"action_id":"${(args["action_id"] as JsonPrimitive).content}",""" +
                                """"entry_id":"meal-1","version":3,"current_version":3,""" +
                                """"time_shape":"exact","retracted":false,"replayed":false}""",
                        ),
                    )
                    "diary.retract_meal" -> {
                        seenUndoPendingAtDispatch += pending.load(PENDING_UNDO_MEAL_KEY)
                        parseResponse(
                            Fixtures.ok(
                                """{"action_id":"${(args["action_id"] as JsonPrimitive).content}",""" +
                                    """"entry_id":"meal-1","version":4,"current_version":4,""" +
                                    """"time_shape":"exact","retracted":true,"replayed":false}""",
                            ),
                        )
                    }
                    else -> parseResponse(Fixtures.error("unknown_op", op))
                }
            }
        }
        val model = TodayViewModel(engine, zone = zone, clock = clock, pendingDiaryActions = pending)
        model.ateNow()
        assertEquals(
            SavedMeal("meal-1", 3, "db-1", currentVersion = 3, canUndo = true),
            model.state.value.lastSavedMeal,
        )

        model.undoSavedMeal()
        val retractCall = calls.single { it.first == "diary.retract_meal" }.second
        assertEquals(JsonPrimitive("db-1"), retractCall["instance"])
        assertEquals(JsonPrimitive("meal-1"), retractCall["entry_id"])
        assertEquals(JsonPrimitive(3), retractCall["expected_version"])
        val undoActionId = (retractCall["action_id"] as JsonPrimitive).content
        assertTrue(undoActionId.startsWith("act-"))
        assertEquals(undoActionId, seenUndoPendingAtDispatch.single()?.actionId)
        assertNull(pending.load(PENDING_UNDO_MEAL_KEY))
        assertNull(model.state.value.lastSavedMeal)
        assertEquals("Meal undone", model.state.value.message)
        assertNull(model.state.value.error)
    }

    @Test
    fun undoSavedMealKeepsSavedMealOnConflict() {
        val pending = MemoryPendingDiaryActionStore()
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult = when (op) {
                "engine.info" -> parseResponse(Fixtures.ok("""{"db_id":"db-1"}"""))
                "diary.save_meal" -> parseResponse(
                    Fixtures.ok(
                        """{"action_id":"${(args["action_id"] as JsonPrimitive).content}",""" +
                            """"entry_id":"meal-1","version":1,"current_version":1,""" +
                            """"time_shape":"exact","retracted":false,"replayed":false}""",
                    ),
                )
                "diary.retract_meal" -> parseResponse(Fixtures.error("conflict", "stale version"))
                else -> parseResponse(Fixtures.error("unknown_op", op))
            }
        }
        val model = TodayViewModel(engine, zone = zone, clock = clock, pendingDiaryActions = pending)
        model.ateNow()
        model.undoSavedMeal()

        assertEquals(SavedMeal("meal-1", 1, "db-1"), model.state.value.lastSavedMeal)
        assertTrue(model.state.value.error.orEmpty().contains("changed"))
        assertNull(pending.load(PENDING_UNDO_MEAL_KEY))
    }

    @Test
    fun ateNowAndUndoDoNotTouchTodayDraftScratch() {
        val drafts = MemoryUnsavedDraftStore()
        val pending = MemoryPendingDiaryActionStore()
        val engine = fake(
            "engine.info" to Fixtures.ok("""{"db_id":"db-1"}"""),
            "diary.save_meal" to Fixtures.ok(
                """{"action_id":"a","entry_id":"meal-1","version":1,"current_version":1,"time_shape":"exact","retracted":false,"replayed":false}""",
            ),
            "diary.retract_meal" to Fixtures.ok(
                """{"action_id":"b","entry_id":"meal-1","version":2,"current_version":2,"time_shape":"exact","retracted":true,"replayed":false}""",
            ),
        )
        val model = TodayViewModel(
            engine,
            zone = zone,
            clock = clock,
            draftStore = drafts,
            pendingDiaryActions = pending,
        )
        model.refresh()
        model.setPhase(2)
        model.setNoteText("Unfinished evening check-in")
        val before = drafts.loadTodayDrafts()

        model.ateNow()
        assertEquals(before, drafts.loadTodayDrafts())
        assertEquals(2, model.state.value.phase)
        assertEquals("Unfinished evening check-in", model.state.value.noteText)

        model.undoSavedMeal()
        assertEquals(before, drafts.loadTodayDrafts())
        assertEquals(2, model.state.value.phase)
        assertEquals("Unfinished evening check-in", model.state.value.noteText)
    }

    @Test
    fun ateNowEditedReplayHidesUndoAndNeverRetractsNewerVersion() {
        val pending = MemoryPendingDiaryActionStore()
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return when (op) {
                    "engine.info" -> parseResponse(Fixtures.ok("""{"db_id":"db-1"}"""))
                    "diary.save_meal" -> parseResponse(
                        Fixtures.ok(
                            """{"action_id":"${(args["action_id"] as JsonPrimitive).content}",""" +
                                """"entry_id":"meal-1","version":1,"current_version":2,""" +
                                """"time_shape":"exact","retracted":false,"replayed":true}""",
                        ),
                    )
                    "diary.retract_meal" -> parseResponse(Fixtures.error("unexpected", "must not retract v2"))
                    else -> parseResponse(Fixtures.error("unknown_op", op))
                }
            }
        }
        val model = TodayViewModel(engine, zone = zone, clock = clock, pendingDiaryActions = pending)
        model.ateNow()

        assertNull(pending.load(PENDING_ATE_NOW_KEY))
        assertEquals(
            SavedMeal(entryId = "meal-1", version = 1, instance = "db-1", currentVersion = 2, canUndo = false),
            model.state.value.lastSavedMeal,
        )
        assertEquals(
            "Earlier meal was already updated (v2). Open it to review changes.",
            model.state.value.message,
        )

        // Calling undoSavedMeal() directly must refuse to dispatch diary.retract_meal.
        model.undoSavedMeal()
        assertTrue(calls.none { it.first == "diary.retract_meal" })
    }

    @Test
    fun ateNowRetractedReplayDoesNotAnnounceSavedOrOfferUndo() {
        val pending = MemoryPendingDiaryActionStore()
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return when (op) {
                    "engine.info" -> parseResponse(Fixtures.ok("""{"db_id":"db-1"}"""))
                    "diary.save_meal" -> parseResponse(
                        Fixtures.ok(
                            """{"action_id":"${(args["action_id"] as JsonPrimitive).content}",""" +
                                """"entry_id":"meal-1","version":1,"current_version":2,""" +
                                """"time_shape":"exact","retracted":true,"replayed":true}""",
                        ),
                    )
                    else -> parseResponse(Fixtures.error("unknown_op", op))
                }
            }
        }
        val model = TodayViewModel(engine, zone = zone, clock = clock, pendingDiaryActions = pending)
        model.ateNow()

        assertNull(pending.load(PENDING_ATE_NOW_KEY))
        assertNull(model.state.value.lastSavedMeal)
        assertEquals("That earlier meal was already removed.", model.state.value.message)
        assertFalse(model.state.value.hasPendingAteNow)
        assertNull(model.state.value.pendingAteNowAt)

        model.undoSavedMeal()
        assertTrue(calls.none { it.first == "diary.retract_meal" })
    }

    @Test
    fun pendingSaveFailurePreventsSaveMealAndRetractMealDispatch() {
        val failingPending = MemoryPendingDiaryActionStore(failSaves = true)
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return when (op) {
                    "engine.info" -> parseResponse(Fixtures.ok("""{"db_id":"db-1"}"""))
                    else -> parseResponse(Fixtures.error("unexpected", op))
                }
            }
        }
        val model = TodayViewModel(engine, zone = zone, clock = clock, pendingDiaryActions = failingPending)
        model.ateNow()

        assertTrue(calls.none { it.first == "diary.save_meal" })
        assertNull(model.state.value.lastSavedMeal)
        assertEquals(
            "Could not save pending action safely. Nothing was sent.",
            model.state.value.error,
        )

        // Undo failure must also block diary.retract_meal dispatch.
        val okPending = MemoryPendingDiaryActionStore()
        var allowSaves = true
        val toggleStore = object : app.guna.tracker.entry.PendingDiaryActionStore by okPending {
            override fun save(action: PendingDiaryAction): Boolean =
                if (allowSaves) okPending.save(action) else false
        }
        val undoCalls = mutableListOf<Pair<String, JsonObject>>()
        val undoEngine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                undoCalls += op to args
                return when (op) {
                    "engine.info" -> parseResponse(Fixtures.ok("""{"db_id":"db-1"}"""))
                    "diary.save_meal" -> parseResponse(
                        Fixtures.ok(
                            """{"action_id":"${(args["action_id"] as JsonPrimitive).content}",""" +
                                """"entry_id":"meal-1","version":1,"current_version":1,""" +
                                """"time_shape":"exact","retracted":false,"replayed":false}""",
                        ),
                    )
                    else -> parseResponse(Fixtures.error("unexpected", op))
                }
            }
        }
        val undoModel = TodayViewModel(undoEngine, zone = zone, clock = clock, pendingDiaryActions = toggleStore)
        undoModel.ateNow()
        assertNotNull(undoModel.state.value.lastSavedMeal)

        allowSaves = false
        undoModel.undoSavedMeal()
        assertTrue(undoCalls.none { it.first == "diary.retract_meal" })
        assertFalse(undoModel.state.value.undoingMeal)
        assertEquals(
            "Could not save pending action safely. Nothing was sent.",
            undoModel.state.value.error,
        )
    }

    @Test
    fun refreshSurfacesMatchingPendingAteNowAndDiscardAllowsFreshMeal() {
        val pending = MemoryPendingDiaryActionStore()
        pending.save(
            PendingDiaryAction(
                actionKey = PENDING_ATE_NOW_KEY,
                instance = "db-1",
                actionId = "act-old",
                intent = "ate",
                occurredStart = "2026-01-05T17:00:00Z",
                occurredEnd = "2026-01-05T17:00:00Z",
                precision = "exact",
                tz = "UTC",
            ),
        )
        val saveArgs = mutableListOf<JsonObject>()
        val engine = fake(
            "engine.info" to Fixtures.ok("""{"db_id":"db-1"}"""),
            "diary.save_meal" to Fixtures.ok(
                """{"action_id":"fresh","entry_id":"meal-new","version":1,"current_version":1,"time_shape":"exact","retracted":false,"replayed":false}""",
            ),
        )
        val model = TodayViewModel(
            object : Engine {
                override suspend fun call(op: String, args: JsonObject): EngineResult {
                    if (op == "diary.save_meal") saveArgs += args
                    return engine.call(op, args)
                }
            },
            zone = zone,
            clock = clock,
            pendingDiaryActions = pending,
        )
        model.refresh()

        assertTrue(model.state.value.hasPendingAteNow)
        assertEquals("2026-01-05T17:00:00Z", model.state.value.pendingAteNowAt)

        model.discardPendingAteNow()
        assertFalse(model.state.value.hasPendingAteNow)
        assertNull(model.state.value.pendingAteNowAt)
        assertNull(pending.load(PENDING_ATE_NOW_KEY))

        model.ateNow()
        val call = saveArgs.single()
        assertTrue((call["action_id"] as JsonPrimitive).content != "act-old")
        val occurred = call["occurred"] as JsonObject
        assertEquals(JsonPrimitive("2026-01-05T19:00:00Z"), occurred["start"])
    }

    @Test
    fun refreshDoesNotSurfacePendingAteNowFromDifferentDatabaseInstance() {
        val pending = MemoryPendingDiaryActionStore()
        pending.save(
            PendingDiaryAction(
                actionKey = PENDING_ATE_NOW_KEY,
                instance = "db-old",
                actionId = "act-old",
                intent = "ate",
                occurredStart = "2026-01-05T17:00:00Z",
                occurredEnd = "2026-01-05T17:00:00Z",
                precision = "exact",
                tz = "UTC",
            ),
        )
        val engine = fake("engine.info" to Fixtures.ok("""{"db_id":"db-current"}"""))
        val model = TodayViewModel(engine, zone = zone, clock = clock, pendingDiaryActions = pending)
        model.refresh()

        assertFalse(model.state.value.hasPendingAteNow)
        assertNull(model.state.value.pendingAteNowAt)
    }
}
