package com.tanisman.tracker.data.search

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The full-text index (ÜR-04).
 *
 * Until now the keyword pass was `LIKE '%q%'`, which reads every row, cannot
 * rank and cannot say where the match was. This replaces it with FTS5, which
 * ships inside the SQLCipher build the app already depends on — no new library,
 * and the index lives inside the encrypted database like everything else.
 *
 * **Why the trigram tokenizer.** The ordinary tokenizers index whole words, so
 * "kitap" does not find "kitaplarımdan" and Turkish needs a stemmer that does
 * not exist for it in SQLite. `trigram` indexes every three-character run
 * instead, which matches inside a word from any position: suffixes stop
 * mattering, and so do prefixes. The cost is a larger index and a three
 * character minimum, and the short-query path in [FtsQuery] covers the latter.
 *
 * **Why the text is folded first.** FTS5 does not know Turkish either: to it
 * "ÇALIŞMA" and "çalışma" are different strings. The columns hold the folded
 * copy written by the projection ([TurkishFold]), and queries are folded the
 * same way.
 *
 * **Why triggers rather than writing both tables from Kotlin.** A write that
 * reached one table and not the other would be a note that exists and cannot
 * be found. SQLite keeps them in step inside the same transaction, including
 * the writes that come from a rebuild.
 */
object Fts {

    const val ITEMS_TABLE = "items_fts"
    const val DOCUMENTS_TABLE = "documents_fts"

    /** The tracker's own notes. Called from the tracker database callback. */
    fun applyItemIndex(db: SupportSQLiteDatabase) = apply(
        db = db,
        table = ITEMS_TABLE,
        sourceTable = "items",
        keyColumn = "item_id",
    )

    /** Everything the phone collected. Called from the assistant database callback. */
    fun applyDocumentIndex(db: SupportSQLiteDatabase) = apply(
        db = db,
        table = DOCUMENTS_TABLE,
        sourceTable = "documents",
        keyColumn = "doc_id",
    )

    private fun apply(
        db: SupportSQLiteDatabase,
        table: String,
        sourceTable: String,
        keyColumn: String,
    ) {
        db.execSQL(
            """
            CREATE VIRTUAL TABLE IF NOT EXISTS $table USING fts5(
                title, tags, body, $keyColumn UNINDEXED, tokenize = 'trigram'
            )
            """.trimIndent(),
        )

        // Dropped and recreated rather than IF NOT EXISTS: a trigger written by
        // an older build keeps the shape it had then, and a corrected rule that
        // only applies to fresh installs is the one place a fix silently fails.
        for (suffix in listOf("ai", "au", "ad")) {
            db.execSQL("DROP TRIGGER IF EXISTS ${table}_$suffix")
        }
        db.execSQL(
            """
            CREATE TRIGGER ${table}_ai AFTER INSERT ON $sourceTable BEGIN
                INSERT INTO $table(title, tags, body, $keyColumn)
                VALUES (new.search_title, new.search_tags, new.search_text, new.id);
            END
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TRIGGER ${table}_au AFTER UPDATE ON $sourceTable BEGIN
                DELETE FROM $table WHERE $keyColumn = old.id;
                INSERT INTO $table(title, tags, body, $keyColumn)
                VALUES (new.search_title, new.search_tags, new.search_text, new.id);
            END
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TRIGGER ${table}_ad AFTER DELETE ON $sourceTable BEGIN
                DELETE FROM $table WHERE $keyColumn = old.id;
            END
            """.trimIndent(),
        )

        // Self-healing backfill. The triggers only see writes that happen after
        // they exist, so rows already in the table on the day the index is
        // added — or after a trigger was somehow lost — would be invisible to
        // search while looking perfectly healthy on screen.
        db.execSQL(
            """
            INSERT INTO $table(title, tags, body, $keyColumn)
            SELECT search_title, search_tags, search_text, id FROM $sourceTable
            WHERE id NOT IN (SELECT $keyColumn FROM $table)
            """.trimIndent(),
        )
    }
}

/**
 * Turning what was typed into something FTS5 will accept.
 *
 * A search box takes anything: quotes, hyphens, `*`, an apostrophe in a Turkish
 * possessive. FTS5's match syntax treats most of those as operators, so an
 * unescaped query is at best wrong and at worst a syntax error thrown at
 * someone who typed a perfectly ordinary sentence. Every term is therefore
 * wrapped in double quotes, with internal quotes doubled, which makes it a
 * literal string to FTS5 and nothing else.
 */
object FtsQuery {

    /** Below this the trigram index has nothing to match on. */
    const val MIN_TRIGRAM = 3

    /**
     * What to ask the index, and what the index cannot answer.
     *
     * Turkish is full of two-letter words — ev, su, iş, ay — and they turn up
     * inside ordinary queries: "ev sahibi", "iş planı". The trigram index has
     * no entry for them, so they are taken out of the match expression and
     * handed back in [contains] for the caller to filter the candidate rows
     * with. Dropping them instead would answer a different question than the
     * one that was asked, and refusing the whole query would blank the screen
     * over one short word.
     *
     * @param expression null when nothing in the query is long enough to look
     *   up, in which case the caller scans instead.
     */
    data class Match(val expression: String?, val contains: List<String>)

    fun of(rawQuery: String): Match = build(
        terms = TurkishFold.fold(rawQuery).split(' ', '\n', '\t').map { it.trim() },
        phrases = emptyList(),
        exclusions = emptyList(),
    )

    /** The same, for a query whose filters have already been taken out (ÜR-05). */
    fun of(query: SearchQuery): Match = build(
        terms = query.terms.map { TurkishFold.fold(it) },
        phrases = query.phrases.map { TurkishFold.fold(it) },
        exclusions = query.exclusions.map { TurkishFold.fold(it) },
    )

    private fun build(
        terms: List<String>,
        phrases: List<String>,
        exclusions: List<String>,
    ): Match {
        val words = terms.filter { it.isNotEmpty() }
        val long = words.filter { it.length >= MIN_TRIGRAM }
        val short = words.filter { it.length < MIN_TRIGRAM }
        val usablePhrases = phrases.filter { it.length >= MIN_TRIGRAM }

        val required = usablePhrases + long
        if (required.isEmpty()) return Match(null, short + phrases.filter { it.isNotEmpty() })

        // Terms are ANDed: every word typed has to appear somewhere in the row.
        // Two words that both appear is what the user meant; either-or turns a
        // narrowing query into a widening one.
        val head = required.joinToString(" AND ") { quote(it) }
        val tail = exclusions.filter { it.length >= MIN_TRIGRAM }
            .joinToString("") { " NOT " + quote(it) }
        return Match(head + tail, short)
    }

    /** The whole query as one literal phrase, spaces included. */
    fun phrase(rawQuery: String): String? {
        val folded = TurkishFold.fold(rawQuery).trim()
        if (folded.length < MIN_TRIGRAM) return null
        return quote(folded)
    }

    private fun quote(term: String): String = "\"" + term.replace("\"", "\"\"") + "\""
}
