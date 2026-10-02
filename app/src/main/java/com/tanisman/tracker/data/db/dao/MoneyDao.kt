package com.tanisman.tracker.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.tanisman.tracker.data.db.entity.*
import kotlinx.coroutines.flow.Flow

/**
 * The ledger.
 *
 * There is deliberately **no** update or delete on `entries`. A correction is a
 * reversing journal; a deletion is a reversal too. That is what makes the
 * ledger auditable, and a DAO method that broke it would be invisible at the
 * call site — so the method does not exist.
 */
@Dao
interface MoneyDao {
    // ----- accounts
    @Upsert suspend fun upsertAccount(account: AccountEntity)

    @Query("SELECT * FROM accounts ORDER BY kind ASC, name ASC")
    fun accounts(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY kind ASC, name ASC")
    suspend fun accountsOnce(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun account(id: String): AccountEntity?

    // ----- journals
    @Upsert suspend fun upsertJournal(journal: JournalEntity)

    @Query("SELECT * FROM journals WHERE id = :id")
    suspend fun journal(id: String): JournalEntity?

    @Query("SELECT * FROM journals ORDER BY date DESC, id DESC")
    fun allJournals(): Flow<List<JournalEntity>>

    @Query("SELECT * FROM journals ORDER BY date ASC, id ASC")
    suspend fun allJournalsOnce(): List<JournalEntity>

    @Query("SELECT * FROM journals WHERE date BETWEEN :from AND :to ORDER BY date ASC, id ASC")
    fun journalsBetween(from: String, to: String): Flow<List<JournalEntity>>

    @Query("SELECT * FROM journals WHERE status IN ('scheduled', 'due') ORDER BY date ASC")
    suspend fun openJournals(): List<JournalEntity>

    /**
     * Overdue is computed here, at query time, never written by a job. A cron
     * that fails to run must not be able to corrupt the ledger (§5.4).
     */
    @Query("SELECT * FROM journals WHERE date < :today AND status IN ('scheduled', 'due') ORDER BY date ASC")
    suspend fun overdue(today: String): List<JournalEntity>

    @Query("SELECT * FROM journals WHERE date = :date AND status IN ('scheduled', 'due') ORDER BY id ASC")
    suspend fun dueOn(date: String): List<JournalEntity>

    // ----- entries: insert only
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEntry(entry: EntryEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEntries(entries: List<EntryEntity>)

    @Query("SELECT * FROM entries ORDER BY date ASC, id ASC")
    suspend fun allEntries(): List<EntryEntity>

    @Query("SELECT * FROM entries WHERE journal_id = :journalId ORDER BY id ASC")
    suspend fun entriesOf(journalId: String): List<EntryEntity>

    @Query("SELECT * FROM entries WHERE date BETWEEN :from AND :to ORDER BY date ASC, id ASC")
    suspend fun entriesBetween(from: String, to: String): List<EntryEntity>

    @Query("SELECT * FROM entries WHERE account_id = :accountId ORDER BY date ASC")
    suspend fun entriesOfAccount(accountId: String): List<EntryEntity>

    @Query("SELECT * FROM entries WHERE raid_id = :raidId")
    suspend fun entriesOfRaid(raidId: String): List<EntryEntity>

    /**
     * What each category cost between two dates.
     *
     * Read from the **expense** side, with its sign (D-086). The expense leg
     * is the one place a journal says "this much of it was spent, on this":
     *
     * * a split receipt has one expense line per category;
     * * a refund or a reversal mirrors the purchase, so its expense line is
     *   negative and takes itself off the category it came from;
     * * a card purchase has its expense line on the day it is made, and the
     *   statement that pays the card later has none, so it is counted once;
     * * a loan to a person, or a person paying back, has none at all — the
     *   money is still the user's;
     * * a bill paid for two has an expense line for the user's half only, the
     *   other half being what the friend now owes.
     *
     * The funding leg, which this used to sum, gets every one of those wrong
     * but the first. Summing every negative entry, before that, counted
     * income as spending.
     */
    @Query(
        """
        SELECT e.category AS category, SUM(e.amount_signed) AS spent
        FROM entries e
        JOIN accounts a ON a.id = e.account_id
        WHERE a.kind = 'expense'
          AND e.date BETWEEN :from AND :to
        GROUP BY e.category
        """,
    )
    suspend fun spendByCategory(from: String, to: String): List<CategorySpend>

    // ----- recurring rules
    @Upsert suspend fun upsertRule(rule: RecurringRuleEntity)

    @Query("SELECT * FROM recurring_rules WHERE active = 1 ORDER BY next_occurrence ASC")
    fun activeRules(): Flow<List<RecurringRuleEntity>>

    @Query("SELECT * FROM recurring_rules WHERE active = 1 ORDER BY next_occurrence ASC")
    suspend fun activeRulesOnce(): List<RecurringRuleEntity>

    @Query("SELECT * FROM recurring_rules WHERE active = 1 AND next_occurrence <= :through ORDER BY next_occurrence ASC")
    suspend fun rulesDueThrough(through: String): List<RecurringRuleEntity>

    @Query("SELECT * FROM recurring_rules WHERE id = :id")
    suspend fun rule(id: String): RecurringRuleEntity?

    @Query("SELECT * FROM recurring_rules ORDER BY next_occurrence ASC")
    suspend fun allRulesOnce(): List<RecurringRuleEntity>

    // ----- reserves
    @Upsert suspend fun upsertBucket(bucket: ReserveBucketEntity)

    @Query("SELECT * FROM reserve_buckets ORDER BY kind ASC, id ASC")
    fun buckets(): Flow<List<ReserveBucketEntity>>

    @Query("SELECT * FROM reserve_buckets ORDER BY kind ASC, id ASC")
    suspend fun bucketsOnce(): List<ReserveBucketEntity>

    @Query("SELECT * FROM reserve_buckets WHERE id = :id")
    suspend fun bucket(id: String): ReserveBucketEntity?

    @Upsert suspend fun upsertFund(fund: SinkingFundEntity)

    @Query("SELECT * FROM sinking_funds ORDER BY due_date ASC, id ASC")
    fun funds(): Flow<List<SinkingFundEntity>>

    @Query("SELECT * FROM sinking_funds ORDER BY due_date ASC, id ASC")
    suspend fun fundsOnce(): List<SinkingFundEntity>

    @Query("SELECT * FROM sinking_funds WHERE id = :id")
    suspend fun fund(id: String): SinkingFundEntity?

    @Upsert suspend fun upsertEnvelope(envelope: EnvelopeEntity)

    @Query("SELECT * FROM envelopes WHERE active = 1 ORDER BY name ASC")
    fun envelopes(): Flow<List<EnvelopeEntity>>

    @Query("SELECT * FROM envelopes WHERE active = 1 ORDER BY name ASC")
    suspend fun envelopesOnce(): List<EnvelopeEntity>

    @Query("SELECT * FROM envelopes WHERE id = :id")
    suspend fun envelope(id: String): EnvelopeEntity?

    @Upsert suspend fun upsertDebt(debt: InternalDebtEntity)

    @Query("SELECT * FROM internal_debt ORDER BY opened_at ASC")
    fun debts(): Flow<List<InternalDebtEntity>>

    @Query("SELECT * FROM internal_debt ORDER BY opened_at ASC")
    suspend fun debtsOnce(): List<InternalDebtEntity>

    @Query("SELECT * FROM internal_debt WHERE raid_id = :raidId")
    suspend fun debtsOfRaid(raidId: String): List<InternalDebtEntity>

    @Query("SELECT COALESCE(SUM(amount), 0) FROM internal_debt WHERE repaid_at IS NULL")
    fun openDebtTotal(): Flow<Long>

    @Query("SELECT * FROM journals WHERE date BETWEEN :from AND :to ORDER BY date ASC")
    suspend fun journalsBetweenOnce(from: String, to: String): List<JournalEntity>

    /**
     * Anything at all changing in the ledger.
     *
     * The value is beside the point — Room re-runs the query whenever the table
     * is written, which is the signal. A screen that reads the ledger once and
     * holds the answer shows yesterday's figures after a payment made anywhere
     * else in the app.
     */
    @Query("SELECT COUNT(*) FROM journals")
    fun journalCount(): Flow<Int>

    @Query("DELETE FROM journals WHERE id = :id")
    suspend fun deleteJournal(id: String)

    /**
     * Take a never-posted journal's entries out ahead of the journal itself.
     *
     * The cascade would do this on its own, but the append-only trigger only
     * lets an entry go while its journal is still there to prove it was never
     * posted — so the order is the permission, and reversing it fails.
     */
    @Query("DELETE FROM entries WHERE journal_id = :id")
    suspend fun deleteEntriesOf(id: String)

    // ----- categories

    @Upsert suspend fun upsertCategory(category: MoneyCategoryEntity)

    @Query("SELECT * FROM money_categories WHERE archived = 0 ORDER BY use_count DESC, name ASC")
    fun categories(): Flow<List<MoneyCategoryEntity>>

    @Query("SELECT * FROM money_categories ORDER BY archived ASC, use_count DESC, name ASC")
    fun allCategories(): Flow<List<MoneyCategoryEntity>>

    @Query("SELECT * FROM money_categories ORDER BY use_count DESC, name ASC")
    suspend fun categoriesOnce(): List<MoneyCategoryEntity>

    @Query("SELECT * FROM money_categories WHERE name = :name")
    suspend fun categoryByName(name: String): MoneyCategoryEntity?

    @Query("DELETE FROM money_categories") suspend fun clearCategories()

    // ----- tags and projects (D-089)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTags(tags: List<JournalTagEntity>)

    @Query("DELETE FROM journal_tags WHERE journal_id = :journalId")
    suspend fun clearTagsOf(journalId: String)

    @Query("SELECT * FROM journal_tags WHERE journal_id = :journalId ORDER BY tag ASC")
    suspend fun tagsOf(journalId: String): List<JournalTagEntity>

    /** Only tags on journals that still exist: a ledger reset leaves the rest behind. */
    @Query("SELECT t.* FROM journal_tags t JOIN journals j ON j.id = t.journal_id ORDER BY t.tag ASC")
    suspend fun allTags(): List<JournalTagEntity>

    @Query("SELECT t.* FROM journal_tags t JOIN journals j ON j.id = t.journal_id WHERE j.date BETWEEN :from AND :to")
    suspend fun tagsBetween(from: String, to: String): List<JournalTagEntity>

    /**
     * What each tag cost, by category: the expense side, as the month's
     * report reads it, so a refund that carries the tag nets it down.
     */
    @Query(
        """
        SELECT t.tag AS tag, e.category AS category, SUM(e.amount_signed) AS spent
        FROM journal_tags t
        JOIN journals j ON j.id = t.journal_id
        JOIN entries e ON e.journal_id = t.journal_id
        JOIN accounts a ON a.id = e.account_id
        WHERE a.kind = 'expense' AND j.status IN ('posted', 'uncovered')
        GROUP BY t.tag, e.category
        """,
    )
    suspend fun tagSpend(): List<TagSpend>

    @Query("SELECT j.* FROM journals j JOIN journal_tags t ON t.journal_id = j.id WHERE t.tag = :tag ORDER BY j.date DESC")
    suspend fun journalsTagged(tag: String): List<JournalEntity>

    @Upsert suspend fun upsertProject(project: ProjectEntity)

    @Query("SELECT * FROM projects ORDER BY closed_at IS NOT NULL, ends_on ASC, name ASC")
    fun projects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects ORDER BY closed_at IS NOT NULL, ends_on ASC, name ASC")
    suspend fun projectsOnce(): List<ProjectEntity>

    @Query("SELECT * FROM projects WHERE tag = :tag")
    suspend fun project(tag: String): ProjectEntity?

    @Query("DELETE FROM journal_tags") suspend fun clearTags()

    // ----- statements (D-090)

    @Upsert suspend fun upsertStatement(statement: StatementEntity)

    @Upsert suspend fun upsertReconciled(rows: List<ReconciledJournalEntity>)

    @Query("SELECT * FROM statements ORDER BY at DESC")
    fun statements(): Flow<List<StatementEntity>>

    @Query("SELECT journal_id FROM reconciled_journals")
    suspend fun reconciledIds(): List<String>

    @Query("DELETE FROM statements") suspend fun clearStatements()

    @Query("DELETE FROM reconciled_journals") suspend fun clearReconciled()

    @Query("DELETE FROM projects") suspend fun clearProjects()

    // ----- category limits
    @Upsert suspend fun upsertLimit(limit: CategoryLimitEntity)

    @Query("SELECT * FROM category_limits WHERE month = :month ORDER BY category ASC")
    suspend fun limitsFor(month: String): List<CategoryLimitEntity>

    @Query("SELECT * FROM category_limits WHERE category = :category AND month = :month")
    suspend fun limit(category: String, month: String): CategoryLimitEntity?

    /**
     * Months that are still open, for the one-shot migration into the log.
     *
     * Closed months are left out on purpose: `month_closed` already carries
     * their figures, so re-emitting them would say the same thing twice.
     */
    @Query("SELECT * FROM category_limits WHERE closed = 0")
    suspend fun openLimits(): List<CategoryLimitEntity>

    // ----- reset, used by the fold rebuild
    @Query("DELETE FROM entries") suspend fun clearEntries()
    @Query("DELETE FROM journals") suspend fun clearJournals()
    @Query("DELETE FROM accounts") suspend fun clearAccounts()
    @Query("DELETE FROM recurring_rules") suspend fun clearRules()
    @Query("DELETE FROM reserve_buckets") suspend fun clearBuckets()
    @Query("DELETE FROM sinking_funds") suspend fun clearFunds()
    @Query("DELETE FROM internal_debt") suspend fun clearDebts()
    @Query("DELETE FROM category_limits") suspend fun clearLimits()

    @Query("DELETE FROM envelopes") suspend fun clearEnvelopes()
}

data class CategorySpend(val category: String, val spent: Long)
