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
        assertEquals(1, pending.loadAll().size)
        val row1Pending = pending.loadAll().single()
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
        assertTrue(pending.loadAll().isEmpty())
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
        val originalPending = pending.loadAll().single()

        // Simulate restore rotating db_id; retry must refuse to retag or dispatch.
        dbId = "db-2"
        model.save()
        assertEquals(1, calls.count { it.first == "diary.save_meal" })
        assertEquals(listOf(originalPending), pending.loadAll())
        assertFalse(model.state.value.saved)
        assertTrue(model.state.value.error.orEmpty().contains("Database changed"))
        assertTrue(model.state.value.unfinished.single().databaseChanged)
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
        val persisted = pending.loadAll().single()
        assertEquals("db-recap", persisted.instance)
        assertEquals("ate", persisted.intent)
        assertTrue(persisted.backfilled)
        assertEquals("""{"items":["Idli"],"portion":"small"}""", persisted.payloadJson)

        // Simulate process death / brand-new ViewModel instance sharing the same store: the
        // unfinished meal is offered as a card and finished without retyping.
        val secondVm = RecapViewModel(dynamic, zone, clock, pendingActionStore = pending)
        val card = secondVm.state.value.unfinished.single()
        assertEquals(listOf("Idli"), card.items)
        secondVm.finishUnfinished(card.actionKey)

        assertEquals(2, saveArgs.size)
        assertEquals(saveArgs[0]["action_id"], saveArgs[1]["action_id"])
        assertEquals(saveArgs[0]["payload"], saveArgs[1]["payload"])
        assertEquals(saveArgs[0]["occurred"], saveArgs[1]["occurred"])
        assertEquals(saveArgs[0]["backfilled"], saveArgs[1]["backfilled"])
        assertFalse(secondVm.state.value.saved)
        assertEquals("Meal saved.", secondVm.state.value.notice)
        assertTrue(secondVm.state.value.unfinished.isEmpty())
        assertTrue(pending.loadAll().isEmpty())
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
        assertTrue(pending.loadAll().isEmpty())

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
        assertTrue(pending.loadAll().isEmpty())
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
        assertTrue(pending.loadAll().isEmpty())
        assertTrue(model.state.value.error.orEmpty().contains("Database changed"))
    }

    // ---- Unfinished meals (Packet R) -------------------------------------------------------

    /**
     * Engine with receipts: a repeated action_id returns the first entry (replayed) when the
     * arguments match, and an error when they differ. [lostReplies] are save-call numbers whose
     * entry is created but whose reply never arrives.
     */
    private class ReceiptEngine(private val lostReplies: Set<Int> = emptySet()) : Engine {
        var dbId = "db-recap"
        var refuseNext = 0
        var retractOnReplay = false
        val receipts = mutableMapOf<String, Pair<JsonObject, String>>()
        val created = mutableListOf<JsonObject>()
        val saveCalls = mutableListOf<JsonObject>()

        override suspend fun call(op: String, args: JsonObject): EngineResult {
            val body = when (op) {
                "kinds.list" -> Fixtures.kinds
                "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"$dbId"}""")
                "store.current" -> Fixtures.entries("entries")
                "diary.save_meal" -> saveMeal(args)
                else -> Fixtures.error("unknown_op", op)
            }
            return parseResponse(body)
        }

        private fun saveMeal(args: JsonObject): String {
            saveCalls += args
            if (refuseNext > 0) {
                refuseNext--
                return Fixtures.error("internal", "busy")
            }
            val actionId = (args["action_id"] as JsonPrimitive).content
            val receipt = receipts[actionId]
            if (receipt != null) {
                val (first, entryId) = receipt
                return if (first == args) {
                    Fixtures.ok(reply(entryId, replayed = true, retracted = retractOnReplay))
                } else {
                    Fixtures.error("conflict", "action_id reused with different arguments")
                }
            }
            val entryId = "e${created.size + 1}"
            receipts[actionId] = args to entryId
            created += args
            if (saveCalls.size in lostReplies) return Fixtures.error("internal", "reply lost")
            return Fixtures.ok(reply(entryId, replayed = false, retracted = false))
        }

        private fun reply(entryId: String, replayed: Boolean, retracted: Boolean) =
            """{"action_id":"ok","entry_id":"$entryId","version":1,"current_version":1,""" +
                """"time_shape":"part_of_day","retracted":$retracted,"replayed":$replayed}"""
    }

    private fun recap(
        engine: Engine,
        pending: PendingDiaryActionStore,
        nowText: () -> String = { "2026-01-05T10:00:00Z" },
        zoneId: String = "UTC",
    ) = RecapViewModel(
        engine,
        { ZoneId.of(zoneId) },
        { Instant.parse(nowText()) },
        pendingActionStore = pending,
    )

    private fun sameCommand(a: JsonObject, b: JsonObject) {
        listOf("instance", "action_id", "intent", "payload", "occurred", "backfilled").forEach { key ->
            assertEquals(key, a[key], b[key])
        }
    }

    @Test
    fun lostSecondReplyIsFinishedAfterRestartWithoutRetyping() {
        val engine = ReceiptEngine(lostReplies = setOf(2))
        val pending = MemoryPendingDiaryActionStore()
        val first = recap(engine, pending)
        first.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        first.addRow()
        first.setRow(RecapRow(1, "Dal", part = DayPart.EVENING, portion = "small"))
        first.save()

        val second = recap(engine, pending)
        val card = second.state.value.unfinished.single()
        assertEquals(listOf("Dal"), card.items)
        assertEquals("small", card.portion)
        assertEquals("part_of_day", card.occurred.precision)
        second.setRow(RecapRow(0, "Tea", part = DayPart.MORNING, portion = "small"))
        assertFalse(second.state.value.canSave)

        second.finishUnfinished(card.actionKey)

        assertEquals(3, engine.saveCalls.size)
        sameCommand(engine.saveCalls[1], engine.saveCalls[2])
        assertEquals(2, engine.created.size)
        assertTrue(second.state.value.unfinished.isEmpty())
        assertTrue(pending.loadAll().isEmpty())
    }

    @Test
    fun mealsNotYetSentSurviveARestart() {
        val engine = ReceiptEngine(lostReplies = setOf(2))
        val pending = MemoryPendingDiaryActionStore()
        val first = recap(engine, pending)
        first.setRow(RecapRow(0, "Rice", part = DayPart.MORNING, portion = "usual"))
        first.addRow()
        first.setRow(RecapRow(1, "Dal", part = DayPart.MIDDAY, portion = "small"))
        first.addRow()
        first.setRow(RecapRow(2, "Tea", part = DayPart.EVENING, portion = "small"))
        first.save()

        val second = recap(engine, pending)
        val cards = second.state.value.unfinished
        assertEquals(listOf(listOf("Dal"), listOf("Tea")), cards.map { it.items })
        cards.forEach { second.finishUnfinished(it.actionKey) }

        assertEquals(3, engine.created.size)
        assertTrue(second.state.value.unfinished.isEmpty())
        assertTrue(pending.loadAll().isEmpty())
    }

    @Test
    fun finishingAfterRolloverAndZoneChangeKeepsTheOriginalCommand() {
        val engine = ReceiptEngine(lostReplies = setOf(1))
        val pending = MemoryPendingDiaryActionStore()
        val first = recap(engine, pending)
        first.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        first.save()

        val later = recap(
            engine,
            pending,
            nowText = { "2026-01-07T10:00:00Z" },
            zoneId = "Asia/Kolkata",
        )
        later.finishUnfinished(later.state.value.unfinished.single().actionKey)

        assertEquals(2, engine.saveCalls.size)
        sameCommand(engine.saveCalls[0], engine.saveCalls[1])
        assertEquals(1, engine.created.size)
    }

    @Test
    fun retryInTheSameScreenAfterRolloverKeepsTheOriginalCommand() {
        val engine = ReceiptEngine(lostReplies = setOf(1))
        val pending = MemoryPendingDiaryActionStore()
        var nowText = "2026-01-05T10:00:00Z"
        val model = recap(engine, pending, nowText = { nowText })
        model.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        model.save()
        assertFalse(model.state.value.saved)

        nowText = "2026-01-07T10:00:00Z"
        model.save()

        assertEquals(2, engine.saveCalls.size)
        sameCommand(engine.saveCalls[0], engine.saveCalls[1])
        assertEquals(1, engine.created.size)
        assertTrue(model.state.value.saved)
    }

    @Test
    fun rowKeyFromAnEarlierBuildIsRecovered() {
        val engine = ReceiptEngine()
        val pending = MemoryPendingDiaryActionStore()
        pending.save(
            PendingDiaryAction(
                actionKey = "recap_row_1",
                instance = "db-recap",
                actionId = "act-old",
                intent = "ate",
                occurredStart = "2026-01-04T05:00:00Z",
                occurredEnd = "2026-01-04T12:00:00Z",
                precision = "part_of_day",
                tz = "UTC",
                payloadJson = """{"items":["Idli"],"portion":"small"}""",
                backfilled = true,
            ),
        )
        val model = recap(engine, pending)
        val card = model.state.value.unfinished.single()
        assertEquals(listOf("Idli"), card.items)

        model.finishUnfinished(card.actionKey)

        assertEquals("act-old", (engine.saveCalls.single()["action_id"] as JsonPrimitive).content)
        assertEquals(1, engine.created.size)
        assertTrue(pending.loadAll().isEmpty())
    }

    @Test
    fun unfinishedMealFromAnotherDatabaseIsNeverSent() {
        val engine = ReceiptEngine(lostReplies = setOf(1))
        val pending = MemoryPendingDiaryActionStore()
        val first = recap(engine, pending)
        first.setRow(RecapRow(0, "Idli", part = DayPart.MIDDAY, portion = "usual"))
        first.save()
        val original = pending.loadAll().single()

        engine.dbId = "db-2"
        val second = recap(engine, pending)
        val card = second.state.value.unfinished.single()
        assertTrue(card.databaseChanged)

        second.finishUnfinished(card.actionKey)
        assertEquals(1, engine.saveCalls.size)
        assertEquals(listOf(original), pending.loadAll())
        assertTrue(second.state.value.error.orEmpty().contains("Check your diary"))

        second.enterAgain(card.actionKey)
        assertTrue(second.state.value.unfinished.isEmpty())
        assertTrue(pending.loadAll().isEmpty())
        val entered = second.state.value.rows.single()
        assertEquals("Idli", entered.items)
        assertEquals(DayPart.MIDDAY, entered.part)

        second.save()
        val fresh = engine.saveCalls.last()
        assertEquals(JsonPrimitive("db-2"), fresh["instance"])
        assertTrue((fresh["action_id"] as JsonPrimitive).content != (engine.saveCalls[0]["action_id"] as JsonPrimitive).content)
        assertEquals(2, engine.created.size)
        assertTrue(second.state.value.saved)
    }

    @Test
    fun failedFinishKeepsTheMeal() {
        val engine = ReceiptEngine(lostReplies = setOf(1))
        val pending = MemoryPendingDiaryActionStore()
        val first = recap(engine, pending)
        first.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        first.save()

        val second = recap(engine, pending)
        val card = second.state.value.unfinished.single()
        engine.refuseNext = 1
        second.finishUnfinished(card.actionKey)
        assertEquals("Not saved: busy", second.state.value.error)
        assertEquals(listOf(card.actionKey), second.state.value.unfinished.map { it.actionKey })
        assertEquals(1, pending.loadAll().size)

        second.finishUnfinished(card.actionKey)
        assertTrue(second.state.value.unfinished.isEmpty())
        assertEquals(3, engine.saveCalls.size)
        sameCommand(engine.saveCalls[1], engine.saveCalls[2])
        assertEquals(1, engine.created.size)
    }

    @Test
    fun finishingARemovedMealDoesNotSayItWasSaved() {
        val engine = ReceiptEngine(lostReplies = setOf(1))
        val pending = MemoryPendingDiaryActionStore()
        val first = recap(engine, pending)
        first.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        first.save()

        engine.retractOnReplay = true
        val second = recap(engine, pending)
        second.finishUnfinished(second.state.value.unfinished.single().actionKey)

        assertTrue(second.state.value.unfinished.isEmpty())
        assertTrue(second.state.value.error.orEmpty().contains("already removed"))
        assertNull(second.state.value.notice)
        assertTrue(pending.loadAll().isEmpty())
    }

    @Test
    fun deliberateRepeatAfterFinishingIsANewEntry() {
        val engine = ReceiptEngine(lostReplies = setOf(1))
        val pending = MemoryPendingDiaryActionStore()
        val first = recap(engine, pending)
        first.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        first.save()

        val second = recap(engine, pending)
        second.finishUnfinished(second.state.value.unfinished.single().actionKey)
        second.addRow()
        second.setRow(RecapRow(1, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        second.save()

        assertEquals(2, engine.created.size)
        val firstId = (engine.saveCalls[0]["action_id"] as JsonPrimitive).content
        val repeatId = (engine.saveCalls.last()["action_id"] as JsonPrimitive).content
        assertTrue(firstId != repeatId)
        assertTrue(second.state.value.saved)
    }

    @Test
    fun dismissedMealIsForgotten() {
        val engine = ReceiptEngine(lostReplies = setOf(1))
        val pending = MemoryPendingDiaryActionStore()
        val first = recap(engine, pending)
        first.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        first.save()

        val second = recap(engine, pending)
        second.dismissUnfinished(second.state.value.unfinished.single().actionKey)
        assertTrue(second.state.value.unfinished.isEmpty())
        assertTrue(pending.loadAll().isEmpty())
        assertEquals(1, engine.saveCalls.size)

        second.setRow(RecapRow(0, "Rice", part = DayPart.MIDDAY, portion = "usual"))
        assertTrue(second.state.value.canSave)
    }
}
