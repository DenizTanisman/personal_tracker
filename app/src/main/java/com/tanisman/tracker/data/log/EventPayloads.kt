package com.tanisman.tracker.data.log

import kotlinx.serialization.Serializable

/**
 * The payload shape for each event type.
 *
 * Every field that could be added later is optional with a default, and the
 * decoder ignores unknown keys. A log written by a newer build must still fold
 * on an older one — the file outlives any single version of the app.
 */
object Payloads {

    @Serializable
    data class ItemCaptured(
        val id: String,
        val createdAt: String,
        val kind: String,
        val url: String? = null,
        val why: String,
        /** The long text, when the capture sheet collected one. */
        val note: String? = null,
        /**
         * Where the capture came from: `share`, `bubble` or `manual`.
         *
         * Defaulted so a log written before this field existed still folds —
         * the log is append-only and older lines have to keep parsing.
         */
        val source: String = "share",
        /**
         * Where it came from in the world: the sharing app, and whoever sent
         * it. This is the part of the context that decays — a link's title can
         * be fetched later and a topic assigned later, but "Ahmet sent this on
         * WhatsApp" exists only in the moment of capture.
         */
        val from: String? = null,
        /**
         * Decisions the user chose to make at capture rather than at triage.
         *
         * All optional. The fast path still writes only `why`; these are what
         * the sheet's "Detaylar" section fills in when it is opened.
         */
        val topic: String? = null,
        val subtopic: String? = null,
        val priority: String? = null,
        val expiry: String? = null,
        /** What the thing is, when capture asked. */
        val outcome: String? = null,
        /**
         * True when capture collected every decision triage would have asked.
         *
         * Absent on every line written before this existed, which folds to
         * `false` — exactly right, because those captures did leave decisions
         * open.
         */
        val triaged: Boolean = false,
    )

    @Serializable
    data class ItemEnriched(
        val id: String,
        val summary: String? = null,
        val expiry: String? = null,
        val topic: String? = null,
        val subtopic: String? = null,
        val confidence: Double = 0.0,
        val model: String = "",
        val vector: String? = null,
        val vectorDim: Int = 0,
    )

    @Serializable
    data class ItemEnrichFailed(val id: String, val reason: String)

    @Serializable
    data class ItemTriaged(
        val id: String,
        val outcome: String,
        val topic: String? = null,
        val subtopic: String? = null,
        val priority: String,
        val expiry: String? = null,
        val keepLink: Boolean = true,
        val at: String,
    )

    @Serializable
    data class ItemEdited(
        val id: String,
        val why: String? = null,
        val note: String? = null,
        val at: String,
    )

    @Serializable
    data class ItemTouched(val id: String, val at: String)

    @Serializable
    data class ItemPriorityChanged(val id: String, val priority: String, val at: String)

    @Serializable
    data class ItemDecayed(val id: String, val from: String, val to: String, val at: String)

    @Serializable
    data class ItemDeleted(val id: String, val at: String)

    /**
     * One link between two notes (ÜR-08).
     *
     * `why` is optional here where it is mandatory on a capture: the reason a
     * link exists is often the relation itself ("bunun kaynağı"), and asking
     * for a sentence every time would make linking expensive enough to stop
     * doing. When there is something to say, it is worth more than the link.
     */
    @Serializable
    data class ItemLinked(
        val id: String,
        val from: String,
        val to: String,
        /** related | continues | source | part | supports | contradicts */
        val rel: String,
        val why: String? = null,
        /** manual | suggested | agent — who proposed it. */
        val origin: String = "manual",
        val at: String,
    )

    @Serializable
    data class ItemUnlinked(val id: String, val at: String)

    @Serializable
    data class TopicRenamed(val from: String, val to: String, val at: String)

    @Serializable
    data class TopicMerged(val from: String, val into: String, val at: String)

    @Serializable
    data class TopicCreated(val name: String, val parent: String? = null)

    /**
     * C7 — what one backlog import brought in.
     *
     * Recorded as its own event so the archive can say where a run of items
     * came from. Replaying it changes no table; it is provenance.
     */
    @Serializable
    data class BacklogImported(
        val source: String,
        val messages: Int,
        val candidates: Int,
        val imported: Int,
        val skippedDuplicate: Int,
        val skippedNoReason: Int,
        val at: String,
    )

