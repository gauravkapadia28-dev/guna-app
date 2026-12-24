package app.guna.tracker.quick

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickMarksTest {
    private val now = Instant.parse("2030-01-02T03:04:05Z")
    private var ids = 0
    private fun run(state: QuickState, action: QuickAction) = reduce(state, action) { "id${ids++}" }
    private fun QuickState.then(action: QuickAction) = run(this, action).state
    private fun on() = QuickState().then(QuickAction.Enable)

    private fun tap(state: QuickState, locked: Boolean = false, token: String = state.token) =
        run(state, QuickAction.MarkTapped(token, now, "UTC", locked))

    private fun undo(state: QuickState, locked: Boolean = false, token: String = state.token) =
        run(state, QuickAction.UndoTapped(token, locked))

    @Test
    fun startsOffAndIgnoresTaps() {
        val off = QuickState()
        assertFalse(off.enabled || off.allowLocked || off.paused || off.trial)
        assertEquals(QuickOutcome.Stale, tap(off).outcome)
        assertEquals(off, tap(off).state)
    }

    @Test
    fun aMarkKeepsOnlyTimeZoneAndLock() {
        val result = tap(on())
        assertEquals(QuickOutcome.Kept, result.outcome)
        val mark = result.state.marks.single()
        assertEquals(Mark(mark.id, now, "UTC", whileLocked = false, trial = false), mark)
        assertEquals(mark.id, result.state.lastMarkId)
    }

    @Test
    fun aTapActsOnce() {
        val before = on()
        val after = tap(before).state
        assertNotEquals(before.token, after.token)
        val second = tap(after, token = before.token)
        assertEquals(QuickOutcome.Stale, second.outcome)
        assertEquals(after, second.state)
        assertEquals(QuickOutcome.Stale, undo(after, token = before.token).outcome)
    }

    @Test
    fun markAgainMakesAFreshMark() {
        val first = tap(on()).state
        val result = run(first, QuickAction.Again(first.token, now.plusSeconds(1), "UTC", false))
        assertEquals(QuickOutcome.Kept, result.outcome)
        assertEquals(2, result.state.marks.size)
        assertEquals(result.state.marks.last().id, result.state.lastMarkId)
    }

    @Test
    fun lockedTapsNeedPermission() {
        val on = on()
        val refused = tap(on, locked = true)
        assertEquals(QuickOutcome.Refused, refused.outcome)
        assertEquals(on, refused.state)
        val allowed = on.then(QuickAction.SetAllowLocked(true))
        assertTrue(tap(allowed, locked = true).state.marks.single().whileLocked)
    }

    @Test
    fun atMostTenLockedMarks() {
        var state = on().then(QuickAction.SetAllowLocked(true))
        repeat(MAX_LOCKED_MARKS) { state = tap(state, locked = true).state }
        val full = tap(state, locked = true)
        assertEquals(QuickOutcome.Full, full.outcome)
        assertEquals(state, full.state)
        assertEquals(QuickOutcome.Kept, tap(state, locked = false).outcome)
    }

    @Test
    fun undoRemovesOnlyTheExactLastMark() {
        val two = tap(tap(on()).state).state
        val result = undo(two)
        assertEquals(QuickOutcome.Undone, result.outcome)
        assertEquals(listOf(two.marks.first()), result.state.marks)
        assertNull(result.state.lastMarkId)
        val again = undo(result.state)
        assertEquals(QuickOutcome.None, again.outcome)
        assertEquals(result.state, again.state)
    }

    @Test
    fun undoWhileLockedOnlyRemovesALockedMark() {
        val allowed = on().then(QuickAction.SetAllowLocked(true))
        val unlocked = tap(allowed).state
        assertEquals(QuickOutcome.Refused, undo(unlocked, locked = true).outcome)
        assertEquals(unlocked, undo(unlocked, locked = true).state)
        val locked = tap(allowed, locked = true).state
        assertEquals(QuickOutcome.Undone, undo(locked, locked = true).outcome)
        val revoked = locked.then(QuickAction.SetAllowLocked(false))
        assertEquals(QuickOutcome.Refused, undo(revoked, locked = true).outcome)
    }

    @Test
    fun resolveAndDiscardRemoveOneMarkAndForgetIt() {
        val one = tap(on()).state
        val id = one.marks.single().id
        for (action in listOf(QuickAction.Resolve(id), QuickAction.Discard(id))) {
            val after = one.then(action)
            assertTrue(after.marks.isEmpty())
            assertNull(after.lastMarkId)
        }
        assertEquals(one, one.then(QuickAction.Resolve("other")))
    }

    @Test
    fun disableAndDismissKeepMarksAndVoidButtons() {
        val one = tap(on()).state
        for (action in listOf(QuickAction.Disable, QuickAction.Pause)) {
            val after = one.then(action)
            assertEquals(one.marks, after.marks)
            assertNotEquals(one.token, after.token)
            assertEquals(QuickOutcome.Stale, tap(after).outcome)
        }
        val back = one.then(QuickAction.Pause).then(QuickAction.ShowAgain)
        assertFalse(back.paused)
        assertEquals(QuickOutcome.Kept, tap(back).outcome)
    }

    @Test
    fun settingsAndRefreshRotateTheToken() {
        val on = on()
        for (action in listOf(QuickAction.SetAllowLocked(true), QuickAction.StartTrial, QuickAction.Refresh)) {
            assertNotEquals(on.token, on.then(action).token)
        }
        val off = QuickState()
        for (action in listOf(QuickAction.Refresh, QuickAction.Pause, QuickAction.ShowAgain)) {
            assertEquals(off, off.then(action))
        }
    }

    @Test
    fun endingTheTrialDeletesOnlyTestMarks() {
        val real = tap(on()).state
        val trial = tap(real.then(QuickAction.StartTrial)).state
        assertEquals(listOf(false, true), trial.marks.map { it.trial })
        val after = trial.then(QuickAction.EndTrial)
        assertEquals(real.marks, after.marks)
        assertFalse(after.trial)
        assertNull(after.lastMarkId)
    }

    @Test
    fun theReceiverMapsOnlyItsOwnBroadcasts() {
        assertEquals(QuickAction.Pause, quickAction(ACTION_DISMISSED, null, now, "UTC", true))
        assertNull(quickAction(ACTION_MARK, null, now, "UTC", false))
        assertNull(quickAction("other", "t", now, "UTC", false))
        assertEquals(
            QuickAction.MarkTapped("t", now, "UTC", true),
            quickAction(ACTION_MARK, "t", now, "UTC", true),
        )
        assertEquals(QuickAction.UndoTapped("t", false), quickAction(ACTION_UNDO, "t", now, "UTC", false))
        assertEquals(QuickAction.Again("t", now, "UTC", false), quickAction(ACTION_AGAIN, "t", now, "UTC", false))
    }
}
