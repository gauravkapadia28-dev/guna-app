package app.guna.tracker.quick

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import app.guna.tracker.MainActivity

/** Opens the kept times; it never writes anything. */
const val EXTRA_OPEN_QUICK_MARKS = "app.guna.tracker.OPEN_QUICK_MARKS"

internal const val QUICK_CHANNEL = "quick_recording"
private const val QUICK_ID = 7301

internal const val ACTION_MARK = "app.guna.tracker.quick.MARK"
internal const val ACTION_AGAIN = "app.guna.tracker.quick.AGAIN"
internal const val ACTION_UNDO = "app.guna.tracker.quick.UNDO"
internal const val ACTION_DISMISSED = "app.guna.tracker.quick.DISMISSED"
internal const val EXTRA_TOKEN = "token"

/** What the app needs from the notification; faked in tests. */
interface QuickNotifier {
    /** Whether Android lets the notification show at all. */
    fun canPost(): Boolean
    fun show(state: QuickState, outcome: QuickOutcome)
    fun cancel()
}

/** The one quiet notification. It is posted only after something he did. */
class QuickNotification(private val context: Context) : QuickNotifier {
    private val manager = context.getSystemService(NotificationManager::class.java)

    override fun canPost(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(QUICK_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    override fun show(state: QuickState, outcome: QuickOutcome) {
        if (!state.enabled || state.paused) return
        createChannel()
        if (!canPost()) return
        manager.notify(QUICK_ID, build(state, quickContent(state, outcome, Build.VERSION.SDK_INT)))
    }

    override fun cancel() = manager.cancel(QUICK_ID)

    private fun createChannel() {
        val channel = NotificationChannel(QUICK_CHANNEL, QUICK_TITLE, NotificationManager.IMPORTANCE_LOW)
        channel.enableVibration(false)
        channel.enableLights(false)
        channel.setShowBadge(false)
        channel.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        manager.createNotificationChannel(channel)
    }

    private fun build(state: QuickState, content: QuickContent): Notification {
        val open = openIntent()
        val builder = Notification.Builder(context, QUICK_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setContentIntent(open)
            .setDeleteIntent(broadcast(ACTION_DISMISSED, state.token))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            .setLocalOnly(true)
            // The posting time would tell when a mark was made.
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        if (Build.VERSION.SDK_INT >= 29) builder.setAllowSystemGeneratedContextualActions(false)
        content.buttons.forEach { button ->
            val intent = when (button) {
                QuickButton.Mark -> broadcast(ACTION_MARK, state.token)
                QuickButton.Again -> broadcast(ACTION_AGAIN, state.token)
                QuickButton.Undo -> broadcast(ACTION_UNDO, state.token)
                QuickButton.Open -> open
            }
            val action = Notification.Action.Builder(null, button.label, intent)
            if (Build.VERSION.SDK_INT >= 31 && button != QuickButton.Open) {
                action.setAuthenticationRequired(!state.allowLocked)
            }
            builder.addAction(action.build())
        }
        return builder.build()
    }

    private fun openIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_OPEN_QUICK_MARKS, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    // The data URI keeps each token and action a separate PendingIntent.
    private fun broadcast(action: String, token: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, QuickMarkReceiver::class.java)
            .setAction(action)
            .setData(Uri.parse("guna-quick://$action/$token"))
            .putExtra(EXTRA_TOKEN, token),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
    )
}

/** Posts again with a fresh token, if he has it on and hasn't swiped it away. */
fun repostQuickNotification(store: QuickMarkStore, notifier: QuickNotifier) {
    if (!store.state.value.enabled || store.state.value.paused) return
    val result = store.apply(QuickAction.Refresh)
    notifier.show(result.state, QuickOutcome.None)
}
