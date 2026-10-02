package com.tanisman.tracker.ml

import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Rule-based enrichment. Always available, no model file, no network beyond the
 * page fetch that already happened.
 *
 * This is not a stand-in for the generative model — it is the floor beneath it.
 * The app has to work on the day it is installed, on a plane, with nothing
 * downloaded (DECISIONS D-012). When a model is present, `ModelEnrichmentEngine`
 * takes over and this becomes the fallback for the cases it declines.
 */
@Singleton
class HeuristicEnrichmentEngine @Inject constructor() : EnrichmentEngine {

    override val name: String = "heuristic-v1"

    override fun isAvailable(): Boolean = true

    override suspend fun enrich(
        pageTitle: String?,
        pageDescription: String?,
        pageText: String,
        why: String,
        knownTopics: List<String>,
        outputLanguage: String,
    ): Enrichment? {
        val summary = buildSummary(pageTitle, pageDescription, pageText)
        val expiry = DateHunter.findDeadline(pageText.take(12_000))
        val topic = TopicMatcher.bestMatch(
            text = listOfNotNull(pageTitle, pageDescription, why).joinToString(" ") + " " + pageText.take(2_000),
            candidates = knownTopics,
        )
        val subtopic = topic?.let { TopicMatcher.subtopicFrom(pageTitle, why) }

        // Confidence reflects what was actually found, not a guess: a summary
        // taken from a real meta description is worth more than one sliced out
        // of body text.
        var confidence = 0.35
        if (!pageDescription.isNullOrBlank()) confidence += 0.2
        if (!pageTitle.isNullOrBlank()) confidence += 0.1
        if (expiry != null) confidence += 0.15
        if (topic != null) confidence += 0.1

        return EnrichmentSchema.validate(
            summary = summary,
            expiry = expiry?.toString(),
            topic = topic,
            subtopic = subtopic,
            confidence = confidence,
            knownTopics = knownTopics,
            engine = name,
        )
    }

    private fun buildSummary(title: String?, description: String?, text: String): String? {
        if (!description.isNullOrBlank()) {
            return if (!title.isNullOrBlank() && !description.startsWith(title)) {
                "$title — $description"
            } else {
                description
            }
        }
        val firstSentences = text
            .split(Regex("(?<=[.!?])\\s+"))
            .asSequence()
            .map { it.trim() }
            .filter { it.length in 30..400 }
            .take(2)
            .joinToString(" ")
        return when {
            firstSentences.isNotEmpty() && !title.isNullOrBlank() -> "$title — $firstSentences"
            firstSentences.isNotEmpty() -> firstSentences
            !title.isNullOrBlank() -> title
            // Last resort: the text itself. A hand-typed note has no page and
            // no title — its own words are the summary, and returning null here
            // marked it `failed`, which then showed as "page could not be read"
            // for an item that never had a page.
            text.isNotBlank() -> text.trim()
            else -> null
        }
    }
}

/**
 * Finds a deadline in free text.
 *
 * A date on its own is not a deadline — a page is full of publication dates and
 * copyright years. Only a date near a deadline word counts, and only one in the
 * future, which is what makes the expiry field trustworthy enough to sort the
 * triage queue by.
 */
object DateHunter {
    private val DEADLINE_WORDS = listOf(
        // Turkish
        "son başvuru", "son tarih", "başvuru tarihi", "başvurular", "bitiş tarihi",
        "kayıt tarihi", "son gün", "kadar", "sona eriyor", "teslim tarihi", "geçerlilik",
        // English
        "deadline", "due date", "due by", "expires", "expiry", "until", "ends on",
        "last day", "closes on", "closing date", "apply by", "submission",
    )

    private val TR_MONTHS = mapOf(
        "ocak" to 1, "şubat" to 2, "subat" to 2, "mart" to 3, "nisan" to 4,
        "mayıs" to 5, "mayis" to 5, "haziran" to 6, "temmuz" to 7, "ağustos" to 8,
        "agustos" to 8, "eylül" to 9, "eylul" to 9, "ekim" to 10, "kasım" to 11,
        "kasim" to 11, "aralık" to 12, "aralik" to 12,
    )

    private val EN_MONTHS = (1..12).associate { m ->
        java.time.Month.of(m).getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase() to m
    } + (1..12).associate { m ->
        java.time.Month.of(m).getDisplayName(TextStyle.SHORT, Locale.ENGLISH).lowercase() to m
    }

    private val NUMERIC = Regex("\\b(\\d{1,2})[./-](\\d{1,2})[./-](\\d{4})\\b")
    private val ISO = Regex("\\b(\\d{4})-(\\d{2})-(\\d{2})\\b")
    private val DAY_MONTH_NAME = Regex("\\b(\\d{1,2})\\s+(\\p{L}+)\\s+(\\d{4})\\b")
    private val MONTH_NAME_DAY = Regex("\\b(\\p{L}+)\\s+(\\d{1,2}),?\\s+(\\d{4})\\b")

