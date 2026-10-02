package com.tanisman.tracker.data.log

/**
 * Every event the log can carry.
 *
 * The names are part of the file format: renaming one makes every existing log
 * line unreadable, so they are constants rather than an enum whose ordinal or
 * name might be refactored by accident.
 */
object EventType {
    // ----- capture and planning
    const val ITEM_CAPTURED = "item_captured"
    const val ITEM_ENRICHED = "item_enriched"
    const val ITEM_ENRICH_FAILED = "item_enrich_failed"
    const val ITEM_TRIAGED = "item_triaged"
    const val ITEM_TOUCHED = "item_touched"
    const val ITEM_PRIORITY_CHANGED = "item_priority_changed"
    const val ITEM_DECAYED = "item_decayed"
    /**
     * A title or note rewritten by hand.
     *
     * The log is append-only, so an edit is a new fact about the item rather
     * than a change to the one already written — the original wording stays
     * readable in the log for as long as anyone wants to look.
     */
    const val ITEM_EDITED = "item_edited"
    const val ITEM_DELETED = "item_deleted"
    /**
     * Two notes tied together by hand (ÜR-08).
     *
     * The link is an event like everything else, so it survives the projection
     * being dropped, travels with the log, and can be taken back without
     * anything being erased. A relation the app inferred is not written here
     * until a person has accepted it — a suggested link is a suggestion, and
     * the log records decisions.
     */
    const val ITEM_LINKED = "item_linked"
    const val ITEM_UNLINKED = "item_unlinked"

    /** A folder renamed, and two folders that turned out to be one. */
    const val TOPIC_RENAMED = "topic_renamed"
    const val TOPIC_MERGED = "topic_merged"

    const val TOPIC_CREATED = "topic_created"

    /** A folder pinned to the top of the inbox, whatever the sort. */
    const val TOPIC_FAVOURITED = "topic_favourited"

    /** C7 — one per backlog import, before the items it produced. */
    const val BACKLOG_IMPORTED = "backlog_imported"

    const val QUARTER_LOADED = "quarter_loaded"

    /**
     * A contract file that failed validation, with every rule it broke.
     *
     * Provenance, not state: nothing was committed, which is the point. It is
     * recorded because "I loaded the file and nothing happened" is otherwise
     * unanswerable a week later (C12).
     */
    const val CONTRACT_REJECTED = "quarter_rejected"
    const val MILESTONE_DONE = "milestone_done"
    const val WEEK_LOADED = "week_loaded"

    /**
     * C19 — the one-way write into the dedicated calendar.
     *
     * Counts only. An event title or a busy interval read from someone else's
     * calendar never enters the log, which is the same rule the reader follows.
     */
    const val CALENDAR_SYNCED = "calendar_synced"
    const val BLOCK_STATE_CHANGED = "block_state_changed"

    /**
     * Undoing a tap on a block.
     *
     * Carries the state to go back to rather than implying it, because the fold
     * has no memory: an append-only log has no "previous row" to look at, so an
     * undo has to say what it means. It also unwinds the counter the undone
     * action raised — a snooze taken back is not a snooze, and three of them is
     * a signal that has to stay true.
     */
    const val BLOCK_STATE_REVERTED = "block_state_reverted"
    const val BLOCK_NOTIFY_CHANGED = "block_notify_changed"

    /**
     * One block rewritten by hand: title, time, duration, type or notification.
     *
     * Separate from `block_state_changed`, which is about what *happened* to a
     * block. This is about what the block *is*, and a re-imported week
     * overwrites it — the file still owns a block's shape (D-022).
     */
    const val BLOCK_EDITED = "block_edited"

    /** A day's published prayer times, entered by hand. */
    const val PRAYER_TIMES_SET = "prayer_times_set"

    /**
     * A day re-timed after its rows were reordered.
     *
     * One event for the whole day rather than one per block, because a drag is
     * a single decision. Splitting it would let a fold that stopped halfway
     * leave the day in an arrangement the user never chose, and would make
     * undoing it eleven separate undos.
     */
    const val BLOCKS_RESCHEDULED = "blocks_rescheduled"

    /**
     * A block removed by hand.
     *
     * Needed because a re-imported week keeps any block something has happened
     * to (D-022), which is right — but it means a block left over from a week
     * that was replaced can sit in the day for ever with no way out. This is
     * the way out.
     */
    const val BLOCK_DELETED = "block_deleted"

    /**
     * Midnight moved a deferred block to the next day, without a time.
     *
     * Separate from `block_state_changed` because the actor is different: every
     * other transition is a tap, this one is the clock. Keeping it apart is what
     * lets "carried three times" mean *the task is too large* rather than "the
     * user pressed something three times" — and it carries `carryCount` so the
     * signal survives a fold from an empty projection.
     */
    const val BLOCK_CARRIED = "block_carried"

