package com.tanisman.tracker.data.repo

import com.tanisman.tracker.data.db.entity.ReminderEntity
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * When a standing reminder fires.
 *
 * Pure, and deliberately separate from the scheduler that arms the alarms.
 * "Every hour between 10:00 and 22:00 for a month" is a rule with several ways
 * to be subtly wrong — the last firing inside or outside the window, a reminder
 * that starts today at 14:00 firing retroactively at 10:00, the day the range
 * ends firing anyway — and none of those are things anyone should have to boot
 * an emulator and wait an hour to check.
 */
object ReminderSchedule {

    /** `mon`..`sun`, matching the week contract's vocabulary. */
    private val DAY_NAMES = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

    /**
     * How far ahead [nextFiring] will look before giving up.
     *
     * A reminder whose weekday set never matches, or whose window is empty,
     * would otherwise walk the calendar forever inside an alarm callback.
     */
    private const val SEARCH_HORIZON_DAYS = 400L

    /**
     * Every time of day this reminder fires, in order.
     *
     * The end of the window is inclusive: "between 10 and 22" with an hourly
     * interval means the 22:00 one happens. Excluding it would make the stated
     * range and the observed behaviour disagree by one firing a day, which is
     * the kind of thing nobody notices for a week and then cannot unsee.
     */
    fun firingsOn(reminder: ReminderEntity): List<LocalTime> {
        val interval = reminder.intervalMin
        if (interval <= 0) return emptyList()
        val start = runCatching { LocalTime.parse(reminder.startTime) }.getOrNull() ?: return emptyList()
        val end = runCatching { LocalTime.parse(reminder.endTime) }.getOrNull() ?: return emptyList()
        val startMin = start.hour * 60 + start.minute
        val endMin = end.hour * 60 + end.minute
        if (endMin < startMin) return emptyList()

        val out = mutableListOf<LocalTime>()
        var m = startMin
        while (m <= endMin) {
            out += LocalTime.of(m / 60, m % 60)
            m += interval
        }
        return out
    }

    /** Whether the reminder is meant to fire at all on this calendar day. */
    fun runsOn(reminder: ReminderEntity, date: LocalDate): Boolean {
        if (!reminder.active) return false
        val from = runCatching { LocalDate.parse(reminder.startDate) }.getOrNull() ?: return false
        if (date < from) return false
        // `end_date` is inclusive: a reminder set for a month should fire on the
        // last day of that month, not stop the evening before.
        reminder.endDate?.let { raw ->
            val until = runCatching { LocalDate.parse(raw) }.getOrNull() ?: return false
            if (date > until) return false
        }
        if (reminder.days.isBlank()) return true
        val wanted = reminder.days.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        return DAY_NAMES[date.dayOfWeek.value - 1] in wanted
    }

    /**
     * The first firing strictly after [from], or null when the reminder is over.
     *
     * Strictly after, not at or after: this is called from the alarm that just
     * fired, and "at or after" would hand back the same instant and arm an
     * alarm that fires immediately, forever.
     */
    fun nextFiring(reminder: ReminderEntity, from: LocalDateTime): LocalDateTime? {
        val times = firingsOn(reminder)
        if (times.isEmpty()) return null

        val end = reminder.endDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        var date = maxOf(
            from.toLocalDate(),
            runCatching { LocalDate.parse(reminder.startDate) }.getOrNull() ?: from.toLocalDate(),
        )
        val horizon = from.toLocalDate().plusDays(SEARCH_HORIZON_DAYS)

        while (date <= horizon) {
            if (end != null && date > end) return null
            if (runsOn(reminder, date)) {
                times.firstOrNull { LocalDateTime.of(date, it) > from }
                    ?.let { return LocalDateTime.of(date, it) }
            }
            date = date.plusDays(1)
        }
        return null
    }

    /** How many times this reminder still has left to fire, capped for display. */
    fun remainingToday(reminder: ReminderEntity, now: LocalDateTime): Int {
        if (!runsOn(reminder, now.toLocalDate())) return 0
        return firingsOn(reminder).count { LocalDateTime.of(now.toLocalDate(), it) > now }
    }
}
