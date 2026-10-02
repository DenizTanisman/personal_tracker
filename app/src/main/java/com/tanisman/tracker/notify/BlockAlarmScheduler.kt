package com.tanisman.tracker.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.tanisman.tracker.data.db.entity.BlockEntity
import com.tanisman.tracker.data.repo.BlockState
import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.PlanRepository
import com.tanisman.tracker.data.repo.hhmmToMinutes
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedules the block reminders across a rolling horizon (M9.4).
 *
 * Notification policy is three-state per block: `default`, `off`, or an
 * explicit `T-<minutes>`. The third state is what keeps a block that was left
 * on the default following later changes to that default — without it, editing
 * a default silently orphans every block the user had already touched.
 */
/** Request code for the single end-of-day alarm. */
private const val DAY_CLOSE_REQUEST = 910_002

@Singleton
class BlockAlarmScheduler @Inject constructor(
    private val context: Context,
    private val plan: PlanRepository,
    private val config: ConfigRepository,
) {
    private val alarmManager get() = context.getSystemService(AlarmManager::class.java)

    suspend fun rebuildHorizon(from: LocalDate = LocalDate.now()) {
        val cfg = config.load()
        val horizon = cfg.planning.notificationHorizonDays.toLong()
        val blocks = plan.blocksBetween(from, from.plusDays(horizon))

        // Cancel first, then re-arm. Alarms survive an app update but not a
        // reboot, and the set they should be is cheaper to recompute than to
        // reconcile.
        blocks.forEach { cancel(it.id) }

        val now = LocalDateTime.now()
        for (block in blocks) {
            val state = BlockState.from(block.state)
            if (state.isSettled) continue
            // A deferred block has given up its time. There is no moment left
            // to remind it "T-10" before, and firing at the old one would nag
            // about a slot the user has already declined.
            if (state.isDeferred || block.unscheduled) continue
            val lead = leadMinutes(block, cfg) ?: continue
            val start = LocalDateTime.of(
                LocalDate.parse(block.date),
                java.time.LocalTime.of(hhmmToMinutes(block.start) / 60, hhmmToMinutes(block.start) % 60),
            )
            val fireAt = start.minusMinutes(lead.toLong())
            if (fireAt.isBefore(now)) continue
            schedule(block.id, fireAt, block.title, block.start, lead)
        }

        scheduleDayClose(from, blocks, cfg, now)
    }

    /**
     * C16 — one prompt a day, when the last planned block has ended.
     *
     * That is the earliest moment the day can honestly be reviewed: before it,
     * closing the day would ask about hours that have not happened yet. A day
     * with nothing planned gets no prompt, because there is no plan to compare
     * against and the gap list would be the whole day.
     *
     * The prompt is dismissible and the screen it opens is skippable — C16 is
     * explicit that a mandatory end-of-day screen is a failure.
     */
    private fun scheduleDayClose(
        from: LocalDate,
        blocks: List<BlockEntity>,
        cfg: com.tanisman.tracker.data.repo.AppConfig,
        now: LocalDateTime,
    ) {
        alarmManager?.cancel(dayCloseIntent())
        val today = blocks.filter { it.date == from.toString() && !it.computed }
        if (today.isEmpty()) return

        val lastEnd = today.maxOf { hhmmToMinutes(it.start) + it.durMin }
        // After the last planned block, but never past the end of the day the
        // gap list itself uses — a block running to 00:04 would otherwise put
        // the prompt after midnight, on a day that is already over.
        val fireMinutes = minOf(lastEnd, hhmmToMinutes(cfg.planning.dayEnd))

        val fireAt = LocalDateTime.of(
            from,
            java.time.LocalTime.of(fireMinutes / 60, fireMinutes % 60),
        )
        if (fireAt.isBefore(now)) return

        val manager = alarmManager ?: return
        val triggerAt = fireAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        runCatching {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, dayCloseIntent(from))
        }
    }

    private fun dayCloseIntent(date: LocalDate? = null): PendingIntent = PendingIntent.getBroadcast(
        context,
        DAY_CLOSE_REQUEST,
        Intent(context, BlockAlarmReceiver::class.java).apply {
            action = BlockAlarmReceiver.ACTION_DAY_CLOSE
            // The alarm is inexact, so it can land after midnight. Carrying the
            // date stops the prompt asking about a day that has not started.
            date?.let { putExtra(BlockAlarmReceiver.EXTRA_DAY, it.toString()) }
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Resolve the three-state notify setting.
     *
     * @return the lead time in minutes, or null when this block is silent.
     */
    private fun leadMinutes(block: BlockEntity, cfg: com.tanisman.tracker.data.repo.AppConfig): Int? {
        val setting = block.notify
        val resolved = when {
            setting == "off" -> return null
            setting.startsWith("T-") -> setting
            // `default` follows the config, so changing the config moves it.
            else -> when (block.type) {
                "study" -> cfg.notifyDefaults.study
                "task" -> cfg.notifyDefaults.task
                "sport" -> cfg.notifyDefaults.sport
                "film" -> cfg.notifyDefaults.film
                "social" -> cfg.notifyDefaults.social
                "prayer" -> cfg.notifyDefaults.prayer
                "meal" -> cfg.notifyDefaults.meal
                "routine" -> cfg.notifyDefaults.routine
                else -> cfg.notifyDefaults.fixed
            }
        }
        if (resolved == "off") return null
        return resolved.removePrefix("T-").toIntOrNull()
    }

    private fun schedule(
        blockId: String,
        at: LocalDateTime,
        title: String,
        startsAt: String,
        leadMinutes: Int,
    ) {
        val manager = alarmManager ?: return
        val triggerAt = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val intent = alarmIntent(blockId, title, startsAt, leadMinutes)

        // An exact alarm needs permission from Android 12; without it an
        // inexact alarm still fires, just later. A reminder that arrives a few
        // minutes late is far better than one that never arrives.
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
            }
        }
    }

    fun cancel(blockId: String) {
        alarmManager?.cancel(alarmIntent(blockId, "", "", 0))
    }

    private fun alarmIntent(
        blockId: String,
        title: String,
        startsAt: String,
        leadMinutes: Int,
    ): PendingIntent = PendingIntent.getBroadcast(
        context,
        blockId.hashCode(),
        Intent(context, BlockAlarmReceiver::class.java).apply {
            action = BlockAlarmReceiver.ACTION_FIRE
            putExtra(Notifications.EXTRA_BLOCK_ID, blockId)
            putExtra(BlockAlarmReceiver.EXTRA_TITLE, title)
            putExtra(BlockAlarmReceiver.EXTRA_STARTS_AT, startsAt)
            putExtra(BlockAlarmReceiver.EXTRA_LEAD, leadMinutes)
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
