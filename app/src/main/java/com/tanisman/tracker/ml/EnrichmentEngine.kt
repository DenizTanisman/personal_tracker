package com.tanisman.tracker.ml

import java.time.LocalDate

/**
 * What enrichment produces (M4).
 *
 * Every field is optional except the summary, because a page that yields
 * nothing useful must still leave the item in a usable state rather than
 * failing the whole queue.
 */
data class Enrichment(
    val summary: String,
    val expiry: LocalDate?,
    val topic: String?,
    val subtopic: String?,
    val confidence: Double,
    /** Which engine produced this. Recorded so the source of a bad field is traceable. */
    val engine: String,
    /**
     * True when the suggestions were withheld for want of confidence. The
     * summary is still present; the decisions are left to triage.
     */
    val lowConfidence: Boolean = false,
)

/**
 * The enrichment contract.
 *
 * Two implementations exist. Which one runs depends on whether a model file has
 * been placed in the app's private `models/` directory — see DECISIONS D-012.
 * Everything that makes enrichment safe (the injection fence, the schema
 * validation, the retry cap, "never a new top-level topic") is enforced around
 * this interface, so swapping the implementation changes the quality of the
 * answer and nothing about how it is handled.
 */
interface EnrichmentEngine {
    val name: String

    /** True when this engine can run right now. */
    fun isAvailable(): Boolean

    suspend fun enrich(
        pageTitle: String?,
        pageDescription: String?,
        pageText: String,
        why: String,
        knownTopics: List<String>,
        outputLanguage: String,
    ): Enrichment?
}

/**
 * Validates and clamps whatever an engine returns.
 *
 * Model output is data. A field outside the schema is dropped, not obeyed: a
 * `topic` the model invented is discarded rather than added to the topic set,
 * which is what stops a page from steering the taxonomy.
 */
object EnrichmentSchema {
    const val MAX_SUMMARY = 240

    /**
     * Below this, a suggestion is withheld and triage asks instead.
     *
     * A low-confidence topic or date is worse than none: it is a default the
     * user has to notice is wrong, and the whole point of triage is that these
     * five decisions were made deliberately. The summary survives at any
     * confidence — it is descriptive, not a decision.
     */
    const val MIN_SUGGESTION_CONFIDENCE = 0.45

    private val ISO_DATE = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    fun validate(
        summary: String?,
        expiry: String?,
        topic: String?,
        subtopic: String?,
        confidence: Double?,
        knownTopics: List<String>,
        engine: String,
    ): Enrichment? {
        val cleanSummary = summary?.trim()?.replace(Regex("\\s+"), " ")?.take(MAX_SUMMARY)
        if (cleanSummary.isNullOrEmpty()) return null

        val cleanExpiry = expiry?.trim()
            ?.takeIf { ISO_DATE.matches(it) }
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            // A deadline in the distant past is a parse error, not a deadline.
            ?.takeIf { it.isAfter(LocalDate.now().minusYears(1)) }

        // The model may propose a new subtopic but never a new top-level topic.
        val cleanTopic = topic?.trim()?.takeIf { proposed ->
            knownTopics.any { it.equals(proposed, ignoreCase = true) }
        }?.let { proposed -> knownTopics.first { it.equals(proposed, ignoreCase = true) } }

        val cleanSubtopic = subtopic?.trim()
            ?.replace(Regex("[^\\p{L}\\p{N} _-]"), "")
            ?.takeIf { it.isNotEmpty() && it.split(" ").size <= 3 }
            ?.take(40)

        val clampedConfidence = (confidence ?: 0.0).coerceIn(0.0, 1.0)
        val trusted = clampedConfidence >= MIN_SUGGESTION_CONFIDENCE

        return Enrichment(
            summary = cleanSummary,
            // A weak guess is withheld rather than pre-filled, so triage asks
            // the question instead of offering an answer nobody stands behind.
            expiry = cleanExpiry.takeIf { trusted },
            topic = cleanTopic.takeIf { trusted },
            subtopic = if (cleanTopic == null || !trusted) null else cleanSubtopic,
            confidence = clampedConfidence,
            engine = engine,
            lowConfidence = !trusted,
        )
    }
}
