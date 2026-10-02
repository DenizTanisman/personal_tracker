package com.tanisman.tracker.data.repo

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * A bank statement, read and set against the ledger (D-090).
 *
 * Everything here is pure: text in, lines out; lines and journals in, a plan
 * out. Nothing is written until the user has seen the plan, and the writing
 * is MoneyRepository's.
 */

/** One row of a statement. [amount] is signed: negative left the account. */
data class StatementLine(
    val date: LocalDate,
    val description: String,
    val amount: Long,
    /** The account's balance after this row, when the bank gives it. */
    val balance: Long? = null,
)

data class ParsedStatement(
    /** Oldest first, whichever way the bank wrote them. */
    val lines: List<StatementLine>,
    /** Rows that could not be read, with their line number. */
    val skipped: List<String>,
) {
    val from: LocalDate? get() = lines.minOfOrNull { it.date }
    val to: LocalDate? get() = lines.maxOfOrNull { it.date }

    /** The balance after the last row, when the bank gave balances. */
    val closingBalance: Long? get() = lines.lastOrNull()?.balance
}

private val TR = Locale.forLanguageTag("tr")

/**
 * Read a CSV export. Banks disagree about everything, so this guesses:
 *
 * * the separator is `;` if the header has one, then tab, then `,` — Turkish
 *   banks use `;` because `,` is their decimal point;
 * * columns are found by name (Tarih, Açıklama, Tutar, Borç/Alacak, Bakiye
 *   and their English twins); a file with no header is read as
 *   date, description, amount, balance;
 * * amounts in either notation, with or without a currency, a sign, or
 *   brackets for a debit;
 * * dates as 22.09.2026, 22/09/2026, 2026-09-22 or 22-09-2026, with or
 *   without a time;
 * * newest-first files are turned round.
 */
fun parseStatement(text: String): ParsedStatement {
    val rows = text.removePrefix("﻿").lines().filter { it.isNotBlank() }
    if (rows.isEmpty()) return ParsedStatement(emptyList(), emptyList())
    val headerIndex = rows.indexOfFirst { row -> DATE_NAMES.any { row.lowercase(TR).contains(it) } }.takeIf { it in 0..10 }
    val separator = separatorOf(rows[headerIndex ?: 0])
    val columns = headerIndex?.let { columnsOf(splitRow(rows[it], separator)) } ?: Columns(0, 1, 2, null, null, 3)
    val lines = mutableListOf<StatementLine>()
    val skipped = mutableListOf<String>()
    rows.drop((headerIndex ?: -1) + 1).forEachIndexed { i, row ->
        val cells = splitRow(row, separator)
        val line = runCatching { columns.read(cells) }.getOrNull()
        if (line == null) skipped += "${i + (headerIndex ?: -1) + 2}: $row" else lines += line
    }
    // Newest first: reversed, so that the last line's balance is the closing one.
    val ordered = if (lines.size > 1 && lines.first().date > lines.last().date) lines.reversed() else lines
    return ParsedStatement(ordered, skipped)
}

private val DATE_NAMES = listOf("tarih", "date")
private val DESCRIPTION_NAMES = listOf("açıklama", "aciklama", "description", "detay", "işlem", "islem", "merchant", "karşı taraf")
private val AMOUNT_NAMES = listOf("tutar", "amount", "miktar")
private val DEBIT_NAMES = listOf("borç", "borc", "çıkan", "cikan", "debit", "gider")
private val CREDIT_NAMES = listOf("alacak", "giren", "credit", "gelir")
private val BALANCE_NAMES = listOf("bakiye", "balance")

private data class Columns(
    val date: Int,
    val description: Int,
    val amount: Int?,
    val debit: Int?,
    val credit: Int?,
    val balance: Int?,
) {
    fun read(cells: List<String>): StatementLine? {
        val date = parseStatementDate(cells.getOrNull(date) ?: return null) ?: return null
        val amount = when {
            amount != null -> parseSignedMinor(cells.getOrNull(amount) ?: return null)
            else -> {
                val out = debit?.let { cells.getOrNull(it) }?.let(::parseSignedMinor)?.let { -kotlin.math.abs(it) } ?: 0L
                val `in` = credit?.let { cells.getOrNull(it) }?.let(::parseSignedMinor)?.let { kotlin.math.abs(it) } ?: 0L
                (out + `in`).takeIf { debit != null || credit != null }
            }
        } ?: return null
        if (amount == 0L) return null
        return StatementLine(
            date = date,
            description = cells.getOrNull(description)?.trim().orEmpty(),
            amount = amount,
            balance = balance?.let { cells.getOrNull(it) }?.let(::parseSignedMinor),
        )
    }
}

