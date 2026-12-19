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
        assertEquals(draft, store.loadToday())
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
        assertEquals(mealA, store.loadForm(mealA.storageKey))
        assertEquals(mealB, store.loadForm(mealB.storageKey))
        store.clearForm(mealA.storageKey)
        assertNull(store.loadForm(mealA.storageKey))
        assertEquals(mealB, store.loadForm(mealB.storageKey))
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
}
