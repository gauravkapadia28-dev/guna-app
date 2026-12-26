package app.guna.tracker.quick

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickMarkStoreTest {
    private val prefs = FakePrefs()
    private val now = Instant.parse("2030-01-02T03:04:05.678Z")

    private fun enabled() = QuickMarkStore(prefs).also { it.apply(QuickAction.Enable) }

    private fun QuickMarkStore.tap() = apply(QuickAction.MarkTapped(state.value.token, now, "UTC", false))

    @Test
    fun whatIsCommittedComesBack() {
        val store = enabled()
        assertEquals(QuickOutcome.Kept, store.tap().outcome)
        assertEquals(store.state.value, QuickMarkStore(prefs).state.value)
    }

    @Test
    fun twoHoldersDoNotLoseUpdates() {
        val receiver = enabled()
        val screen = QuickMarkStore(prefs)
        receiver.tap()
        screen.apply(QuickAction.SetAllowLocked(true))
        assertEquals(1, screen.state.value.marks.size)
        assertTrue(screen.state.value.allowLocked)
    }

    @Test
    fun aFailedCommitIsReportedAndChangesNothing() {
        val store = enabled()
        val before = store.state.value
        prefs.failCommits = true
        assertEquals(QuickOutcome.Failed, store.tap().outcome)
        assertEquals(before, store.state.value)
        prefs.failCommits = false
        assertEquals(before, QuickMarkStore(prefs).state.value)
    }

    @Test
    fun unreadableContentIsSetAsideAndTheFeatureIsOff() {
        for (raw in listOf<Any>("{not json", """{"enabled":true}""", 7)) {
            prefs.values.clear()
            prefs.values[QUICK_STATE_KEY] = raw
            val store = QuickMarkStore(prefs)
            assertFalse(store.state.value.enabled)
            val aside = prefs.values.filterKeys { it.startsWith(QUICK_CORRUPT_PREFIX) }
            assertEquals(listOf(raw.toString()), aside.values.toList())
        }
    }
}
