package com.tanisman.tracker.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * The money side of the projection.
 *
 * Every amount is an `i64` count of kuruş (see DECISIONS D-001). `entries` has
 * no update path in any DAO: a correction inserts a reversing journal that
 * references the original.
 */
@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** asset | liability | receivable | payable | expense | revenue */
    val kind: String,
)

@Entity(tableName = "journals", indices = [Index("date"), Index("status"), Index("kind")])
data class JournalEntity(
    @PrimaryKey val id: String,
    val date: String,
    /** withdrawal | deposit | transfer | split | adjustment */
    val kind: String,
    /** scheduled | due | posted | skipped | uncovered */
    val status: String,
    @ColumnInfo(name = "recurring_rule_id") val recurringRuleId: String?,
    @ColumnInfo(name = "snooze_count") val snoozeCount: Int = 0,
    /** The date the rule originally produced, so D15 always counts from it. */
    @ColumnInfo(name = "original_due") val originalDue: String?,
    @ColumnInfo(name = "reverses_journal_id") val reversesJournalId: String? = null,
    val note: String? = null,
    /** True for a commitment the sacrifice proposal may suggest cutting. */
    val flexible: Boolean = false,
)

@Entity(
    tableName = "entries",
    foreignKeys = [
        ForeignKey(
            entity = JournalEntity::class,
            parentColumns = ["id"],
            childColumns = ["journal_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("journal_id"), Index("account_id"), Index("date"), Index("category"), Index("raid_id")],
)
data class EntryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "journal_id") val journalId: String,
    @ColumnInfo(name = "account_id") val accountId: String,
    val date: String,
    /** Minor units. A zero amount is rejected by a CHECK constraint. */
    @ColumnInfo(name = "amount_signed") val amountSigned: Long,
    val category: String,
    val subtype: String?,
    val note: String?,
    @ColumnInfo(name = "raid_id") val raidId: String?,
    @ColumnInfo(name = "reversed_by") val reversedBy: String?,
)

@Entity(tableName = "recurring_rules", indices = [Index("next_occurrence")])
data class RecurringRuleEntity(
    @PrimaryKey val id: String,
    /** in | out */
    val direction: String,
    val category: String,
    /**
     * What this particular item is called, when that differs from its category.
     *
     * Rent, the phone bill and the building charge are three different things
     * that all total into "Faturalar"; walnuts and chocolate both total into
     * "Atıştırmalık". A list that showed three rows called "Faturalar" would
     * have lost the only thing distinguishing them.
     *
     * Null means the category is the name, which is the ordinary case.
     */
    val name: String? = null,
    val amount: Long?,
    /** RFC 5545 RRULE text. */
    val rrule: String,
    @ColumnInfo(name = "next_occurrence") val nextOccurrence: String,
    @ColumnInfo(name = "last_materialized") val lastMaterialized: String?,
    val flexible: Boolean = false,
    val active: Boolean = true,
    /**
     * The date the rule stops producing occurrences, `YYYY-MM-DD`.
     *
     * A cancelled subscription usually has a last billing date, and "off from
     * today" is the wrong answer for one that still runs to the end of the
     * month. Null means the rule has no end.
     */
    @ColumnInfo(name = "active_until") val activeUntil: String? = null,
    /**
     * The currency the item is actually priced in, when it is not lira.
     *
     * A subscription billed in dollars does not have a lira price — it has a
     * dollar price and whatever the rate is that month. Keeping the dollar
     * figure means the rate can move without anyone retyping the amount, and
     * means the app can still say what the thing costs rather than only what it
     * cost the last time somebody looked.
     *
     * Null for anything priced in lira, which is nearly everything.
     */
    @ColumnInfo(name = "fx_currency") val fxCurrency: String? = null,
    /** The price in [fxCurrency]'s minor unit, e.g. 12000 for $120,00. */
    @ColumnInfo(name = "fx_amount") val fxAmount: Long? = null,
)

@Entity(tableName = "reserve_buckets")
data class ReserveBucketEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** guarantee | investment | sinking */
    val kind: String,
    val pct: Int?,
    /** Always 0 for a sinking bucket; its money lives in the funds (D-003). */
    val held: Long = 0,
)

