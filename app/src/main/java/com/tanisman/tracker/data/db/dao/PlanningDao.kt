package com.tanisman.tracker.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.SkipQueryVerification
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.room.Upsert
import com.tanisman.tracker.data.db.entity.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ItemDao {
    @Upsert
    suspend fun upsert(item: ItemEntity)

    @Upsert
    suspend fun upsertAll(items: List<ItemEntity>)

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun byId(id: String): ItemEntity?

    /**
     * What a triage session has to decide.
     *
     * Two kinds of item: one never triaged, and one the decay sweep demoted.
     * The second is not optional. Decay drops an item a level and flags it for
     * re-confirmation — and a flag on a row in a collapsed list is not a
     * re-confirmation, it is a label nobody acts on. Bringing it back into the
     * session is what makes the demotion a question rather than a verdict.
     */
    @Query(
        "SELECT * FROM items WHERE deleted = 0 AND (triage_state = 'pending' OR decay_flagged = 1) " +
            "ORDER BY COALESCE(expiry, '9999-12-31') ASC, created_at ASC",
    )
    fun pendingTriage(): Flow<List<ItemEntity>>

    @Query(
        "SELECT * FROM items WHERE deleted = 0 AND (triage_state = 'pending' OR decay_flagged = 1) " +
            "ORDER BY COALESCE(expiry, '9999-12-31') ASC, created_at ASC LIMIT :limit",
    )
    suspend fun pendingTriageBatch(limit: Int): List<ItemEntity>

    @Query("SELECT COUNT(*) FROM items WHERE deleted = 0 AND (triage_state = 'pending' OR decay_flagged = 1)")
    fun pendingTriageCount(): Flow<Int>

    @Query("SELECT * FROM items WHERE deleted = 0 AND enrich_state = 'raw' ORDER BY created_at ASC LIMIT :limit")
    suspend fun awaitingEnrichment(limit: Int): List<ItemEntity>

    /**
     * Every item worth enriching again, whatever state it is in. Used only when
     * the enrichment logic itself has changed — a parser fix does not reach
     * summaries that were already written.
     */
    @Query("SELECT * FROM items WHERE deleted = 0 ORDER BY created_at ASC LIMIT :limit")
    suspend fun allForReenrichment(limit: Int): List<ItemEntity>

    @Query("SELECT * FROM items WHERE deleted = 0 ORDER BY created_at DESC")
    fun all(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE deleted = 0 AND triage_state = 'triaged' ORDER BY created_at DESC")
    fun triaged(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE deleted = 0 AND priority = :priority ORDER BY created_at DESC")
    fun byPriority(priority: String): Flow<List<ItemEntity>>

    @Query("SELECT COUNT(*) FROM items WHERE deleted = 0 AND priority = 'high'")
    suspend fun highPriorityCount(): Int

    @Query("SELECT * FROM items WHERE deleted = 0 AND priority = 'high' ORDER BY last_touched_at ASC")
    suspend fun highPriorityItems(): List<ItemEntity>

    /**
     * Candidates for the decay sweep: high priority, untouched past the cut-off.
     *
     * An item with a deadline still ahead of it is never a candidate. Decay
     * exists to clear out what stopped mattering, and the one thing a date
     * proves is that this has not stopped mattering — demoting it would push
     * the item down the list precisely as it becomes urgent. A deadline that
     * has already passed offers no such protection.
     */
    @Query(
        "SELECT * FROM items WHERE deleted = 0 AND priority = 'high' AND last_touched_at < :cutoff " +
            "AND (expiry IS NULL OR expiry < :today)",
    )
    suspend fun decayCandidates(cutoff: String, today: String): List<ItemEntity>

    @Query("SELECT * FROM items WHERE deleted = 0 AND expiry IS NOT NULL AND expiry >= :today ORDER BY expiry ASC")
    fun upcoming(today: String): Flow<List<ItemEntity>>

    /** Every note filed under one folder — what a rename or a merge has to walk. */
    @Query("SELECT * FROM items WHERE topic = :topic")
    suspend fun withTopic(topic: String): List<ItemEntity>

    /**
     * Keyword pass. Parameterised, never concatenated — the query text is fixed
     * and only the bound value changes (0.4 GÜVENLİK PROTOKOLÜ).
     *
     * Ordered by where the match landed, not by when the item was last opened.
     * An item whose own words begin with the query is the one that was meant;
     * a hit buried in a fetched summary or a URL path is a coincidence, and
     * ranking the coincidence above the intention on recency alone is how a
     * search stops being trusted.
     *
     * `q` arrives **already folded** (`TurkishFold.fold`), and matches the
     * folded columns rather than the original fields — otherwise "CALISMA"
     * would not find "çalışma". The search columns include the note body, so
     * the text written by hand is searchable like everything else.
     */
    @Query(
        """
        SELECT * FROM items
        WHERE deleted = 0 AND search_text LIKE '%' || :q || '%'
        ORDER BY
            CASE
                WHEN search_title LIKE :q || '%' THEN 0
                WHEN search_title LIKE '%' || :q || '%' THEN 1
                WHEN search_tags LIKE '%' || :q || '%' THEN 2
                ELSE 3
            END,
            last_touched_at DESC
        LIMIT :limit
        """,
    )
    suspend fun keywordSearch(q: String, limit: Int): List<ItemEntity>

    /**
     * Every id the keyword pass matches, not just the page of them shown.
     *
     * The semantic group exists to surface what the keyword pass *missed*. With
     * a few hundred matches and a fifty-row limit, excluding only the rows on
     * screen fills the semantic group with more literal matches — the same
     * answer again, wearing a similarity score.
     */
    @Query(
        """
        SELECT id FROM items
        WHERE deleted = 0 AND search_text LIKE '%' || :q || '%'
        """,
    )
    suspend fun keywordSearchIds(q: String): List<String>

    /**
     * The indexed keyword pass (ÜR-04).
     *
     * `q` is a folded FTS5 match expression built by
     * [com.tanisman.tracker.data.search.FtsQuery]; the query above stays for
     * the one- and two-letter case, which the trigram index cannot answer.
     *
     * Verification is skipped because `items_fts` is created by raw SQL in the
     * database callback: Room builds its schema from entities, and an FTS5
     * table is not one of the kinds it can declare, so it cannot know the
     * table exists.
     *
     * `bm25` gives a smaller number to a better match, so ascending is right.
     * The weights are the ranking rule that the CASE ladder used to be: a hit
     * in the title counts ten times a hit in the body, a folder four times.
     */
    @SkipQueryVerification
    @Query(
        """
        SELECT items.* FROM items_fts
        JOIN items ON items.id = items_fts.item_id
        WHERE items_fts MATCH :q AND items.deleted = 0
        ORDER BY bm25(items_fts, 10.0, 4.0, 1.0, 0.0), items.last_touched_at DESC
        LIMIT :limit
        """,
    )
    suspend fun ftsSearch(q: String, limit: Int): List<ItemEntity>

    /**
     * Search with filters (ÜR-05).
     *
     * The shape of the query depends on what was typed — an index join, a
     * scan, or neither — so it is built by [com.tanisman.tracker.data.search.ItemQueryBuilder]
     * and handed over here. Values are bound, never pasted: what varies is the
     * arguments, not the SQL.
     */
    @RawQuery
    suspend fun rawSearch(query: SupportSQLiteQuery): List<ItemEntity>

    @Query("SELECT * FROM items WHERE deleted = 0 AND last_touched_at < :cutoff ORDER BY last_touched_at ASC LIMIT :limit")
    suspend fun longUntouched(cutoff: String, limit: Int): List<ItemEntity>

    @Query("SELECT * FROM items WHERE deleted = 0 AND created_at >= :since ORDER BY created_at DESC")
    suspend fun capturedSince(since: String): List<ItemEntity>

    @Query("DELETE FROM items")
    suspend fun clear()
}

@Dao
interface EmbeddingDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(embedding: ItemEmbeddingEntity)

    @Query("SELECT * FROM item_embeddings WHERE model = :model")
    suspend fun byModel(model: String): List<ItemEmbeddingEntity>

    @Query("SELECT COUNT(*) FROM item_embeddings WHERE model <> :model")
    suspend fun countOtherModels(model: String): Int

    @Query("SELECT item_id FROM item_embeddings WHERE model = :model")
    suspend fun idsForModel(model: String): List<String>

    @Query("DELETE FROM item_embeddings")
    suspend fun clear()
}

@Dao
interface TopicDao {
    @Upsert
    suspend fun upsert(topic: TopicEntity)

    @Upsert
    suspend fun upsertSub(sub: SubtopicEntity)

    @Query("SELECT * FROM topics ORDER BY use_count DESC, name ASC")
    fun byFrequency(): Flow<List<TopicEntity>>

    /** Every folder, favourites first. Ordering inside the app is finer than this. */
    @Query("SELECT * FROM topics ORDER BY favourite DESC, name ASC")
    fun allTopics(): Flow<List<TopicEntity>>

    @Query("SELECT * FROM subtopics ORDER BY use_count DESC, name ASC")
    fun allSubtopics(): Flow<List<SubtopicEntity>>

    @Query("SELECT * FROM topics ORDER BY use_count DESC, name ASC")
    suspend fun byFrequencyOnce(): List<TopicEntity>

    @Query("SELECT * FROM subtopics WHERE topic = :topic ORDER BY use_count DESC, name ASC")
    suspend fun subtopicsOf(topic: String): List<SubtopicEntity>

    @Query("SELECT * FROM topics WHERE name = :name")
    suspend fun byName(name: String): TopicEntity?

    /** A folder that was renamed or merged away (ÜR-11). */
    @Query("DELETE FROM topics WHERE name = :name")
    suspend fun deleteByName(name: String)

    @Query("DELETE FROM subtopics WHERE topic = :topic")
    suspend fun deleteSubtopicsOf(topic: String)

    @Query("DELETE FROM topics")
    suspend fun clear()

    @Query("DELETE FROM subtopics")
    suspend fun clearSub()
}

@Dao
interface QuarterDao {
    @Upsert suspend fun upsertQuarter(q: QuarterEntity)
    @Upsert suspend fun upsertSubjects(s: List<SubjectEntity>)
    @Upsert suspend fun upsertMilestones(m: List<MilestoneEntity>)

    @Query("SELECT * FROM quarters ORDER BY start DESC LIMIT 1")
    fun current(): Flow<QuarterEntity?>

    @Query("SELECT * FROM quarters ORDER BY start DESC LIMIT 1")
    suspend fun currentOnce(): QuarterEntity?

    @Query("SELECT * FROM subjects WHERE quarter_id = :quarterId ORDER BY share DESC, id ASC")
    fun subjects(quarterId: String): Flow<List<SubjectEntity>>

    @Query("SELECT * FROM subjects WHERE quarter_id = :quarterId ORDER BY share DESC, id ASC")
    suspend fun subjectsOnce(quarterId: String): List<SubjectEntity>

    @Query("SELECT * FROM milestones WHERE subject_id IN (SELECT id FROM subjects WHERE quarter_id = :quarterId) ORDER BY month ASC, id ASC")
    fun milestones(quarterId: String): Flow<List<MilestoneEntity>>

    @Query("SELECT * FROM milestones WHERE subject_id IN (SELECT id FROM subjects WHERE quarter_id = :quarterId) ORDER BY month ASC, id ASC")
    suspend fun milestonesOnce(quarterId: String): List<MilestoneEntity>

    @Query("SELECT * FROM milestones WHERE id = :id")
    suspend fun milestone(id: String): MilestoneEntity?

    @Query("UPDATE milestones SET done_at = :doneAt WHERE id = :id")
    suspend fun markDone(id: String, doneAt: String?)

    @Query("DELETE FROM quarters") suspend fun clear()
}

@Dao
interface BlockDao {
    @Upsert suspend fun upsert(block: BlockEntity)
    @Upsert suspend fun upsertAll(blocks: List<BlockEntity>)

    @Query("SELECT * FROM blocks WHERE id = :id")
    suspend fun byId(id: String): BlockEntity?

    @Query("SELECT * FROM blocks WHERE date = :date ORDER BY start ASC")
    fun forDate(date: String): Flow<List<BlockEntity>>

    @Query("SELECT * FROM blocks WHERE date = :date ORDER BY start ASC")
    suspend fun forDateOnce(date: String): List<BlockEntity>

    @Query("SELECT * FROM blocks WHERE week = :week ORDER BY date ASC, start ASC")
    fun forWeek(week: String): Flow<List<BlockEntity>>

    @Query("SELECT * FROM blocks WHERE week = :week ORDER BY date ASC, start ASC")
    suspend fun forWeekOnce(week: String): List<BlockEntity>

    @Query("SELECT * FROM blocks WHERE date BETWEEN :from AND :to ORDER BY date ASC, start ASC")
    suspend fun between(from: String, to: String): List<BlockEntity>

    @Query("SELECT * FROM blocks WHERE date <= :through ORDER BY date ASC, start ASC")
    suspend fun through(through: String): List<BlockEntity>

    @Query("SELECT * FROM blocks WHERE ref = :ref ORDER BY date DESC")
    suspend fun forRef(ref: String): List<BlockEntity>

    @Query("SELECT * FROM blocks WHERE state = 'active' LIMIT 1")
    suspend fun active(): BlockEntity?

    /**
     * Every week id the projection holds blocks for.
     *
     * This is what "covered day" is computed from (CMD-001). Coverage is a
     * property of the *week file*, not of a day having something in it: a
     * deliberately empty Sunday inside a loaded week is planned, and nagging
     * about it would train the user to dismiss the one notification that is
     * allowed to be undismissable.
     */
    @Query("SELECT DISTINCT week FROM blocks")
    suspend fun loadedWeeks(): List<String>

    /** Deferred blocks that a midnight has to look at. */
    @Query("SELECT * FROM blocks WHERE state IN ('snoozed', 'carried') AND date <= :through")
    suspend fun deferredThrough(through: String): List<BlockEntity>

    @Query("DELETE FROM blocks WHERE week = :week AND computed = 1")
    suspend fun clearComputedForWeek(week: String)

    /**
     * Drop blocks a re-imported week no longer declares — but only the ones
     * nothing has happened to yet.
     *
     * A block that was done, missed or snoozed is a fact about the week, not a
     * line in a file, and deleting it because the file changed would quietly
     * rewrite history the weekly review reads back (C17).
     */
    @Query("DELETE FROM blocks WHERE week = :week AND state = 'planned' AND id NOT IN (:keep)")
    suspend fun deleteUndeclaredPlanned(week: String, keep: List<String>)

    @Query("DELETE FROM blocks WHERE id = :id") suspend fun deleteById(id: String)

    @Query("DELETE FROM blocks") suspend fun clear()
}

/** Standing reminders, independent of any week. */
@Dao
interface ReminderDao {
    @Upsert suspend fun upsert(reminder: ReminderEntity)

    @Query("SELECT * FROM reminders WHERE id = :id")
    suspend fun byId(id: String): ReminderEntity?

    @Query("SELECT * FROM reminders ORDER BY created_at ASC")
    fun all(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE active = 1 ORDER BY created_at ASC")
    suspend fun activeOnce(): List<ReminderEntity>

    @Query("DELETE FROM reminders WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM reminders") suspend fun clear()
}

@Dao
interface CountdownDao {
    @Upsert suspend fun upsert(countdown: CountdownEntity)

    @Query("SELECT * FROM countdowns WHERE id = :id")
    suspend fun byId(id: String): CountdownEntity?

    @Query("SELECT * FROM countdowns ORDER BY target_date ASC")
    fun all(): Flow<List<CountdownEntity>>

    @Query("SELECT * FROM countdowns ORDER BY target_date ASC")
    suspend fun allOnce(): List<CountdownEntity>

    @Query("DELETE FROM countdowns WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM countdowns") suspend fun clear()
}

/** The published prayer times, where they have been entered. */
@Dao
interface PrayerTimeDao {
    @Upsert suspend fun upsert(times: PrayerTimeEntity)

    @Query("SELECT * FROM prayer_times WHERE date = :date")
    suspend fun forDate(date: String): PrayerTimeEntity?

    @Query("SELECT COUNT(*) FROM prayer_times")
    fun count(): Flow<Int>

    @Query("SELECT COUNT(*) FROM prayer_times")
    suspend fun countOnce(): Int

    @Query("SELECT MIN(date) FROM prayer_times")
    suspend fun firstDate(): String?

    @Query("SELECT MAX(date) FROM prayer_times")
    suspend fun lastDate(): String?

    /**
     * The stored dates from [date] onward, in order.
     *
     * Dates rather than rows: this answers "how far does the list reach", and
     * pulling six times a day into memory to count days would be wasteful.
     */
    @Query("SELECT date FROM prayer_times WHERE date >= :date ORDER BY date ASC")
    suspend fun datesFrom(date: String): List<String>

    @Query("DELETE FROM prayer_times") suspend fun clear()
}

@Dao
interface OffplanDao {
    @Upsert suspend fun upsert(log: OffplanLogEntity)

    @Query("SELECT * FROM offplan_logs WHERE date = :date ORDER BY ts ASC")
    suspend fun forDate(date: String): List<OffplanLogEntity>

    @Query("SELECT * FROM offplan_logs WHERE date BETWEEN :from AND :to ORDER BY ts ASC")
    suspend fun between(from: String, to: String): List<OffplanLogEntity>

    @Query("DELETE FROM offplan_logs") suspend fun clear()
}

@Dao
interface WeekReviewDao {
    @Upsert suspend fun upsert(review: WeekReviewEntity)

    @Query("SELECT * FROM week_reviews WHERE week = :week")
    suspend fun byWeek(week: String): WeekReviewEntity?

    @Query("SELECT * FROM week_reviews ORDER BY week DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<WeekReviewEntity>

    @Query("DELETE FROM week_reviews") suspend fun clear()
}

@Dao
interface MetaDao {
    @Upsert suspend fun put(meta: MetaEntity)

    @Query("SELECT value FROM meta WHERE key = :key")
    suspend fun get(key: String): String?

    @Query("DELETE FROM meta") suspend fun clear()
}

/**
 * Links, in both directions (ÜR-08).
 *
 * A note's neighbourhood is everything it points at and everything pointing at
 * it. Backlinks are not a second feature — they are the same table read the
 * other way round, which is why they cost nothing to keep correct.
 */
@Dao
interface ItemLinkDao {

    @Upsert
    suspend fun upsert(link: ItemLinkEntity)

    @Query("DELETE FROM item_links WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM item_links WHERE from_id = :id ORDER BY created_at DESC")
    suspend fun outgoing(id: String): List<ItemLinkEntity>

    @Query("SELECT * FROM item_links WHERE to_id = :id ORDER BY created_at DESC")
    suspend fun incoming(id: String): List<ItemLinkEntity>

    @Query("SELECT * FROM item_links WHERE from_id = :id OR to_id = :id ORDER BY created_at DESC")
    suspend fun of(id: String): List<ItemLinkEntity>

    @Query("SELECT COUNT(*) FROM item_links WHERE from_id = :id OR to_id = :id")
    suspend fun countOf(id: String): Int

    @Query("SELECT * FROM item_links WHERE from_id = :from AND to_id = :to")
    suspend fun between(from: String, to: String): List<ItemLinkEntity>

    /**
     * Notes with no link and no folder (ÜR-11).
     *
     * Not a health metric — a work list. A note nothing points at and that
     * points at nothing is either the start of something or a capture that was
     * never triaged, and both want a decision.
     */
    @Query(
        """
        SELECT * FROM items
        WHERE deleted = 0 AND (topic IS NULL OR topic = '')
          AND id NOT IN (SELECT from_id FROM item_links)
          AND id NOT IN (SELECT to_id FROM item_links)
        ORDER BY last_touched_at DESC
        LIMIT :limit
        """,
    )
    suspend fun orphans(limit: Int): List<ItemEntity>

    @Query("SELECT * FROM items WHERE url = :url AND deleted = 0 LIMIT 1")
    suspend fun byUrl(url: String): ItemEntity?

    @Query("DELETE FROM item_links")
    suspend fun clear()
}
