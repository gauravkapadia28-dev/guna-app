package app.guna.tracker.entry

import app.guna.tracker.engine.EngineFake
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DraftsViewModelTest {
    private val draft = Fixtures.entry(id = "d1", kind = "sleep", payload = "{}", source = "draft")
    private val mine = Fixtures.entry(id = "m1", kind = "sleep", payload = "{}")

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun engine() = EngineFake(
        mapOf(
            "kinds.list" to Fixtures.kinds,
            "store.drafts" to Fixtures.entries("entries", draft),
            "store.draft_duplicates" to Fixtures.ok("""{"duplicates":{"d1":[$mine]}}"""),
            "store.edit" to Fixtures.ok(draft),
            "store.confirm_draft" to Fixtures.ok(draft),
        ),
    )

    private fun model(engine: EngineFake) =
        DraftsViewModel(engine) { Instant.parse("2026-01-05T10:00:00Z") }.also { it.refresh() }

    @Test
    fun aDraftShowsItsPossibleDuplicate() {
        val row = model(engine()).state.value.rows.single()

        assertEquals("d1", row.entry.entryId)
        assertEquals(listOf("m1"), row.duplicates.map { it.entryId })
    }

    @Test
    fun confirmingUnchangedTimesDoesNotEdit() {
        val engine = engine()
        val model = model(engine)
        val entry = model.state.value.rows.single().entry

        model.confirm(entry, editText(entry, entry.occurred.start), editText(entry, entry.occurred.end))

        assertTrue(engine.calls.none { it.first == "store.edit" })
        assertTrue(engine.calls.any { it.first == "store.confirm_draft" })
    }

    @Test
    fun aChangedTimeIsSavedBeforeConfirming() {
        val engine = engine()
        val model = model(engine)
        val entry = model.state.value.rows.single().entry

        model.confirm(entry, "2026-01-02 07:00", "2026-01-02 09:00")

        val writes = engine.calls.map { it.first }.filter { it == "store.edit" || it == "store.confirm_draft" }
        assertEquals(listOf("store.edit", "store.confirm_draft"), writes)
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
    }
}
