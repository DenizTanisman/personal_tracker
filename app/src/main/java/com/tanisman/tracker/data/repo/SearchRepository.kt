package com.tanisman.tracker.data.repo

import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.db.entity.TopicEntity
import androidx.sqlite.db.SimpleSQLiteQuery
import com.tanisman.tracker.data.search.FtsQuery
import com.tanisman.tracker.data.search.ItemQueryBuilder
import com.tanisman.tracker.data.search.SearchQuery
import com.tanisman.tracker.data.search.SearchQueryParser
import com.tanisman.tracker.data.search.Snippet
import com.tanisman.tracker.data.search.SnippetBuilder
import com.tanisman.tracker.data.search.TurkishFold
import com.tanisman.tracker.ml.Embedder
import com.tanisman.tracker.ml.Vectors
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Search (M6, flows C10/C11).
 *
 * Two passes, kept visually separate. The keyword pass is exact and instant.
 * The semantic pass is appended below it as its own group, never interleaved:
 * a fuzzy match that sorts above an exact one makes the exact one look missing.
 */
@Singleton
class SearchRepository @Inject constructor(
    private val db: TrackerDatabase,
    private val embedder: Embedder,
) {
    data class Results(
        val query: String,
        val keyword: List<ItemEntity>,
        val semantic: List<ScoredItem>,
        /** Why the semantic group is absent, when it is. */
        val semanticStatus: SemanticStatus,
        val elapsedMillis: Long,
        /** What the query turned out to mean: its words and its filters (ÜR-05). */
        val parsed: SearchQuery = SearchQuery(raw = query),
        /** Counts beside the results, so a wide query can be narrowed by tapping (ÜR-06). */
        val facets: Facets = Facets(),
    ) {
        val total: Int get() = keyword.size + semantic.size

        /** The folded words a snippet should mark. */
        val terms: List<String>
            get() = (parsed.phrases + parsed.terms).map { TurkishFold.fold(it) }.filter { it.isNotEmpty() }
    }

    /**
     * How the results divide up.
     *
     * Counted from the rows on screen rather than the whole archive: the number
     * beside a folder has to agree with what tapping it shows, and a count of
     * everything would promise results the page does not have.
     */
    data class Facets(
        val topics: List<Count> = emptyList(),
        val kinds: List<Count> = emptyList(),
    )

    data class Count(val label: String, val n: Int)

    data class ScoredItem(val item: ItemEntity, val score: Float)

    enum class SemanticStatus {
        OK,
        /** The store holds vectors, but from a different model than the one loaded. */
        MODEL_MISMATCH,
        /** No embedder is available at all.  */
        UNAVAILABLE,
        NO_VECTORS,
    }

    data class EmptyState(
        val topics: List<TopicEntity>,
        val thisWeek: List<ItemEntity>,
        val longUntouched: List<ItemEntity>,
        /**
         * Notes with no folder and no link (ÜR-11).
         *
         * On the search screen rather than in a corner of the settings, because
         * this is where you come when you are looking for something — and an
         * orphan is most often a note you could not find because it was never
         * filed anywhere.
         */
        val orphans: List<ItemEntity> = emptyList(),
    )

    /** The screen before a query is typed. */
    suspend fun emptyState(today: LocalDate = LocalDate.now()): EmptyState = withContext(Dispatchers.IO) {
        EmptyState(
            topics = db.topics().byFrequencyOnce().take(24),
            thisWeek = db.items().capturedSince(startOfDay(today.minusDays(7))).take(20),
            longUntouched = db.items().longUntouched(startOfDay(today.minusDays(60)), 20),
            orphans = db.links().orphans(12),
        )
    }

    /**
     * Archived and completed items are included by default: the archive exists
     * to be searched, and hiding what was already dealt with is how a note gets
     * saved twice.
     */
    suspend fun search(query: String, limit: Int = DEFAULT_LIMIT): Results =
        withSemantic(keyword(query, limit), limit)

    /**
     * The first pass: exact, indexed, and on screen before the second one
     * starts.
     *
     * It is deliberately separable. The semantic pass has to load and score
     * every vector in the store, and with a real embedding model it also has to
     * embed the query itself — neither of which the user should wait through to
     * see the match they typed the exact words of.
     */
    suspend fun keyword(query: String, limit: Int = DEFAULT_LIMIT): Results =
        withContext(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                return@withContext Results(query, emptyList(), emptyList(), SemanticStatus.OK, 0)
            }
            val parsed = SearchQueryParser.parse(trimmed)
            val rows = if (parsed.isEmpty) emptyList() else run(parsed, limit)
            Results(
                query = trimmed,
                keyword = rows,
                semantic = emptyList(),
                semanticStatus = SemanticStatus.OK,
                elapsedMillis = System.currentTimeMillis() - started,
                parsed = parsed,
                facets = facetsOf(rows),
            )
        }

    /**
     * The index when it can answer, a scan when it cannot.
     *
     * Three paths, and the middle one is why they exist. A query of ordinary
     * words goes to the index. A query mixing a long word with a short one —
     * "ev sahibi", "iş planı", which is half of Turkish — asks the index for
     * the long word and keeps only the rows that also contain the short one. A
     * query of nothing but short words, or of nothing but filters, is answered
     * without the index at all.
     */
    private suspend fun run(parsed: SearchQuery, limit: Int): List<ItemEntity> {
        val match = FtsQuery.of(parsed)
        val postFiltered = match.contains.isNotEmpty()
        val sql = ItemQueryBuilder.build(
            query = parsed,
            match = match,
            limit = if (postFiltered) limit * OVERFETCH else limit,
        )
        val rows = db.items().rawSearch(SimpleSQLiteQuery(sql.text, sql.args.toTypedArray()))
        if (!postFiltered) return rows
        return rows
            .filter { row -> match.contains.all { row.searchText.contains(it) } }
            .take(limit)
    }

    private fun facetsOf(rows: List<ItemEntity>): Facets = Facets(
        topics = rows.mapNotNull { it.topic }
            .groupingBy { it }.eachCount()
            .map { (label, n) -> Count(label, n) }
            .sortedByDescending { it.n }
            .take(6),
        kinds = rows.groupingBy { it.kind }.eachCount()
            .map { (label, n) -> Count(label, n) }
            .sortedByDescending { it.n },
    )

    /**
     * The line of context under a result.
     *
     * The body first, then the fetched summary, then the title: the snippet is
     * there to show *why this row matched*, and a match the user cannot see is
     * what makes a result look like a mistake. The title is already on screen,
     * so it is the last resort rather than the first.
     */
    fun snippetFor(item: ItemEntity, terms: List<String>): Snippet? {
        if (terms.isEmpty()) return null
        return SnippetBuilder.of(item.note.orEmpty(), terms)
            ?: SnippetBuilder.of(item.summary.orEmpty(), terms)
            ?: SnippetBuilder.of(item.why, terms)
    }

    /** The second pass, appended to what [keyword] already returned. */
    suspend fun withSemantic(base: Results, limit: Int = DEFAULT_LIMIT): Results =
        withContext(Dispatchers.IO) {
            if (base.query.isEmpty()) return@withContext base
            val started = System.currentTimeMillis()
            val exclude = run(SearchQueryParser.parse(base.query), ID_SCAN_LIMIT)
                .map { it.id }.toHashSet()
            val (semantic, status) = semanticPass(base.query, exclude, limit)
            base.copy(
                semantic = semantic,
                semanticStatus = status,
                elapsedMillis = base.elapsedMillis + (System.currentTimeMillis() - started),
            )
        }

    /**
     * The semantic pass never returns garbage in place of nothing.
     *
     * If the vectors in the store were produced by a different embedder than
     * the one answering the query, the group is disabled and the reason is
     * surfaced — a cosine between two embedding spaces is a confident number
     * with no meaning behind it.
     */
    private suspend fun semanticPass(
        query: String,
        exclude: Set<String>,
        limit: Int,
    ): Pair<List<ScoredItem>, SemanticStatus> {
        if (!embedder.isAvailable()) return emptyList<ScoredItem>() to SemanticStatus.UNAVAILABLE

        val rows = db.embeddings().byModel(embedder.model)
        if (rows.isEmpty()) {
            val others = db.embeddings().countOtherModels(embedder.model)
            return emptyList<ScoredItem>() to
                if (others > 0) SemanticStatus.MODEL_MISMATCH else SemanticStatus.NO_VECTORS
        }

        val queryVector = embedder.embed(query)
            ?: return emptyList<ScoredItem>() to SemanticStatus.UNAVAILABLE

        val scored = rows.asSequence()
            .filter { it.itemId !in exclude && it.dim == embedder.dim }
            .map { it.itemId to Vectors.cosine(queryVector, Vectors.fromBytes(it.vector)) }
            .filter { it.second >= MIN_SIMILARITY }
            .sortedByDescending { it.second }
            .take(limit)
            .toList()

        if (scored.isEmpty()) return emptyList<ScoredItem>() to SemanticStatus.OK

        val items = scored.mapNotNull { (id, score) ->
            db.items().byId(id)?.takeIf { !it.deleted }?.let { ScoredItem(it, score) }
        }
        return items to SemanticStatus.OK
    }

    private companion object {
        /** Below this the match is noise, and noise below an exact hit is worse than nothing. */
        const val MIN_SIMILARITY = 0.35f
        const val DEFAULT_LIMIT = 50

        /**
         * How many rows to ask the index for when a short word still has to be
         * checked afterwards. Three times the page: enough that filtering
         * rarely empties it, small enough that a wide query stays cheap.
         */
        const val OVERFETCH = 3

        /** The ids the semantic pass excludes. Bounded, because it is only an exclusion set. */
        const val ID_SCAN_LIMIT = 2000
    }
}
