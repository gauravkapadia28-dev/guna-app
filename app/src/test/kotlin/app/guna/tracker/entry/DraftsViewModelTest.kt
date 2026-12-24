package app.guna.tracker.entry

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import java.time.Instant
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DraftsViewModelTest {
    private val draft = Fixtures.entry(
        id = "d1",
        version = 1,
        kind = "sleep",
        payload = "{}",
        start = "2026-01-02T07:00:00.000000Z",
        end = "2026-01-02T08:10:00.000000Z",
        source = "draft",
        confirmed = false,
    )
    private val mine = Fixtures.entry(id = "m1", version = 3, kind = "sleep", payload = "{}")

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun engine(overrides: Map<String, String> = emptyMap()) = EngineFake(
        mapOf(
            "kinds.list" to Fixtures.kinds,
            "store.drafts" to Fixtures.entries("entries", draft),
            "store.draft_duplicates" to Fixtures.ok("""{"duplicates":{"d1":[$mine]}}"""),
            "store.edit" to Fixtures.ok(draft),
            "store.confirm_draft" to Fixtures.ok(draft),
            "store.retract" to Fixtures.ok(draft),
            "store.merge_draft" to Fixtures.ok(mine),
        ) + overrides,
    )

    private fun model(engine: EngineFake) =
        DraftsViewModel(engine) { Instant.parse("2026-01-05T10:00:00Z") }.also { it.refresh() }

    @Test
    fun aDraftShowsItsPossibleDuplicate() {
        val row = model(engine()).state.value.rows.single()

        assertEquals("d1", row.entry.entryId)
        assertEquals(listOf("m1"), row.duplicates.map { it.entryId })
        assertEquals(listOf(3), row.duplicates.map { it.version })
    }

    @Test
    fun confirmingUnchangedTimesDoesNotEdit() {
        val engine = engine()
        val model = model(engine)
        val entry = model.state.value.rows.single().entry

        model.confirm(entry, editText(entry, entry.occurred.start), editText(entry, entry.occurred.end))

        assertTrue(engine.calls.none { it.first == "store.edit" })
        val confirm = engine.calls.single { it.first == "store.confirm_draft" }.second
        assertEquals(1, confirm["expected_version"]?.jsonPrimitive?.int)
        assertNull(confirm["occurred"])
    }

    @Test
    fun aChangedTimeIsConfirmedInOneAtomicVersionGuardedCall() {
        val engine = engine()
        val model = model(engine)
        val entry = model.state.value.rows.single().entry

        model.confirm(entry, "2026-01-02 07:15", "2026-01-02 09:00")

        val writes = engine.calls.map { it.first }.filter { it == "store.edit" || it == "store.confirm_draft" }
        assertEquals(listOf("store.confirm_draft"), writes)
        val confirm = engine.calls.single { it.first == "store.confirm_draft" }.second
        assertEquals("d1", confirm["entry_id"]?.jsonPrimitive?.content)
        assertEquals(1, confirm["expected_version"]?.jsonPrimitive?.int)
        val occurred = confirm["occurred"] as JsonObject
        assertEquals("2026-01-02T07:15:00Z", occurred["start"]?.jsonPrimitive?.content)
        assertEquals("2026-01-02T09:00:00Z", occurred["end"]?.jsonPrimitive?.content)
        assertEquals("exact", occurred["precision"]?.jsonPrimitive?.content)
        assertEquals("UTC", occurred["tz"]?.jsonPrimitive?.content)
    }

    @Test
    fun saveDraftChangesCallsOnlyStoreEditWithExpectedVersionAndNeverConfirms() {
        val engine = engine()
        val model = model(engine)
        val entry = model.state.value.rows.single().entry

        model.saveDraftChanges(entry, "2026-01-02 07:15", "2026-01-02 09:00")

        val writes = engine.calls.map { it.first }.filter { it == "store.edit" || it == "store.confirm_draft" }
        assertEquals(listOf("store.edit"), writes)
        val edit = engine.calls.single { it.first == "store.edit" }.second
        assertEquals("d1", edit["entry_id"]?.jsonPrimitive?.content)
        assertEquals(1, edit["expected_version"]?.jsonPrimitive?.int)
        val changes = edit["changes"] as JsonObject
        val occurred = changes["occurred"] as JsonObject
        assertEquals("2026-01-02T07:15:00Z", occurred["start"]?.jsonPrimitive?.content)
        assertEquals("2026-01-02T09:00:00Z", occurred["end"]?.jsonPrimitive?.content)
        assertEquals("exact", occurred["precision"]?.jsonPrimitive?.content)
        assertEquals("UTC", occurred["tz"]?.jsonPrimitive?.content)
        assertTrue(engine.calls.none { it.first == "store.confirm_draft" })
    }

    @Test
    fun dismissPassesExpectedVersionToRetract() {
        val engine = engine()
        val model = model(engine)

        model.dismiss("d1", expectedVersion = 2)

        val retract = engine.calls.single { it.first == "store.retract" }.second
        assertEquals("d1", retract["entry_id"]?.jsonPrimitive?.content)
        assertEquals(2, retract["expected_version"]?.jsonPrimitive?.int)
    }

    @Test
    fun mergePassesExpectedVersionsAndPreservesDraftOnConflict() {
        val conflictEngine = engine(
            mapOf("store.merge_draft" to Fixtures.error("conflict", "entry d1 is at version 2, expected 1")),
        )
        val model = model(conflictEngine)
        val genBefore = model.state.value.reviewGeneration

        model.merge("d1", "m1", expectedDraftVersion = 1, expectedEntryVersion = 3)

        val mergeArgs = conflictEngine.calls.single { it.first == "store.merge_draft" }.second
        assertEquals("d1", mergeArgs["draft_id"]?.jsonPrimitive?.content)
        assertEquals("m1", mergeArgs["entry_id"]?.jsonPrimitive?.content)
        assertEquals(1, mergeArgs["expected_draft_version"]?.jsonPrimitive?.int)
        assertEquals(3, mergeArgs["expected_entry_version"]?.jsonPrimitive?.int)
        assertEquals("d1", model.state.value.conflictEntryId)
        assertEquals(genBefore, model.state.value.reviewGeneration)
        assertEquals(1, model.state.value.rows.single().entry.version)
        assertTrue(model.state.value.error?.contains("changed") == true)
    }

    @Test
    fun conflictOnConfirmKeepsDisplayedDraftAndReviewGenerationUntilExplicitReload() {
        val v2 = Fixtures.entry(
            id = "d1",
            version = 2,
            kind = "sleep",
            payload = "{}",
            start = "2026-01-02T07:05:00.000000Z",
            end = "2026-01-02T08:15:00.000000Z",
            source = "draft",
            confirmed = false,
        )
        var currentDraft = draft
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val dynamicEngine = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                val body = when (op) {
                    "kinds.list" -> Fixtures.kinds
                    "store.drafts" -> Fixtures.entries("entries", currentDraft)
                    "store.draft_duplicates" -> Fixtures.ok("""{"duplicates":{"d1":[$mine]}}""")
                    "store.confirm_draft" -> Fixtures.error("conflict", "entry d1 is at version 2, expected 1")
                    else -> error("unexpected op $op")
                }
                return parseResponse(body)
            }
        }
        val model = DraftsViewModel(dynamicEngine) { Instant.parse("2026-01-05T10:00:00Z") }.also { it.refresh() }
        val entry = model.state.value.rows.single().entry
        val genBefore = model.state.value.reviewGeneration

        // Simulate concurrent update on engine before user submits.
        currentDraft = v2
        model.confirm(entry, "2026-01-02 07:15", "2026-01-02 08:30")

        assertEquals("d1", model.state.value.conflictEntryId)
        assertEquals(genBefore, model.state.value.reviewGeneration)
        assertEquals(1, model.state.value.rows.single().entry.version)
        assertNotNull(model.state.value.error)
        assertTrue(calls.none { it.first == "store.edit" })

        // Explicit "Review updated record" reloads v2 and advances reviewGeneration.
        model.reviewUpdatedRecord()
        assertEquals(2, model.state.value.rows.single().entry.version)
        assertEquals(genBefore + 1, model.state.value.reviewGeneration)
        assertNull(model.state.value.conflictEntryId)
    }

    @Test
    fun shorteningSleepExcludingWakeBoutIsBlockedWithoutCallingEngine() {
        val sleepWithBout = Fixtures.entry(
            id = "s1",
            version = 1,
            kind = "sleep",
            start = "2026-03-07T22:30:00.000000Z",
            end = "2026-03-08T07:30:00.000000Z",
            source = "draft",
            confirmed = false,
            payload = """{"wake_bouts":[{"start":"2026-03-08T06:50:00Z","end":"2026-03-08T07:00:00Z","from":"health_connect"}]}""",
        )
        val engine = engine(mapOf("store.drafts" to Fixtures.entries("entries", sleepWithBout)))
        val model = DraftsViewModel(engine) { Instant.parse("2026-03-08T10:00:00Z") }.also { it.refresh() }
        val entry = model.state.value.rows.single().entry

        model.saveDraftChanges(entry, "2026-03-07 23:15", "2026-03-08 06:45")
        model.confirm(entry, "2026-03-07 23:15", "2026-03-08 06:45")

        assertTrue(engine.calls.none { it.first == "store.edit" || it.first == "store.confirm_draft" })
        assertTrue(model.state.value.error?.contains("06:50") == true)
        assertTrue(model.state.value.error?.contains("07:00") == true)
    }

    @Test
    fun anEndBeforeTheStartIsRefused() {
        val engine = engine()
        val model = model(engine)

        model.confirm(model.state.value.rows.single().entry, "2026-01-02 09:00", "2026-01-02 07:00")

        assertTrue(engine.calls.none { it.first == "store.confirm_draft" })
        assertTrue(model.state.value.error != null)
    }

    @Test
    fun anIncompleteExerciseDraftAsksForEffortOnceBeforeConfirming() {
        val exercise = Fixtures.entry(
            id = "e1", kind = "exercise", payload = """{"type":"walk"}""",
            source = "draft", confirmed = false, draftIncomplete = true,
        )
        val engine = EngineFake(
            mapOf(
                "kinds.list" to Fixtures.kinds,
                "store.drafts" to Fixtures.entries("entries", exercise),
                "store.draft_duplicates" to Fixtures.ok("""{"duplicates":{}}"""),
                "store.confirm_draft" to Fixtures.ok(
                    Fixtures.entry(id = "e1", kind = "exercise", version = 2),
                ),
            ),
        )
        val model = DraftsViewModel(engine) { Instant.parse("2026-01-05T10:00:00Z") }.also { it.refresh() }
        val entry = model.state.value.rows.single().entry
        assertTrue(entry.draftIncomplete)

        model.confirm(entry)
        assertTrue(engine.calls.none { it.first == "store.confirm_draft" })
        assertEquals("Choose the effort before confirming.", model.state.value.error)

        model.confirm(entry, effort = "light")
        val confirm = engine.calls.first { it.first == "store.confirm_draft" }.second
        assertEquals("""{"type":"walk","intensity":"light"}""", confirm["payload"].toString())
        assertEquals(1, confirm["expected_version"]?.jsonPrimitive?.int)
    }

    @Test
    fun aLegacyPlaceholderDraftIsConfirmedWithTheChosenEffortNotThePlaceholder() {
        val legacy = Fixtures.entry(
            id = "e2", kind = "exercise", payload = """{"type":"walk","intensity":"moderate"}""",
            source = "draft", confirmed = false, draftIncomplete = true,
        )
        val engine = EngineFake(
            mapOf(
                "kinds.list" to Fixtures.kinds,
                "store.drafts" to Fixtures.entries("entries", legacy),
                "store.draft_duplicates" to Fixtures.ok("""{"duplicates":{}}"""),
                "store.confirm_draft" to Fixtures.ok(Fixtures.entry(id = "e2", kind = "exercise", version = 2)),
            ),
        )
        val model = DraftsViewModel(engine) { Instant.parse("2026-01-05T10:00:00Z") }.also { it.refresh() }
        model.confirm(model.state.value.rows.single().entry, effort = "vigorous")
        val confirm = engine.calls.first { it.first == "store.confirm_draft" }.second
        assertEquals("""{"type":"walk","intensity":"vigorous"}""", confirm["payload"].toString())
        assertEquals(1, confirm["expected_version"]?.jsonPrimitive?.int)
    }
}
