package com.tanisman.tracker.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tanisman.tracker.data.repo.BlockState
import com.tanisman.tracker.data.repo.PlanRepository
import com.tanisman.tracker.widget.WidgetRefresher
import com.tanisman.tracker.work.WorkScheduler
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Fires the reminder for one block. */
@AndroidEntryPoint
class BlockAlarmReceiver : BroadcastReceiver() {

    @Inject lateinit var notifications: Notifications
    @Inject lateinit var plan: PlanRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_DAY_CLOSE) {
            dayClose(intent.getStringExtra(EXTRA_DAY))
            return
        }
        if (intent.action != ACTION_FIRE) return
        val blockId = intent.getStringExtra(Notifications.EXTRA_BLOCK_ID) ?: return
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val startsAt = intent.getStringExtra(EXTRA_STARTS_AT).orEmpty()
        val lead = intent.getIntExtra(EXTRA_LEAD, 0)

        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // The alarm was set some time ago; the block may have been
                // completed or moved since. Re-reading it here is what keeps a
                // stale alarm from nagging about work already done.
                val block = plan.block(blockId)
                if (block != null && BlockState.from(block.state) !in setOf(BlockState.DONE, BlockState.MISSED)) {
                    notifications.post(
                        blockId.hashCode(),
                        notifications.blockReminder(blockId, title.ifEmpty { block.title }, startsAt, lead),
                    )
                }
            } finally {
                pending.finish()
            }
        }
    }

    /**
     * C16 — prompt to close the day, once the last planned block has ended.
     *
     * Silent when the day is already accounted for. The screen it leads to is
     * skippable, so this must be too — it is a reminder, not a gate.
     */
    private fun dayClose(day: String?) {
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val date = day
                    ?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
                    ?: java.time.LocalDate.now()
                val gaps = plan.unloggedGaps(
                    date = date,
                    // End of the day it is about, not the moment the alarm
                    // happened to land — an inexact alarm can arrive after
                    // midnight, and the day it is closing is already over.
                    now = date.atTime(23, 59),
                )
                if (gaps.isNotEmpty()) {
                    notifications.post(Notifications.DAY_CLOSE_ID, notifications.dayClose(gaps.size))
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "com.tanisman.tracker.BLOCK_ALARM"
        const val ACTION_DAY_CLOSE = "com.tanisman.tracker.DAY_CLOSE"
        const val EXTRA_DAY = "day"
        const val EXTRA_TITLE = "title"
        const val EXTRA_STARTS_AT = "starts_at"
        const val EXTRA_LEAD = "lead"
    }
}

/** The done / snooze buttons on a block notification (M9.3). */
@AndroidEntryPoint
class BlockActionReceiver : BroadcastReceiver() {

    @Inject lateinit var plan: PlanRepository
    @Inject lateinit var notifications: Notifications
    @Inject lateinit var widgets: WidgetRefresher

    override fun onReceive(context: Context, intent: Intent) {
        val blockId = intent.getStringExtra(Notifications.EXTRA_BLOCK_ID) ?: return
        val snooze = when (intent.action) {
            ACTION_DONE -> false
            ACTION_SNOOZE -> true
            else -> return
        }
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // Deferring from the notification does exactly what deferring
                // in the app does: the block keeps its day, loses its time and
                // waits in orange (C14, revised in M20).
                if (snooze) plan.snoozeBlock(blockId) else plan.setBlockState(blockId, BlockState.DONE)
                notifications.cancel(blockId.hashCode())
                widgets.refreshAll(context)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_DONE = "com.tanisman.tracker.BLOCK_DONE"
        const val ACTION_SNOOZE = "com.tanisman.tracker.BLOCK_SNOOZE"
    }
}

/**
 * Alarms do not survive a reboot, so they are rebuilt here.
 *
 * The rebuild is the same one the app runs on open and the periodic worker runs
 * twice a day. Three independent triggers for one job, because a missed
 * reminder is invisible until it is too late to matter.
 *
 * Deliberately **not** a Hilt entry point. This receiver fires at boot and
 * immediately after an install, which are the two moments a dependency graph is
 * least likely to be ready — and a crash there takes the reminders down for the
 * whole day. Everything it needs is a `Context`, so it builds its one
 * collaborator by hand and cannot fail for want of a graph.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            intent.action != Intent.ACTION_TIMEZONE_CHANGED
        ) {
            return
        }
        // Scheduling is best-effort: a device that refuses it must not be left
        // with a crash loop on every boot.
        runCatching {
            val scheduler = WorkScheduler(context.applicationContext)
            scheduler.scheduleNightlyBackup()
            scheduler.scheduleNotificationRefresh()
            scheduler.enqueueNotificationRefreshNow()
        }
    }
}
