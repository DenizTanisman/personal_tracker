package com.tanisman.tracker.data.assistant

import androidx.room.Dao
import androidx.room.Query
import androidx.room.SkipQueryVerification
import androidx.room.Upsert

@Dao
interface DocumentDao {

    @Upsert
    suspend fun upsert(document: DocumentEntity)

    @Upsert
    suspend fun upsertAll(documents: List<DocumentEntity>)

    @Query("SELECT * FROM documents WHERE id = :id")
    suspend fun byId(id: String): DocumentEntity?

    @Query("SELECT * FROM documents WHERE source = :source AND source_id = :sourceId")
    suspend fun bySourceId(source: String, sourceId: String): DocumentEntity?

    @Query("SELECT * FROM documents WHERE deleted = 0 ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<DocumentEntity>

    @Query("SELECT COUNT(*) FROM documents WHERE deleted = 0")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM documents WHERE source = :source AND deleted = 0")
    suspend fun countOf(source: String): Int

    /** A source removed something: keep the row, drop the text. */
    @Query("UPDATE documents SET deleted = 1, body = NULL, search_text = '' WHERE id = :id")
    suspend fun markDeleted(id: String)

    @Query("DELETE FROM documents")
    suspend fun clear()

    /**
     * The keyword pass over everything the phone knows (ÜR-04).
     *
     * `q` is a folded FTS5 match expression, already quoted by
     * [com.tanisman.tracker.data.search.FtsQuery]. The verification is skipped
     * because `documents_fts` is created by raw SQL in the database callback:
     * Room builds its schema from entities and FTS5 is not one of the table
     * kinds it can declare, so it cannot know this table exists.
     *
     * bm25 returns a smaller number for a better match, so ascending is right.
     * The weights say where a hit counts most: the title, then the folders,
     * then the body.
     */
    @SkipQueryVerification
    @Query(
        """
        SELECT documents.* FROM documents_fts
        JOIN documents ON documents.id = documents_fts.doc_id
        WHERE documents_fts MATCH :q AND documents.deleted = 0
        ORDER BY bm25(documents_fts, 10.0, 4.0, 1.0, 0.0), documents.ts DESC
        LIMIT :limit
        """,
    )
    suspend fun search(q: String, limit: Int): List<DocumentEntity>
}

@Dao
interface SyncStateDao {

    @Upsert
    suspend fun upsert(state: SyncStateEntity)

    @Query("SELECT * FROM sync_state WHERE source = :source")
    suspend fun of(source: String): SyncStateEntity?

    @Query("SELECT * FROM sync_state")
    suspend fun all(): List<SyncStateEntity>

    @Query("DELETE FROM sync_state")
    suspend fun clear()
}

@Dao
interface JobDao {

    @Upsert
    suspend fun upsert(job: JobEntity)

    @Query(
        """
        SELECT * FROM jobs
        WHERE state = 'pending' AND next_at <= :now
        ORDER BY priority ASC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun due(now: Long, limit: Int): List<JobEntity>

    @Query("SELECT COUNT(*) FROM jobs WHERE state = 'pending'")
    suspend fun pending(): Int

    @Query("DELETE FROM jobs WHERE state = 'done'")
    suspend fun sweepDone()

    @Query("DELETE FROM jobs")
    suspend fun clear()
}
