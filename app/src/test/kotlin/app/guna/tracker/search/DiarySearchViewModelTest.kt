package app.guna.tracker.search

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import app.guna.tracker.entry.Fixtures
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiarySearchViewModelTest {
    private val zone = { ZoneId.of("UTC") }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun resultJson(
        id: String,
        kind: String = "food",
        snippet: String? = "Dal, Rice",
        start: String = "2026-01-05T12:00:00.000000Z",
        loggedAt: String = "2026-01-05T12:05:00.000000Z",
        confirmed: Boolean = true,
        retracted: Boolean = false,
        source: String = "manual",
    ): String {
        val snippetJson = snippet?.let { "\"$it\"" } ?: "null"
        return """{"entry_id":"$id","version":1,"kind":"$kind","source":"$source",""" +
            """"confirmed":$confirmed,"retracted":$retracted,""" +
            """"occurred":{"start":"$start","end":"$start","precision":"exact","tz":"UTC"},""" +
            """"logged_at":"$loggedAt","time_shape":"instant","snippet":$snippetJson}"""
    }

    private fun searchOk(vararg items: String, total: Int = items.size): String =
        Fixtures.ok("""{"query":"","sort":"occurred","total":$total,"results":[${items.joinToString(",")}]}""")

    private class FakeDiaryEngine(
        var dbId: String = "db-1",
        var rolloverHour: Int = 3,
        var handler: suspend (op: String, args: JsonObject) -> String,
    ) : Engine {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        override suspend fun call(op: String, args: JsonObject): EngineResult {
            calls += op to args
            return when (op) {
                "engine.info" -> parseResponse(Fixtures.ok("""{"engine":"0.1.0","db_id":"$dbId"}"""))
                "settings.get" -> parseResponse(Fixtures.ok("""{"rollover_hour":$rolloverHour}"""))
                else -> parseResponse(handler(op, args))
            }
        }
    }

    @Test
    fun emptyQueryLoadsResultsAndBindsInstance() {
        val engine = FakeDiaryEngine(dbId = "db-alpha") { op, _ ->
            if (op == "diary.search") {
                searchOk(resultJson("e1", snippet = "Idli, Sambar"))
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        val state = model.state.value
        assertEquals("db-alpha", state.boundInstance)
        assertEquals(1, state.results.size)
        assertEquals("Idli, Sambar", state.results.single().snippet)
        assertEquals(1, state.total)
        assertFalse(state.loading)
        assertNull(state.error)
        assertFalse(state.staleInstance)
    }

    @Test
    fun textQueryAndRecentlyChangedSortSendExpectedArgs() {
        val engine = FakeDiaryEngine { op, _ ->
            if (op == "diary.search") {
                searchOk(resultJson("e2", kind = "note", snippet = "Slept better"))
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        model.setQuery("slept")
        model.setSort(DIARY_SEARCH_SORT_RECENTLY_CHANGED)

        val lastArgs = engine.calls.last { it.first == "diary.search" }.second
        assertEquals(JsonPrimitive("slept"), lastArgs["query"])
        assertEquals(JsonPrimitive("logged_at"), lastArgs["sort"])
        assertEquals(JsonPrimitive(DEFAULT_DIARY_SEARCH_LIMIT), lastArgs["limit"])
        assertEquals(JsonPrimitive("UTC"), lastArgs["tz"])
        assertEquals(JsonPrimitive(false), lastArgs["private_mode"])
    }

    @Test
    fun privateModeImmediatelyInvalidatesCachedResultsAndHidesSnippets() {
        val pendingPrivate = CompletableDeferred<String>()
        var privateCall = false
        val engine = FakeDiaryEngine { op, args ->
            if (op == "diary.search") {
                if ((args["private_mode"] as? JsonPrimitive)?.content == "true") {
                    privateCall = true
                    pendingPrivate.await()
                } else {
                    searchOk(resultJson("e1", snippet = "Sensitive note text"))
                }
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        assertEquals("Sensitive note text", model.state.value.results.single().snippet)

        // Toggle private mode while response is still pending: cached snippets clear immediately.
        model.setPrivateMode(true)
        assertTrue(privateCall)
        assertTrue(model.state.value.privateMode)
        assertTrue(model.state.value.results.isEmpty())
        assertEquals(0, model.state.value.total)

        // Even if the backend returned a snippet, privateMode strips it before storing.
        pendingPrivate.complete(searchOk(resultJson("e1", snippet = "Should stay hidden")))
        assertNull(model.state.value.results.single().snippet)
    }

    @Test
    fun excludeKindsImmediatelyInvalidatesCachedResultsAndSendsFilter() {
        val pendingFiltered = CompletableDeferred<String>()
        val engine = FakeDiaryEngine { op, args ->
            if (op == "diary.search") {
                if (args["exclude_kinds"] != null) {
                    pendingFiltered.await()
                } else {
                    searchOk(resultJson("e1", kind = "note", snippet = "Private journal"))
                }
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        assertEquals(1, model.state.value.results.size)

        model.toggleExcludeKind("note")
        assertTrue(model.state.value.results.isEmpty())
        assertEquals(0, model.state.value.total)

        pendingFiltered.complete(searchOk())
        val lastArgs = engine.calls.last { it.first == "diary.search" }.second
        assertEquals(
            listOf("note"),
            (lastArgs["exclude_kinds"] as JsonArray).map { (it as JsonPrimitive).content },
        )
        assertTrue(model.state.value.results.isEmpty())
    }

    @Test
    fun dbIdChangeMarksStaleInstanceAndClearsResultsUntilReload() {
        val engine = FakeDiaryEngine(dbId = "db-1") { op, _ ->
            if (op == "diary.search") {
                searchOk(resultJson("e1", snippet = "Old DB snippet"))
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        assertEquals(1, model.state.value.results.size)

        engine.dbId = "db-restored"
        model.search()

        assertTrue(model.state.value.staleInstance)
        assertTrue(model.state.value.results.isEmpty())
        assertEquals(0, model.state.value.total)

        model.reloadAfterStale()
        assertFalse(model.state.value.staleInstance)
        assertEquals("db-restored", model.state.value.boundInstance)
        assertEquals(1, model.state.value.results.size)
    }

    @Test
    fun preservesQueryFiltersAndScrollAcrossNavigation() {
        val engine = FakeDiaryEngine { op, _ ->
            if (op == "diary.search") {
                searchOk(resultJson("e1", snippet = "Dal"), resultJson("e2", snippet = "Rice"))
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        model.setQuery("dal")
        model.setSort(DIARY_SEARCH_SORT_RECENTLY_CHANGED)
        model.setIncludeDrafts(true)
        model.setIncludePassive(true)
        model.setIncludeRetracted(true)
        model.setDayFilter(LocalDate.of(2026, 1, 5))
        model.updateScroll(index = 4, offset = 128)

        val state = model.state.value
        assertEquals("dal", state.query)
        assertEquals(DIARY_SEARCH_SORT_RECENTLY_CHANGED, state.sort)
        assertTrue(state.includeDrafts)
        assertTrue(state.includePassive)
        assertTrue(state.includeRetracted)
        assertEquals(LocalDate.of(2026, 1, 5), state.dayFilter)
        assertEquals(4, state.scrollIndex)
        assertEquals(128, state.scrollOffset)
    }

    @Test
    fun dayFilterSendsHalfOpenTrueAndRolloverHour() {
        val engine = FakeDiaryEngine(rolloverHour = 4) { op, _ ->
            if (op == "diary.search") searchOk() else Fixtures.error("unknown_op", op)
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        model.setDayFilter(LocalDate.of(2026, 1, 10))

        val lastArgs = engine.calls.last { it.first == "diary.search" }.second
        assertEquals(JsonPrimitive("2026-01-10"), lastArgs["day"])
        assertEquals(JsonPrimitive(4), lastArgs["rollover_hour"])
        assertEquals(JsonPrimitive(true), lastArgs["half_open"])
    }

    @Test
    fun errorStateIsShownCalmlyAndClearsResults() {
        val engine = FakeDiaryEngine { op, _ ->
            if (op == "diary.search") {
                Fixtures.error("internal", "storage busy")
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        assertTrue(model.state.value.results.isEmpty())
        assertEquals("Could not search diary: storage busy", model.state.value.error)
        assertFalse(model.state.value.loading)
    }

    private fun diarySearchCount(engine: FakeDiaryEngine): Int =
        engine.calls.count { it.first == "diary.search" }

    @Test
    fun firstShowingDoesNotRepeatTheInitialSearch() {
        val engine = FakeDiaryEngine { op, _ ->
            if (op == "diary.search") searchOk(resultJson("e1")) else Fixtures.error("unknown_op", op)
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        model.onShown()
        assertEquals(1, diarySearchCount(engine))
    }

    @Test
    fun returningShowsARenamedEntry() {
        var snippet = "Old name"
        val engine = FakeDiaryEngine { op, _ ->
            if (op == "diary.search") {
                searchOk(resultJson("e1", snippet = snippet))
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        assertEquals("Old name", model.state.value.results.single().snippet)

        model.onHidden()
        assertTrue(model.state.value.results.isEmpty())
        assertEquals(0, model.state.value.total)

        snippet = "New name"
        val before = diarySearchCount(engine)
        model.onShown()
        assertEquals(before + 1, diarySearchCount(engine))
        assertEquals("New name", model.state.value.results.single().snippet)
    }

    @Test
    fun returningDropsARetractedEntry() {
        var retracted = false
        val engine = FakeDiaryEngine { op, _ ->
            if (op == "diary.search") {
                if (retracted) searchOk() else searchOk(resultJson("e1"))
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        assertEquals(1, model.state.value.total)

        model.onHidden()
        retracted = true
        model.onShown()

        assertTrue(model.state.value.results.isEmpty())
        assertEquals(0, model.state.value.total)
        assertNull(model.state.value.error)
    }

    @Test
    fun returningKeepsSubmittedQueryFiltersAndScroll() {
        val engine = FakeDiaryEngine { op, _ ->
            if (op == "diary.search") {
                searchOk(resultJson("e1", snippet = "Dal"), resultJson("e2", snippet = "Rice"))
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        model.setQuery("dal")
        model.setSort(DIARY_SEARCH_SORT_RECENTLY_CHANGED)
        model.setIncludeDrafts(true)
        model.setDayFilter(LocalDate.of(2026, 1, 5))
        model.setExcludeKinds(setOf("note"))
        model.updateScroll(index = 4, offset = 128)

        // Typed but not submitted: must stay in the box and not be searched on return.
        model.setQuery("dal ri")
        model.onHidden()
        model.updateScroll(0, 0)
        model.onShown()

        val lastArgs = engine.calls.last { it.first == "diary.search" }.second
        assertEquals(JsonPrimitive("dal"), lastArgs["query"])
        assertEquals(JsonPrimitive(DIARY_SEARCH_SORT_RECENTLY_CHANGED), lastArgs["sort"])
        assertEquals(JsonPrimitive(true), lastArgs["include_drafts"])
        assertEquals(JsonPrimitive("2026-01-05"), lastArgs["day"])
        assertEquals(
            listOf("note"),
            (lastArgs["exclude_kinds"] as JsonArray).map { (it as JsonPrimitive).content },
        )

        val state = model.state.value
        assertEquals("dal ri", state.query)
        assertEquals("dal", state.submittedQuery)
        assertEquals(4, state.scrollIndex)
        assertEquals(128, state.scrollOffset)
        assertTrue(state.restoreScroll)

        model.onScrollRestored()
        assertFalse(model.state.value.restoreScroll)
    }

    @Test
    fun answerFromBeforeLeavingIsIgnored() {
        var slowNext = false
        var slow = CompletableDeferred<String>()
        var snippet = "Initial"
        val engine = FakeDiaryEngine { op, _ ->
            if (op == "diary.search") {
                if (slowNext) {
                    slowNext = false
                    slow.await()
                } else {
                    searchOk(resultJson("e1", snippet = snippet))
                }
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)

        // A search is waiting when the screen leaves; the return completes with fresh results.
        slowNext = true
        model.search()
        model.onHidden()
        snippet = "Fresh"
        model.onShown()
        assertEquals("Fresh", model.state.value.results.single().snippet)

        slow.complete(searchOk(resultJson("e1", snippet = "Stale")))
        assertEquals("Fresh", model.state.value.results.single().snippet)
        assertFalse(model.state.value.loading)

        // An old answer arriving while the screen is hidden leaves results empty.
        slowNext = true
        slow = CompletableDeferred()
        model.search()
        model.onHidden()
        slow.complete(searchOk(resultJson("e2", snippet = "Also stale")))
        assertTrue(model.state.value.results.isEmpty())
        assertEquals(0, model.state.value.total)
    }

    @Test
    fun returningInPrivateModeShowsNoSnippets() {
        val engine = FakeDiaryEngine { op, _ ->
            if (op == "diary.search") {
                searchOk(resultJson("e1", snippet = "Sensitive note text"))
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        model.setPrivateMode(true)

        model.onHidden()
        model.onShown()

        val lastArgs = engine.calls.last { it.first == "diary.search" }.second
        assertEquals(JsonPrimitive(true), lastArgs["private_mode"])
        assertNull(model.state.value.results.single().snippet)
    }

    @Test
    fun returningToARestoredDatabaseAsksBeforeRebinding() {
        val engine = FakeDiaryEngine(dbId = "db-1") { op, _ ->
            if (op == "diary.search") {
                searchOk(resultJson("e1", snippet = "Old DB snippet"))
            } else {
                Fixtures.error("unknown_op", op)
            }
        }
        val model = DiarySearchViewModel(engine, zone = zone)
        assertEquals("db-1", model.state.value.boundInstance)

        model.onHidden()
        engine.dbId = "db-restored"
        val before = diarySearchCount(engine)
        model.onShown()

        assertTrue(model.state.value.staleInstance)
        assertTrue(model.state.value.results.isEmpty())
        assertEquals("db-1", model.state.value.boundInstance)
        assertEquals(before, diarySearchCount(engine))

        model.reloadAfterStale()
        assertFalse(model.state.value.staleInstance)
        assertEquals("db-restored", model.state.value.boundInstance)
        assertEquals(1, model.state.value.results.size)
    }
}
