package com.tanisman.tracker.ml

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

/**
 * Turns text into a vector for the semantic pass of search (M6).
 *
 * `model` is written to `item_embeddings.model` alongside every vector. Search
 * compares only vectors whose model matches the one answering the query —
 * cosine between two different embedding spaces is confident nonsense, so a
 * mismatch disables the semantic group rather than ranking by it.
 */
interface Embedder {
    val model: String
    val dim: Int
    fun isAvailable(): Boolean
    fun embed(text: String): FloatArray?
}

/**
 * Character n-grams and word unigrams hashed into a fixed-width vector.
 *
 * Cheap, deterministic, identical on every device, and no download. It captures
 * lexical similarity rather than meaning — which in Turkish, where a stem
 * carries half a dozen suffixes, already beats exact keyword matching by a wide
 * margin. When a real embedding model is installed it supersedes this one, and
 * the `model` column makes the changeover safe (DECISIONS D-012).
 */
@Singleton
class HashNgramEmbedder @Inject constructor() : Embedder {
    override val model: String = "hash-ngram-v1"
    override val dim: Int = 256
    override fun isAvailable(): Boolean = true

    override fun embed(text: String): FloatArray? {
        val normalised = normalise(text)
        if (normalised.isBlank()) return null

        val vector = FloatArray(dim)

        // Word unigrams carry the strongest signal, so they weigh most.
        for (word in normalised.split(' ')) {
            if (word.length < 2) continue
            add(vector, "w:$word", 1.0f)
            // Prefixes let a stem match its inflections.
            if (word.length > 4) add(vector, "p:${word.take(4)}", 0.5f)
            if (word.length > 6) add(vector, "p:${word.take(6)}", 0.4f)
        }

        // Character trigrams over the whole string catch typos and compounds.
        val padded = " $normalised "
        for (i in 0..padded.length - 3) {
            add(vector, "c:${padded.substring(i, i + 3)}", 0.25f)
        }

        val norm = sqrt(vector.sumOf { (it * it).toDouble() }).toFloat()
        if (norm == 0f) return null
        for (i in vector.indices) vector[i] /= norm
        return vector
    }

    private fun add(vector: FloatArray, token: String, weight: Float) {
        val h = token.hashCode()
        val index = ((h ushr 1) % dim + dim) % dim
        // A second hash decides the sign, which keeps unrelated tokens from
        // piling into the same bucket with the same polarity.
        val sign = if ((h and 1) == 0) 1f else -1f
        vector[index] += weight * sign
    }

    private fun normalise(text: String): String = text
        .lowercase()
        .replace('İ', 'i')
        .replace('I', 'ı')
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
}

/** Vector storage and comparison. */
object Vectors {
    fun toBytes(vector: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(vector.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        vector.forEach { buffer.putFloat(it) }
        return buffer.array()
    }

    fun fromBytes(bytes: ByteArray): FloatArray {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(bytes.size / 4)
        for (i in out.indices) out[i] = buffer.getFloat()
        return out
    }

    /**
     * Cosine similarity. Both vectors are stored normalised, so this is a dot
     * product; the length guard is here because a corrupted row must return a
     * low score rather than read past the end of an array.
     */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot.coerceIn(-1f, 1f)
    }
}