private fun columnsOf(header: List<String>): Columns {
    val names = header.map { it.lowercase(TR).trim() }
    fun find(keys: List<String>, not: Set<Int> = emptySet()) =
        names.indices.firstOrNull { i -> i !in not && keys.any { names[i].contains(it) } }
    // "İşlem tarihi" before "Valör tarihi": the day it happened.
    val date = names.indices.firstOrNull { names[it].contains("işlem tarihi") || names[it].contains("islem tarihi") }
        ?: find(DATE_NAMES) ?: 0
    val balance = find(BALANCE_NAMES, setOf(date))
    val amount = find(AMOUNT_NAMES, setOfNotNull(date, balance))
    val debit = if (amount == null) find(DEBIT_NAMES, setOfNotNull(date, balance)) else null
    val credit = if (amount == null) find(CREDIT_NAMES, setOfNotNull(date, balance, debit)) else null
    val description = find(DESCRIPTION_NAMES, setOfNotNull(date, balance, amount, debit, credit))
        ?: names.indices.firstOrNull { it !in setOfNotNull(date, balance, amount, debit, credit) } ?: 1
    return Columns(date, description, amount, debit, credit, balance)
}

private fun separatorOf(header: String): Char = when {
    ';' in header -> ';'
    '\t' in header -> '\t'
    else -> ','
}

/** One CSV row, with quoted cells that may hold the separator or doubled quotes. */
internal fun splitRow(row: String, separator: Char): List<String> {
    val cells = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var i = 0
    while (i < row.length) {
        val c = row[i]
        when {
            c == '"' && quoted && i + 1 < row.length && row[i + 1] == '"' -> { cell.append('"'); i++ }
            c == '"' -> quoted = !quoted
            c == separator && !quoted -> { cells += cell.toString().trim(); cell.clear() }
            else -> cell.append(c)
        }
        i++
    }
    cells += cell.toString().trim()
    return cells
}

private val DATE_FORMATS = listOf("d.M.yyyy", "d/M/yyyy", "yyyy-M-d", "d-M-yyyy", "d.M.yy").map { DateTimeFormatter.ofPattern(it) }

internal fun parseStatementDate(raw: String): LocalDate? {
    val day = raw.trim().trim('"').substringBefore(' ').substringBefore('T')
    return DATE_FORMATS.firstNotNullOfOrNull { runCatching { LocalDate.parse(day, it) }.getOrNull() }
}

/**
 * An amount in kuruş, signed. `-1.234,56`, `1,234.56`, `(250,00)`, `+500 TL`.
 *
 * The last of `.` and `,` is the decimal point when two digits or one follow
 * it; otherwise both are thousands separators.
 */
internal fun parseSignedMinor(raw: String): Long? {
    var s = raw.trim().trim('"').replace(" ", "").replace(" ", "")
    if (s.isEmpty()) return null
    var negative = false
    if (s.startsWith("(") && s.endsWith(")")) { negative = true; s = s.substring(1, s.length - 1) }
    s = s.replace(Regex("(?i)(try|tl|₺)"), "")
    if (s.endsWith("-")) { negative = true; s = s.dropLast(1) }
    if (s.startsWith("-") || s.startsWith("−")) { negative = !negative; s = s.drop(1) } else if (s.startsWith("+")) s = s.drop(1)
    if (s.isEmpty() || s.any { !it.isDigit() && it != '.' && it != ',' }) return null
    val lastSep = maxOf(s.lastIndexOf('.'), s.lastIndexOf(','))
    val decimals = if (lastSep >= 0) s.length - lastSep - 1 else 0
    val (whole, fraction) = if (lastSep >= 0 && decimals in 1..2) {
        s.substring(0, lastSep) to s.substring(lastSep + 1).padEnd(2, '0')
    } else {
        s to "00"
    }
    val digits = whole.replace(".", "").replace(",", "")
    val value = (digits.ifEmpty { "0" }.toLongOrNull() ?: return null) * 100 + fraction.toLong()
    return if (negative) -value else value
}

// ------------------------------------------------------------------ merchants

/**
 * Lower case, and Turkish letters folded to their ASCII twins. Banks write
 * "MIGROS" and "SOK", which the Turkish rule lowercases to "mıgros" and a
 * user types as "Şok"; folded, all three meet.
 */
private fun fold(text: String): String =
    text.lowercase(TR).map {
        when (it) {
            'ı' -> 'i'; 'ş' -> 's'; 'ğ' -> 'g'; 'ç' -> 'c'; 'ö' -> 'o'; 'ü' -> 'u'
            else -> it
        }
    }.joinToString("")

private val NOISE = setOf(
    "pos", "harcama", "harcaması", "işlemi", "islem", "işlem", "ödeme", "odeme", "tr", "tur", "ref", "no",
    "kart", "kartı", "visa", "mastercard", "troy", "istanbul", "ankara", "izmir", "internet", "sanal", "www", "com",
)

