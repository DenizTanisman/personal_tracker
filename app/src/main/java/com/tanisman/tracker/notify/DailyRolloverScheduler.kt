package com.tanisman.tracker.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The 00:00 alarm.
 *
 * An exact alarm rather than a `WorkManager` job, because everything it drives
 * is defined by the calendar day: a carry that runs at 00:40 leaves the user
 * looking at yesterday's orange rows for forty minutes, and a pace tick that
 * moves whenever the system feels like it is not a pace tick.
 *
 * A minute past midnight, not midnight exactly. `LocalDate.now()` inside the
 * receiver has to agree with the day the alarm was armed for, and an alarm
 * scheduled for 00:00:00 that fires a few milliseconds early computes the
 * previous day for everything downstream.
 */
@Singleton
class DailyRolloverScheduler @Inject constructor(
    private val context: Context,
) {
    private val alarmManager get() = context.getSystemService(AlarmManager::class.java)

    fun arm(now: LocalDateTime = LocalDateTime.now()) {
        val manager = alarmManager ?: return
        val next = LocalDateTime.of(nextDay(now), ROLLOVER_TIME)
        val triggerAt = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent())
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent())
            }
        }
    }

    /**
     * Tomorrow, unless it is currently before the rollover time — in which case
     * today's rollover has not happened yet and arming for tomorrow would skip
     * a day. This is the case after a reboot at 00:00:30.
     */
    private fun nextDay(now: LocalDateTime): LocalDate =
        if (now.toLocalTime() < ROLLOVER_TIME) now.toLocalDate() else now.toLocalDate().plusDays(1)

    private fun intent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST,
        Intent(context, DailyRolloverReceiver::class.java).apply {
            action = DailyRolloverReceiver.ACTION_FIRE
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object {
        val ROLLOVER_TIME: LocalTime = LocalTime.of(0, 1)
        const val REQUEST = 950_000
    }
}