    @Serializable
    data class ContractError(val field: String, val message: String)

    @Serializable
    data class ContractRejected(
        /** `quarter` or `week` — which contract was being loaded. */
        val kind: String,
        val errors: List<ContractError>,
        val at: String,
    )

    @Serializable
    data class QuarterLoaded(
        val id: String,
        val start: String,
        val end: String,
        val weeks: Int,
        val studyHoursTotal: Double,
        val studyHoursPerWeek: Double,
        val cutLevel: Int,
        val overheadPct: Int,
        val rawYaml: String,
        val subjects: List<SubjectPayload>,
        val loadedAt: String,
    )

    @Serializable
    data class SubjectPayload(
        val id: String,
        val name: String,
        val share: Int,
        val milestones: List<MilestonePayload>,
        /** Optional exam date, ISO. Absent in logs written before M20. */
        val deadline: String? = null,
    )

    @Serializable
    data class MilestonePayload(
        val id: String,
        val title: String,
        val doneWhen: String,
        val estHours: Double,
        val month: Int,
        /**
         * Week of the quarter, 1..weeks. Zero in logs written before M20; the
         * fold derives it from `month` in that case, so an old log still
         * produces a usable pace tick rather than a milestone due in week 0.
         */
        val dueWeek: Int = 0,
    )

    @Serializable
    data class MilestoneDone(val id: String, val doneAt: String?)

    @Serializable
    data class WeekLoaded(
        val week: String,
        val quarterRef: String,
        val cutLevel: Int,
        val blocks: List<BlockPayload>,
        val loadedAt: String,
    )

    @Serializable
    data class CalendarSynced(
        val week: String,
        /** How many blocks were written into the app's own calendar. */
        val written: Int,
        val at: String,
    )

    @Serializable
    data class BlockPayload(
        val id: String,
        val date: String,
        val day: String,
        val start: String,
        val durMin: Int,
        val type: String,
        val ref: String? = null,
        val title: String,
        val notify: String = "default",
        val computed: Boolean = false,
    )

    @Serializable
    data class BlockStateChanged(
        val id: String,
        val state: String,
        val at: String,
        val newStart: String? = null,
        val newDate: String? = null,
        /**
         * Moved to a day without a time of its own.
         *
         * Nullable, meaning "unchanged". A `block_state_changed` that is not
         * about scheduling — marking a block done, for instance — must not
         * quietly give a block back a time it had already lost, because that is
         * the fact an undo needs in order to put it back where it was.
         */
        val unscheduled: Boolean? = null,
    )

    @Serializable
    data class BlockStateReverted(
        val id: String,
        /** What the block goes back to. */
        val state: String,
        val start: String,
        val date: String,
        /**
         * The action being taken back, so the fold knows which counter to
         * unwind. The current state cannot say: a rescheduled snooze leaves the
         * block `planned`, which looks like nothing happened.
         */
        val undo: String,
        val at: String,
        /** Whether the block had a time of its own before the undone action. */
        val unscheduled: Boolean = false,
    )

    @Serializable
    data class BlockNotifyChanged(val id: String, val notify: String)

    @Serializable
    data class PrayerTimesSet(
        /** ISO date. */
        val date: String,
        /** `HH:mm`, in the order a published table prints them. */
        val fajr: String,
        val sunrise: String,
        val dhuhr: String,
        val asr: String,
        val maghrib: String,
        val isha: String,
        val at: String,
    )

    @Serializable
    data class BlockEdited(
        val id: String,
        val title: String,
        val start: String,
        val durMin: Int,
        val type: String,
        val notify: String,
        val at: String,
    )

    @Serializable
    data class BlocksRescheduled(
        val date: String,
        val moves: List<BlockMove>,
        val at: String,
    )

    @Serializable
    data class BlockMove(val id: String, val start: String)

    @Serializable
    data class BlockDeleted(val id: String, val at: String)

    @Serializable
    data class TopicFavourited(val name: String, val favourite: Boolean, val at: String)

    @Serializable
    data class MoneyCategorySet(
        val name: String,
        /** `in`, `out` or `both`. */
        val direction: String,
        val useCount: Int = 0,
        val at: String,
    )

