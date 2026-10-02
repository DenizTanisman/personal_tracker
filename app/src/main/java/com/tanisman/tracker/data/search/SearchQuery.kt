package com.tanisman.tracker.data.search

import java.time.LocalDate

/**
 * What was typed, understood (ÜR-05).
 *
 * One language, two audiences. On the phone the filters are chips, and tapping
 * one writes its text into the box; later the assistant will compile a question
 * like "geçen ay Ömer'in attığı linkler" into the same text. Having one syntax
 * rather than a chip state and a separate query object means the assistant can
 * be checked by reading what it typed.
 *
 * Everything that is not a filter stays free text, including a word that looks
 * like a filter but has no value ("kimden:" on its own). A search box that
 * refuses input is worse than one that searches for the input literally.
 */
data class SearchQuery(
    val raw: String,
    /** Free words, in the order they were typed. */
    val terms: List<String> = emptyList(),
    /** Quoted runs, matched with their spaces. */
    val phrases: List<String> = emptyList(),
    /** Words after a minus: rows carrying them are dropped. */
    val exclusions: List<String> = emptyList(),
    val filters: Filters = Filters(),
) {
    val hasText: Boolean get() = terms.isNotEmpty() || phrases.isNotEmpty()
    val isEmpty: Boolean get() = !hasText && exclusions.isEmpty() && filters.isEmpty

    /** The text part, as one string, for the index and for the snippet. */
    fun text(): String = (phrases + terms).joinToString(" ")

    data class Filters(
        /** `kaynak:` — where it came from: share, bubble, manual, whatsapp. */
        val source: String? = null,
        /** `tür:` — link or note. */
        val kind: String? = null,
        /** `#konu` or `konu:` */
        val topic: String? = null,
        val subtopic: String? = null,
        /** `kimden:` — the app or person a capture arrived from. */
        val from: String? = null,
        /** `öncelik:` — high, medium, low. */
        val priority: String? = null,
        /** `sonuç:` — task, reference, event, idea. */
        val outcome: String? = null,
        /** `tarih:>…` and `tarih:<…`, or the bounds a word like "eylül" implies. */
        val after: LocalDate? = null,
        val before: LocalDate? = null,
        /** `bitiş:` — items whose deadline falls before this. */
        val expiryBefore: LocalDate? = null,
    ) {
        val isEmpty: Boolean
            get() = source == null && kind == null && topic == null && subtopic == null &&
                from == null && priority == null && outcome == null && after == null &&
                before == null && expiryBefore == null
    }
}

/**
 * The parser.
 *
 * Deterministic and small on purpose. A model may write these queries one day,
 * but it will write them into a language whose rules are in code and can be
 * tested — the model never reaches the database itself.
 */
object SearchQueryParser {

    /** Turkish words for the values the database stores in English. */
    private val PRIORITIES = mapOf(
        "yüksek" to "high", "yuksek" to "high", "high" to "high",
        "orta" to "medium", "medium" to "medium",
        "düşük" to "low", "dusuk" to "low", "low" to "low",
    )

    private val OUTCOMES = mapOf(
        "iş" to "task", "is" to "task", "task" to "task", "görev" to "task", "gorev" to "task",
        "kaynak" to "reference", "reference" to "reference",
        "etkinlik" to "event", "event" to "event",
        "fikir" to "idea", "idea" to "idea",
    )

    private val KINDS = mapOf(
        "link" to "link", "bağlantı" to "link", "baglanti" to "link",
        "not" to "note", "note" to "note",
    )

    private val MONTHS = mapOf(
        "ocak" to 1, "şubat" to 2, "subat" to 2, "mart" to 3, "nisan" to 4,
        "mayıs" to 5, "mayis" to 5, "haziran" to 6, "temmuz" to 7, "ağustos" to 8,
        "agustos" to 8, "eylül" to 9, "eylul" to 9, "ekim" to 10, "kasım" to 11,
        "kasim" to 11, "aralık" to 12, "aralik" to 12,
    )

    fun parse(input: String, today: LocalDate = LocalDate.now()): SearchQuery {
        val terms = mutableListOf<String>()
        val phrases = mutableListOf<String>()
        val exclusions = mutableListOf<String>()
        var filters = SearchQuery.Filters()

        for (token in tokenize(input)) {
            when {
                token.startsWith("\"") && token.length > 1 -> {
                    val phrase = token.trim('"').trim()
                    if (phrase.isNotEmpty()) phrases += phrase
                }
                token.startsWith("-") && token.length > 1 -> exclusions += token.drop(1)
                token.startsWith("#") && token.length > 1 -> {
                    filters = filters.copy(topic = token.drop(1))
                }
                token.contains(':') && token.substringAfter(':').isNotEmpty() -> {
                    val applied = applyFilter(filters, token, today)
                    if (applied == null) terms += token else filters = applied
                }
                else -> terms += token
            }
        }

        return SearchQuery(
            raw = input.trim(),
            terms = terms,
            phrases = phrases,
            exclusions = exclusions,
            filters = filters,
        )
    }

