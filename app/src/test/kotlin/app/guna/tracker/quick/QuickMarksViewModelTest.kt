package app.guna.tracker.quick

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickMarksViewModelTest {
    private val prefs = FakePrefs()
    private val store = QuickMarkStore(prefs)
    private val notifier = FakeNotifier()
    private val model = QuickMarksViewModel(store, notifier)

    @Test
    fun turningOnShowsAndTurningOffCancels() {
        model.enable()
        assertTrue(model.state.value.enabled)
        assertEquals(model.state.value.token, notifier.shown.last().token)
        model.disable()
        assertFalse(model.state.value.enabled)
        assertEquals(1, notifier.cancelled)
    }

    @Test
    fun staysOffWhenAndroidWontShowIt() {
        notifier.allowed = false
        model.enable()
        assertFalse(model.state.value.enabled)
        assertTrue(model.blocked.value)
        assertTrue(notifier.shown.isEmpty())
    }

    @Test
    fun repostsOnlyWhenOnAndNotDismissed() {
        repostQuickNotification(store, notifier)
        assertTrue(notifier.shown.isEmpty())
        model.enable()
        store.apply(QuickAction.Pause)
        repostQuickNotification(store, notifier)
        assertEquals(1, notifier.shown.size)
        model.showAgain()
        repostQuickNotification(store, notifier)
        assertEquals(3, notifier.shown.size)
    }

    @Test
    fun aFailedWriteSaysSo() {
        prefs.failCommits = true
        model.enable()
        assertFalse(model.state.value.enabled)
        assertEquals(QUICK_NOT_SAVED, model.message.value)
        assertTrue(notifier.shown.isEmpty())
        prefs.failCommits = false
        model.enable()
        assertNull(model.message.value)
    }

    @Test
    fun discardRemovesTheMark() {
        model.enable()
        store.apply(QuickAction.MarkTapped(store.state.value.token, Instant.EPOCH, "UTC", false))
        model.discard(model.state.value.marks.single().id)
        assertTrue(model.state.value.marks.isEmpty())
    }
}
