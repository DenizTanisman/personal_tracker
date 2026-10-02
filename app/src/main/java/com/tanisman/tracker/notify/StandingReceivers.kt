package com.tanisman.tracker.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tanisman.tracker.data.repo.PlanRepository
import com.tanisman.tracker.data.repo.ReminderRepository
import com.tanisman.tracker.widget.WidgetRefresher
import dagger.hilt.android.AndroidEntryPoint
import java.time.LocalDateTime
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * One firing of a standing reminder, and the arming of the next.
 *
 * Re-arming here rather than from a periodic job is what keeps the chain exact:
 * the next alarm is set from the instant this one actually fired, so drift
 * cannot accumulate across a month of hourly firings.
 */
@AndroidEntryPoint
class ReminderAlarmReceiver : BroadcastReceiver() {

    @Inject lateinit var notifications: Notifications
    @Inject lateinit var reminders: ReminderRepository
    @Inject lateinit var scheduler: ReminderScheduler

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        val id = intent.getStringExtra(EXTRA_REMINDER_ID) ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // Re-read rather than trusting the intent's extras. The alarm
                // was armed up to an hour ago and the reminder may have been
                // edited, paused or deleted since — a reminder that keeps
                // firing after you switch it off is worse than one that never
                // fires at all.
                val reminder = reminders.reminder(id) ?: return@launch
                val now = LocalDateTime.now()
                if (reminder.active && com.tanisman.tracker.data.repo.ReminderSchedule
                        .runsOn(reminder, now.toLocalDate())
                ) {
                    notifications.post(
                        REMINDER_ID_BASE + id.hashCode(),
                        notifications.reminder(reminder.label, reminder.text, reminder.silent),
                    )
                }
                scheduler.armNext(reminder, now)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "com.tanisman.tracker.REMINDER_ALARM"
        const val EXTRA_REMINDER_ID = "reminder_id"

        /** One posting per reminder, replaced each firing rather than stacked. */
        const val REMINDER_ID_BASE = 920_500
    }
}

/** A prayer time, posted silently. */
@AndroidEntryPoint
class PrayerAlarmReceiver : BroadcastReceiver() {

    @Inject lateinit var notifications: Notifications
    @Inject lateinit var scheduler: PrayerNotificationScheduler

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        val label = intent.getStringExtra(EXTRA_LABEL) ?: return
        val at = intent.getStringExtra(EXTRA_AT).orEmpty()
        val index = intent.getIntExtra(EXTRA_INDEX, 0)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                notifications.post(
                    Notifications.PRAYER_ID_BASE + index,
                    notifications.prayerTime(label, at),
                )
                // Isha firing is the last of the day, so this is also where
                // tomorrow gets armed on a device that stays awake through
                // midnight without the rollover running.
                scheduler.rebuild()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "com.tanisman.tracker.PRAYER_ALARM"
        const val EXTRA_NAME = "prayer_name"
        const val EXTRA_LABEL = "prayer_label"
        const val EXTRA_INDEX = "prayer_index"
        const val EXTRA_AT = "prayer_at"
    }
}

/**
 * CMD-001 firing at one of the four slots.
 *
 * Coverage is recomputed here rather than trusted from the extras. The alarm
 * may have been armed yesterday, and if a week has been loaded since then the
 * correct behaviour is silence — "a valid week.yaml is loaded → pending alarms
 * are cancelled at once".
 */
@AndroidEntryPoint
class PlanCoverageReceiver : BroadcastReceiver() {

    @Inject lateinit var notifications: Notifications
    @Inject lateinit var plan: PlanRepository
    @Inject lateinit var watchdog: PlanCoverageWatchdog

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val coverage = plan.planCoverage()
                if (coverage.daysLeft <= LEAD_DAYS) {
                    notifications.post(
                        Notifications.COVERAGE_ID,
                        notifications.planCoverage(coverage.daysLeft),
                    )
                } else {
                    notifications.cancel(Notifications.COVERAGE_ID)
                }
                watchdog.refresh()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "com.tanisman.tracker.PLAN_COVERAGE"
        const val EXTRA_SLOT = "slot"
        const val EXTRA_DAYS_LEFT = "days_left"

