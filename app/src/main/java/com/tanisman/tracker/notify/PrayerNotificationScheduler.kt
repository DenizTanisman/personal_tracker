package com.tanisman.tracker.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.tanisman.tracker.data.repo.PlanRepository
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A silent notification at each prayer time.
 *
 * Independent of the plan on purpose. Prayer times are computed on device from
 * latitude, longitude and season (D-010) and exist whether or not a `week.yaml`
 * has ever been loaded — tying these alarms to the prayer *blocks* would mean
 * the notifications stop the moment the plan runs out, which is precisely the
 * week they should keep going.
 *
 * Two days are armed at a time rather than one. The midnight rollover normally
 * re-arms them, but a device that was off at midnight, or a Doze window that
 * swallowed the rollover, would otherwise lose the whole next day.
 */
@Singleton
class PrayerNotificationScheduler @Inject constructor(
    private val context: Context,
    private val plan: PlanRepository,
) {
    private val alarmManager get() = context.getSystemService(AlarmManager::class.java)

    /**
     * The five daily prayers, in order. Sunrise is not one: it is a boundary
     * for the fajr window, not a time anything is prayed at.
     */
    private val prayers = listOf(
        "fajr" to "Sabah",
        "dhuhr" to "Öğle",
        "asr" to "İkindi",
        "maghrib" to "Akşam",
        "isha" to "Yatsı",
    )

    suspend fun rebuild(now: LocalDateTime = LocalDateTime.now()) {
        val manager = alarmManager ?: return
        for (offset in 0L..1L) {
            val date = now.toLocalDate().plusDays(offset)
            val times = plan.prayerTimes(date) ?: continue
            val minutes = listOf(
                times.fajr.toInt(),
                times.dhuhr.toInt(),
                times.asr.toInt(),
                times.maghrib.toInt(),
                times.isha.toInt(),
            )
            minutes.forEachIndexed { index, startMin ->
                val at = LocalDateTime.of(date, java.time.LocalTime.of(startMin / 60, startMin % 60))
                // A time that has already gone is not re-armed. Firing "Öğle"
                // at half past three because the app happened to open then
                // would make the notification mean nothing.
                if (at.isBefore(now)) return@forEachIndexed
                arm(manager, index, date, prayers[index].first, prayers[index].second, at)
            }
        }
    }

    private fun arm(
        manager: AlarmManager,
        index: Int,
        date: LocalDate,
        name: String,
        label: String,
        at: LocalDateTime,
    ) {
        val triggerAt = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val intent = PendingIntent.getBroadcast(
            context,
            // The date is in the request code so that today's asr and
            // tomorrow's asr are two alarms rather than one overwriting
            // the other.
            REQUEST_BASE + index * 8 + (date.dayOfYear % 2) * 4,
            Intent(context, PrayerAlarmReceiver::class.java).apply {
                action = PrayerAlarmReceiver.ACTION_FIRE
                putExtra(PrayerAlarmReceiver.EXTRA_NAME, name)
                putExtra(PrayerAlarmReceiver.EXTRA_LABEL, label)
                putExtra(PrayerAlarmReceiver.EXTRA_INDEX, index)
                putExtra(
                    PrayerAlarmReceiver.EXTRA_AT,
                    "%02d:%02d".format(at.hour, at.minute),
                )
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
            } else {
                // Inexact is a real downgrade here — a prayer time is a time,
                // not a rough hour — but a late notification still beats none,
                // and the alternative is refusing to schedule at all.
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
            }
        }
    }

    private companion object {
        const val REQUEST_BASE = 930_000
    }
}
