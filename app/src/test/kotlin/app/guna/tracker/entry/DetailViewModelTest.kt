package app.guna.tracker.entry

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModelTest {
    private val utc = ZoneId.of("UTC")
    private val now = Instant.parse("2026-03-08T10:00:00Z")

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun historyEngine(
        byId: Map<String, String>,
        current: String = Fixtures.entries("entries"),
        info: String = Fixtures.error("unknown_op", "unknown op"),
        edit: String = Fixtures.error("unknown_op", "unknown op"),
        retract: String = Fixtures.error("unknown_op", "unknown op"),
        retractMeal: String = Fixtures.error("unknown_op", "unknown op"),
    ): Pair<Engine, MutableList<Pair<String, JsonObject>>> {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                val raw = when (op) {
                    "kinds.list" -> Fixtures.kinds
                    "engine.info" -> info
                    "store.history" -> {
                        val id = args["entry_id"]?.jsonPrimitive?.content
                        byId[id] ?: Fixtures.error("not_found", "no such entry")
                    }
                    "store.current" -> current
                    "store.edit" -> edit
                    "store.retract" -> retract
                    "diary.retract_meal" -> retractMeal
                    else -> Fixtures.error("unknown_op", op)
                }
                return parseResponse(raw)
            }
        }
        return engine to calls
    }

    @Test
    fun fixMealRefSendsExpectedVersionAndHandlesConflictWithoutLosingState() {
        val after = Fixtures.entry(
            id = "fa1",
            version = 4,
            kind = "food_after",
            payload = """{"meal":"m-gone","effects":["heavy"]}""",
        )
        val validMeal = Fixtures.entry(
            id = "m-ok",
            version = 2,
            kind = "food",
            payload = """{"items":["Rice"],"portion":"usual"}""",
        )
        val (engine, calls) = historyEngine(
            byId = mapOf("fa1" to Fixtures.entries("versions", after)),
            current = Fixtures.entries("entries", validMeal),
            edit = Fixtures.error("conflict", "version mismatch"),
        )
        val vm = DetailViewModel(engine, entryId = "fa1", zone = { utc }, clock = { now })
        vm.refresh()

        val loaded = vm.state.value as DetailState.Ready
        assertEquals(listOf(2), loaded.mealChoices.map { it.version })

        vm.fixMealRef("m-ok")

        val editCall = calls.single { it.first == "store.edit" }.second
        assertEquals("fa1", editCall["entry_id"]?.jsonPrimitive?.content)
        assertEquals(4, editCall["expected_version"]?.jsonPrimitive?.int)
        val changes = editCall["changes"] as JsonObject
        val payload = changes["payload"] as JsonObject
        assertEquals("m-ok", payload["meal"]?.jsonPrimitive?.content)

        val afterConflict = vm.state.value as DetailState.Ready
        assertEquals("fa1", afterConflict.current.entryId)
        assertEquals(4, afterConflict.current.version)
        assertEquals(
            "Not saved: this entry changed since you opened it.",
            afterConflict.error,
        )
        assertEquals(listOf("m-ok"), afterConflict.mealChoices.map { it.entryId })
    }

    @Test
    fun fixMealRefRejectsTargetNotInLoadedMealChoices() {
        val after = Fixtures.entry(
            id = "fa1",
            version = 1,
            kind = "food_after",
            payload = """{"meal":"m-gone","effects":["heavy"]}""",
        )
        val (engine, calls) = historyEngine(
            byId = mapOf("fa1" to Fixtures.entries("versions", after)),
            current = Fixtures.entries("entries"),
        )
        val vm = DetailViewModel(engine, entryId = "fa1", zone = { utc }, clock = { now })
        vm.refresh()

        vm.fixMealRef("m-stale")

        assertTrue(calls.none { it.first == "store.edit" })
        val state = vm.state.value as DetailState.Ready
        assertEquals("Not saved: this entry changed since you opened it.", state.error)
    }

    @Test
    fun retractConfirmedManualFoodRoutesThroughDiaryRetractMeal() {
        val food = Fixtures.entry(
            id = "m5",
            version = 3,
            kind = "food",
            source = "manual",
            confirmed = true,
            payload = """{"items":["Idli"],"portion":"usual"}""",
        )
        val (engine, calls) = historyEngine(
            byId = mapOf("m5" to Fixtures.entries("versions", food)),
            info = Fixtures.ok("""{"db_id":"db-123","bridge_versions":[1],"engine":"0.1.0","python":"3.13.1"}"""),
            retractMeal = Fixtures.ok("""{"action_id":"act-1","entry_id":"m5","version":4,"retracted":true}"""),
        )
        val vm = DetailViewModel(engine, entryId = "m5", zone = { utc }, clock = { now })
        vm.refresh()
        vm.retract()

        val call = calls.single { it.first == "diary.retract_meal" }.second
        assertEquals("db-123", call["instance"]?.jsonPrimitive?.content)
        val actionId = call["action_id"]?.jsonPrimitive?.content.orEmpty()
        assertTrue(actionId.startsWith("act-"))
        assertEquals("m5", call["entry_id"]?.jsonPrimitive?.content)
        assertEquals(3, call["expected_version"]?.jsonPrimitive?.int)
        assertTrue(calls.none { it.first == "store.retract" })
    }

    @Test
    fun retractConfirmedManualFoodFailsSafelyWhenDbIdMissing() {
        val food = Fixtures.entry(
            id = "m6",
            version = 2,
            kind = "food",
            source = "manual",
            confirmed = true,
            payload = """{"items":["Dosa"],"portion":"small"}""",
        )
        val (engine, calls) = historyEngine(
            byId = mapOf("m6" to Fixtures.entries("versions", food)),
            info = Fixtures.ok("""{"bridge_versions":[1],"engine":"0.1.0","python":"3.13.1"}"""),
            retract = Fixtures.ok(Fixtures.entry(id = "m6", version = 3, kind = "food", retracted = true)),
        )
        val vm = DetailViewModel(engine, entryId = "m6", zone = { utc }, clock = { now })
        vm.refresh()
        vm.retract()

        assertTrue(calls.none { it.first == "diary.retract_meal" })
        assertTrue(calls.none { it.first == "store.retract" })
        val state = vm.state.value as DetailState.Ready
        assertNull(state.reviewedInstance)
        assertEquals("Not retracted: could not verify database instance.", state.error)
    }

    @Test
    fun retractUsesInstanceBoundAtLoadAndInvalidatesOnStaleInstance() {
        var currentDbId = "db-1"
        val food = Fixtures.entry(
            id = "m7",
            version = 2,
            kind = "food",
            source = "manual",
            confirmed = true,
            payload = """{"items":["Upma"],"portion":"small"}""",
        )
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                val raw = when (op) {
                    "kinds.list" -> Fixtures.kinds
                    "engine.info" -> Fixtures.ok("""{"db_id":"$currentDbId"}""")
                    "store.history" -> Fixtures.entries("versions", food)
                    "store.current" -> Fixtures.entries("entries")
                    "diary.retract_meal" ->
                        """{"v":1,"id":"1","ok":false,"error":{"code":"conflict","message":"stale","detail":{"reason":"stale_instance"}}}"""
                    else -> Fixtures.error("unknown_op", op)
                }
                return parseResponse(raw)
            }
        }
        val pending = MemoryPendingDiaryActionStore()
        val vm = DetailViewModel(engine, entryId = "m7", zone = { utc }, clock = { now }, pendingDiaryActions = pending)
        vm.refresh()
        assertEquals("db-1", (vm.state.value as DetailState.Ready).reviewedInstance)

        // Restore happens after load; retract must still send bound db-1, NOT db-2.
        currentDbId = "db-2"
        val infoCallsBeforeRetract = calls.count { it.first == "engine.info" }
        vm.retract()

        assertEquals(infoCallsBeforeRetract, calls.count { it.first == "engine.info" })
        val retractCall = calls.single { it.first == "diary.retract_meal" }.second
        assertEquals("db-1", retractCall["instance"]?.jsonPrimitive?.content)
        assertNull(pending.load("retract_m7_v2"))
        val state = vm.state.value as DetailState.Failed
        assertEquals("Database changed since you opened this entry. Reload to review again.", state.message)
    }

    @Test
    fun retractRetryReusesPersistedActionIdAcrossNewDetailViewModel() {
        val food = Fixtures.entry(
            id = "m8",
            version = 3,
            kind = "food",
            source = "manual",
            confirmed = true,
            payload = """{"items":["Poha"],"portion":"usual"}""",
        )
        val retractCalls = mutableListOf<JsonObject>()
        var fail = true
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult = parseResponse(
                when (op) {
                    "kinds.list" -> Fixtures.kinds
                    "engine.info" -> Fixtures.ok("""{"db_id":"db-1"}""")
                    "store.history" -> Fixtures.entries("versions", food)
                    "store.current" -> Fixtures.entries("entries")
                    "diary.retract_meal" -> {
                        retractCalls += args
                        if (fail) {
                            fail = false
                            Fixtures.error("internal", "lost ack")
                        } else {
                            Fixtures.ok("""{"action_id":"ok","entry_id":"m8","version":4,"retracted":true}""")
                        }
                    }
                    else -> Fixtures.error("unknown_op", op)
                },
            )
        }
        val pending = MemoryPendingDiaryActionStore()
        val first = DetailViewModel(engine, entryId = "m8", zone = { utc }, clock = { now }, pendingDiaryActions = pending)
        first.refresh()
        first.retract()
        assertEquals("retract_m8_v3", pending.load("retract_m8_v3")?.actionKey)

        val second = DetailViewModel(engine, entryId = "m8", zone = { utc }, clock = { now }, pendingDiaryActions = pending)
        second.refresh()
        second.retract()

        assertEquals(2, retractCalls.size)
        assertEquals(retractCalls[0]["action_id"], retractCalls[1]["action_id"])
        assertNull(pending.load("retract_m8_v3"))
    }

    @Test
    fun retractSaveFailurePreventsDiaryRetractMealDispatch() {
        val food = Fixtures.entry(
            id = "m9",
            version = 1,
            kind = "food",
            source = "manual",
            confirmed = true,
            payload = """{"items":["Roti"],"portion":"small"}""",
        )
        val (engine, calls) = historyEngine(
            byId = mapOf("m9" to Fixtures.entries("versions", food)),
            info = Fixtures.ok("""{"db_id":"db-1"}"""),
        )
        val vm = DetailViewModel(
            engine,
            entryId = "m9",
            zone = { utc },
            clock = { now },
            pendingDiaryActions = MemoryPendingDiaryActionStore(failSaves = true),
        )
        vm.refresh()
        vm.retract()

        assertTrue(calls.none { it.first == "diary.retract_meal" || it.first == "store.retract" })
        val state = vm.state.value as DetailState.Ready
        assertEquals("Could not save pending retraction safely. Nothing was sent.", state.error)
    }

    @Test
    fun fixMealRefInvalidatesWhenDbIdChangedAfterLoad() {
        var currentDbId = "db-1"
        val after = Fixtures.entry(
            id = "fa-db",
            version = 2,
            kind = "food_after",
            payload = """{"meal":"m-gone","effects":["heavy"]}""",
        )
        val validMeal = Fixtures.entry(
            id = "m-ok",
            version = 1,
            kind = "food",
            payload = """{"items":["Rice"],"portion":"usual"}""",
        )
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val engine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return parseResponse(
                    when (op) {
                        "kinds.list" -> Fixtures.kinds
                        "engine.info" -> Fixtures.ok("""{"db_id":"$currentDbId"}""")
                        "store.history" -> {
                            val id = args["entry_id"]?.jsonPrimitive?.content
                            if (id == "fa-db") Fixtures.entries("versions", after)
                            else Fixtures.error("not_found", "gone")
                        }
                        "store.current" -> Fixtures.entries("entries", validMeal)
                        "store.edit" -> Fixtures.error("unexpected", "must not edit across instances")
                        else -> Fixtures.error("unknown_op", op)
                    },
                )
            }
        }
        val vm = DetailViewModel(engine, entryId = "fa-db", zone = { utc }, clock = { now })
        vm.refresh()
        assertEquals("db-1", (vm.state.value as DetailState.Ready).reviewedInstance)

        currentDbId = "db-2"
        vm.fixMealRef("m-ok")

        assertTrue(calls.none { it.first == "store.edit" })
        val state = vm.state.value as DetailState.Failed
        assertEquals("Database changed since you opened this entry. Reload to review again.", state.message)
    }

    @Test
    fun retractDraftFoodUsesStoreRetractWithExpectedVersion() {
        val draftFood = Fixtures.entry(
            id = "m-draft",
            version = 1,
            kind = "food",
            source = "draft",
            confirmed = false,
            payload = """{"items":["Soup"],"portion":"small"}""",
        )
        val (engine, calls) = historyEngine(
            byId = mapOf("m-draft" to Fixtures.entries("versions", draftFood)),
            info = Fixtures.ok("""{"db_id":"db-123"}"""),
            retract = Fixtures.ok(Fixtures.entry(id = "m-draft", version = 2, kind = "food", retracted = true)),
        )
        val vm = DetailViewModel(engine, entryId = "m-draft", zone = { utc }, clock = { now })
        vm.refresh()
        vm.retract()

        assertTrue(calls.none { it.first == "diary.retract_meal" })
        val call = calls.single { it.first == "store.retract" }.second
        assertEquals("m-draft", call["entry_id"]?.jsonPrimitive?.content)
        assertEquals(1, call["expected_version"]?.jsonPrimitive?.int)
    }

    @Test
    fun retractedMealRefReportsUnavailableAndOffersOnlyValidLiveCompleteChoices() {
        val after = Fixtures.entry(
            id = "fa2",
            version = 1,
            kind = "food_after",
            payload = """{"meal":"m-ret","effects":["light"]}""",
        )
        val retractedMeal = Fixtures.entry(
            id = "m-ret",
            version = 2,
            kind = "food",
            retracted = true,
            payload = """{"items":["Curd rice"],"portion":"usual"}""",
        )
        val sparseEmpty = Fixtures.entry(id = "m-empty", kind = "food", payload = "{}")
        val sparseNoPortion = Fixtures.entry(
            id = "m-noportion",
            kind = "food",
            payload = """{"items":["Roti"]}""",
        )
        val draftMeal = Fixtures.entry(
            id = "m-draft",
            kind = "food",
            confirmed = false,
            source = "draft",
            payload = """{"items":["Dal"],"portion":"usual"}""",
        )
        val passiveMeal = Fixtures.entry(
            id = "m-passive",
            kind = "food",
            source = "passive",
            payload = """{"items":["Apple"],"portion":"small"}""",
        )
        val daySpanMeal = """{"entry_id":"m-span","version":1,"kind":"food",""" +
            """"payload":{"items":["Khichdi"],"portion":"usual"},""" +
            """"occurred":{"start":"2026-03-01T00:00:00Z","end":"2026-03-02T00:00:00Z",""" +
            """"precision":"day_span","tz":"UTC"},""" +
            """"logged_at":"2026-03-02T09:00:00Z","retracted":false,"source":"manual","confirmed":true}"""
        val retractedChoice = Fixtures.entry(
            id = "m-retracted-choice",
            kind = "food",
            retracted = true,
            payload = """{"items":["Poha"],"portion":"usual"}""",
        )
        val validMeal = Fixtures.entry(
            id = "m-valid",
            version = 3,
            kind = "food",
            payload = """{"items":["Upma"],"portion":"small"}""",
        )
        val (engine, _) = historyEngine(
            byId = mapOf(
                "fa2" to Fixtures.entries("versions", after),
                "m-ret" to Fixtures.entries("versions", retractedMeal),
            ),
            current = Fixtures.entries(
                "entries",
                sparseEmpty,
                sparseNoPortion,
                draftMeal,
                passiveMeal,
                daySpanMeal,
                retractedChoice,
                validMeal,
            ),
        )
        val vm = DetailViewModel(engine, entryId = "fa2", zone = { utc }, clock = { now })
        vm.refresh()

        val state = vm.state.value as DetailState.Ready
        assertEquals("Meal unavailable (retracted).", state.mealProblem)
        assertEquals("Meal unavailable (retracted)", state.mealNames["m-ret"])
        assertEquals(listOf("Meal: Meal unavailable (retracted)", "Effects: light"),
            describePayload(state.current.payload, mealNames = state.mealNames))
        assertEquals(listOf("m-valid"), state.mealChoices.map { it.entryId })
        assertEquals(listOf(3), state.mealChoices.map { it.version })
    }

    @Test
    fun sparseFoodEntryRendersWithoutInventingPortionAndHidesHowDidItSit() {
        val emptyFood = Fixtures.entry(id = "f-empty", kind = "food", payload = "{}")
        val itemsOnly = Fixtures.entry(id = "f-items", kind = "food", payload = """{"items":["Khichdi"]}""")
        val complete = Fixtures.entry(
            id = "f-full",
            kind = "food",
            payload = """{"items":["Khichdi"],"portion":"small"}""",
        )

        val emptyVm = DetailViewModel(
            EngineFake(
                mapOf(
                    "kinds.list" to Fixtures.kinds,
                    "engine.info" to Fixtures.ok("""{"db_id":"db-1"}"""),
                    "store.history" to Fixtures.entries("versions", emptyFood),
                    "store.current" to Fixtures.entries("entries"),
                ),
            ),
            "f-empty",
        )
        emptyVm.refresh()
        val emptyState = emptyVm.state.value as DetailState.Ready
        assertEquals("Meal · amount not recorded", sparseFoodLabel(emptyState.current))
        assertFalse(emptyState.canHowDidItSit)
        assertTrue(describePayload(emptyState.current.payload).isEmpty())

        val itemsVm = DetailViewModel(
            EngineFake(
                mapOf(
                    "kinds.list" to Fixtures.kinds,
                    "engine.info" to Fixtures.ok("""{"db_id":"db-1"}"""),
                    "store.history" to Fixtures.entries("versions", itemsOnly),
                    "store.current" to Fixtures.entries("entries"),
                ),
            ),
            "f-items",
        )
        itemsVm.refresh()
        val itemsState = itemsVm.state.value as DetailState.Ready
        assertEquals("Items recorded · portion not recorded", sparseFoodLabel(itemsState.current))
        assertFalse(itemsState.canHowDidItSit)
        assertFalse(itemsState.current.payload.containsKey("portion"))

        val fullVm = DetailViewModel(
            EngineFake(
                mapOf(
                    "kinds.list" to Fixtures.kinds,
                    "engine.info" to Fixtures.ok("""{"db_id":"db-1"}"""),
                    "store.history" to Fixtures.entries("versions", complete),
                    "store.current" to Fixtures.entries("entries"),
                ),
            ),
            "f-full",
        )
        fullVm.refresh()
        val fullState = fullVm.state.value as DetailState.Ready
        assertNull(sparseFoodLabel(fullState.current))
        assertTrue(fullState.canHowDidItSit)
    }
}