        /**
         * The threshold, read here rather than from config, because this runs in
         * a receiver where the config may not have been loaded yet and a
         * defaulted `AppConfig` would silently disable the command.
         */
        const val LEAD_DAYS = 2
    }
}

/**
 * One subscription warning.
 *
 * Re-reads the charge before posting. The alarm was armed up to three days ago
 * and the subscription may have been cancelled since — nagging about one that
 * was ended last week is exactly the failure the rebuild-everything design
 * exists to prevent, and this is the last place to catch it.
 */
@AndroidEntryPoint
class SubscriptionAlarmReceiver : BroadcastReceiver() {

    @Inject lateinit var notifications: Notifications
    @Inject lateinit var money: com.tanisman.tracker.data.repo.MoneyRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        val journalId = intent.getStringExtra(EXTRA_JOURNAL) ?: return
        val label = intent.getStringExtra(EXTRA_LABEL).orEmpty()
        val daysLeft = intent.getIntExtra(EXTRA_DAYS_LEFT, 0)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val stillDue = money.upcomingSubscriptions(withinDays = 14)
                    .any { it.journalId == journalId }
                if (stillDue) {
                    notifications.post(
                        Notifications.SUBSCRIPTION_ID_BASE + (journalId.hashCode() and 0xFFFF),
                        notifications.subscriptionDue(journalId, label, daysLeft),
                    )
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "com.tanisman.tracker.SUBSCRIPTION_ALARM"
        const val EXTRA_JOURNAL = "journal"
        const val EXTRA_LABEL = "label"
        const val EXTRA_DAYS_LEFT = "days_left"
    }
}

/**
 * Midnight.
 *
 * Four things change at 00:00 and nothing else moves them: deferred blocks
 * become carried, the quarter's pace tick advances a day, prayer times are a
 * new day's times, and coverage is one day shorter. Doing them in one alarm and
 * in this order matters — the carry runs **before** the widgets re-render, so
 * the first thing the morning shows is already correct rather than correcting
 * itself a few seconds later.
 */
@AndroidEntryPoint
class DailyRolloverReceiver : BroadcastReceiver() {

    @Inject lateinit var plan: PlanRepository
    @Inject lateinit var widgets: WidgetRefresher
    @Inject lateinit var prayer: PrayerNotificationScheduler
    @Inject lateinit var reminders: ReminderScheduler
    @Inject lateinit var watchdog: PlanCoverageWatchdog
    @Inject lateinit var prayerTable: PrayerTableWatchdog
    @Inject lateinit var rollover: DailyRolloverScheduler
    @Inject lateinit var blocks: BlockAlarmScheduler
    @Inject lateinit var subscriptions: SubscriptionAlarmScheduler

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // Order matters: state first, then everything that renders it.
                runCatching { plan.carryDeferred() }
                // The published timetable, checked against today's blocks. A
                // list entered in March has to reach the day it describes.
                runCatching { plan.syncPrayerBlocks(java.time.LocalDate.now()) }
                runCatching { blocks.rebuildHorizon() }
                runCatching { prayer.rebuild() }
                runCatching { reminders.rebuild() }
                runCatching { watchdog.refresh() }
                // The pasted timetable is a day shorter than it was yesterday,
                // whether or not anything else happened (D-068).
                runCatching { prayerTable.refresh() }
                runCatching { subscriptions.rebuild() }
                runCatching { widgets.refreshAll(context) }
            } finally {
                // Always re-arm, even if something above threw. A rollover that
                // stops running is invisible until the day it was needed.
                runCatching { rollover.arm() }
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "com.tanisman.tracker.DAILY_ROLLOVER"
    }
}
