package com.tanisman.tracker.widget

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The quarter widget's whole reason for existing is the sentence "you are
 * behind on this subject". These are the ways that sentence can be wrong.
 */
class ChartMathTest {

    private fun ms(hours: Double, week: Int, done: Boolean) =
        ChartMath.MilestonePace(hours, week, done)

    @Test
    fun `pace is weighted by hours, not by milestone count`() {
        // Four of ten done — but they were the two-hour ones, and the six left
        // are twelve-hour ones. Counting milestones would call this 40%.
        val subject = List(4) { ms(2.0, it + 1, true) } + List(6) { ms(12.0, it + 5, false) }
        val pace = ChartMath.pace(subject, currentWeek = 5, weekFraction = 0.0)
        assertEquals(10, pace.actualPct)
    }

    @Test
    fun `expected includes a fraction of the current week`() {
        // Ten equal milestones, one per week. At the exact start of week 3, two
        // are due; halfway through week 3, two and a half.
        val subject = List(10) { ms(10.0, it + 1, false) }
        assertEquals(20, ChartMath.pace(subject, 3, 0.0).expectedPct)
        assertEquals(25, ChartMath.pace(subject, 3, 0.5).expectedPct)
        assertEquals(30, ChartMath.pace(subject, 3, 1.0).expectedPct)
    }

    @Test
    fun `delta is in hours, negative when behind`() {
        val subject = List(10) { ms(10.0, it + 1, it < 1) }
        val pace = ChartMath.pace(subject, currentWeek = 4, weekFraction = 0.0)
        // 10% done, 30% expected, 100 total hours: twenty hours behind, which
        // is a fifth of the subject — past the 10% warning and short of the
        // 25% that makes it critical.
        assertEquals(-20.0, pace.deltaHours, 0.001)
        assertEquals(ChartMath.PaceStatus.BEHIND, pace.status)
    }

    @Test
    fun `thresholds are ten and twenty five percent of the subject's hours`() {
        val total = 100.0
        fun statusFor(donePct: Int, expectedWeek: Int): ChartMath.PaceStatus {
            val subject = List(10) { ms(total / 10, it + 1, it < donePct / 10) }
            return ChartMath.pace(subject, expectedWeek, 0.0).status
        }
        // 20% done against 30% expected: 10 hours behind on 100, exactly at the
        // boundary, which is not "more than 10%".
        assertEquals(ChartMath.PaceStatus.ON_TRACK, statusFor(20, 3))
        // 20% against 40%: 20 hours behind, past 10% and short of 25%.
        assertEquals(ChartMath.PaceStatus.BEHIND, statusFor(20, 5))
        // 20% against 60%: 40 hours behind.
        assertEquals(ChartMath.PaceStatus.FAR_BEHIND, statusFor(20, 7))
    }

    @Test
    fun `being ahead reads as on track, never as ahead`() {
        // A subject can only be ahead by taking hours from another one, so the
        // widget has no state that rewards it.
        val subject = List(10) { ms(10.0, it + 1, it < 8) }
        val pace = ChartMath.pace(subject, currentWeek = 3, weekFraction = 0.0)
        assertTrue(pace.deltaHours > 0)
        assertEquals(ChartMath.PaceStatus.ON_TRACK, pace.status)
    }

    @Test
    fun `a subject that has not started says so, rather than on track`() {
        val subject = List(10) { ms(5.0, it + 6, false) }
        val pace = ChartMath.pace(subject, currentWeek = 3, weekFraction = 0.5)
        assertEquals(ChartMath.PaceStatus.NOT_STARTED, pace.status)
        assertEquals(6, pace.startsWeek)
    }

    @Test
    fun `a subject with work already done is not not-started`() {
        val subject = List(10) { ms(5.0, it + 6, it == 0) }
        val pace = ChartMath.pace(subject, currentWeek = 3, weekFraction = 0.5)
        assertEquals(ChartMath.PaceStatus.ON_TRACK, pace.status)
    }

    @Test
    fun `an empty subject does not divide by zero`() {
        val pace = ChartMath.pace(emptyList(), currentWeek = 4, weekFraction = 0.5)
        assertEquals(0, pace.actualPct)
        assertEquals(ChartMath.PaceStatus.NOT_STARTED, pace.status)
    }

    @Test
    fun `week of quarter counts from the start date`() {
        val start = LocalDate.of(2026, 9, 21)
        assertEquals(1, ChartMath.weekOfQuarter(start, 12, start.atTime(9, 0)).first)
        assertEquals(1, ChartMath.weekOfQuarter(start, 12, start.plusDays(6).atTime(9, 0)).first)
        assertEquals(2, ChartMath.weekOfQuarter(start, 12, start.plusDays(7).atTime(9, 0)).first)
        assertEquals(12, ChartMath.weekOfQuarter(start, 12, start.plusWeeks(11).atTime(9, 0)).first)
    }

