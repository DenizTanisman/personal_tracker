package com.tanisman.tracker.data.repo

import java.time.LocalDate

/**
 * Reading a list of fixed items the way one is actually written down.
 *
 * A person setting this app up does not have one subscription, they have
 * twelve, and they already have the list — in a note, in a message, in their
 * head as a block of lines. Entering twelve of them through a sheet with eight
 * fields each is ninety-six fields, which is how a ledger ends up half entered.
 *
 * So: the same shape as the prayer timetable (D-063). One line per item,
 * pipe-separated, forgiving about everything except the order of the columns:
 *
 * ```
 * gelir  | KYK             | 4000     | 6       | 2026-10-06 | 2027-05-31
 * gider  | Youtube Premium | 100      | 16      |            | 2027-05-31
 * gider  | Claude          | 120 USD  | 24      |            | 2027-05-31
 * gider  | kira            | 14750    | 6       |            |            | Faturalar
 * bütçe  | Yemek           | 350      | günlük
 * ```
 *
 * direction | name | amount [currency] | when | start | end | category. Only
 * the first four are required. The last is the group the item totals into when
 * that differs from its name: rent, the phone bill and the building charge are
 * three different things that all count as "Faturalar".
 *
 * A line that does not parse is skipped and counted, so a paste that half
 * worked says so rather than looking like it worked.
 */
object FixedItemText {

    /**
     * What a line is.
     *
     * A budget is not a transaction — nothing is scheduled and nothing is owed
     * — but it belongs in the same list, because "what comes in, what goes out
     * and what I expect to spend" is one thing in the user's head and one paste.
     */
    enum class Kind { INCOME, EXPENSE, BUDGET }

    data class Item(
        val kind: Kind,
        /** What the item is called. */
        val name: String,
        /** What it totals into; the name itself when no group was given. */
        val category: String,
        /** Minor units of [currency]. */
        val amount: Long,
        /** Null for lira, which is the normal case. */
        val currency: String?,
        val period: Period,
        /** 1..31 for [Period.MONTHLY_DAY], ignored otherwise. */
        val dayOfMonth: Int,
        val start: LocalDate?,
        val end: LocalDate?,
    ) {
        val income: Boolean get() = kind == Kind.INCOME
    }

    enum class Period { MONTHLY_DAY, MONTHLY_END, WEEKLY, DAILY, YEARLY }

    data class Parsed(val items: List<Item>, val skipped: List<String>)

    private val INCOME_WORDS = setOf("gelir", "in", "income", "+")
    private val EXPENSE_WORDS = setOf("gider", "out", "expense", "harcama", "-")
    private val BUDGET_WORDS = setOf("bütçe", "butce", "budget", "beklenen", "=")

    private val CURRENCY_WORDS = mapOf(
        "usd" to "USD", "dolar" to "USD", "$" to "USD",
        "eur" to "EUR", "euro" to "EUR", "€" to "EUR",
        "try" to null, "tl" to null, "₺" to null, "lira" to null,
    )

    fun parse(text: String): Parsed {
        val items = mutableListOf<Item>()
        val skipped = mutableListOf<String>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val item = parseLine(line)
            if (item == null) skipped += line else items += item
        }
        return Parsed(items, skipped)
    }

    private fun parseLine(line: String): Item? {
        val cells = line.split("|").map { it.trim() }
        if (cells.size < 4) return null

        val kind = when (cells[0].lowercase()) {
            in INCOME_WORDS -> Kind.INCOME
            in EXPENSE_WORDS -> Kind.EXPENSE
            in BUDGET_WORDS -> Kind.BUDGET
            else -> return null
        }
        val name = cells[1].takeIf { it.isNotBlank() } ?: return null

        // "120 USD", "120$", "4.000", "1.234,50" — the number and, optionally,
        // what it is quoted in.
        val amountCell = cells[2]
        var currency: String? = null
        for ((word, code) in CURRENCY_WORDS) {
            if (amountCell.contains(word, ignoreCase = true)) {
                currency = code
                break
            }
        }
        val amount = parseAmount(amountCell) ?: return null
        if (amount <= 0) return null

        val (period, day) = parseWhen(cells[3]) ?: return null
        val start = cells.getOrNull(4)?.takeIf { it.isNotBlank() }?.let { parseDate(it) ?: return null }
        val end = cells.getOrNull(5)?.takeIf { it.isNotBlank() }?.let { parseDate(it) ?: return null }
        if (start != null && end != null && end < start) return null
        val category = cells.getOrNull(6)?.takeIf { it.isNotBlank() } ?: name

        return Item(kind, name, category, amount, currency, period, day, start, end)
    }

    /**
     * "4.000" is four thousand and "1.234,50" is a thousand-odd: a dot groups
     * thousands here and a comma is the decimal point, which is the opposite of
     * what [String.toDouble] assumes. Getting this backwards turns four thousand
     * lira into four.
     */
    private fun parseAmount(cell: String): Long? {
        val digits = cell.filter { it.isDigit() || it == ',' || it == '.' }
        if (digits.isEmpty()) return null
        val normalised = digits.replace(".", "").replace(',', '.')
        val value = normalised.toDoubleOrNull() ?: return null
        return Math.round(value * 100)
    }

    private fun parseWhen(cell: String): Pair<Period, Int>? {
        val text = cell.lowercase()
        return when {
            text.startsWith("gün") || text == "daily" -> Period.DAILY to 1
            text.startsWith("haft") || text == "weekly" -> Period.WEEKLY to 1
            text.startsWith("yıl") || text.startsWith("yil") || text == "yearly" ->
                Period.YEARLY to 1
            text.contains("son") || text == "-1" -> Period.MONTHLY_END to -1
            else -> {
                val day = Regex("""\d{1,2}""").find(text)?.value?.toIntOrNull() ?: return null
                if (day !in 1..31) return null
                Period.MONTHLY_DAY to day
            }
        }
    }

    private fun parseDate(cell: String): LocalDate? =
        runCatching { LocalDate.parse(cell.trim()) }.getOrNull()
}
