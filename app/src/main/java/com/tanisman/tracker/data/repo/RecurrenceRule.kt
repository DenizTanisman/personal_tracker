package com.tanisman.tracker.data.repo

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * The subset of RFC 5545 `RRULE` that a personal ledger needs.
 *
 * Rent on the fifth, a salary at month end, a subscription every year, an
 * allowance every other Friday. Supported: `FREQ`, `INTERVAL`, `BYMONTHDAY`,
 * `BYDAY`, `COUNT`, `UNTIL`. Anything else in the string is ignored rather than
 * rejected, so a rule copied from a calendar export still works for the parts
 * that matter.
 *
 * `BYMONTHDAY=-1` means the last day of the month, which is how a monthly
 * salary is usually expressed and cannot be written any other way.
 */
data class RecurrenceRule(
    val freq: Freq,
    val interval: Int = 1,
    val byMonthDay: List<Int> = emptyList(),
    val byMonth: List<Int> = emptyList(),
    val byDay: List<DayOfWeek> = emptyList(),
    val count: Int? = null,
    val until: LocalDate? = null,
) {
    enum class Freq { DAILY, WEEKLY, MONTHLY, YEARLY }

    /**
     * The first occurrence strictly after [after], starting the search from
     * [start].
     *
     * @return null when the rule has run out — `UNTIL` passed, or `COUNT`
     *   occurrences already produced.
     */
    fun next(start: LocalDate, after: LocalDate): LocalDate? {
        var produced = 0
        var candidate = start
        // A bounded walk: a rule that produces nothing within ten years of its
        // start is malformed, and looping forever on it would hang the worker.
        val limit = start.plusYears(MAX_LOOKAHEAD_YEARS)

        while (candidate <= limit) {
            for (occurrence in occurrencesIn(candidate, start)) {
                if (occurrence < start) continue
                if (until != null && occurrence > until) return null
                produced++
                if (count != null && produced > count) return null
                if (occurrence > after) return occurrence
            }
            candidate = advance(candidate)
        }
        return null
    }

    /**
     * Every occurrence inside the period that [anchor] falls in, in order.
     *
     * [start] stands in for `DTSTART`: RFC 5545 fills any field the rule leaves
     * unspecified from it, which is why a `FREQ=YEARLY;BYMONTHDAY=15` rule
     * starting in March recurs in March and not in January.
     */
    private fun occurrencesIn(anchor: LocalDate, start: LocalDate): List<LocalDate> = when (freq) {
        Freq.DAILY -> listOf(anchor)

        Freq.WEEKLY -> if (byDay.isEmpty()) {
            listOf(anchor)
        } else {
            val monday = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            byDay.map { day -> monday.with(TemporalAdjusters.nextOrSame(day)) }.sorted()
        }

        Freq.MONTHLY -> when {
            byMonthDay.isNotEmpty() -> byMonthDay.mapNotNull { dayOfMonth(anchor, it) }.sorted()
            byDay.isNotEmpty() -> byDay.map { anchor.with(TemporalAdjusters.firstInMonth(it)) }.sorted()
            else -> listOf(anchor)
        }

        Freq.YEARLY -> {
            val months = byMonth.ifEmpty { listOf(start.monthValue) }
            val days = byMonthDay.ifEmpty { listOf(start.dayOfMonth) }
            months
                .mapNotNull { month ->
                    runCatching { LocalDate.of(anchor.year, month, 1) }.getOrNull()
                }
                .flatMap { first -> days.mapNotNull { dayOfMonth(first, it) } }
                .sorted()
        }
    }

    /**
     * Resolve a `BYMONTHDAY` value against a month.
     *
     * A negative value counts back from the end, so `-1` is the last day. A
     * positive value that the month does not have — the 31st of February —
     * produces nothing rather than being clamped, because a clamped date lands
     * on a day the rule did not name.
     */
    private fun dayOfMonth(anchor: LocalDate, day: Int): LocalDate? {
        val length = anchor.lengthOfMonth()
        val resolved = if (day < 0) length + day + 1 else day
        return if (resolved in 1..length) anchor.withDayOfMonth(resolved) else null
    }

    private fun advance(from: LocalDate): LocalDate = when (freq) {
        Freq.DAILY -> from.plusDays(interval.toLong())
        Freq.WEEKLY -> from.plusWeeks(interval.toLong())
        Freq.MONTHLY -> from.withDayOfMonth(1).plusMonths(interval.toLong())
        Freq.YEARLY -> from.withDayOfYear(1).plusYears(interval.toLong())
    }

    fun toRruleString(): String = buildString {
        append("FREQ=").append(freq.name)
        if (interval != 1) append(";INTERVAL=").append(interval)
        if (byMonth.isNotEmpty()) append(";BYMONTH=").append(byMonth.joinToString(","))
        if (byMonthDay.isNotEmpty()) append(";BYMONTHDAY=").append(byMonthDay.joinToString(","))
        if (byDay.isNotEmpty()) append(";BYDAY=").append(byDay.joinToString(",") { it.toIcal() })
        count?.let { append(";COUNT=").append(it) }
        until?.let { append(";UNTIL=").append(it.toString().replace("-", "")) }
    }

    companion object {
        private const val MAX_LOOKAHEAD_YEARS = 10L

        private val ICAL_DAYS = mapOf(
            "MO" to DayOfWeek.MONDAY,
            "TU" to DayOfWeek.TUESDAY,
            "WE" to DayOfWeek.WEDNESDAY,
            "TH" to DayOfWeek.THURSDAY,
            "FR" to DayOfWeek.FRIDAY,
            "SA" to DayOfWeek.SATURDAY,
            "SU" to DayOfWeek.SUNDAY,
        )

        /** @return null when the string names no frequency this app understands. */
        fun parse(rrule: String): RecurrenceRule? {
            val parts = rrule
                .removePrefix("RRULE:")
                .split(';')
                .mapNotNull { part ->
                    val index = part.indexOf('=')
                    if (index <= 0) null else part.substring(0, index).uppercase() to
                        part.substring(index + 1)
                }
                .toMap()

            val freq = when (parts["FREQ"]?.uppercase()) {
                "DAILY" -> Freq.DAILY
                "WEEKLY" -> Freq.WEEKLY
                "MONTHLY" -> Freq.MONTHLY
                "YEARLY" -> Freq.YEARLY
                else -> return null
            }

            return RecurrenceRule(
                freq = freq,
                interval = parts["INTERVAL"]?.toIntOrNull()?.takeIf { it > 0 } ?: 1,
                byMonthDay = parts["BYMONTHDAY"]
                    ?.split(',')
                    ?.mapNotNull { it.trim().toIntOrNull() }
                    ?.filter { it in -31..31 && it != 0 }
                    .orEmpty(),
                byMonth = parts["BYMONTH"]
                    ?.split(',')
                    ?.mapNotNull { it.trim().toIntOrNull() }
                    ?.filter { it in 1..12 }
                    .orEmpty(),
                byDay = parts["BYDAY"]
                    ?.split(',')
                    // A BYDAY may carry an ordinal prefix such as "2FR"; the
                    // day is what this subset uses, and the ordinal is dropped.
                    ?.mapNotNull { ICAL_DAYS[it.trim().takeLast(2).uppercase()] }
                    .orEmpty(),
                count = parts["COUNT"]?.toIntOrNull()?.takeIf { it > 0 },
                until = parts["UNTIL"]?.let { raw ->
                    val digits = raw.take(8)
                    runCatching {
                        LocalDate.of(
                            digits.substring(0, 4).toInt(),
                            digits.substring(4, 6).toInt(),
                            digits.substring(6, 8).toInt(),
                        )
                    }.getOrNull()
                },
            )
        }

        /** Rent on a fixed day of the month, the commonest case by far. */
        fun monthlyOn(day: Int) = RecurrenceRule(Freq.MONTHLY, byMonthDay = listOf(day))

        /** A salary at month end, which no fixed day expresses correctly. */
        fun monthlyAtEnd() = RecurrenceRule(Freq.MONTHLY, byMonthDay = listOf(-1))
    }
}

private fun DayOfWeek.toIcal(): String = when (this) {
    DayOfWeek.MONDAY -> "MO"
    DayOfWeek.TUESDAY -> "TU"
    DayOfWeek.WEDNESDAY -> "WE"
    DayOfWeek.THURSDAY -> "TH"
    DayOfWeek.FRIDAY -> "FR"
    DayOfWeek.SATURDAY -> "SA"
    DayOfWeek.SUNDAY -> "SU"
}
