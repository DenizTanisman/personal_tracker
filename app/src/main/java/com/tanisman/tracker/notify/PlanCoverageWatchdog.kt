package com.tanisman.tracker.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.PlanRepository
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * CMD-001 — the app must never let a day start without a plan.
 *
 * Once the first uncovered day is two days out or nearer, this notifies at four
 * prayer slots a day, every day, until a validated `week.yaml` covers that day.
 * The three properties that make it work are all things it would be easy to get
 * wrong:
 *
 * - **It does not stop at one day left.** Fewer days is more urgent, not less;
 *   at zero days the user is living without a plan and the notifications keep
 *   coming.
 * - **Dismissing does nothing.** Each slot is its own alarm, so swiping away
 *   the fajr notification has no effect on the dhuhr one. The notification also
 *   carries no snooze action.
 * - **A rejected file is not coverage.** Only validated contracts are ever
 *   loaded, so this falls out of reading coverage from the projection rather
 *   than from "the user opened a file recently".
 *
 * The slots are the device's own prayer times, the same ones the planner uses,
 * so the notifications land at moments the user is already looking at the
 * phone. Where prayer times cannot be computed — the flagged high-latitude case
 * of D-011 — four fixed slots are used instead. Four approximate reminders are
 * a worse answer than four real ones, and a much better answer than silence.
 */
@Singleton
class PlanCoverageWatchdog @Inject constructor(
    private val context: Context,
    private val plan: PlanRepository,
    private val config: ConfigRepository,
) {
    private val alarmManager get() = context.getSystemService(AlarmManager::class.java)

    /** The four slots the command names. Isha is not one: it is too late to act on. */
    private val slotNames = listOf("fajr", "dhuhr", "asr", "maghrib")

    /**
     * Recompute coverage and arm or cancel accordingly.
     *
     * Called on app open, on boot, at midnight (coverage changes with the date
     * even when nothing else does), and immediately after any week is loaded —
     * which is what makes a successful import silence the pending alarms "at
     * once", as the command's behaviour table requires.
     */
    suspend fun refresh(now: LocalDateTime = LocalDateTime.now()): Int {
        val cfg = config.current()
        val coverage = plan.planCoverage(now.toLocalDate())
        if (!cfg.watchdog.enabled || coverage.daysLeft > cfg.watchdog.leadDays) {
            cancelAll()
            return coverage.daysLeft
        }
        armDay(now, now.toLocalDate(), coverage.daysLeft)
        // Tomorrow too, so a device that is off over midnight still wakes into
        // an armed day. `daysLeft` is recomputed when each alarm fires, so
        // arming ahead cannot make it notify about a plan that has since
        // arrived.
        armDay(now, now.toLocalDate().plusDays(1), coverage.daysLeft)
        return coverage.daysLeft
    }

    private suspend fun armDay(now: LocalDateTime, date: LocalDate, daysLeft: Int) {
        val manager = alarmManager ?: return
        val times = slotTimes(date)
        times.forEachIndexed { index, time ->
            val at = LocalDateTime.of(date, time)
            if (at.isBefore(now)) return@forEachIndexed
            val triggerAt = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val intent = slotIntent(index, date, daysLeft)
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
            runCatching {
                if (canExact) {
                    manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
                } else {
                    manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
                }
            }
        }
    }

    /** Device-computed prayer times, or the configured fixed fallback. */
    private suspend fun slotTimes(date: LocalDate): List<LocalTime> {
        val times = plan.prayerTimes(date)
        if (times != null) {
            return listOf(
                times.fajr.toInt(),
                times.dhuhr.toInt(),
                times.asr.toInt(),
                times.maghrib.toInt(),
            ).map { LocalTime.of(it / 60, it % 60) }
        }
        return config.current().watchdog.fallbackSlots
            .mapNotNull { runCatching { LocalTime.parse(it) }.getOrNull() }
    }

    fun cancelAll() {
        val manager = alarmManager ?: return
        for (offset in 0L..1L) {
            val date = LocalDate.now().plusDays(offset)
            slotNames.indices.forEach { index ->
                manager.cancel(slotIntent(index, date, 0))
            }
        }
    }

    private fun slotIntent(index: Int, date: LocalDate, daysLeft: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_BASE + index * 4 + (date.dayOfYear % 2) * 2,
            Intent(context, PlanCoverageReceiver::class.java).apply {
                action = PlanCoverageReceiver.ACTION_FIRE
                putExtra(PlanCoverageReceiver.EXTRA_SLOT, slotNames.getOrElse(index) { "slot" })
                putExtra(PlanCoverageReceiver.EXTRA_DAYS_LEFT, daysLeft)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private companion object {
        const val REQUEST_BASE = 940_000
    }
}
