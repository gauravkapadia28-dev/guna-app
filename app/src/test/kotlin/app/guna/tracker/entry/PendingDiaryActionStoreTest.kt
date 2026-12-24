package app.guna.tracker.entry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingDiaryActionStoreTest {
    @Test
    fun encodeAndDecodeRoundTripAllFields() {
        val action = PendingDiaryAction(
            actionKey = "ate_now",
            instance = "db-123",
            actionId = "act-abc",
            intent = "ate",
            entryId = "meal-9",
            expectedVersion = 3,
            occurredStart = "2026-01-05T19:00:00Z",
            occurredEnd = "2026-01-05T19:00:00Z",
            precision = "exact",
            tz = "America/New_York",
            payloadJson = """{"items":["Rice"],"portion":"usual"}""",
            clearVariations = true,
            backfilled = true,
        )
        val encoded = encodePendingDiaryAction(action)
        assertEquals(action, decodePendingDiaryAction(encoded))
    }

    @Test
    fun encodeAndDecodeRoundTripMinimalFields() {
        val action = PendingDiaryAction(
            actionKey = "undo_meal",
            instance = "db-1",
            actionId = "act-1",
            intent = "retract_meal",
        )
        assertEquals(action, decodePendingDiaryAction(encodePendingDiaryAction(action)))
    }

    @Test
    fun decodeRejectsBlankInvalidAndIncompleteJson() {
        assertNull(decodePendingDiaryAction(null))
        assertNull(decodePendingDiaryAction(""))
        assertNull(decodePendingDiaryAction("not json"))
        assertNull(decodePendingDiaryAction("""{"action_key":"ate_now","instance":"db-1"}"""))
    }

    @Test
    fun memoryStoreSupportsSaveLoadAllAndCompareClear() {
        val store = MemoryPendingDiaryActionStore()
        val ate = PendingDiaryAction(
            actionKey = "ate_now",
            instance = "db-1",
            actionId = "act-ate",
            intent = "ate",
        )
        val undo = PendingDiaryAction(
            actionKey = "undo_meal",
            instance = "db-1",
            actionId = "act-undo",
            intent = "retract_meal",
        )
        store.save(ate)
        store.save(undo)
        assertEquals(ate, store.load("ate_now"))
        assertEquals(listOf(ate, undo), store.loadAll())

        // Wrong actionId must not clear the current record.
        store.clear("ate_now", actionId = "act-stale")
        assertEquals(ate, store.load("ate_now"))

        // Matching actionId clears only that key.
        store.clear("ate_now", actionId = "act-ate")
        assertNull(store.load("ate_now"))
        assertEquals(undo, store.load("undo_meal"))

        // Null actionId clears unconditionally.
        store.clear("undo_meal")
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun newDiaryActionIdProducesUniquePrefixedIds() {
        val a = newDiaryActionId()
        val b = newDiaryActionId()
        assertTrue(a.startsWith("act-"))
        assertTrue(b.startsWith("act-"))
        assertNotEquals(a, b)
    }

    @Test
    fun memoryStoreReturnsFalseAndDoesNotPersistWhenFailSavesIsTrue() {
        val store = MemoryPendingDiaryActionStore(failSaves = true)
        val action = PendingDiaryAction(
            actionKey = "recap_row_0",
            instance = "db-1",
            actionId = "act-fail",
            intent = "ate",
            payloadJson = """{"items":["Dal"],"portion":"small"}""",
            backfilled = true,
        )
        assertFalse(store.save(action))
        assertNull(store.load("recap_row_0"))
        assertTrue(store.loadAll().isEmpty())
    }
}
