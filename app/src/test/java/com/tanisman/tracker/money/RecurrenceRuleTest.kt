package com.tanisman.tracker.money

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.repo.RecurrenceRule
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Test

/**
 * The RRULE subset a personal ledger needs (P4).
 *
 * The cases that matter are the ones a naive implementation gets wrong: month
 * end, a day the month does not have, and an interval that must not drift.
 */
class RecurrenceRuleTest {

    private fun on(d: String) = LocalDate.parse(d)

    @Test
    fun `monthly on a fixed day`() {
        val rule = RecurrenceRule.parse("FREQ=MONTHLY;BYMONTHDAY=5")!!
        val start = on("2026-09-01")
        assertThat(rule.next(start, on("2026-09-01"))).isEqualTo(on("2026-09-05"))
        assertThat(rule.next(start, on("2026-09-05"))).isEqualTo(on("2026-10-05"))
        assertThat(rule.next(start, on("2026-12-05"))).isEqualTo(on("2027-01-05"))
    }

    /** A salary at month end cannot be written as a fixed day. */
    @Test
    fun `month end follows the length of each month`() {
        val rule = RecurrenceRule.monthlyAtEnd()
        val start = on("2026-01-01")
        assertThat(rule.next(start, on("2026-01-01"))).isEqualTo(on("2026-01-31"))
        assertThat(rule.next(start, on("2026-01-31"))).isEqualTo(on("2026-02-28"))
        assertThat(rule.next(start, on("2028-01-31"))).isEqualTo(on("2028-02-29"))
    }

    /**
     * The 31st of a 30-day month produces nothing rather than sliding to the
     * 30th. A clamped date lands on a day the rule did not name, and a bill
     * would then post a day early every other month.
     */
    @Test
    fun `a day the month does not have is skipped, not clamped`() {
        val rule = RecurrenceRule.parse("FREQ=MONTHLY;BYMONTHDAY=31")!!
        val start = on("2026-01-01")
        assertThat(rule.next(start, on("2026-01-31"))).isEqualTo(on("2026-03-31"))
    }

    @Test
    fun `weekly on named days`() {
        val rule = RecurrenceRule.parse("FREQ=WEEKLY;BYDAY=MO,FR")!!
        val start = on("2026-09-07") // a Monday
        assertThat(rule.next(start, on("2026-09-07"))).isEqualTo(on("2026-09-11"))
        assertThat(rule.next(start, on("2026-09-11"))).isEqualTo(on("2026-09-14"))
    }

    @Test
    fun `an interval does not drift`() {
        val rule = RecurrenceRule.parse("FREQ=WEEKLY;INTERVAL=2;BYDAY=FR")!!
        val start = on("2026-09-07")
        val first = rule.next(start, start)!!
        val second = rule.next(start, first)!!
        assertThat(first.dayOfWeek).isEqualTo(DayOfWeek.FRIDAY)
        assertThat(second).isEqualTo(first.plusWeeks(2))
    }

    /** RFC 5545 fills the unspecified month from DTSTART, not from January. */
    @Test
    fun `yearly takes its month from the start date`() {
        val rule = RecurrenceRule.parse("FREQ=YEARLY;BYMONTHDAY=15")!!
        val start = on("2026-03-01")
        val first = rule.next(start, on("2026-03-01"))!!
        assertThat(first).isEqualTo(on("2026-03-15"))
        assertThat(rule.next(start, first)).isEqualTo(on("2027-03-15"))
    }

    @Test
    fun `yearly with no BYMONTHDAY repeats the start date`() {
        val rule = RecurrenceRule.parse("FREQ=YEARLY")!!
        val start = on("2026-06-21")
        assertThat(rule.next(start, start)).isEqualTo(on("2027-06-21"))
    }

    @Test
    fun `BYMONTH overrides the month from the start date`() {
        val rule = RecurrenceRule.parse("FREQ=YEARLY;BYMONTH=11;BYMONTHDAY=1")!!
        val start = on("2026-03-01")
        assertThat(rule.next(start, start)).isEqualTo(on("2026-11-01"))
    }

    @Test
    fun `UNTIL ends the series`() {
        val rule = RecurrenceRule.parse("FREQ=MONTHLY;BYMONTHDAY=5;UNTIL=20261105")!!
        val start = on("2026-09-01")
        assertThat(rule.next(start, on("2026-10-05"))).isEqualTo(on("2026-11-05"))
        assertThat(rule.next(start, on("2026-11-05"))).isNull()
    }

    @Test
    fun `COUNT ends the series`() {
        val rule = RecurrenceRule.parse("FREQ=MONTHLY;BYMONTHDAY=5;COUNT=2")!!
        val start = on("2026-09-01")
        assertThat(rule.next(start, on("2026-09-05"))).isEqualTo(on("2026-10-05"))
        assertThat(rule.next(start, on("2026-10-05"))).isNull()
    }

    @Test
    fun `a BYDAY with an ordinal prefix still names its day`() {
        val rule = RecurrenceRule.parse("FREQ=MONTHLY;BYDAY=2FR")!!
        assertThat(rule.byDay).containsExactly(DayOfWeek.FRIDAY)
    }

    @Test
    fun `an unknown frequency is refused rather than guessed`() {
        assertThat(RecurrenceRule.parse("FREQ=HOURLY")).isNull()
        assertThat(RecurrenceRule.parse("")).isNull()
        assertThat(RecurrenceRule.parse("nonsense")).isNull()
    }

    @Test
    fun `the RRULE prefix is tolerated`() {
        assertThat(RecurrenceRule.parse("RRULE:FREQ=DAILY")).isNotNull()
    }

    @Test
    fun `a rule round trips through its string form`() {
        val rule = RecurrenceRule.parse("FREQ=MONTHLY;INTERVAL=3;BYMONTHDAY=1,15;COUNT=4")!!
        assertThat(RecurrenceRule.parse(rule.toRruleString())).isEqualTo(rule)
    }

    @Test
    fun `a malformed rule terminates instead of looping`() {
        // BYMONTHDAY=30 in a February-only search still has to end.
        val rule = RecurrenceRule.parse("FREQ=YEARLY;BYMONTHDAY=30;UNTIL=19990101")!!
        assertThat(rule.next(on("2026-02-01"), on("2026-02-01"))).isNull()
    }
}
