package com.tanisman.tracker.notify

import android.app.Notification
import com.tanisman.tracker.data.repo.AppConfig
import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.PlanRepository
import com.tanisman.tracker.data.repo.PrayerConfig
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * When the app says the pasted timetable is running out, and when it says
 * nothing (D-068).
 *
 * Both halves matter. A reminder that never fires leaves the user's published
 * times silently replaced by the computation a month from now; one that fires
 * when it should not is a notification about a choice the user already made.
 */
class PrayerTableWatchdogTest {

    private val today = LocalDate.of(2026, 9, 12)
    private val notification = mockk<Notification>()

    private fun watchdog(
        coverage: PlanRepository.PrayerTableCoverage,
        leadDays: Int = 7,
    ): Pair<PrayerTableWatchdog, Notifications> {
        val plan = mockk<PlanRepository>()
        coEvery { plan.prayerTableCoverage(today) } returns coverage
        val config = mockk<ConfigRepository>()
        every { config.current() } returns
            AppConfig(prayer = PrayerConfig(tableLeadDays = leadDays))
        val notifications = mockk<Notifications>(relaxed = true)
        every { notifications.prayerTableLow(any(), any()) } returns notification
        return PrayerTableWatchdog(plan, config, notifications) to notifications
    }

    @Test
    fun `a list running out inside the lead window is announced`() {
        val (watchdog, notifications) = watchdog(
            PlanRepository.PrayerTableCoverage(
                present = true,
                daysLeft = 5,
                lastCovered = LocalDate.of(2026, 9, 16),
            ),
        )
        runTest { assertEquals(5, watchdog.refresh(today)) }
        verify { notifications.prayerTableLow(5, "2026-09-16") }
        verify { notifications.post(Notifications.PRAYER_TABLE_ID, notification) }
    }

    @Test
    fun `a list with a month left says nothing`() {
        val (watchdog, notifications) = watchdog(
            PlanRepository.PrayerTableCoverage(
                present = true,
                daysLeft = 30,
                lastCovered = LocalDate.of(2026, 10, 11),
            ),
        )
        runTest { assertEquals(30, watchdog.refresh(today)) }
        verify(exactly = 0) { notifications.post(any(), any()) }
        verify { notifications.cancel(Notifications.PRAYER_TABLE_ID) }
    }

    @Test
    fun `no list at all is not a warning`() {
        // The computation is the normal case, not a fallback. Someone who never
        // pasted a table is not missing anything, and telling them daily that
        // they have no table would be nagging them for their own choice.
        val (watchdog, notifications) = watchdog(
            PlanRepository.PrayerTableCoverage(present = false, daysLeft = 0, lastCovered = null),
        )
        runTest { assertNull(watchdog.refresh(today)) }
        verify(exactly = 0) { notifications.post(any(), any()) }
    }

    @Test
    fun `once the list has run out the reminder stops`() {
        // Not "keep shouting louder". Coverage of zero means the computed times
        // are already in use and there is nothing left to top up in time; a
        // notification repeated every morning about a settled state is clutter.
        val (watchdog, notifications) = watchdog(
            PlanRepository.PrayerTableCoverage(present = true, daysLeft = 0, lastCovered = null),
        )
        runTest { assertEquals(0, watchdog.refresh(today)) }
        verify(exactly = 0) { notifications.post(any(), any()) }
        verify { notifications.cancel(Notifications.PRAYER_TABLE_ID) }
    }

    @Test
    fun `a lead of zero turns the reminder off`() {
        val (watchdog, notifications) = watchdog(
            PlanRepository.PrayerTableCoverage(
                present = true,
                daysLeft = 1,
                lastCovered = today,
            ),
            leadDays = 0,
        )
        runTest { assertNull(watchdog.refresh(today)) }
        verify(exactly = 0) { notifications.post(any(), any()) }
    }

    @Test
    fun `the last day inside the window still counts`() {
        // Off-by-one at the boundary is the difference between seven days of
        // warning and six.
        val (watchdog, notifications) = watchdog(
            PlanRepository.PrayerTableCoverage(
                present = true,
                daysLeft = 7,
                lastCovered = LocalDate.of(2026, 9, 18),
            ),
        )
        runTest { watchdog.refresh(today) }
        verify { notifications.post(Notifications.PRAYER_TABLE_ID, notification) }
    }
}
