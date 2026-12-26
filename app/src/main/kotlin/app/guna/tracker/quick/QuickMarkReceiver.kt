package app.guna.tracker.quick

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.guna.tracker.GunaApp
import java.time.Instant
import java.time.ZoneId

/**
 * A button on the notification, or its dismissal. It only writes the small kept-times file and
 * redraws: it opens nothing, queues nothing and does not call the engine.
 */
class QuickMarkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val now = Instant.now()
        val locked = context.getSystemService(KeyguardManager::class.java).isDeviceLocked
        val app = context.applicationContext as? GunaApp ?: return
        val action = quickAction(
            intent.action,
            intent.getStringExtra(EXTRA_TOKEN),
            now,
            ZoneId.systemDefault().id,
            locked,
        ) ?: return
        val result = app.quickMarks.apply(action)
        // A stale button changes nothing, but it still redraws (when on and not paused) so the
        // buttons get the current token. A dismissed notification stays away.
        if (action != QuickAction.Pause) {
            val outcome = if (result.outcome == QuickOutcome.Stale) QuickOutcome.None else result.outcome
            QuickNotification(context).show(result.state, outcome)
        }
    }
}

/** The reducer's action for a broadcast, or null for one that isn't ours. */
internal fun quickAction(name: String?, token: String?, now: Instant, zone: String, locked: Boolean): QuickAction? =
    when {
        name == ACTION_DISMISSED -> QuickAction.Pause
        token == null -> null
        name == ACTION_MARK -> QuickAction.MarkTapped(token, now, zone, locked)
        name == ACTION_AGAIN -> QuickAction.Again(token, now, zone, locked)
        name == ACTION_UNDO -> QuickAction.UndoTapped(token, locked)
        else -> null
    }
