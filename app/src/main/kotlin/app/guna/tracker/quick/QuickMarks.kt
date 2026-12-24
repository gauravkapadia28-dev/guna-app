package app.guna.tracker.quick

import java.time.Instant
import java.util.UUID

/** At most this many unresolved marks made while the phone was locked. */
const val MAX_LOCKED_MARKS = 10

/** A kept time: only when and where the tap was. Nothing else is ever inferred. */
data class Mark(
    val id: String,
    val at: Instant,
    val zone: String,
    val whileLocked: Boolean,
    val trial: Boolean,
)

data class QuickState(
    val enabled: Boolean = false,
    val allowLocked: Boolean = false,
    /** He swiped the notification away; only he brings it back. */
    val paused: Boolean = false,
    val trial: Boolean = false,
    val marks: List<Mark> = emptyList(),
    /** Changes with every render; a button carrying an older one does nothing. */
    val token: String = "",
    val lastMarkId: String? = null,
)

sealed interface QuickAction {
    data object Enable : QuickAction
    data object Disable : QuickAction
    /** The notification was dismissed. */
    data object Pause : QuickAction
    data object ShowAgain : QuickAction
    /** A new render for opening the app: only the token changes. */
    data object Refresh : QuickAction
    data class SetAllowLocked(val allow: Boolean) : QuickAction
    data object StartTrial : QuickAction
    data object EndTrial : QuickAction
    data class MarkTapped(val token: String, val now: Instant, val zone: String, val locked: Boolean) : QuickAction
    data class Again(val token: String, val now: Instant, val zone: String, val locked: Boolean) : QuickAction
    data class UndoTapped(val token: String, val locked: Boolean) : QuickAction
    data class Resolve(val id: String) : QuickAction
    data class Discard(val id: String) : QuickAction
}

/** [Failed] comes only from the store, when nothing could be written. */
enum class QuickOutcome { Kept, Undone, Refused, Full, Stale, None, Failed }

data class QuickResult(val state: QuickState, val outcome: QuickOutcome)

private fun newUuid(): String = UUID.randomUUID().toString()

/** The whole behaviour of quick recording, with no Android in it. */
fun reduce(state: QuickState, action: QuickAction, newId: () -> String = ::newUuid): QuickResult {
    fun same(outcome: QuickOutcome = QuickOutcome.None) = QuickResult(state, outcome)
    fun rendered(next: QuickState, outcome: QuickOutcome = QuickOutcome.None) =
        QuickResult(next.copy(token = newId()), outcome)
    fun stale(token: String) = !state.enabled || state.paused || token != state.token

    fun mark(token: String, now: Instant, zone: String, locked: Boolean): QuickResult {
        if (stale(token)) return same(QuickOutcome.Stale)
        if (locked && !state.allowLocked) return same(QuickOutcome.Refused)
        if (locked && state.marks.count { it.whileLocked } >= MAX_LOCKED_MARKS) return same(QuickOutcome.Full)
        val mark = Mark(newId(), now, zone, locked, state.trial)
        return rendered(state.copy(marks = state.marks + mark, lastMarkId = mark.id), QuickOutcome.Kept)
    }

    fun remove(id: String): QuickState = state.copy(
        marks = state.marks.filterNot { it.id == id },
        lastMarkId = state.lastMarkId.takeIf { it != id },
    )

    return when (action) {
        QuickAction.Enable -> rendered(state.copy(enabled = true, paused = false))
        QuickAction.Disable -> rendered(state.copy(enabled = false, paused = false))
        QuickAction.Pause -> if (state.enabled) rendered(state.copy(paused = true)) else same()
        QuickAction.ShowAgain -> if (state.enabled) rendered(state.copy(paused = false)) else same()
        QuickAction.Refresh -> if (state.enabled && !state.paused) rendered(state) else same()
        is QuickAction.SetAllowLocked -> rendered(state.copy(allowLocked = action.allow))
        QuickAction.StartTrial -> rendered(state.copy(trial = true))
        QuickAction.EndTrial -> {
            val kept = state.marks.filterNot { it.trial }
            rendered(
                state.copy(
                    trial = false,
                    marks = kept,
                    lastMarkId = state.lastMarkId.takeIf { last -> kept.any { it.id == last } },
                ),
            )
        }
        is QuickAction.MarkTapped -> mark(action.token, action.now, action.zone, action.locked)
        is QuickAction.Again -> mark(action.token, action.now, action.zone, action.locked)
        is QuickAction.UndoTapped -> {
            val last = state.marks.firstOrNull { it.id == state.lastMarkId }
            when {
                stale(action.token) -> same(QuickOutcome.Stale)
                last == null -> same()
                action.locked && (!state.allowLocked || !last.whileLocked) -> same(QuickOutcome.Refused)
                else -> rendered(remove(last.id), QuickOutcome.Undone)
            }
        }
        is QuickAction.Resolve -> QuickResult(remove(action.id), QuickOutcome.None)
        is QuickAction.Discard -> QuickResult(remove(action.id), QuickOutcome.None)
    }
}
