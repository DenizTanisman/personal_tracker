package com.tanisman.tracker.ui.common

import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** Turkish locale, because every label in this app is Turkish. */
val TR: Locale = Locale.forLanguageTag("tr-TR")

/**
 * Money formatting.
 *
 * The whole app carries kuruş as `Long`; this is the only place that turns one
 * into text, so a figure can never be shown at the wrong scale by accident.
 */
object Money {
    fun format(minor: Long, withSign: Boolean = false): String {
        val negative = minor < 0
        val abs = kotlin.math.abs(minor)
        val lira = abs / 100
        val kurus = abs % 100
        val grouped = lira.toString().reversed().chunked(3).joinToString(".").reversed()
        val sign = when {
            negative -> "−"
            withSign -> "+"
            else -> ""
        }
        return "$sign$grouped,${"%02d".format(kurus)} ₺"
    }

    /** Compact form for widgets, where width is scarce. */
    fun compact(minor: Long): String {
        val lira = minor / 100
        return when {
            kotlin.math.abs(lira) >= 1_000_000 -> "%.1fM ₺".format(lira / 1_000_000.0)
            kotlin.math.abs(lira) >= 1_000 -> "%.1fk ₺".format(lira / 1_000.0)
            else -> "$lira ₺"
        }
    }

    /**
     * Parse user input in lira.
     *
     * Turkish writes `1.234,56` — dot for thousands, comma for decimals — but
     * the same person on an English keyboard types `1234.56` and means the same
     * amount. Getting this wrong is a factor of one hundred on the figure the
     * user is about to commit, so the rule is explicit rather than lenient:
     *
     * * a comma anywhere means Turkish notation: dots are thousands separators,
     *   the comma is the decimal point;
     * * with no comma, a single dot followed by one or two digits is a decimal
     *   point (`1234.5`, `1234.56`);
     * * with no comma, anything else is a thousands separator (`1.234`,
     *   `1.234.567`), which is what the Turkish convention says.
     */
    fun parse(input: String): Long? {
        val cleaned = input.trim().replace(" ", "").replace("₺", "").replace("\u00A0", "")
        if (cleaned.isEmpty()) return null
        if (!cleaned.any { it.isDigit() }) return null

        val normalised = when {
            cleaned.contains(',') -> cleaned.replace(".", "").replace(',', '.')
            DECIMAL_DOT.matches(cleaned) -> cleaned
            else -> cleaned.replace(".", "")
        }
        val value = normalised.toDoubleOrNull() ?: return null
        // Round rather than truncate: half a kuruş lost on every entry is a
        // visible drift across a year of them.
        return Math.round(value * 100)
    }

    /** A single dot with one or two digits after it, and nothing else. */
    private val DECIMAL_DOT = Regex("^-?\\d+\\.\\d{1,2}$")
}

object Dates {
    fun dayLabel(date: LocalDate): String =
        "${date.dayOfMonth} ${date.month.getDisplayName(TextStyle.FULL, TR)}"

    fun shortDay(date: LocalDate): String =
        "${date.dayOfWeek.getDisplayName(TextStyle.SHORT, TR)} ${date.dayOfMonth}"

    fun weekdayFull(date: LocalDate): String = date.dayOfWeek.getDisplayName(TextStyle.FULL, TR)

    fun ddmm(date: LocalDate): String = "%02d.%02d".format(date.dayOfMonth, date.monthValue)

    /** `25 Eki` — day and abbreviated month, for widget rows where space is scarce. */
    fun shortDate(date: LocalDate): String =
        "${date.dayOfMonth} ${date.month.getDisplayName(TextStyle.SHORT, TR)}"

    fun relative(date: LocalDate, today: LocalDate = LocalDate.now()): String {
        val days = date.toEpochDay() - today.toEpochDay()
        return when {
            days == 0L -> "bugün"
            days == 1L -> "yarın"
            days == -1L -> "dün"
            days in 2..6 -> "$days gün sonra"
            days in -6..-2 -> "${-days} gün önce"
            else -> ddmm(date)
        }
    }
}

fun minutesToLabel(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0 -> "$m dk"
        m == 0 -> "$h sa"
        else -> "$h sa $m dk"
    }
}

fun hhmm(minutes: Int): String {
    val m = ((minutes % 1440) + 1440) % 1440
    return "%02d:%02d".format(m / 60, m % 60)
}
