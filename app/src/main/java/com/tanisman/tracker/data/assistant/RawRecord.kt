package com.tanisman.tracker.data.assistant

import com.tanisman.tracker.data.search.TurkishFold
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One thing as its source handed it over (ÜR-03).
 *
 * This is what lands in the raw store, and the raw store is the truth the index
 * is rebuilt from. It therefore holds what the source said and nothing the app
 * decided: no ranking, no folded copies, no tier. Those are computed again on
 * every rebuild, which is what lets the rules change without re-downloading a
 * mailbox.
 */
@Serializable
data class RawRecord(
    val source: String,
    val sourceId: String,
    val kind: String,
    /** Epoch milliseconds, the source's own timestamp. */
    val ts: Long,
    val title: String? = null,
    val body: String? = null,
    val url: String? = null,
    val threadId: String? = null,
    val person: String? = null,
    /** kendi | dis | karisik */
    val trust: String = TRUST_EXTERNAL,
    /** 0 ordinary, 1 sensitive, 2 secret. */
    val sensitivity: Int = 0,
    val lang: String? = null,
    /** Whatever else the source carried, as a JSON object string. */
    val meta: String? = null,
    /** The source says this is gone. */
    val deleted: Boolean = false,
) {

    /**
     * The row this record projects to.
     *
     * Every derived value is computed here, from the record alone, so two
     * rebuilds of the same raw file produce byte-identical rows — the same
     * promise the event log makes for the tracker's own data.
     */
    fun toDocument(indexedAt: Long): DocumentEntity {
        val searchable = listOfNotNull(title, body, person, url)
            .filter { it.isNotBlank() }
            .joinToString("\n")
        return DocumentEntity(
            id = idOf(source, sourceId),
            source = source,
            sourceId = sourceId,
            threadId = threadId,
            kind = kind,
            ts = ts,
            personId = person,
            title = title,
            body = body,
            bodyHash = hashOf(title.orEmpty() + "\u0000" + body.orEmpty()),
            url = url,
            trust = trust,
            sensitivity = sensitivity,
            tier = "hot",
            lang = lang,
            meta = meta,
            deleted = deleted,
            indexedAt = indexedAt,
            searchTitle = TurkishFold.fold(title.orEmpty()),
            searchTags = TurkishFold.fold(listOfNotNull(source, person).joinToString(" ")),
            searchText = TurkishFold.fold(searchable),
        )
    }

    fun toLine(): String = json.encodeToString(serializer(), this)

    companion object {
        const val TRUST_MINE = "kendi"
        const val TRUST_EXTERNAL = "dis"
        const val TRUST_MIXED = "karisik"

        private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

        fun fromLine(line: String): RawRecord = json.decodeFromString(serializer(), line)

        /**
         * A document's id is derived, never generated.
         *
         * A random id would make every rebuild produce different rows, so
         * anything pointing at a document — a card's citation, a link, a job in
         * the queue — would break the moment the index was rebuilt. Hashing the
         * source and its own id keeps the same mail the same document for ever.
         */
        fun idOf(source: String, sourceId: String): String =
            hashOf("$source\u0000$sourceId").take(32)

        private fun hashOf(text: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
