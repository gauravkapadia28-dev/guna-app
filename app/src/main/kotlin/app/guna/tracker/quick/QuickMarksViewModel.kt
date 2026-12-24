package app.guna.tracker.quick

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val QUICK_NOT_SAVED = "That wasn't saved. Try again."

/** For the settings section and the kept-times list. */
class QuickMarksViewModel(
    private val store: QuickMarkStore,
    private val notifier: QuickNotifier,
) : ViewModel() {
    val state: StateFlow<QuickState> = store.state

    private val mutableBlocked = MutableStateFlow(false)
    /** Android won't show the notification: permission or settings. */
    val blocked: StateFlow<Boolean> = mutableBlocked.asStateFlow()

    private val mutableMessage = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = mutableMessage.asStateFlow()

    /** Checks again, as after a visit to Android's settings. */
    fun checkBlocked() {
        if (state.value.enabled) mutableBlocked.value = !notifier.canPost()
    }

    /** Call once any permission question is answered; stays off if Android won't show it. */
    fun enable() {
        mutableBlocked.value = !notifier.canPost()
        if (!mutableBlocked.value) change(QuickAction.Enable)
    }

    fun permissionDenied() {
        mutableBlocked.value = true
    }

    fun disable() {
        mutableBlocked.value = false
        change(QuickAction.Disable)
    }

    fun showAgain() = change(QuickAction.ShowAgain)
    fun setAllowLocked(allow: Boolean) = change(QuickAction.SetAllowLocked(allow))
    fun startTrial() = change(QuickAction.StartTrial)
    fun endTrial() = change(QuickAction.EndTrial)

    fun discard(id: String) {
        save(QuickAction.Discard(id))
    }

    private fun save(action: QuickAction): QuickResult {
        val result = store.apply(action)
        mutableMessage.value = if (result.outcome == QuickOutcome.Failed) QUICK_NOT_SAVED else null
        return result
    }

    private fun change(action: QuickAction) {
        val result = save(action)
        if (result.outcome == QuickOutcome.Failed) return
        if (result.state.enabled) notifier.show(result.state, QuickOutcome.None) else notifier.cancel()
    }
}