    /** @return the filters with the token applied, or null when it is not a filter after all. */
    private fun applyFilter(
        filters: SearchQuery.Filters,
        token: String,
        today: LocalDate,
    ): SearchQuery.Filters? {
        val key = TurkishFold.fold(token.substringBefore(':'))
        val value = token.substringAfter(':')
        val folded = TurkishFold.fold(value)

        return when (key) {
            "kaynak", "source" -> filters.copy(source = folded)
            "tur", "tür", "type" -> KINDS[folded]?.let { filters.copy(kind = it) }
            "konu", "topic" -> filters.copy(topic = value)
            "altkonu", "subtopic" -> filters.copy(subtopic = value)
            "kimden", "from" -> filters.copy(from = value)
            "oncelik", "priority" -> PRIORITIES[folded]?.let { filters.copy(priority = it) }
            "sonuc", "outcome" -> OUTCOMES[folded]?.let { filters.copy(outcome = it) }
            "son", "last" -> daysOf(folded)?.let { filters.copy(after = today.minusDays(it)) }
            "bitis", "bitiş", "expiry" -> parseDate(folded, today)?.let {
                filters.copy(expiryBefore = it.end)
            }
            "tarih", "date" -> parseDateFilter(filters, folded, today)
            else -> null
        }
    }

    private fun parseDateFilter(
        filters: SearchQuery.Filters,
        value: String,
        today: LocalDate,
    ): SearchQuery.Filters? = when {
        value.startsWith(">") -> parseDate(value.drop(1), today)?.let { filters.copy(after = it.start) }
        value.startsWith("<") -> parseDate(value.drop(1), today)?.let { filters.copy(before = it.start) }
        else -> parseDate(value, today)?.let { filters.copy(after = it.start, before = it.end) }
    }

    private data class Span(val start: LocalDate, val end: LocalDate)

    /**
     * A date, or the span a word stands for.
     *
     * "eylül" is a month, not a day: asking for September should return the
     * whole of it. The two bounds are what the caller needs anyway, so a single
     * day is simply a span of one.
     */
    private fun parseDate(value: String, today: LocalDate): Span? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null

        MONTHS[trimmed]?.let { month ->
            // A month already past this year means this year; a month still to
            // come means last year, because notes are in the past.
            val year = if (month <= today.monthValue) today.year else today.year - 1
            val first = LocalDate.of(year, month, 1)
            return Span(first, first.plusMonths(1).minusDays(1))
        }

        return when (trimmed) {
            "bugun" -> Span(today, today)
            "dun" -> Span(today.minusDays(1), today.minusDays(1))
            "bu-hafta", "buhafta" -> Span(today.minusDays(6), today)
            "bu-ay", "buay" -> Span(today.withDayOfMonth(1), today)
            "gecen-ay", "gecenay" -> {
                val first = today.minusMonths(1).withDayOfMonth(1)
                Span(first, first.plusMonths(1).minusDays(1))
            }
            else -> runCatching { LocalDate.parse(trimmed) }.getOrNull()?.let { Span(it, it) }
        }
    }

    /** "7g" / "30gun" / "2h" — days, or weeks turned into days. */
    private fun daysOf(value: String): Long? {
        val number = value.takeWhile { it.isDigit() }.toLongOrNull() ?: return null
        val unit = value.dropWhile { it.isDigit() }
        return when (unit) {
            "", "g", "gun" -> number
            "h", "hafta" -> number * 7
            "a", "ay" -> number * 30
            else -> null
        }
    }

    /** Splits on spaces, keeping a quoted run together. */
    private fun tokenize(input: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false

        for (ch in input) {
            when {
                ch == '"' -> {
                    inQuotes = !inQuotes
                    current.append(ch)
                    if (!inQuotes) {
                        tokens += current.toString()
                        current.clear()
                    }
                }
                ch.isWhitespace() && !inQuotes -> {
                    if (current.isNotEmpty()) {
                        tokens += current.toString()
                        current.clear()
                    }
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) tokens += current.toString()
        return tokens.filter { it.isNotBlank() }
    }
}