@Entity(
    tableName = "sinking_funds",
    foreignKeys = [
        ForeignKey(
            entity = ReserveBucketEntity::class,
            parentColumns = ["id"],
            childColumns = ["bucket_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("bucket_id"), Index("due_date"), Index("status")],
)
data class SinkingFundEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "bucket_id") val bucketId: String,
    val name: String,
    val total: Long,
    val months: Int,
    @ColumnInfo(name = "months_paid") val monthsPaid: Int,
    val accrued: Long,
    @ColumnInfo(name = "due_date") val dueDate: String,
    /** open | paid | cancelled */
    val status: String,
    /**
     * Whether paying this one should start saving for next year's.
     *
     * A yearly bill does not stop being yearly because it was paid. Without
     * this the fund closes and the next twelve months quietly save nothing,
     * and the bill arrives next October against a balance that never expected
     * it.
     */
    @ColumnInfo(name = "renews_yearly") val renewsYearly: Boolean = false,
)

@Entity(tableName = "internal_debt", indices = [Index("raid_id"), Index("bucket_id"), Index("repaid_at")])
data class InternalDebtEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "raid_id") val raidId: String,
    @ColumnInfo(name = "bucket_id") val bucketId: String,
    @ColumnInfo(name = "fund_id") val fundId: String?,
    val amount: Long,
    @ColumnInfo(name = "opened_at") val openedAt: String,
    @ColumnInfo(name = "repaid_at") val repaidAt: String?,
    /** Mandatory one-line reason when the guarantee bucket was raided. */
    val reason: String?,
)

/**
 * A spending or income category the user can pick from.
 *
 * Categories were free text on every entry, which meant "Market", "market" and
 * "Markt" were three categories, the monthly limits in [CategoryLimitEntity]
 * could not be attached to anything reliably, and there was nowhere to see or
 * edit the set. The string on the entry stays — an entry records the category it
 * was filed under at the time, and renaming a category later must not silently
 * rewrite history — but the *picker* now has a catalogue behind it.
 */
@Entity(tableName = "money_categories", indices = [Index("direction"), Index("archived")])
data class MoneyCategoryEntity(
    /** The stored name, which is also the key: entries carry the name, not an id. */
    @PrimaryKey val name: String,
    /**
     * `in`, `out`, or `both`.
     *
     * Kept because a salary is never an expense and rent is never income;
     * offering the whole list in both directions is how a category picker turns
     * into a scrolling chore.
     */
    val direction: String,
    /** Orders the picker: what you use most is what you reach for next. */
    @ColumnInfo(name = "use_count") val useCount: Int = 0,
    /**
     * Hidden from the picker, not deleted. Entries filed under it keep their
     * category, and the monthly close still has something to report against.
     */
    val archived: Boolean = false,
)

/** Per-category monthly limits, and the overrun D16 carries forward. */
/**
 * A tag on a journal (D-089): "tatil", "doğum-günü". Free words, several per
 * journal, and not a category — a category says what the money was for, a
 * tag says what it was part of. Dinner and a train ticket are different
 * categories and the same trip.
 */
@Entity(tableName = "journal_tags", primaryKeys = ["journal_id", "tag"], indices = [Index("tag")])
data class JournalTagEntity(
    @ColumnInfo(name = "journal_id") val journalId: String,
    val tag: String,
)

/** A tag with a budget and an end: a trip, a move, a birthday (D-089). */
@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val tag: String,
    val name: String,
    val budget: Long,
    @ColumnInfo(name = "ends_on") val endsOn: String?,
    @ColumnInfo(name = "closed_at") val closedAt: String?,
)

/** A bank statement that was reconciled, and what came of it (D-090). */
@Entity(tableName = "statements")
data class StatementEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "from_date") val from: String,
    @ColumnInfo(name = "to_date") val to: String,
    val lines: Int,
    val matched: Int,
    val added: Int,
    val confirmed: Int,
    val difference: Long?,
    val corrected: Boolean,
    val at: String,
)

/** A journal a bank statement has seen (D-090). */
@Entity(tableName = "reconciled_journals")
data class ReconciledJournalEntity(
    @PrimaryKey @ColumnInfo(name = "journal_id") val journalId: String,
    @ColumnInfo(name = "statement_id") val statementId: String,
)

/** What a tag's journals cost, net of refunds, by category. */
data class TagSpend(val tag: String, val category: String, val spent: Long)

@Entity(tableName = "category_limits", primaryKeys = ["category", "month"])
data class CategoryLimitEntity(
    val category: String,
    /** `YYYY-MM` */
    val month: String,
    val limit: Long,
    val spent: Long = 0,
    val overrun: Long = 0,
    val closed: Boolean = false,
)

/**
 * A monthly allowance for a set of bills whose amounts are not known in advance.
 *
 * Water, electricity and gas arrive at different times for different amounts.
 * Budgeting each one separately means guessing three numbers; budgeting nothing
 * means the money is spent before the bills come. An envelope holds one figure
 * for all three, and each bill that is paid comes out of it.
 *
 * The part that makes it useful rather than decorative: once **every** member
 * has been paid this month, whatever is left is released. The money was held
 * against bills that have now all arrived, and continuing to reserve it would
 * hide money the user actually has.
 */
@Entity(tableName = "envelopes")
data class EnvelopeEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** What is set aside each month, in kuruş. */
    val monthly: Long,
    /** The categories it covers, comma-separated. */
    val members: String,
    val active: Boolean = true,
) {
    val memberList: List<String>
        get() = members.split(",").map { it.trim() }.filter { it.isNotEmpty() }
}
