package com.tanisman.tracker.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.tanisman.tracker.data.repo.PlanRepository
import com.tanisman.tracker.notify.BlockAlarmScheduler
import com.tanisman.tracker.notify.DailyRolloverScheduler
import com.tanisman.tracker.notify.PlanCoverageWatchdog
import com.tanisman.tracker.notify.PrayerNotificationScheduler
import com.tanisman.tracker.notify.PrayerTableWatchdog
import com.tanisman.tracker.notify.ReminderScheduler
import com.tanisman.tracker.notify.SubscriptionAlarmScheduler
import com.tanisman.tracker.widget.WidgetRefresher
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Rebuilds the pending block notifications across the configured horizon.
 *
 * Rebuilding rather than incrementally patching is deliberate: alarms are lost
 * on reboot, on a timezone change and when the system trims them, and only a
 * full rebuild is guaranteed to converge on the right set.
 */
@HiltWorker
class NotificationRefreshWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val scheduler: BlockAlarmScheduler,
    private val plan: PlanRepository,
    private val money: com.tanisman.tracker.data.repo.MoneyRepository,
    private val widgets: WidgetRefresher,
    private val reminders: ReminderScheduler,
    private val prayer: PrayerNotificationScheduler,
    private val watchdog: PlanCoverageWatchdog,
    private val prayerTable: PrayerTableWatchdog,
    private val rollover: DailyRolloverScheduler,
    private val subscriptions: SubscriptionAlarmScheduler,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        return try {
            // Midnight may have been missed entirely — the device was off, or
            // Doze swallowed the alarm — so the carry runs here too. It is
            // idempotent: a block already carried today is no longer on a past
            // day and is not picked up twice.
            plan.carryDeferred()
            // A month may have turned while the app was closed, and last
            // month's envelope should not still be holding money.
            runCatching { money.syncEnvelopes() }
            // A block that ended while the app was closed is still a miss, and
            // the alarm horizon should not carry a reminder for it.
            val changed = plan.sweepBlockStates()
            scheduler.rebuildHorizon()

            // The alarm chains. Each is independently re-armable, and this is
            // the third of the three triggers that rebuild them — app open,
            // boot, and here — because a chain that breaks silently is a
            // reminder that stops one day with nothing on screen to say so.
            reminders.rebuild()
            prayer.rebuild()
            watchdog.refresh()
            // Same reason as the alarm chains: a device that was off over
            // midnight missed the rollover, and this is where it catches up.
            prayerTable.refresh()
            subscriptions.rebuild()
            rollover.arm()
            // The widgets show block state, so a sweep that moved one has to
            // reach them. Anything else would leave a completed day looking
            // pending on the home screen until the next periodic refresh.
            if (changed > 0) widgets.refreshAll(applicationContext)
            Result.success()
        } catch (t: Throwable) {
            Result.retry()
        }
    }

    companion object {
        const val NAME = "notification-refresh"
    }
}
