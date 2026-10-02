package com.tanisman.tracker.repo

import com.tanisman.tracker.data.db.entity.ReminderEntity
import com.tanisman.tracker.data.repo.ReminderSchedule
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The breathing reminder, as specified: every hour from 10:00 to 22:00, for a
 * month. Every assertion here is a way that rule can be one firing wrong
 * without anybody noticing for a week.
 */
class ReminderScheduleTest {

    private fun breathing(
        start: String = "2026-09-10",
        end: String? = "2026-10-09",
        from: String = "10:00",
        to: String = "22:00",
        every: Int = 60,
        days: String = "",
        active: Boolean = true,
    ) = ReminderEntity(
        id = "seed-breath-v1",
        label = "Nefes",
        text = "10x derin sakin nefes. Omuz çene rahatla",
        startDate = start,
        endDate = end,
        startTime = from,
        endTime = to,
        intervalMin = every,
        days = days,
        silent = false,
        active = active,
        createdAt = "2026-09-10T09:00:00Z",
    )

    @Test
    fun `fires hourly from ten to twenty two inclusive`() {
        val times = ReminderSchedule.firingsOn(breathing())
        assertEquals(13, times.size)
        assertEquals(LocalTime.of(10, 0), times.first())
        // The end of the window fires. "Between 10 and 22" that stops at 21:00
        // is a rule and an implementation disagreeing by one a day.
        assertEquals(LocalTime.of(22, 0), times.last())
    }

    @Test
    fun `a partial interval does not overshoot the window`() {
        val times = ReminderSchedule.firingsOn(breathing(from = "10:00", to = "11:30", every = 45))
        assertEquals(listOf(LocalTime.of(10, 0), LocalTime.of(10, 45), LocalTime.of(11, 30)), times)
    }

    @Test
    fun `next firing is strictly after now`() {
        val at1000 = LocalDateTime.of(2026, 9, 10, 10, 0)
        // Not 10:00 again: this is called from the alarm that just fired, and
        // returning the same instant arms an alarm that fires immediately for
        // ever.
        assertEquals(LocalDateTime.of(2026, 9, 10, 11, 0), ReminderSchedule.nextFiring(breathing(), at1000))
    }

    @Test
    fun `before the window the same day is used, not tomorrow`() {
        val early = LocalDateTime.of(2026, 9, 10, 7, 30)
        assertEquals(LocalDateTime.of(2026, 9, 10, 10, 0), ReminderSchedule.nextFiring(breathing(), early))
    }

    @Test
    fun `after the window it rolls to the next morning`() {
        val late = LocalDateTime.of(2026, 9, 10, 23, 15)
        assertEquals(LocalDateTime.of(2026, 9, 11, 10, 0), ReminderSchedule.nextFiring(breathing(), late))
    }

    @Test
    fun `a reminder that starts tomorrow does not fire today`() {
        val now = LocalDateTime.of(2026, 9, 10, 12, 0)
        val next = ReminderSchedule.nextFiring(breathing(start = "2026-09-11"), now)
        assertEquals(LocalDateTime.of(2026, 9, 11, 10, 0), next)
    }

    @Test
    fun `the month ends on the last day, inclusive`() {
        val reminder = breathing(start = "2026-09-10", end = "2026-10-09")
        // Thirty days counted from the tenth ends on the ninth, and that day
        // still fires.
        assertTrue(ReminderSchedule.runsOn(reminder, LocalDate.of(2026, 10, 9)))
        assertFalse(ReminderSchedule.runsOn(reminder, LocalDate.of(2026, 10, 10)))

        val lastMorning = LocalDateTime.of(2026, 10, 9, 9, 0)
        assertEquals(LocalDateTime.of(2026, 10, 9, 10, 0), ReminderSchedule.nextFiring(reminder, lastMorning))

        // And then it stops, rather than quietly running for ever.
        assertNull(ReminderSchedule.nextFiring(reminder, LocalDateTime.of(2026, 10, 9, 22, 1)))
    }

    @Test
    fun `an inactive reminder never fires`() {
        assertFalse(ReminderSchedule.runsOn(breathing(active = false), LocalDate.of(2026, 9, 10)))
    }

    @Test
    fun `weekday restriction is honoured`() {
        // 2026-09-10 is a Thursday, 2026-09-12 a Saturday.
        val weekdaysOnly = breathing(days = "mon,tue,wed,thu,fri")
        assertTrue(ReminderSchedule.runsOn(weekdaysOnly, LocalDate.of(2026, 9, 10)))
        assertFalse(ReminderSchedule.runsOn(weekdaysOnly, LocalDate.of(2026, 9, 12)))
        assertEquals(
            LocalDateTime.of(2026, 9, 14, 10, 0),
            ReminderSchedule.nextFiring(weekdaysOnly, LocalDateTime.of(2026, 9, 11, 23, 0)),
        )
    }

    @Test
    fun `a nonsensical window yields nothing rather than looping`() {
        assertEquals(emptyList<LocalTime>(), ReminderSchedule.firingsOn(breathing(from = "22:00", to = "10:00")))
        assertEquals(emptyList<LocalTime>(), ReminderSchedule.firingsOn(breathing(every = 0)))
        assertNull(ReminderSchedule.nextFiring(breathing(every = 0), LocalDateTime.of(2026, 9, 10, 9, 0)))
    }

    @Test
    fun `no end date means it keeps going`() {
        val forever = breathing(end = null)
        assertTrue(ReminderSchedule.runsOn(forever, LocalDate.of(2030, 1, 1)))
    }

    @Test
    fun `remaining today counts only what is still ahead`() {
        val noon = LocalDateTime.of(2026, 9, 10, 12, 0)
        // 13:00 through 22:00 inclusive.
        assertEquals(10, ReminderSchedule.remainingToday(breathing(), noon))
    }
}
