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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val KEY_HABIT_ID = ActionParameters.Key<String>("habit_id")
private val KEY_LOG_KEY = ActionParameters.Key<String>("log_key")
private val KEY_PREV_STATUS = ActionParameters.Key<String>("prev_status")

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
            val habits = parseHabits(result).first.take(MAX_WIDGET_HABITS).map { h ->
                WidgetHabit(
                    habitId = h.habitId,
                    logKey = h.logKey,
                    label = h.label,
                    status = h.summary?.todayStatus ?: "unknown",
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
            val todayDay = logicalDate(now, tz, rollover)
            val entriesArgs = buildJsonObject {
                put("kind", "measure_log")
                put("start", now.minusSeconds(48L * 3600).toString())
                put("end", now.plusSeconds(3600).toString())
                put("exclude_passive", true)
            }
            val current = (app.engine.call("store.current", entriesArgs) as? EngineResult.Ok)
                ?.let { parseEntries(it.result, "entries") }
                .orEmpty()
                .filter {
                    (it.payload["measure_id"] as? JsonPrimitive)?.content == logKey &&
                        logicalDate(it.occurred.start, tz, rollover) == todayDay
                }
                .maxByOrNull { it.loggedAt }
            if (current != null) {
                app.engine.call("store.retract", buildJsonObject { put("entry_id", current.entryId) })
            } else {
                EngineResult.Ok(buildJsonObject {})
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
        }
    }
}
