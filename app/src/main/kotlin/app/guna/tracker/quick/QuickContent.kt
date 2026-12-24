package app.guna.tracker.quick

/*
 * Everything the notification can ever say. Fixed words only: never a count, a time, a name,
 * a kind or anything from an entry.
 */
const val QUICK_TITLE = "Quick recording"
const val QUICK_TRIAL_TITLE = "Quick recording (trial)"
const val QUICK_READY = "Ready"
const val QUICK_KEPT = "Time kept"
const val QUICK_FULL = "Full. Open to sort them"
const val QUICK_FAILED = "Couldn't keep that time"

enum class QuickButton(val label: String) {
    Mark("Mark"),
    Undo("Undo"),
    Again("Mark again"),
    Open("Open"),
}

data class QuickContent(val title: String, val text: String, val buttons: List<QuickButton>)

/** Below API 31 a button can't require unlocking. */
private const val AUTH_SDK = 31

fun quickContent(state: QuickState, outcome: QuickOutcome, sdk: Int): QuickContent {
    val text = when (outcome) {
        QuickOutcome.Kept -> QUICK_KEPT
        QuickOutcome.Full -> QUICK_FULL
        QuickOutcome.Refused, QuickOutcome.Failed -> QUICK_FAILED
        else -> QUICK_READY
    }
    val buttons = when {
        sdk < AUTH_SDK && !state.allowLocked -> listOf(QuickButton.Open)
        outcome == QuickOutcome.Kept -> listOf(QuickButton.Undo, QuickButton.Again, QuickButton.Open)
        else -> listOf(QuickButton.Mark, QuickButton.Open)
    }
    return QuickContent(if (state.trial) QUICK_TRIAL_TITLE else QUICK_TITLE, text, buttons)
}
