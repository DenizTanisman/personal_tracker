package com.tanisman.tracker.data.search

/**
 * The SQL a parsed query turns into (ÜR-05).
 *
 * Three shapes, picked by what the query actually contains:
 *
 * * **words the index can answer** — join the FTS table, rank by bm25;
 * * **only short words** — scan the folded column with `LIKE`, because the
 *   trigram index has no entry shorter than three characters;
 * * **no words at all**, just filters — no text matching, newest first. "Bu
 *   ayın yüksek öncelikli işleri" is a legitimate question with nothing to
 *   search for.
 *
 * Values are always bound, never pasted. The query text is fixed and only the
 * arguments change, which is the same rule the hand-written queries follow.
 */
object ItemQueryBuilder {

    data class Sql(val text: String, val args: List<Any>)

    fun build(query: SearchQuery, match: FtsQuery.Match, limit: Int): Sql {
        val args = mutableListOf<Any>()
        val where = mutableListOf("items.deleted = 0")

        val indexed = match.expression != null
        val head = if (indexed) {
            args += match.expression!!
            where += "items_fts MATCH ?"
            "SELECT items.* FROM items_fts JOIN items ON items.id = items_fts.item_id"
        } else {
            if (query.hasText) {
                args += TurkishFold.fold(query.text())
                where += "items.search_text LIKE '%' || ? || '%'"
            }
            "SELECT items.* FROM items"
        }

        with(query.filters) {
            kind?.let { where += "items.kind = ?"; args += it }
            priority?.let { where += "items.priority = ?"; args += it }
            outcome?.let { where += "items.outcome = ?"; args += it }
            source?.let { where += "items.source = ?"; args += it }
            topic?.let {
                // The folded tag column rather than the topic itself: SQLite
                // compares "Ev" and "ev" as different strings outside ASCII, so
                // an exact match would fail on the folders most likely to be
                // typed by hand.
                where += "items.search_tags LIKE '%' || ? || '%'"
                args += TurkishFold.fold(it)
            }
            subtopic?.let {
                where += "items.search_tags LIKE '%' || ? || '%'"
                args += TurkishFold.fold(it)
            }
            from?.let {
                where += "items.search_tags LIKE '%' || ? || '%'"
                args += TurkishFold.fold(it)
            }
            // created_at is an ISO timestamp, so its first ten characters sort
            // exactly like the date they spell.
            after?.let { where += "substr(items.created_at, 1, 10) >= ?"; args += it.toString() }
            before?.let { where += "substr(items.created_at, 1, 10) <= ?"; args += it.toString() }
            expiryBefore?.let {
                where += "items.expiry IS NOT NULL AND items.expiry <= ?"
                args += it.toString()
            }
        }

        // Exclusions the index could not take (a word shorter than a trigram)
        // are applied here instead, so a "-word" always means something.
        for (excluded in query.exclusions.map { TurkishFold.fold(it) }) {
            if (excluded.length >= FtsQuery.MIN_TRIGRAM && indexed) continue
            if (excluded.isEmpty()) continue
            where += "items.search_text NOT LIKE '%' || ? || '%'"
            args += excluded
        }

        val order = if (indexed) {
            "ORDER BY bm25(items_fts, 10.0, 4.0, 1.0, 0.0), items.last_touched_at DESC"
        } else {
            "ORDER BY items.last_touched_at DESC"
        }

        args += limit
        return Sql(
            text = "$head WHERE ${where.joinToString(" AND ")} $order LIMIT ?",
            args = args,
        )
    }
}
