package com.tanisman.tracker.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.tanisman.tracker.data.repo.MoneyRepository
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Three days' warning before a subscription renews, twice a day.
 *
 * A charge on Friday warns on Tuesday, Wednesday and Thursday, at midday and in
 * the evening: six notifications, which is deliberate. One is missed; two is
 * ignored; six across three days is hard to sleepwalk past, and cancelling
 * costs one tap the moment any of them arrives.
 *
 * ## Cancelling silences the rest for free
 *
 * The whole set is **rebuilt** rather than patched — [MoneyRepository.upcomingSubscriptions]
 * reads the charges that are still scheduled, so a journal that has been
 * confirmed, skipped or cancelled simply stops appearing and its alarms are not
 * re-armed. Nothing has to hunt down individual pending notifications, which is
 * the version of this that goes wrong: one missed cancellation and the user is
 * nagged about a subscription they ended last week.
 *
 * The rebuild runs wherever the block horizon is rebuilt — app open, boot, and
 * the midnight rollover.
 */
@Singleton
class SubscriptionAlarmScheduler @Inject constructor(
    private val context: Context,
    private val money: MoneyRepository,
) {
    private val alarmManager get() = context.getSystemService(AlarmManager::class.java)

    suspend fun rebuild(now: LocalDateTime = LocalDateTime.now()) {
        val manager = alarmManager ?: return
        val today = now.toLocalDate()

        // Cancel everything armed last time, then arm what is still due. Alarms
        // survive an app update but not a reboot, and the set they should be is
        // cheaper to recompute than to reconcile.
        cancelArmed(manager)

        val charges = runCatching { money.upcomingSubscriptions(today, LEAD_DAYS.toLong()) }
            .getOrDefault(emptyList())

        val armed = mutableSetOf<String>()
        for (charge in charges) {
            for (daysBefore in 1..LEAD_DAYS) {
                val day = charge.dueDate.minusDays(daysBefore.toLong())
                if (day < today) continue
                SLOTS.forEachIndexed { slot, time ->
                    val at = LocalDateTime.of(day, time)
                    if (at.isBefore(now)) return@forEachIndexed
                    val code = requestCode(charge.journalId, daysBefore, slot)
                    arm(manager, charge, at, code)
                    armed += code.toString()
                }
            }
        }
        remember(armed)
    }

    private fun arm(
        manager: AlarmManager,
        charge: MoneyRepository.UpcomingCharge,
        at: LocalDateTime,
        code: Int,
    ) {
        val daysBefore = java.time.temporal.ChronoUnit.DAYS
            .between(at.toLocalDate(), charge.dueDate).toInt()
        val triggerAt = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val intent = PendingIntent.getBroadcast(
            context,
            code,
            Intent(context, SubscriptionAlarmReceiver::class.java).apply {
                action = SubscriptionAlarmReceiver.ACTION_FIRE
                putExtra(SubscriptionAlarmReceiver.EXTRA_JOURNAL, charge.journalId)
                putExtra(SubscriptionAlarmReceiver.EXTRA_LABEL, charge.label)
                putExtra(SubscriptionAlarmReceiver.EXTRA_DAYS_LEFT, daysBefore)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
            } else {
                // A renewal warning that arrives an hour late is still a
                // warning; refusing to schedule it is not.
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
            }
        }
    }

    /**
     * Cancel everything the last rebuild armed.
     *
     * From a written-down list rather than by recomputing which codes *should*
     * exist, because the two disagree exactly when it matters: cancel a
     * subscription, or take the sample data away, and the charge the code was
     * derived from is gone — so the alarm can no longer be named, and it sits
     * there waking the phone until a reboot. This device had sixty-six of them.
     *
     * The list outlives the process, which is the whole point. Alarms do too.
     */
    private fun cancelArmed(manager: AlarmManager) {
        val codes = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_ARMED, emptySet())
            .orEmpty()
        for (code in codes) {
            val id = code.toIntOrNull() ?: continue
            manager.cancel(
                PendingIntent.getBroadcast(
                    context,
                    id,
                    Intent(context, SubscriptionAlarmReceiver::class.java)
                        .setAction(SubscriptionAlarmReceiver.ACTION_FIRE),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }
    }

    private fun remember(codes: Set<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_ARMED, codes)
            .apply()
    }

    private fun requestCode(journalId: String, daysBefore: Int, slot: Int): Int =
        REQUEST_BASE + (journalId.hashCode() and 0xFFFF) * 8 + daysBefore * 2 + slot

    companion object {
        /** Tuesday, Wednesday and Thursday for a Friday charge. */
        const val LEAD_DAYS = 3

        /**
         * Midday and evening.
         *
         * Fixed rather than tied to the prayer times the coverage watchdog
         * uses: those move with the season, and a subscription warning is about
         * a bank's calendar, not the sky's.
         */
        val SLOTS = listOf(LocalTime.of(13, 0), LocalTime.of(20, 0))

        private const val REQUEST_BASE = 970_000

        private const val PREFS = "subscription_alarms"
        private const val KEY_ARMED = "armed_codes"
    }
}
