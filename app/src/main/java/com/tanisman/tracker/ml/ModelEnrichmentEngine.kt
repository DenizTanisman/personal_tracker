package com.tanisman.tracker.ml

import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The model-backed engine (M4.3–M4.6).
 *
 * Temperature 0 and three attempts, then the caller falls through to the
 * heuristic engine. Every attempt goes through the same fence and the same
 * schema, so an answer that arrives malformed is discarded rather than partly
 * applied.
 */
@Singleton
class ModelEnrichmentEngine @Inject constructor(
    private val registry: ModelRegistry,
    private val runner: LocalLlmRunner?,
) : EnrichmentEngine {

    override val name: String = "lfm2.5-q4"

    override fun isAvailable(): Boolean =
        runner?.isLoaded() == true && registry.generativeModel() != null

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val random = SecureRandom()

    override suspend fun enrich(
        pageTitle: String?,
        pageDescription: String?,
        pageText: String,
        why: String,
        knownTopics: List<String>,
        outputLanguage: String,
    ): Enrichment? {
        val local = runner ?: return null
        if (!isAvailable()) return null

        val body = listOfNotNull(pageTitle, pageDescription, pageText).joinToString("\n")

        repeat(MAX_ATTEMPTS) {
            // A fresh nonce per attempt, so a document that guessed the fence
            // once cannot rely on it again.
            val nonce = ByteArray(8).also { random.nextBytes(it) }.joinToString("") { b ->
                "%02x".format(b)
            }
            val prompt = PromptGuard.buildEnrichmentPrompt(
                pageText = body,
                why = why,
                knownTopics = knownTopics,
                outputLanguage = outputLanguage,
                nonce = nonce,
            )
            val raw = local.complete(prompt, MAX_TOKENS, TEMPERATURE) ?: return@repeat
            val parsed = parse(raw, knownTopics)
            if (parsed != null) return parsed
        }
        return null
    }

    /** Model output is data: anything that is not the expected shape is dropped. */
    private fun parse(raw: String, knownTopics: List<String>): Enrichment? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj: JsonObject = runCatching {
            json.parseToJsonElement(raw.substring(start, end + 1)).jsonObject
        }.getOrNull() ?: return null

        return EnrichmentSchema.validate(
            summary = obj["summary"]?.jsonPrimitive?.contentOrNull,
            expiry = obj["expiry"]?.jsonPrimitive?.contentOrNull,
            topic = obj["topic"]?.jsonPrimitive?.contentOrNull,
            subtopic = obj["subtopic"]?.jsonPrimitive?.contentOrNull,
            confidence = obj["confidence"]?.jsonPrimitive?.doubleOrNull,
            knownTopics = knownTopics,
            engine = name,
        )
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
        const val MAX_TOKENS = 256
        const val TEMPERATURE = 0.0f
    }
}
