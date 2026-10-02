package com.tanisman.tracker.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.tanisman.tracker.data.db.entity.ReminderEntity
import com.tanisman.tracker.data.repo.ReminderRepository
import com.tanisman.tracker.data.repo.ReminderSchedule
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Arms the standing reminders.
 *
 * One alarm per reminder, re-armed as each fires, rather than one alarm per
 * firing. A month of hourly reminders is about four hundred firings; arming
 * them all would spend four hundred `PendingIntent` slots to buy nothing, and
 * editing the reminder would leave the stale ones behind.
 *
 * The chain is re-established from three independent places — app open, boot,
 * and the midnight rollover — because a chain that breaks silently is a
 * reminder that simply stops one day with nothing on screen to say so.
 */
@Singleton
class ReminderScheduler @Inject constructor(
    private val context: Context,
    private val reminders: ReminderRepository,
) {
    private val alarmManager get() = context.getSystemService(AlarmManager::class.java)

    /** Re-arm every active reminder. Safe to call as often as you like. */
    suspend fun rebuild(now: LocalDateTime = LocalDateTime.now()) {
        val active = reminders.activeReminders()
        for (reminder in active) {
            armNext(reminder, now)
        }
    }

    /**
     * Arm the next firing of one reminder.
     *
     * A reminder whose range has ended arms nothing and cancels what it had, so
     * the month simply stops when the month is over.
     */
    fun armNext(reminder: ReminderEntity, now: LocalDateTime = LocalDateTime.now()) {
        val manager = alarmManager ?: return
        val next = ReminderSchedule.nextFiring(reminder, now)
        if (next == null) {
            cancel(reminder.id)
            return
        }
        val triggerAt = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val intent = intentFor(reminder.id)
        // Exact where the platform allows it. A breathing reminder that arrives
        // eleven minutes into the wrong hour is still a breathing reminder, so
        // the inexact fallback is a downgrade rather than a failure.
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
            }
        }
    }

    fun cancel(reminderId: String) {
        alarmManager?.cancel(intentFor(reminderId))
    }

    private fun intentFor(reminderId: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_BASE + reminderId.hashCode(),
        Intent(context, ReminderAlarmReceiver::class.java).apply {
            action = ReminderAlarmReceiver.ACTION_FIRE
            putExtra(ReminderAlarmReceiver.EXTRA_REMINDER_ID, reminderId)
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object {
        /** Keeps reminder request codes clear of the block alarms' hashes. */
        const val REQUEST_BASE = 920_000
    }
}