    @Test
    fun `a date past the quarter clamps instead of reporting week thirteen`() {
        val start = LocalDate.of(2026, 9, 21)
        val (week, fraction) = ChartMath.weekOfQuarter(start, 12, start.plusWeeks(20).atTime(9, 0))
        // Otherwise every subject would read catastrophically behind the day
        // after the quarter ended.
        assertEquals(12, week)
        assertEquals(1.0, fraction, 0.001)
    }

    @Test
    fun `week fraction advances daily, not weekly`() {
        val start = LocalDate.of(2026, 9, 21)
        val monday = ChartMath.weekOfQuarter(start, 12, start.atTime(0, 0)).second
        val thursday = ChartMath.weekOfQuarter(start, 12, start.plusDays(3).atTime(0, 0)).second
        assertEquals(0.0, monday, 0.001)
        assertEquals(3.0 / 7.0, thursday, 0.001)
    }

    @Test
    fun `over budget bars cap rather than rescaling the strip`() {
        assertEquals(1.0, ChartMath.barFraction(30.0, 22.0), 0.001)
        assertEquals(8.0, ChartMath.overflow(30.0, 22.0), 0.001)
        assertEquals(0.0, ChartMath.overflow(20.0, 22.0), 0.001)
        assertEquals(0.0, ChartMath.barFraction(10.0, 0.0), 0.001)
    }

    @Test
    fun `adherence with nothing elapsed is unknown, not zero`() {
        // Monday 09:00. "0%" would say the week has already been failed.
        assertNull(ChartMath.adherencePct(done = 0, elapsed = 0))
        assertEquals(0, ChartMath.adherencePct(done = 0, elapsed = 4))
        assertEquals(81, ChartMath.adherencePct(done = 13, elapsed = 16))
    }

    @Test
    fun `column fractions scale against the busiest day`() {
        val (done, missed, planned) = ChartMath.columnFractions(240, 60, 0, maxMin = 600)
        assertEquals(0.4, done, 0.001)
        assertEquals(0.1, missed, 0.001)
        assertEquals(0.0, planned, 0.001)
        assertEquals(Triple(0.0, 0.0, 0.0), ChartMath.columnFractions(0, 0, 0, 0))
    }

    /**
     * Grouping is what keeps a widget from failing outright.
     *
     * Glance throws on a container's eleventh child and the throw takes the
     * whole widget with it, leaving an empty rectangle on the home screen. Four
     * places were over the line: a thirteen-cell day column, a twelve-cell week
     * bar, a twenty-segment meter and a row with one child per week of an
     * eighteen-week quarter.
     */
    @Test
    fun `no group is ever over the container limit`() {
        // Up to a hundred, which is what one level of nesting holds: ten groups
        // of ten. Every caller is far inside it — a quarter has eighteen weeks,
        // the meter has twenty segments, a day has a few dozen blocks — and the
        // one that could grow caps itself (DayPlanLayout.MAX_SLOTS).
        for (count in 0..100) {
            val groups = ChartMath.evenGroups(count)
            groups.forEach {
                assertTrue("group of $it from $count", it <= ChartMath.MAX_CONTAINER_CHILDREN)
            }
            assertTrue(
                "$count needed ${groups.size} groups",
                groups.size <= ChartMath.MAX_CONTAINER_CHILDREN,
            )
            assertEquals(count, groups.sum())
        }
    }

    @Test
    fun `groups are as even as they can be`() {
        // Evenness is not tidiness. Each group gets an equal share of the
        // width, so eighteen split as 10 and 8 would draw the last eight weeks
        // wider than the first ten. Split as 9 and 9 every week is the same.
        assertEquals(listOf(9, 9), ChartMath.evenGroups(18))
        assertEquals(listOf(10, 10), ChartMath.evenGroups(20))
        assertEquals(listOf(7, 7, 7), ChartMath.evenGroups(21))
        for (count in 1..100) {
            val groups = ChartMath.evenGroups(count)
            assertTrue("$count -> $groups", groups.max() - groups.min() <= 1)
        }
    }

    @Test
    fun `a count inside the limit is left as one group`() {
        assertEquals(listOf(7), ChartMath.evenGroups(7))
        assertEquals(listOf(10), ChartMath.evenGroups(10))
        assertEquals(emptyList<Int>(), ChartMath.evenGroups(0))
    }

    @Test
    fun `splitting a list keeps its order and every element`() {
        val items = (1..23).toList()
        val groups = ChartMath.inEvenGroups(items)
        assertEquals(items, groups.flatten())
        groups.forEach { assertTrue(it.size <= ChartMath.MAX_CONTAINER_CHILDREN) }
    }
}