    @Serializable
    data class MoneyCategoryArchived(val name: String, val archived: Boolean, val at: String)

    @Serializable
    data class CategoryLimitSet(
        val category: String,
        /** `YYYY-MM` */
        val month: String,
        val limit: Long,
        val at: String,
    )

    /**
     * Midnight moved a deferred block forward.
     *
     * `carryCount` is absolute rather than an increment so that the fold is
     * idempotent: replaying the log twice must not produce a block that claims
     * to have been carried fourteen times.
     */
    @Serializable
    data class BlockCarried(
        val id: String,
        /** The day it now lives on. */
        val date: String,
        val day: String,
        val carryCount: Int,
        val at: String,
    )

    @Serializable
    data class BlockAbandoned(
        val id: String,
        /** The captured item it became, so the two can be tied together. */
        val itemId: String? = null,
        val at: String,
    )

    @Serializable
    data class ReminderWritten(
        val id: String,
        val label: String,
        val text: String,
        val startDate: String,
        val endDate: String? = null,
        val startTime: String,
        val endTime: String,
        val intervalMin: Int,
        val days: String = "",
        val silent: Boolean = false,
        val active: Boolean = true,
        val createdAt: String,
    )

    @Serializable
    data class ReminderDeleted(val id: String, val at: String)

    @Serializable
    data class CountdownWritten(
        val id: String,
        val label: String,
        val targetDate: String,
        val createdAt: String,
    )

    @Serializable
    data class CountdownDeleted(val id: String, val at: String)

    @Serializable
    data class OffplanLogged(
        val id: String,
        val ts: String,
        val date: String,
        val durationMin: Int,
        val category: String,
        val ref: String? = null,
        val note: String? = null,
        val displaced: String? = null,
        val entered: String,
        /** `HH:mm` the logged time began; absent means it ended at `ts`. */
        val startsAt: String? = null,
    )

    @Serializable
    data class WeekReviewed(
        val week: String,
        val adherencePct: Int,
        val hoursWorked: Double,
        val retroRatioPct: Int,
        val exportText: String,
        val createdAt: String,
    )

    // ------------------------------------------------------------------ money

    @Serializable
    data class AccountCreated(val id: String, val name: String, val kind: String)

    @Serializable
    data class EntryPayload(
        val id: String,
        val accountId: String,
        val date: String,
        val amountSigned: Long,
        val category: String,
        val subtype: String? = null,
        val note: String? = null,
        val raidId: String? = null,
    )

    @Serializable
    data class JournalWritten(
        val id: String,
        val date: String,
        val kind: String,
        val status: String,
        val entries: List<EntryPayload>,
        val recurringRuleId: String? = null,
        val originalDue: String? = null,
        val reversesJournalId: String? = null,
        val note: String? = null,
        val flexible: Boolean = false,
    )

    @Serializable
    data class JournalSnoozed(val id: String, val snoozeCount: Int, val newDue: String)

    @Serializable
    data class JournalDeleted(val id: String, val at: String)

    @Serializable
    data class JournalSkipped(val id: String, val at: String)

    @Serializable
    data class RecurringRuleSet(
        val id: String,
        val direction: String,
        val category: String,
        /** The item's own name, when it differs from the category it totals into. */
        val name: String? = null,
        val amount: Long? = null,
        val rrule: String,
        val nextOccurrence: String,
        val lastMaterialized: String? = null,
        val flexible: Boolean = false,
        val active: Boolean = true,
        /** Last date the rule may produce an occurrence on; null is open-ended. */
        val activeUntil: String? = null,
        /** What the item is priced in, when that is not lira. */
        val fxCurrency: String? = null,
        /** The price in [fxCurrency]'s minor unit; `amount` is its lira value. */
        val fxAmount: Long? = null,
    )

    @Serializable
    data class RecurringRuleDeleted(val id: String, val activeUntil: String? = null)

    @Serializable
    data class BucketSet(
        val id: String,
        val name: String,
        val kind: String,
        val pct: Int? = null,
        val held: Long = 0,
    )

    /** A relative movement, so two devices applying it in either order agree. */
    @Serializable
    data class BucketAdjusted(val id: String, val delta: Long, val reason: String? = null)

