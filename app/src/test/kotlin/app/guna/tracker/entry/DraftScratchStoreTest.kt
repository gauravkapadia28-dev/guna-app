package app.guna.tracker.entry

import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DraftScratchStoreTest {
    @Test
    fun todayDraftRoundTripsBoundsChecksAndEmptyClears() {
        val store = PrefsUnsavedDraftStore(RuntimeEnvironment.getApplication())
        store.clearToday()
        assertNull(store.loadToday())
        val draft = TodayDraft(
            logicalDay = "2026-12-18",
            morningQuality = 4,
            phase = 1,
            mood = -1,
            energy = 0,
            noteText = "Synthetic note",
        )
        assertEquals(draft, decodeTodayDraft(encodeTodayDraft(draft)))
        // Out-of-bounds ints decode to null instead of corrupting UI scales (B1-1).
        val outOfRange = decodeTodayDraft("""{"phase":99,"mood":-9,"morning_quality":6,"note_text":"kept"}""")
        assertNull(outOfRange?.phase)
        assertNull(outOfRange?.mood)
        assertNull(outOfRange?.morningQuality)
        assertEquals("kept", outOfRange?.noteText)

        store.saveToday(draft)
        assertEquals(draft.copy(revision = 1L), store.loadToday())
        store.saveToday(TodayDraft())
        assertNull(store.loadToday())
    }

    @Test
    fun formDraftSeparatesTargetsPreservesWhenAndIgnoresCorruptJson() {
        val store = PrefsUnsavedDraftStore(RuntimeEnvironment.getApplication())
        val mealA = FormDraft(
            kindId = "food_after",
            values = mapOf("meal" to JsonPrimitive("m1")),
            texts = emptyMap(),
            date = "2026-12-18",
            presetKey = "meal:m1",
            whenEncoded = encodeWhenChoice(
                WhenChoice.Interval(LocalDate.of(2026, 12, 18), LocalTime.of(12, 15), LocalTime.of(13, 0), true),
            ),
            logicalDay = "2026-12-18",
        )
        val mealB = mealA.copy(
            values = mapOf("meal" to JsonPrimitive("m2")),
            presetKey = "meal:m2",
        )
        assertNotEquals(mealA.storageKey, mealB.storageKey)
        assertEquals(mealA, decodeFormDraft(encodeFormDraft(mealA)))
        assertEquals(
            WhenChoice.Interval(LocalDate.of(2026, 12, 18), LocalTime.of(12, 15), LocalTime.of(13, 0), true),
            decodeWhenChoice(mealA.whenEncoded),
        )
        assertNull(decodeFormDraft("not json {"))
        assertNull(decodeTodayDraft("not json {"))
        store.saveForm(mealA)
        store.saveForm(mealB)
        assertEquals(mealA.copy(revision = 1L), store.loadForm(mealA.storageKey))
        assertEquals(mealB.copy(revision = 1L), store.loadForm(mealB.storageKey))
        store.clearForm(mealA.storageKey)
        assertNull(store.loadForm(mealA.storageKey))
        assertEquals(mealB.copy(revision = 1L), store.loadForm(mealB.storageKey))
    }

    @Test
    fun everyWhenChoicePreservesDateAndPrecisionThroughDraftEncoding() {
        val choices = listOf(
            WhenChoice.Now,
            WhenChoice.Exact(LocalDate.of(2026, 12, 18).atTime(12, 5)),
            WhenChoice.Around(LocalDate.of(2026, 12, 18).atTime(23, 50)),
            WhenChoice.Part(LocalDate.of(2026, 12, 18), DayPart.EVENING),
            WhenChoice.Interval(LocalDate.of(2026, 12, 19), LocalTime.of(23, 0), LocalTime.of(7, 0), false),
            WhenChoice.Interval(LocalDate.of(2026, 12, 19)),
            WhenChoice.DayRange(LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 19), DayPart.MIDDAY, null),
            WhenChoice.Span(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 5)),
        )
        choices.forEach { choice ->
            assertEquals(choice, decodeWhenChoice(encodeWhenChoice(choice)))
        }
        assertNull(decodeWhenChoice(encodeWhenChoice(WhenChoice.Unchanged)))
        assertNull(decodeWhenChoice("unknown:whatever"))
    }

    @Test
    fun multipleDraftsKeepSeparateIdentitiesAndCompareAndClearHonoursRevision() {
        val store = PrefsUnsavedDraftStore(RuntimeEnvironment.getApplication())
        store.clearToday()
        store.clearForm("food")

        val a = store.saveTodayDraft(TodayDraft(draftId = "today-a", logicalDay = "2026-12-18", noteText = "Old note"))
        val b = store.saveTodayDraft(TodayDraft(draftId = "today-b", logicalDay = "2026-12-19", phase = 1))
        assertEquals(1L, a.revision)
        assertEquals(1L, b.revision)

        // Fresh PrefsUnsavedDraftStore instance simulates restart.
        val reopened = PrefsUnsavedDraftStore(RuntimeEnvironment.getApplication())
        assertEquals(listOf("today-a", "today-b"), reopened.loadTodayDrafts().map { it.draftId })

        // Saving/updating B and clearing B leaves A untouched.
        val b2 = reopened.saveTodayDraft(b.copy(phase = 2))
        assertEquals(2L, b2.revision)
        // Stale revision clear is refused.
        assertEquals(false, reopened.clearTodayDraft("today-b", expectedRevision = 1L))
        assertEquals(2, reopened.loadTodayDrafts().size)
        // Current revision clear removes only B.
        assertEquals(true, reopened.clearTodayDraft("today-b", expectedRevision = 2L))
        assertEquals(listOf("today-a"), reopened.loadTodayDrafts().map { it.draftId })

        // Legacy single-object JSON in SharedPreferences migrates gracefully as a recoverable draft.
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences(PrefsUnsavedDraftStore.PREFS_NAME, android.content.Context.MODE_PRIVATE)
        prefs.edit().putString("form:food", """{"kind_id":"food","values":{},"texts":{"items":"Legacy Dal"}}""").commit()
        val loaded = reopened.loadFormDrafts("food")
        assertEquals(1, loaded.size)
        assertEquals("Legacy Dal", loaded.single().texts["items"])
        assertEquals(1L, loaded.single().revision)

        // New meal draft B saved and cleared does not erase legacy meal A.
        val mealB = reopened.saveFormDraft(FormDraft("food", emptyMap(), mapOf("items" to "Rice"), draftId = "meal-b"))
        assertEquals(2, reopened.loadFormDrafts("food").size)
        assertEquals(true, reopened.clearFormDraft("food", "meal-b", expectedRevision = mealB.revision))
        assertEquals(listOf("Legacy Dal"), reopened.loadFormDrafts("food").map { it.texts["items"] })
    }
}
