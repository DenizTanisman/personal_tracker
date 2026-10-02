package com.tanisman.tracker.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The two one-shot alarms the day plan widget needs, and nothing else.
 *
 * A widget cannot run a timer. The undo row's countdown ticks by itself inside
 * a `Chronometer`, but something has to re-render the widget when the window
 * closes so the row leaves the list — and something has to close an expanded
 * row that the user opened and walked away from. Both are single alarms set at
 * the moment of the tap, cancelled by being replaced, and they are the only
 * periodic work these widgets do.
 *
 * `setExact` is used where allowed. If it is not, the fallback is a few seconds
 * late, which for "the row disappears" is invisible.
 */
object WidgetAlarms {

    fun scheduleUndoExpiry(context: Context, afterMs: Long) {
        arm(context, WidgetTickReceiver.ACTION_UNDO_EXPIRED, UNDO_REQUEST, afterMs)
    }

    fun scheduleCollapse(context: Context, afterMs: Long) {
        arm(context, WidgetTickReceiver.ACTION_COLLAPSE, COLLAPSE_REQUEST, afterMs)
    }

    private fun arm(context: Context, action: String, request: Int, afterMs: Long) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = PendingIntent.getBroadcast(
            context,
            request,
            Intent(context, WidgetTickReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val at = System.currentTimeMillis() + afterMs
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                manager.setExact(AlarmManager.RTC_WAKEUP, at, intent)
            } else {
                manager.set(AlarmManager.RTC_WAKEUP, at, intent)
            }
        }
    }

    private const val UNDO_REQUEST = 960_001
    private const val COLLAPSE_REQUEST = 960_002
}

/**
 * Re-renders the day plan widget when a window closes.
 *
 * The preference is not cleared here. The composable already treats an expired
 * `undo_until` as no undo at all, so the stale key is harmless, and clearing it
 * would need the `GlanceId` this receiver does not have. A widget removed from
 * the home screen loses its preferences with it.
 */
class WidgetTickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_UNDO_EXPIRED && intent.action != ACTION_COLLAPSE) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                runCatching {
                    if (intent.action == ACTION_COLLAPSE) {
                        androidx.glance.appwidget.GlanceAppWidgetManager(context)
                            .getGlanceIds(DayPlanWidget::class.java)
                            .forEach { id ->
                                androidx.glance.appwidget.state.updateAppWidgetState(context, id) {
                                    it.remove(DayPlanWidget.KEY_EXPANDED)
                                }
                            }
                    }
                    DayPlanWidget().updateAll(context)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_UNDO_EXPIRED = "com.tanisman.tracker.WIDGET_UNDO_EXPIRED"
        const val ACTION_COLLAPSE = "com.tanisman.tracker.WIDGET_COLLAPSE"
    }
}
