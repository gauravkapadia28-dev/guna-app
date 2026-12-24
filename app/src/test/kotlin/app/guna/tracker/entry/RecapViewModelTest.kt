package app.guna.tracker.entry

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecapViewModelTest {
    private val zone = { ZoneId.of("UTC") }
    private val clock = { Instant.parse("2026-01-05T10:00:00Z") }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun fake(vararg answers: Pair<String, String>) = EngineFake(
        mapOf(
            "kinds.list" to Fixtures.kinds,
            "settings.get" to Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}"""),
            "store.current" to Fixtures.entries("entries"),
            "store.record" to Fixtures.ok(Fixtures.entry(kind = "food")),
            *answers,
        ),
    )

    @Test
    fun itemListUsesSharedCommaNewlineParserAndKeepAsOne() {
        val split = RecapRow(0, "Crème, Grandma's Soup\nGrandma's Soup\r\nDal (w/ ghee)")
        assertEquals(
            listOf("Crème", "Grandma's Soup", "Grandma's Soup", "Dal (w/ ghee)"),
            split.itemList,
        )

        val kept = RecapRow(1, "Rice, dal\nwith ghee", keepAsOne = true)
        assertEquals(listOf("Rice, dal\nwith ghee"), kept.itemList)
    }

    @Test
    fun findDuplicatesPreservesDuplicateServingsAndOrder() {
        val engine = fake(
            "store.current" to Fixtures.entries(
                "entries",
                Fixtures.entry(
                    id = "m1",
                    kind = "food",
                    start = "2026-01-04T12:00:00Z",
                    payload = """{"items":["B"],"portion":"usual"}""",
                ),
                Fixtures.entry(
                    id = "m2",
                    kind = "food",
                    start = "2026-01-04T19:00:00Z",
                    payload = """{"items":["A","B"],"portion":"small"}""",
                ),
            ),
        )
        val model = RecapViewModel(engine, zone, clock)
        assertEquals(LocalDate.of(2026, 1, 4), model.state.value.date)

        // ["B", "B"] must NOT match existing ["B"].
        model.setRow(RecapRow(0, "B, B", part = DayPart.MIDDAY, portion = "usual"))
        assertEquals(emptySet<Int>(), model.state.value.duplicates)

        // ["b"] matches existing ["B"] (case-folded).
        model.addRow()
        model.setRow(RecapRow(1, "b", part = DayPart.EVENING, portion = "small"))
        assertEquals(setOf(1), model.state.value.duplicates)

        // ["B", "A"] must NOT match existing ["A", "B"] (order preserved).
        model.addRow()
        model.setRow(RecapRow(2, "B\nA", part = DayPart.MORNING, portion = "small"))
        assertEquals(setOf(1), model.state.value.duplicates)

        // ["a", "b"] matches existing ["A", "B"].
        model.addRow()
        model.setRow(RecapRow(3, "a, b", part = DayPart.MORNING, portion = "small"))
        assertEquals(setOf(1, 3), model.state.value.duplicates)
    }

    @Test
    fun partialSaveRetryReusesStableActionIdPerRowAndClearsOnSuccess() {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var diaryAttempts = 0
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return parseResponse(
                    when (op) {
                        "kinds.list" -> Fixtures.kinds
                        "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                        "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"db-recap"}""")
                        "store.current" -> Fixtures.entries("entries")
                        "diary.save_meal" -> {
                            diaryAttempts++
                            if (diaryAttempts == 2) {
                                Fixtures.error("internal", "disk full")
                            } else {
                                Fixtures.ok("""{"action_id":"ok","entry_id":"m$diaryAttempts","version":1,"current_version":1,"time_shape":"instant","replayed":false}""")
                            }
                        }
                        else -> Fixtures.error("unknown_op", op)
                    },
                )
            }
        }
        val pending = MemoryPendingDiaryActionStore()
        val model = RecapViewModel(dynamic, zone, clock, pendingActionStore = pending)
        model.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        model.addRow()
        model.setRow(RecapRow(1, "Dal\nDal", part = DayPart.EVENING, portion = "small"))

        model.save()
        // Row 0 succeeded and left the list; row 1 failed and stayed with its pending action.
        assertEquals(listOf(1), model.state.value.rows.map { it.id })
        assertEquals(1, model.state.value.savedCount)
        assertFalse(model.state.value.saved)
        assertNull(pending.load("recap_row_0"))
        val row1Pending = pending.load("recap_row_1")!!
        assertEquals("""{"items":["Dal","Dal"],"portion":"small"}""", row1Pending.payloadJson)
        assertTrue(row1Pending.backfilled)
        val saveCallsFirst = calls.filter { it.first == "diary.save_meal" }.map { it.second }
        assertEquals(2, saveCallsFirst.size)
        assertEquals(JsonPrimitive("db-recap"), saveCallsFirst[0]["instance"])
        assertEquals(JsonPrimitive("ate"), saveCallsFirst[0]["intent"])
        assertEquals(JsonPrimitive(true), saveCallsFirst[0]["backfilled"])
        assertEquals(json("""{"items":["Dal","Dal"],"portion":"small"}"""), saveCallsFirst[1]["payload"])
        assertEquals(row1Pending.actionId, (saveCallsFirst[1]["action_id"] as JsonPrimitive).content)
        assertNotEquals(
            (saveCallsFirst[0]["action_id"] as JsonPrimitive).content,
            (saveCallsFirst[1]["action_id"] as JsonPrimitive).content,
        )

        // Retry: row 1 reuses the exact same action_id, succeeds, and clears pending storage.
        model.save()
        val saveCallsAll = calls.filter { it.first == "diary.save_meal" }.map { it.second }
        assertEquals(3, saveCallsAll.size)
        assertEquals(row1Pending.actionId, (saveCallsAll[2]["action_id"] as JsonPrimitive).content)
        assertTrue(model.state.value.saved)
        assertTrue(model.state.value.rows.isEmpty())
        assertNull(pending.load("recap_row_1"))
        assertTrue(calls.none { it.first == "store.record" })
    }

    @Test
    fun editedFailedRowMintsFreshActionId() {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var fail = true
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return parseResponse(
                    when (op) {
                        "kinds.list" -> Fixtures.kinds
                        "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                        "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"db-recap"}""")
                        "store.current" -> Fixtures.entries("entries")
                        "diary.save_meal" -> if (fail) {
                            fail = false
                            Fixtures.error("internal", "offline")
                        } else {
                            Fixtures.ok("""{"action_id":"ok","entry_id":"m1","version":1,"current_version":1,"time_shape":"instant","replayed":false}""")
                        }
                        else -> Fixtures.error("unknown_op", op)
                    },
                )
            }
        }
        val model = RecapViewModel(dynamic, zone, clock)
        model.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "small"))
        model.save()
        val firstActionId = (calls.last { it.first == "diary.save_meal" }.second["action_id"] as JsonPrimitive).content

        // Change portion before retry -> must mint a new action_id.
        model.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "large"))
        model.save()
        val secondActionId = (calls.last { it.first == "diary.save_meal" }.second["action_id"] as JsonPrimitive).content
        assertNotEquals(firstActionId, secondActionId)
        assertTrue(model.state.value.saved)
    }

    @Test
    fun dbIdChangeBeforeRetryFailsClosedWithoutRetagging() {
        var dbId = "db-1"
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return parseResponse(
                    when (op) {
                        "kinds.list" -> Fixtures.kinds
                        "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                        "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"$dbId"}""")
                        "store.current" -> Fixtures.entries("entries")
                        "diary.save_meal" -> Fixtures.error("internal", "lost response")
                        else -> Fixtures.error("unknown_op", op)
                    },
                )
            }
        }
        val pending = MemoryPendingDiaryActionStore()
        val model = RecapViewModel(dynamic, zone, clock, pendingActionStore = pending)
        model.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "small"))
        model.save()
        val originalPending = pending.load("recap_row_0")!!

        // Simulate restore rotating db_id; retry must refuse to retag or dispatch.
        dbId = "db-2"
        model.save()
        assertEquals(1, calls.count { it.first == "diary.save_meal" })
        assertEquals(originalPending, pending.load("recap_row_0"))
        assertFalse(model.state.value.saved)
        assertTrue(model.state.value.error.orEmpty().contains("Database changed"))
    }

    @Test
    fun freshRecapViewModelReusesPersistedActionIdAndExactCommand() {
        val pending = MemoryPendingDiaryActionStore()
        val saveArgs = mutableListOf<JsonObject>()
        var fail = true
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult = parseResponse(
                when (op) {
                    "kinds.list" -> Fixtures.kinds
                    "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                    "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"db-recap"}""")
                    "store.current" -> Fixtures.entries("entries")
                    "diary.save_meal" -> {
                        saveArgs += args
                        if (fail) {
                            fail = false
                            Fixtures.error("internal", "lost ack")
                        } else {
                            Fixtures.ok("""{"action_id":"ok","entry_id":"m1","version":1,"current_version":1,"time_shape":"part_of_day","retracted":false,"replayed":true}""")
                        }
                    }
                    else -> Fixtures.error("unknown_op", op)
                },
            )
        }
        val firstVm = RecapViewModel(dynamic, zone, clock, pendingActionStore = pending)
        firstVm.setRow(RecapRow(0, "Idli", part = DayPart.MORNING, portion = "small"))
        firstVm.save()
        assertFalse(firstVm.state.value.saved)
        val persisted = pending.load("recap_row_0")!!
        assertEquals("db-recap", persisted.instance)
        assertEquals("ate", persisted.intent)
        assertTrue(persisted.backfilled)
        assertEquals("""{"items":["Idli"],"portion":"small"}""", persisted.payloadJson)

        // Simulate process death / brand-new ViewModel instance sharing the same store.
        val secondVm = RecapViewModel(dynamic, zone, clock, pendingActionStore = pending)
        secondVm.setRow(RecapRow(0, "Idli", part = DayPart.MORNING, portion = "small"))
        secondVm.save()

        assertEquals(2, saveArgs.size)
        assertEquals(saveArgs[0]["action_id"], saveArgs[1]["action_id"])
        assertEquals(saveArgs[0]["payload"], saveArgs[1]["payload"])
        assertEquals(saveArgs[0]["occurred"], saveArgs[1]["occurred"])
        assertEquals(saveArgs[0]["backfilled"], saveArgs[1]["backfilled"])
        assertTrue(secondVm.state.value.saved)
        assertNull(pending.load("recap_row_0"))
    }

    @Test
    fun saveFailureInPendingStoreAbortsDispatch() {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return parseResponse(
                    when (op) {
                        "kinds.list" -> Fixtures.kinds
                        "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                        "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"db-recap"}""")
                        "store.current" -> Fixtures.entries("entries")
                        else -> Fixtures.error("unexpected", op)
                    },
                )
            }
        }
        val failingStore = MemoryPendingDiaryActionStore(failSaves = true)
        val model = RecapViewModel(dynamic, zone, clock, pendingActionStore = failingStore)
        model.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        model.save()

        assertTrue(calls.none { it.first == "diary.save_meal" || it.first == "store.record" })
        assertFalse(model.state.value.saved)
        assertEquals(
            "Could not persist pending meal safely. Nothing was sent.",
            model.state.value.error,
        )
    }

    @Test
    fun missingOrFailedDbIdFailsSafelyWithoutFallingBackToStoreRecord() {
        val missingCalls = mutableListOf<Pair<String, JsonObject>>()
        val missingEngine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                missingCalls += op to args
                return parseResponse(
                    when (op) {
                        "kinds.list" -> Fixtures.kinds
                        "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                        "engine.info" -> Fixtures.ok("{}")
                        "store.current" -> Fixtures.entries("entries")
                        else -> Fixtures.error("unexpected", op)
                    },
                )
            }
        }
        val m1 = RecapViewModel(missingEngine, zone, clock)
        m1.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        m1.save()
        assertTrue(missingCalls.none { it.first == "store.record" || it.first == "diary.save_meal" })
        assertFalse(m1.state.value.saved)
        assertEquals("Not saved: could not verify database instance.", m1.state.value.error)

        val errCalls = mutableListOf<Pair<String, JsonObject>>()
        val errEngine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                errCalls += op to args
                return parseResponse(
                    when (op) {
                        "kinds.list" -> Fixtures.kinds
                        "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                        "engine.info" -> Fixtures.error("internal", "engine busy")
                        "store.current" -> Fixtures.entries("entries")
                        else -> Fixtures.error("unexpected", op)
                    },
                )
            }
        }
        val m2 = RecapViewModel(errEngine, zone, clock)
        m2.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        m2.save()
        assertTrue(errCalls.none { it.first == "store.record" || it.first == "diary.save_meal" })
        assertFalse(m2.state.value.saved)
        assertEquals("Not saved: could not verify database instance.", m2.state.value.error)
    }

    @Test
    fun intentionalRepeatAfterSuccessMintsFreshActionId() {
        val actionIds = mutableListOf<String>()
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult = parseResponse(
                when (op) {
                    "kinds.list" -> Fixtures.kinds
                    "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                    "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"db-recap"}""")
                    "store.current" -> Fixtures.entries("entries")
                    "diary.save_meal" -> {
                        actionIds += (args["action_id"] as JsonPrimitive).content
                        Fixtures.ok("""{"action_id":"ok","entry_id":"m${actionIds.size}","version":1,"current_version":1,"time_shape":"part_of_day","retracted":false,"replayed":false}""")
                    }
                    else -> Fixtures.error("unknown_op", op)
                },
            )
        }
        val pending = MemoryPendingDiaryActionStore()
        val first = RecapViewModel(dynamic, zone, clock, pendingActionStore = pending)
        first.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "small"))
        first.save()
        assertTrue(first.state.value.saved)
        assertNull(pending.load("recap_row_0"))

        val repeat = RecapViewModel(dynamic, zone, clock, pendingActionStore = pending)
        repeat.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "small"))
        repeat.save()
        assertTrue(repeat.state.value.saved)
        assertEquals(2, actionIds.size)
        assertNotEquals(actionIds[0], actionIds[1])
    }

    @Test
    fun retractedReplayIsNotReportedAsSavedAndClearsPendingAction() {
        val pending = MemoryPendingDiaryActionStore()
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult = parseResponse(
                when (op) {
                    "kinds.list" -> Fixtures.kinds
                    "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                    "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"db-recap"}""")
                    "store.current" -> Fixtures.entries("entries")
                    "diary.save_meal" -> Fixtures.ok(
                        """{"action_id":"ok","entry_id":"m1","version":1,"current_version":2,"time_shape":"part_of_day","retracted":true,"replayed":true}""",
                    )
                    else -> Fixtures.error("unknown_op", op)
                },
            )
        }
        val model = RecapViewModel(dynamic, zone, clock, pendingActionStore = pending)
        model.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "small"))
        model.save()

        assertFalse(model.state.value.saved)
        assertEquals(0, model.state.value.savedCount)
        assertEquals(listOf(0), model.state.value.rows.map { it.id })
        assertNull(pending.load("recap_row_0"))
        assertTrue(model.state.value.error.orEmpty().contains("already removed"))
    }

    @Test
    fun staleInstanceConflictClearsPendingActionAndLeavesRowUnsaved() {
        val pending = MemoryPendingDiaryActionStore()
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult = parseResponse(
                when (op) {
                    "kinds.list" -> Fixtures.kinds
                    "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                    "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"db-recap"}""")
                    "store.current" -> Fixtures.entries("entries")
                    "diary.save_meal" ->
                        """{"v":1,"id":"1","ok":false,"error":{"code":"conflict","message":"stale","detail":{"reason":"stale_instance"}}}"""
                    else -> Fixtures.error("unknown_op", op)
                },
            )
        }
        val model = RecapViewModel(dynamic, zone, clock, pendingActionStore = pending)
        model.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "small"))
        model.save()

        assertFalse(model.state.value.saved)
        assertEquals(0, model.state.value.savedCount)
        assertEquals(listOf(0), model.state.value.rows.map { it.id })
        assertNull(pending.load("recap_row_0"))
        assertTrue(model.state.value.error.orEmpty().contains("Database changed"))
    }
}