    @Serializable
    data class SinkingCreated(
        val id: String,
        val bucketId: String,
        val name: String,
        val total: Long,
        val months: Int,
        val dueDate: String,
        /** Paying it starts the next year's fund. */
        val renewsYearly: Boolean = false,
    )

    @Serializable
    data class SinkingAccrued(val id: String, val amount: Long, val monthsPaid: Int)

    @Serializable
    data class EnvelopeSet(
        val id: String,
        val name: String,
        val monthly: Long,
        /** The categories it covers. */
        val members: List<String>,
        val active: Boolean = true,
    )

    @Serializable
    data class EnvelopeRemoved(val id: String)

    /**
     * The tags on one journal (D-089). The whole set, not a change to it, so
     * a replay lands on the last word and removing a tag is writing the rest.
     */
    @Serializable
    data class JournalTagsSet(val journalId: String, val tags: List<String>)

    /**
     * A statement reconciled (D-090): its span, what came of it, and every
     * journal it accounted for — matched, confirmed or added — so the ledger
     * can say which rows the bank has seen.
     */
    @Serializable
    data class StatementReconciled(
        val id: String,
        val from: String,
        val to: String,
        val lines: Int,
        val matched: Int,
        val added: Int,
        val confirmed: Int,
        /** Statement balance minus the app's, before any correction; null without balances. */
        val difference: Long? = null,
        val corrected: Boolean = false,
        val at: String,
        val journalIds: List<String> = emptyList(),
    )

    /** A project, keyed by the tag its journals carry (D-089). */
    @Serializable
    data class ProjectSet(
        val tag: String,
        val name: String,
        /** In kuruş; 0 for none. */
        val budget: Long = 0,
        val endsOn: String? = null,
        /** When it was closed, or null while it runs. */
        val closedAt: String? = null,
    )

    /**
     * A whole layout, sections and all.
     *
     * One event per layout rather than one per section, because every edit the
     * editor makes — reorder, split, merge — is a change to the *list*. Writing
     * the list is what makes a rebuild land on the same arrangement; writing
     * individual moves would make the order depend on replaying them all
     * correctly.
     */
    @Serializable
    data class WidgetLayoutSet(
        val id: String,
        val name: String,
        val appWidgetId: Int? = null,
        val order: Int = 0,
        val sections: List<WidgetSectionPayload> = emptyList(),
    )

    @Serializable
    data class WidgetSectionPayload(
        val id: String,
        val type: String,
        val weight: Int,
        val order: Int,
        val page: Int = 0,
        val config: String = "{}",
    )

    @Serializable
    data class WidgetLayoutDeleted(val id: String)

    @Serializable
    data class WidgetCategorySet(
        val id: String,
        val title: String,
        val iconPath: String? = null,
        val packages: List<String> = emptyList(),
        val order: Int = 0,
    )

    @Serializable
    data class WidgetCategoryDeleted(val id: String)

    /**
     * The ledger starts again from a stated balance (D-074).
     *
     * Not a deletion: the events before it stay in the log and can still be
     * read. What this says is that the *balance* they add up to is no longer
     * believed, and the projection is to be built from here instead.
     */
    @Serializable
    data class LedgerReset(
        val at: String,
        val date: String,
        val openingBalance: Long,
    )

    @Serializable
    data class SinkingClosed(val id: String, val status: String, val at: String)

    @Serializable
    data class RaidStepPayload(
        val source: String,
        val bucketId: String,
        val fundId: String? = null,
        val amount: Long,
        val debtId: String,
    )

    @Serializable
    data class RaidPerformed(
        val raidId: String,
        val journalId: String,
        val deficit: Long,
        val steps: List<RaidStepPayload>,
        val uncovered: Long = 0,
        val reason: String? = null,
        val at: String,
    )

    @Serializable
    data class DebtRepaid(val debtId: String, val amount: Long, val at: String)

    @Serializable
    data class MonthClosed(
        val month: String,
        val categories: List<CategoryClosePayload>,
        val at: String,
    )

    @Serializable
    data class CategoryClosePayload(
        val category: String,
        val spent: Long,
        val limit: Long,
        val overrun: Long,
        val nextLimit: Long,
    )

    @Serializable
    data class ConfigUpdated(val json: String, val at: String)
}