/**
 * What a bank writes, turned into the name of the shop: "POS HARCAMA MIGROS
 * 4521 ISTANBUL TR" is "migros". Card numbers, reference numbers, city names
 * and the bank's own words go; the first two words that are left are the key.
 */
fun merchantKey(description: String): String =
    fold(description)
        .replace(Regex("[*x]{2,}\\d*"), " ")
        .replace(Regex("\\d{3,}"), " ")
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .split(' ')
        .filter { it.length > 1 && it !in FOLDED_NOISE }
        .take(2)
        .joinToString(" ")

/** The key, for a person to read: "Migros Sanal" rather than "migros sanal". */
fun merchantName(description: String): String =
    merchantKey(description).split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(TR) } }
        .ifEmpty { description.trim().take(40) }

private val FOLDED_NOISE = NOISE.map(::fold).toSet()

/** Shops the app knows without having seen them, for a first statement. */
private val KNOWN = listOf(
    Regex("migros|a101|bim|şok|sok market|carrefour|file market|macro|getir büyük") to "Market",
    Regex("getir|yemeksepeti|trendyol yemek|burger|starbucks|kahve|cafe|restoran|lokanta|döner|pizza") to "Yemek",
    Regex("shell|opet|petrol ofisi|\\bpo\\b|bp|total|akaryakıt|istanbulkart|metro|iett|marmaray|uber|bitaksi|taksi|thy|pegasus") to "Ulaşım",
    Regex("netflix|spotify|youtube|apple com|google|disney|amazon prime|exxen|blutv") to "Abonelik",
    Regex("turkcell|vodafone|türk telekom|turk telekom|igdaş|igdas|enerjisa|iski|elektrik|doğalgaz|su idaresi") to "Fatura",
    Regex("eczane|hastane|klinik|diş") to "Sağlık",
    Regex("kira") to "Kira",
    Regex("maaş|maas|salary|ücret") to "Maaş",
).map { (pattern, category) -> Regex(fold(pattern.pattern)) to category }

/** A category for a line the app has never seen: from its words, or null. */
fun guessCategory(description: String): String? {
    val text = fold(description)
    return KNOWN.firstOrNull { (pattern, _) -> pattern.containsMatchIn(text) }?.second
}

// --------------------------------------------------------------- reconciling

/** A journal as the statement sees it: a date and what it did to the account. */
data class LedgerCandidate(
    val journalId: String,
    val date: LocalDate,
    /** Signed, as the bank would show it. */
    val amount: Long,
    val posted: Boolean,
    val label: String,
)

data class StatementMatch(val line: StatementLine, val candidate: LedgerCandidate)

data class ReconcilePlan(
    /** Already in the ledger, paid: nothing to do. */
    val matched: List<StatementMatch>,
    /** A plan the bank says was paid: to be confirmed on the bank's date. */
    val paid: List<StatementMatch>,
    /** On the statement, not in the ledger: to be added. */
    val missing: List<StatementLine>,
    /** In the ledger for those days, not on the statement: cash, or a mistake. */
    val notOnStatement: List<LedgerCandidate>,
)

/**
 * Pair each statement line with the journal it is.
 *
 * Same amount to the kuruş, and a date close enough: [postedWindow] days
 * either side for a journal already paid — a card payment posts a day or two
 * after it is made — and [plannedWindow] for one still planned, since a bill
 * is paid when it is paid. The nearest date wins, a paid journal before a
 * planned one on a tie, and a journal pairs with one line at most.
 */
fun reconcile(
    lines: List<StatementLine>,
    candidates: List<LedgerCandidate>,
    postedWindow: Long = 3,
    plannedWindow: Long = 10,
): ReconcilePlan {
    val used = mutableSetOf<String>()
    val matched = mutableListOf<StatementMatch>()
    val paid = mutableListOf<StatementMatch>()
    val missing = mutableListOf<StatementLine>()
    for (line in lines.sortedBy { it.date }) {
        val best = candidates
            .filter { it.journalId !in used && it.amount == line.amount }
            .map { it to kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(it.date, line.date)) }
            .filter { (c, days) -> days <= if (c.posted) postedWindow else plannedWindow }
            .minWithOrNull(compareBy<Pair<LedgerCandidate, Long>> { it.second }.thenBy { if (it.first.posted) 0 else 1 })
            ?.first
        when {
            best == null -> missing += line
            best.posted -> matched += StatementMatch(line, best)
            else -> paid += StatementMatch(line, best)
        }
        best?.let { used += it.journalId }
    }
    val from = lines.minOfOrNull { it.date }
    val to = lines.maxOfOrNull { it.date }
    val notOnStatement = if (from == null || to == null) emptyList() else candidates.filter {
        it.posted && it.journalId !in used && it.date in from..to
    }
    return ReconcilePlan(matched, paid, missing, notOnStatement)
}
