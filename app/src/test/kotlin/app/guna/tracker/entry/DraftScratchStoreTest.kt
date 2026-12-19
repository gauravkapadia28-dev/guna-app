package app.guna.tracker.entry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlinx.serialization.json.JsonPrimitive

class DraftScratchStoreTest {
    @Test
    fun todayDraftRoundTripsAndEmptyClears() {
        val store = MemoryUnsavedDraftStore()
        assertNull(store.loadToday())
        val draft = TodayDraft(phase = 1, mood = -1, energy = 0, noteText = "Synthetic note")
        val decoded = decodeTodayDraft(encodeTodayDraft(draft))
        assertEquals(draft, decoded)
        store.saveToday(draft)
        assertEquals(draft, store.loadToday())
        store.saveToday(TodayDraft())
        assertNull(store.loadToday())
    }

    @Test
    fun formDraftRoundTripsIgnoresCorruptJsonAndClears() {
        val store = MemoryUnsavedDraftStore()
        val draft = FormDraft(
            kindId = "food",
            values = mapOf("portion" to JsonPrimitive("usual")),
            texts = mapOf("items" to "Dish 1"),
        )
        assertEquals(draft, decodeFormDraft(encodeFormDraft(draft)))
        assertNull(decodeFormDraft("not json {"))
        assertNull(decodeTodayDraft("not json {"))
        store.saveForm(draft)
        assertEquals(draft, store.loadForm("food"))
        store.clearForm("food")
        assertNull(store.loadForm("food"))
    }
}