    /**
     * Fold Turkish diacritics away before matching.
     *
     * Turkish text online is written with and without them interchangeably -
     * "son başvuru" and "son basvuru" are the same phrase to a reader. The
     * mapping is one character to one character, so the offsets used for
     * proximity stay aligned with the original text.
     */
    internal fun fold(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text.lowercase()) {
            out.append(
                when (ch) {
                    'ş' -> 's'
                    'ı' -> 'i'
                    'ğ' -> 'g'
                    'ü' -> 'u'
                    'ö' -> 'o'
                    'ç' -> 'c'
                    'â' -> 'a'
                    'î' -> 'i'
                    'û' -> 'u'
                    else -> ch
                },
            )
        }
        return out.toString()
    }

    /** The nearest future date that sits within a window of a deadline word. */
    fun findDeadline(text: String, today: LocalDate = LocalDate.now()): LocalDate? {
        val lowered = fold(text)
        val markers = DEADLINE_WORDS.flatMap { word ->
            Regex(Regex.escape(fold(word))).findAll(lowered).map { it.range.first }.toList()
        }
        if (markers.isEmpty()) return null

        val candidates = allDates(text).filter { (_, date) ->
            date.isAfter(today.minusDays(1)) && date.isBefore(today.plusYears(3))
        }
        if (candidates.isEmpty()) return null

        val near = candidates.filter { (position, _) ->
            markers.any { marker -> kotlin.math.abs(marker - position) <= PROXIMITY }
        }
        // The earliest qualifying date: a page listing several deadlines is
        // constrained by the first of them.
        return (near.ifEmpty { emptyList() }).minByOrNull { it.second }?.second
    }

    /** Every parseable date, with the character offset it was found at. */
    fun allDates(text: String): List<Pair<Int, LocalDate>> {
        val out = mutableListOf<Pair<Int, LocalDate>>()

        ISO.findAll(text).forEach { m ->
            build(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                ?.let { out += m.range.first to it }
        }
        NUMERIC.findAll(text).forEach { m ->
            // Day-first: this app is used in Türkiye, where 03.04.2026 is April.
            build(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt())
                ?.let { out += m.range.first to it }
        }
        DAY_MONTH_NAME.findAll(text).forEach { m ->
            val month = monthOf(m.groupValues[2]) ?: return@forEach
            build(m.groupValues[3].toInt(), month, m.groupValues[1].toInt())
                ?.let { out += m.range.first to it }
        }
        MONTH_NAME_DAY.findAll(text).forEach { m ->
            val month = monthOf(m.groupValues[1]) ?: return@forEach
            build(m.groupValues[3].toInt(), month, m.groupValues[2].toInt())
                ?.let { out += m.range.first to it }
        }
        return out
    }

    private fun monthOf(word: String): Int? {
        val w = word.lowercase()
        val folded = fold(word)
        return TR_MONTHS[w] ?: TR_MONTHS[folded] ?: EN_MONTHS[w] ?: EN_MONTHS[w.take(3)]
    }

    private fun build(year: Int, month: Int, day: Int): LocalDate? =
        runCatching { LocalDate.of(year, month, day) }.getOrNull()

    private const val PROXIMITY = 120
}

/** Matches text against the topics that already exist. Never invents one. */
object TopicMatcher {
    private val STOPWORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "have", "not", "you",
        "are", "was", "but", "all", "can", "her", "his", "its", "our", "out",
        "ve", "bir", "bu", "için", "ile", "olarak", "daha", "gibi", "çok", "ama",
        "ise", "olan", "kadar", "sonra", "önce", "veya", "her", "de", "da",
    )

    fun bestMatch(text: String, candidates: List<String>): String? {
        if (candidates.isEmpty()) return null
        val tokens = tokenise(text)
        if (tokens.isEmpty()) return null

        var best: String? = null
        var bestScore = 0
        for (candidate in candidates) {
            val parts = tokenise(candidate)
            if (parts.isEmpty()) continue
            val score = parts.sumOf { part -> tokens.count { it == part || it.startsWith(part) } }
            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        // One incidental mention is not a classification.
        return if (bestScore >= 2) best else null
    }

    fun subtopicFrom(title: String?, why: String): String? {
        val source = (title ?: why).trim()
        if (source.isEmpty()) return null
        val words = source
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length > 3 && it.lowercase() !in STOPWORDS }
            .take(2)
        return words.takeIf { it.isNotEmpty() }?.joinToString(" ")?.lowercase()
    }

    private fun tokenise(text: String): List<String> = DateHunter.fold(text)
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length > 2 && it !in STOPWORDS }
}
