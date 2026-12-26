package app.guna.tracker.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import app.guna.tracker.GunaApp
import app.guna.tracker.MainActivity
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.StartupState
import app.guna.tracker.engine.string
import app.guna.tracker.entry.DEFAULT_ROLLOVER_HOUR
import app.guna.tracker.entry.WhenChoice
import app.guna.tracker.entry.logicalDate
import app.guna.tracker.entry.occurred
import app.guna.tracker.entry.parseEntries
import app.guna.tracker.habits.parseHabits
import app.guna.tracker.habits.parseRolloverHour
import app.guna.tracker.today.currentDayPart
import app.guna.tracker.ui.PreferenceDisplayStore
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

private val KEY_HABIT_ID = ActionParameters.Key<String>("habit_id")
private val KEY_LOG_KEY = ActionParameters.Key<String>("log_key")
private val KEY_PREV_STATUS = ActionParameters.Key<String>("prev_status")
private val KEY_LAST_ENTRY_ID = ActionParameters.Key<String>("last_entry_id")
private val KEY_LAST_ENTRY_VERSION = ActionParameters.Key<Int>("last_entry_version")

/**
 * Home-screen Glance widget (`I10`): zero polling (`updatePeriodMillis="0"`), ≤28 dp corner radius,
 * optimistic inline toggles for up to 3 active habits, discreet icon-only option, and 1-tap
 * launcher into Today check-in.
 */
class GunaWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = WidgetStore(context).load()
        val discreet = PreferenceDisplayStore(context).widgetDiscreetMode.value
        val shown = snapshot.copy(discreet = discreet)
        provideContent {
            GlanceTheme {
                WidgetContent(context, shown, LocalSize.current)
            }
        }
    }

    companion object {
        /** Refreshes the cached snapshot from the engine and redraws every widget instance. */
        suspend fun syncFromEngine(context: Context, engine: Engine) {
            val tz = ZoneId.systemDefault()
            val args = buildJsonObject {
                put("include_archived", false)
                put("days", 7)
                put("tz", tz.id)
            }
            val result = (engine.call("habits.list", args) as? EngineResult.Ok)?.result ?: return
            val existing = WidgetStore(context).load().habits.associateBy { it.habitId }
            val habits = parseHabits(result).first.take(MAX_WIDGET_HABITS).map { h ->
                val status = h.summary?.todayStatus ?: "unknown"
                val keep = existing[h.habitId]?.takeIf { it.status == status }
                WidgetHabit(
                    habitId = h.habitId,
                    logKey = h.logKey,
                    label = h.label,
                    status = status,
                    lastEntryId = keep?.lastEntryId,
                    lastEntryVersion = keep?.lastEntryVersion,
                )
            }
            val discreet = PreferenceDisplayStore(context).widgetDiscreetMode.value
            WidgetStore(context).save(WidgetSnapshot(habits, discreet))
            runCatching { GunaWidget().updateAll(context) }
        }
    }
}

@Composable
private fun WidgetContent(context: Context, snapshot: WidgetSnapshot, size: DpSize) {
    val openToday = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(EXTRA_OPEN_TODAY, true)
    }
    val openFood = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(EXTRA_OPEN_KIND, "food")
    }
    val openNote = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(EXTRA_OPEN_KIND, "note")
    }
    val compact = size.height < 110.dp

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.surface)
            .cornerRadius(24.dp)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (snapshot.discreet) "●" else "Guna",
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontWeight = FontWeight.Medium,
                ),
            )
            Spacer(GlanceModifier.defaultWeight())
            Text(
                text = if (snapshot.discreet) "+" else "Check in",
                modifier = GlanceModifier
                    .background(GlanceTheme.colors.primaryContainer)
                    .cornerRadius(14.dp)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .clickable(actionStartActivity(openToday)),
                style = TextStyle(color = GlanceTheme.colors.onPrimaryContainer),
            )
            Spacer(GlanceModifier.width(4.dp))
            Text(
                text = if (snapshot.discreet) "F" else "Food",
                modifier = GlanceModifier
                    .background(GlanceTheme.colors.secondaryContainer)
                    .cornerRadius(14.dp)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .clickable(actionStartActivity(openFood)),
                style = TextStyle(color = GlanceTheme.colors.onSecondaryContainer),
            )
            Spacer(GlanceModifier.width(4.dp))
            Text(
                text = if (snapshot.discreet) "N" else "Note",
                modifier = GlanceModifier
                    .background(GlanceTheme.colors.secondaryContainer)
                    .cornerRadius(14.dp)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .clickable(actionStartActivity(openNote)),
                style = TextStyle(color = GlanceTheme.colors.onSecondaryContainer),
            )
        }
        if (!compact && snapshot.habits.isNotEmpty()) {
            Spacer(GlanceModifier.height(8.dp))
            snapshot.habits.take(MAX_WIDGET_HABITS).forEachIndexed { index, habit ->
                if (index > 0) Spacer(GlanceModifier.height(4.dp))
                val mark = when (habit.status) {
                    "done" -> "●"
                    "skipped" -> "◐"
                    "not_done" -> "−"
                    else -> "○"
                }
                val title = when {
                    habit.retryFailed -> if (snapshot.discreet) "!" else "${habit.label} · Retry"
                    snapshot.discreet -> mark
                    else -> "$mark  ${habit.label}"
                }
                Row(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .background(
                            if (habit.status == "done") {
                                GlanceTheme.colors.secondaryContainer
                            } else {
                                GlanceTheme.colors.surfaceVariant
                            },
                        )
                        .cornerRadius(12.dp)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .clickable(
                            actionRunCallback<ToggleHabitAction>(
                                actionParametersOf(
                                    KEY_HABIT_ID to habit.habitId,
                                    KEY_LOG_KEY to habit.logKey,
                                    KEY_PREV_STATUS to habit.status,
                                    KEY_LAST_ENTRY_ID to habit.lastEntryId.orEmpty(),
                                    KEY_LAST_ENTRY_VERSION to (habit.lastEntryVersion ?: -1),
                                ),
                            ),
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant),
                        maxLines = 1,
                    )
                    Spacer(GlanceModifier.width(4.dp))
                }
            }
        }
    }
}

class ToggleHabitAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val habitId = parameters[KEY_HABIT_ID] ?: return
        val logKey = parameters[KEY_LOG_KEY] ?: "habit:$habitId"
        val prevStatus = parameters[KEY_PREV_STATUS] ?: "unknown"
        val lastEntryId = parameters[KEY_LAST_ENTRY_ID]?.takeIf { it.isNotBlank() }
        val lastEntryVersion = parameters[KEY_LAST_ENTRY_VERSION]?.takeIf { it > 0 }
        val nextStatus = nextWidgetHabitStatus(prevStatus)

        val store = WidgetStore(context)
        val optimistic = store.load().withHabitStatus(habitId, nextStatus, retryFailed = false)
        store.save(optimistic)
        GunaWidget().update(context, glanceId)

        val app = context.applicationContext as? GunaApp ?: return
        val ready = runCatching { app.startup.await() is StartupState.Ready }.getOrDefault(false)
        if (!ready) {
            store.save(store.load().withHabitError(habitId, prevStatus))
            GunaWidget().update(context, glanceId)
            return
        }

        val now = Instant.now()
        val tz = ZoneId.systemDefault()
        val rollover = (app.engine.call("settings.get") as? EngineResult.Ok)
            ?.let { parseRolloverHour(it.result) }
            ?: DEFAULT_ROLLOVER_HOUR
        val time = occurred(
            WhenChoice.Part(logicalDate(now, tz, rollover), currentDayPart(now, tz)),
            tz,
            now,
        ) ?: return

        val answer = if (nextStatus == "unknown") {
            // Only retract the exact entry+version written by this widget toggle (B2-1).
            if (lastEntryId != null) {
                app.engine.call(
                    "store.retract",
                    buildJsonObject {
                        put("entry_id", lastEntryId)
                        lastEntryVersion?.let { put("expected_version", it) }
                    },
                )
            } else {
                EngineResult.Err("no_entry", "Open the app to change this entry")
            }
        } else {
            val args = buildJsonObject {
                put("kind", "measure_log")
                put(
                    "payload",
                    buildJsonObject {
                        put("measure_id", logKey)
                        put("status", nextStatus)
                    },
                )
                put("occurred", time.toJson())
                put("source", "manual")
                put("backfilled", false)
            }
            app.engine.call("store.record", args)
        }
        if (answer is EngineResult.Err) {
            store.save(store.load().withHabitError(habitId, prevStatus))
            runCatching {
                GlanceAppWidgetManager(context).getGlanceIds(GunaWidget::class.java)
                    .forEach { GunaWidget().update(context, it) }
            }
        } else if (answer is EngineResult.Ok) {
            val obj = answer.result as? JsonObject
            val newId = if (nextStatus == "unknown") null else obj?.string("entry_id")
            val newVer = if (nextStatus == "unknown") null else (obj?.get("version") as? JsonPrimitive)?.intOrNull
            store.save(
                store.load().withHabitStatus(
                    habitId = habitId,
                    status = nextStatus,
                    retryFailed = false,
                    lastEntryId = newId,
                    lastEntryVersion = newVer,
                    updateEntryId = true,
                ),
            )
            runCatching {
                GlanceAppWidgetManager(context).getGlanceIds(GunaWidget::class.java)
                    .forEach { GunaWidget().update(context, it) }
            }
        }
    }
}