    /**
     * A carried block that ran out of days and left the plan for the inbox.
     *
     * Seven days of being carried is not a scheduling problem any more, it is an
     * item that was never going to be done in this week. It goes back to capture
     * where it can be triaged like anything else.
     */
    const val BLOCK_ABANDONED = "block_abandoned"
    const val OFFPLAN_LOGGED = "offplan_logged"
    const val WEEK_REVIEWED = "week_reviewed"

    // ----- standing reminders and countdowns
    /**
     * A reminder that repeats on its own schedule, independent of the plan.
     *
     * Not a block: a block is a commitment the week made and the review counts,
     * a reminder is a nudge that produces no progress and never touches
     * adherence. Modelling breathing exercises as blocks would put thirteen
     * "missed" rows a day into the weekly signal.
     */
    const val REMINDER_CREATED = "reminder_created"
    const val REMINDER_UPDATED = "reminder_updated"
    const val REMINDER_DELETED = "reminder_deleted"

    /** One countdown widget instance: a label and a date the user typed. */
    const val COUNTDOWN_CREATED = "countdown_created"
    const val COUNTDOWN_UPDATED = "countdown_updated"
    const val COUNTDOWN_DELETED = "countdown_deleted"

    // ----- money
    const val ACCOUNT_CREATED = "account_created"
    const val JOURNAL_POSTED = "journal_posted"
    const val JOURNAL_SCHEDULED = "journal_scheduled"
    const val JOURNAL_SNOOZED = "journal_snoozed"
    const val JOURNAL_SKIPPED = "journal_skipped"
    const val JOURNAL_REVERSED = "journal_reversed"

    /**
     * A journal withdrawn before it ever affected the ledger.
     *
     * Only ever written for a journal that is still `scheduled` or `due`. A
     * posted journal is corrected by a reversing journal and never by this —
     * that rule is the whole basis of the ledger being auditable. A plan that
     * was never carried out is not history, it is a plan, and taking it back is
     * not rewriting anything.
     */
    const val JOURNAL_DELETED = "journal_deleted"
    const val RECURRING_RULE_SET = "recurring_rule_set"
    /**
     * The name the app writes now. Deactivating a rule stops future
     * occurrences and leaves every posted journal alone — nothing is deleted,
     * and the old name said otherwise.
     */
    const val RECURRING_RULE_DEACTIVATED = "recurring_rule_deactivated"

    /**
     * The name written before that. Still folded, and always will be: the log
     * is append-only, so a rename is a new name plus an old reader, never an
     * edit.
     */
    const val RECURRING_RULE_DELETED = "recurring_rule_deleted"
    /**
     * A category the picker offers.
     *
     * The name is the key, so renaming is a create plus an archive rather than
     * an edit — entries keep the category they were filed under, and rewriting
     * history to match a new name is exactly what an append-only log exists to
     * prevent.
     */
    const val MONEY_CATEGORY_SET = "money_category_set"
    const val MONEY_CATEGORY_ARCHIVED = "money_category_archived"

    const val BUCKET_SET = "bucket_set"
    const val BUCKET_ADJUSTED = "bucket_adjusted"
    const val SINKING_CREATED = "sinking_created"
    const val SINKING_PAID = "sinking_paid"
    const val SINKING_CANCELLED = "sinking_cancelled"
    const val SINKING_ACCRUED = "sinking_accrued"
    const val WIDGET_LAYOUT_SET = "widget_layout_set"
    const val WIDGET_LAYOUT_DELETED = "widget_layout_deleted"
    const val WIDGET_CATEGORY_SET = "widget_category_set"
    const val WIDGET_CATEGORY_DELETED = "widget_category_deleted"
    const val LEDGER_RESET = "ledger_reset"
    const val ENVELOPE_SET = "envelope_set"
    const val ENVELOPE_REMOVED = "envelope_removed"

    /** A journal's tags, the whole set each time (D-089). */
    const val JOURNAL_TAGS_SET = "journal_tags_set"

    /** A project: a tag with a budget and an end (D-089). */
    const val PROJECT_SET = "project_set"

    /** A bank statement set against the ledger, and the journals it saw (D-090). */
    const val STATEMENT_RECONCILED = "statement_reconciled"
    const val RAID_PERFORMED = "raid_performed"
    const val DEBT_REPAID = "debt_repaid"
    const val MONTH_CLOSED = "month_closed"

    /**
     * A category's ceiling for one month.
     *
     * The figure used to be written straight to the table — the one write in
     * the app that never reached the log — so every budget the user typed, and
     * every one the "Kalemleri al" import filled in, was gone at the first
     * rebuild. [MONTH_CLOSED] carries the closing figures; this carries the
     * ceiling, and the two fold into the same row.
     */
    const val CATEGORY_LIMIT_SET = "category_limit_set"

    // ----- configuration
    const val CONFIG_UPDATED = "config_updated"

    /** Current schema version written on every new event. */
    const val VERSION = 1
}
