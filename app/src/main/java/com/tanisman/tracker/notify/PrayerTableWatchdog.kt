package com.tanisman.tracker.notify

import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.PlanRepository
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Saying that the pasted prayer timetable is about to run out, while there is
 * still time to paste the next one (D-068).
 *
 * The published table wins over the computation for the days it covers (D-063),
 * and a table is pasted a month at a time. So there is a date, a month away and
 * invisible until it arrives, when the app quietly stops using the mosque's
 * times and goes back to computing them. Nothing breaks — but the user chose
 * the published times for a reason, and losing them without being told is the
 * app deciding on their behalf.
 *
 * Three things keep this from becoming noise:
 *
 * - **It only speaks when there is a list.** A user who never pasted a table is
 *   not missing anything; the computation is the normal case, not a fallback.
 *   Nagging them about a feature they declined would be nagging them for their
 *   own choice.
 * - **One posting, replaced daily.** Same notification id every day, so seven
 *   days of warning is one line in the shade, not seven.
 * - **It stops when the list is gone.** Once the table has fully run out the
 *   reminder is cancelled: at that point the computation is simply what the app
 *   uses, and a standing notification about a resolved state is clutter.
 *
 * Deliberately not the [PlanCoverageWatchdog] pattern. That one is CMD-001 —
 * four alarms a day, undismissable, for a day with no plan at all. This is a
 * low-priority nudge about data going stale. Treating them the same would
 * either cry wolf here or go quiet there.
 */
@Singleton
class PrayerTableWatchdog @Inject constructor(
    private val plan: PlanRepository,
    private val config: ConfigRepository,
    private val notifications: Notifications,
) {

    /**
     * Recompute and post or cancel accordingly.
     *
     * Called at the midnight rollover — coverage shrinks by a day even when
     * nothing happens — and immediately after a table is pasted, so that
     * topping the list up clears the reminder at once rather than leaving it
     * standing until the next midnight.
     *
     * @return days of timetable left, or null when there is no list to warn about
     */
    suspend fun refresh(today: LocalDate = LocalDate.now()): Int? {
        val lead = config.current().prayer.tableLeadDays
        val coverage = plan.prayerTableCoverage(today)
        if (!coverage.present || lead <= 0) {
            notifications.cancel(Notifications.PRAYER_TABLE_ID)
            return null
        }
        // Run out entirely: there is nothing left to top up in time, and the
        // computed times are already in use. Saying so every day from here on
        // would be a notification about the steady state.
        if (coverage.daysLeft <= 0 || coverage.daysLeft > lead) {
            notifications.cancel(Notifications.PRAYER_TABLE_ID)
            return coverage.daysLeft
        }
        notifications.post(
            Notifications.PRAYER_TABLE_ID,
            notifications.prayerTableLow(coverage.daysLeft, coverage.lastCovered?.toString()),
        )
        return coverage.daysLeft
    }
}
