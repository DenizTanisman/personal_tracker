package com.tanisman.tracker.data.repo

import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.db.entity.ItemLinkEntity
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import com.tanisman.tracker.data.log.Ulid
import com.tanisman.tracker.data.search.FtsQuery
import com.tanisman.tracker.data.search.TurkishFold
import com.tanisman.tracker.ml.Embedder
import com.tanisman.tracker.ml.Vectors
import java.time.OffsetDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What a note has to do with the others (ÜR-08 … ÜR-11).
 *
 * The second brain, in the only form that survives this app's rules: links are
 * events, so they outlive the projection, travel with the log and can be taken
 * back. Nothing here infers anything on its own — it proposes, and a link is
 * written when a person accepts it.
 */
@Singleton
class LinkRepository @Inject constructor(
    private val db: TrackerDatabase,
    private val log: EventLog,
    private val projector: Projector,
    private val embedder: Embedder,
) {

    /**
     * A closed set of relations, on purpose.
     *
     * An open vocabulary grows a synonym for every mood — "ilgili", "alakalı",
     * "benzer" — and then needs a second system to keep itself tidy. Six
     * relations answer the questions that actually come up, and a seventh can
     * be added the day one of them is genuinely missing.
     */
    enum class Relation(val wire: String, val label: String, val symmetric: Boolean) {
        RELATED("related", "ilgili", true),
        CONTINUES("continues", "devamı", false),
        SOURCE("source", "kaynağı", false),
        PART("part", "parçası", false),
        SUPPORTS("supports", "destekler", false),
        CONTRADICTS("contradicts", "çelişir", true);

        companion object {
            fun from(wire: String?) = entries.firstOrNull { it.wire == wire } ?: RELATED
        }
    }

    /** One end of a link, resolved to the note it points at. */
    data class Edge(
        val link: ItemLinkEntity,
        val other: ItemEntity?,
        /** True when this note is the one the link points **at**. */
        val incoming: Boolean,
    ) {
        val relation: Relation get() = Relation.from(link.rel)
        val broken: Boolean get() = other == null || other.deleted
    }

    data class Neighbourhood(val outgoing: List<Edge>, val incoming: List<Edge>) {
        val isEmpty: Boolean get() = outgoing.isEmpty() && incoming.isEmpty()
    }

    /** Why a link is being proposed. Shown, because an unexplained suggestion is noise. */
    enum class Reason(val label: String) {
        SIMILAR("benzer"),
        MENTION("adı geçiyor"),
    }

    data class Suggestion(val item: ItemEntity, val reason: Reason, val score: Float)

    // ------------------------------------------------------------------ links

    /**
     * Tie two notes together.
     *
     * A link to itself is refused rather than stored and hidden: it is always a
     * mistake, and a row that exists but never shows is worse than an error.
     */
    suspend fun link(
        from: String,
        to: String,
        relation: Relation = Relation.RELATED,
        why: String? = null,
        origin: String = ORIGIN_MANUAL,
    ): Result<String> = withContext(Dispatchers.IO) {
        if (from == to) return@withContext Result.failure(IllegalArgumentException("kendine bağlanamaz"))
        if (db.items().byId(from) == null || db.items().byId(to) == null) {
            return@withContext Result.failure(IllegalArgumentException("not bulunamadı"))
        }
        db.links().between(from, to).firstOrNull { it.rel == relation.wire }?.let {
            return@withContext Result.success(it.id)
        }

        val id = Ulid.generate()
        val event = log.append(
            EventType.ITEM_LINKED,
            buildJsonObject {
                put("id", id)
                put("from", from)
                put("to", to)
                put("rel", relation.wire)
                why?.trim()?.takeIf { it.isNotEmpty() }?.let { put("why", it) }
                put("origin", origin)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
        Result.success(id)
    }

    suspend fun unlink(linkId: String) = withContext(Dispatchers.IO) {
        val event = log.append(
            EventType.ITEM_UNLINKED,
            buildJsonObject {
                put("id", linkId)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /** Everything this note points at, and everything pointing at it. */
    suspend fun neighbourhood(id: String): Neighbourhood = withContext(Dispatchers.IO) {
        Neighbourhood(
            outgoing = db.links().outgoing(id).map {
                Edge(it, db.items().byId(it.toId), incoming = false)
            },
            incoming = db.links().incoming(id).map {
                Edge(it, db.items().byId(it.fromId), incoming = true)
            },
        )
    }

    suspend fun linkCount(id: String): Int = withContext(Dispatchers.IO) { db.links().countOf(id) }

    // ------------------------------------------------------------ suggestions

    /**
     * Notes this one might belong with (ÜR-10).
     *
     * Two cheap signals, no model: rows whose vectors sit near this one, and
     * rows whose text contains this note's title. Both are reasons a person can
     * check in a second, which is what makes accepting or dismissing them fast
     * enough to do daily. Anything already linked is left out — a suggestion to
     * do what is done is how a list stops being read.
     */
    suspend fun suggestions(id: String, limit: Int = 6): List<Suggestion> = withContext(Dispatchers.IO) {
        val item = db.items().byId(id) ?: return@withContext emptyList()
        val linked = db.links().of(id).flatMap { listOf(it.fromId, it.toId) }.toSet() + id

        val mentions = mentionsOf(item, linked)
        val similar = similarTo(item, linked + mentions.map { it.item.id })

        (mentions + similar).take(limit)
    }

    private suspend fun mentionsOf(item: ItemEntity, exclude: Set<String>): List<Suggestion> {
        val match = FtsQuery.of(item.why).expression ?: return emptyList()
        return db.items().ftsSearch(match, MENTION_SCAN)
            .filter { it.id !in exclude && !it.deleted }
            .map { Suggestion(it, Reason.MENTION, 1f) }
            .take(3)
    }

    private suspend fun similarTo(item: ItemEntity, exclude: Set<String>): List<Suggestion> {
        if (!embedder.isAvailable()) return emptyList()
        val own = db.embeddings().byModel(embedder.model).firstOrNull { it.itemId == item.id }
            ?: return emptyList()
        val ownVector = Vectors.fromBytes(own.vector)

        return db.embeddings().byModel(embedder.model)
            .asSequence()
            .filter { it.itemId !in exclude && it.dim == own.dim }
            .map { it.itemId to Vectors.cosine(ownVector, Vectors.fromBytes(it.vector)) }
            .filter { it.second >= MIN_SIMILARITY }
            .sortedByDescending { it.second }
            .take(6)
            .toList()
            .mapNotNull { (candidateId, score) ->
                db.items().byId(candidateId)
                    ?.takeIf { !it.deleted }
                    ?.let { Suggestion(it, Reason.SIMILAR, score) }
            }
    }

    // ---------------------------------------------------------------- tidying

    /** Notes with no folder and no link — the work list, not a score (ÜR-11). */
    suspend fun orphans(limit: Int = 20): List<ItemEntity> =
        withContext(Dispatchers.IO) { db.links().orphans(limit) }

    /**
     * The same link, saved before (ÜR-11).
     *
     * Checked at capture, because the moment to say "you already have this" is
     * before a second copy exists, and because the old note's reason is the
     * thing worth seeing: what you wanted it for three weeks ago is usually
     * what you want it for now.
     */
    suspend fun existingWithUrl(url: String?): ItemEntity? = withContext(Dispatchers.IO) {
        val raw = url?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
        val normalised = normaliseUrl(raw) ?: return@withContext null

        // The exact string first, because the same app shares the same link the
        // same way and that is the common case. The stored column holds the URL
        // as it arrived, so the normalised form would not match it.
        db.links().byUrl(raw)
            ?: db.items().ftsSearch(FtsQuery.phrase(normalised) ?: return@withContext null, 10)
                .firstOrNull { normaliseUrl(it.url) == normalised }
    }

    suspend fun renameTopic(from: String, to: String) = withContext(Dispatchers.IO) {
        if (from.isBlank() || to.isBlank() || from == to) return@withContext
        val event = log.append(
            EventType.TOPIC_RENAMED,
            buildJsonObject {
                put("from", from)
                put("to", to)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    suspend fun mergeTopics(from: String, into: String) = withContext(Dispatchers.IO) {
        if (from.isBlank() || into.isBlank() || from == into) return@withContext
        val event = log.append(
            EventType.TOPIC_MERGED,
            buildJsonObject {
                put("from", from)
                put("into", into)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    companion object {
        const val ORIGIN_MANUAL = "manual"
        const val ORIGIN_SUGGESTED = "suggested"
        const val ORIGIN_AGENT = "agent"

        private const val MIN_SIMILARITY = 0.40f
        private const val MENTION_SCAN = 20

        /**
         * Two links to the same page written two ways.
         *
         * Only the parts that never change the page are dropped: the scheme,
         * `www.`, a trailing slash and the tracking parameters every share
         * sheet adds. Query strings are kept otherwise, because for plenty of
         * sites they *are* the page.
         */
        fun normaliseUrl(url: String?): String? {
            val trimmed = url?.trim()?.lowercase() ?: return null
            if (trimmed.isEmpty()) return null
            var rest = trimmed.substringAfter("://", trimmed)
            rest = rest.removePrefix("www.")
            rest = rest.substringBefore('#')
            val (path, query) = rest.substringBefore('?') to rest.substringAfter('?', "")
            val kept = query.split('&')
                .filter { it.isNotEmpty() && TRACKING.none { tag -> it.startsWith("$tag=") } }
                .sorted()
                .joinToString("&")
            val base = path.trimEnd('/')
            return if (kept.isEmpty()) base else "$base?$kept"
        }

        private val TRACKING = listOf(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
            "fbclid", "gclid", "igshid", "si", "ref", "ref_src", "s",
        )
    }
}

/** The kind an entity note carries (ÜR-09). */
enum class EntityKind(val wire: String, val label: String) {
    PERSON("person", "kişi"),
    ORG("org", "kurum"),
    PROJECT("project", "proje"),
    CONCEPT("concept", "kavram"),
    PLACE("place", "yer");

    companion object {
        fun from(wire: String?) = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * An entity is a note (ÜR-09).
 *
 * "Ömer", "İnfina", "42 okulu" get a row in `items` like everything else, with
 * `kind = "entity"` and the kind of entity in the subtopic. No second table, no
 * second screen, no second set of rules — and the page for a person is simply
 * the backlinks of their note, which the link table already answers.
 */
const val KIND_ENTITY = "entity"

fun ItemEntity.isEntity(): Boolean = kind == KIND_ENTITY

fun ItemEntity.entityKind(): EntityKind? =
    if (isEntity()) EntityKind.from(subtopic?.let { TurkishFold.fold(it) }) else null
