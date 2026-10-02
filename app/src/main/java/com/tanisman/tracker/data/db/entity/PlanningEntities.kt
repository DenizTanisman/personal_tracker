package com.tanisman.tracker.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A captured item. `why` is not nullable and not blank: a link saved without a
 * reason is the thing this app exists to prevent (C3).
 */
@Entity(
    tableName = "items",
    indices = [
        Index("triage_state"),
        Index("enrich_state"),
        Index("priority"),
        Index("expiry"),
        Index("topic"),
        Index("last_touched_at"),
    ],
)
data class ItemEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
    val kind: String,
    val url: String?,
    /**
     * The short line you read to know what this is. Capped at 50 characters,
     * because a title you have to read twice is not a title (ORG-04).
     */
    val why: String,
    /**
     * The long text, written or edited afterwards. Separate from [why] so a
     * glance costs one line and reading costs a screen.
     */
    val note: String? = null,
    val summary: String?,
    val expiry: String?,
    val topic: String?,
    val subtopic: String?,
    val priority: String?,
    val outcome: String?,
    @ColumnInfo(name = "triage_state") val triageState: String,
    @ColumnInfo(name = "enrich_state") val enrichState: String,
    @ColumnInfo(name = "last_touched_at") val lastTouchedAt: String,
    /** share | bubble | manual — which entry point created this item. */
    val source: String = "share",
    /** The app it was shared from, and whoever sent it. Set at capture only. */
    @ColumnInfo(name = "from_whom") val from: String? = null,
    /** Set by the decay sweep; cleared when the item is re-confirmed at triage. */
    @ColumnInfo(name = "decay_flagged") val decayFlagged: Boolean = false,
    val deleted: Boolean = false,
    /**
     * Turkish-folded copies of the text, rewritten by the fold on every upsert
     * (`ItemSearchText.indexed`). Derived columns in a derived database: they
     * carry nothing the other fields do not, and a rebuild recreates them.
     *
     * They exist because SQLite's `LIKE` folds case for ASCII only, so a note
     * written "çalışma" cannot be found by typing "ÇALIŞMA" — or "calisma" —
     * without them. [searchText] is what a query matches against; the other two
     * only decide where the row ranks.
     */
    @ColumnInfo(name = "search_title") val searchTitle: String = "",
    @ColumnInfo(name = "search_tags") val searchTags: String = "",
    @ColumnInfo(name = "search_text") val searchText: String = "",
)

/**
 * A link between two notes (ÜR-08).
 *
 * Directed, but most relations read both ways on screen: "ilgili" from A to B
 * is the same fact as from B to A, and showing it twice would make a note look
 * busier than it is. The direction matters for the relations where it carries
 * meaning — what is the source of what, what continues what.
 *
 * There is no foreign key to `items`. A link whose target has been deleted is
 * not corruption, it is history: the note it pointed at existed, the deletion
 * is in the log, and the screen shows the link greyed rather than losing the
 * fact that it was made.
 */
@Entity(
    tableName = "item_links",
    indices = [Index("from_id"), Index("to_id"), Index(value = ["from_id", "to_id", "rel"], unique = true)],
)
data class ItemLinkEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "from_id") val fromId: String,
    @ColumnInfo(name = "to_id") val toId: String,
    /** related | continues | source | part | supports | contradicts */
    val rel: String,
    /** Why this link was made, when there was something to say. */
    val why: String? = null,
    /** manual | suggested | agent */
    val origin: String = "manual",
    @ColumnInfo(name = "created_at") val createdAt: String,
)

/**
 * One vector per item. `model` records which embedder produced it: comparing
 * vectors from two different models returns confident nonsense, so a mismatch
 * disables the semantic group rather than ranking by it (M6).
 */
@Entity(
    tableName = "item_embeddings",
    foreignKeys = [
        ForeignKey(
            entity = ItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["item_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("model")],
)
data class ItemEmbeddingEntity(
    @PrimaryKey @ColumnInfo(name = "item_id") val itemId: String,
    val vector: ByteArray,
    val model: String,
    val dim: Int,
) {
    // Room generates neither for a ByteArray field, and the default identity
    // comparison would make two equal rows compare unequal in tests.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ItemEmbeddingEntity) return false
        return itemId == other.itemId &&
            model == other.model &&
            dim == other.dim &&
            vector.contentEquals(other.vector)
    }

    override fun hashCode(): Int {
        var result = itemId.hashCode()
        result = 31 * result + vector.contentHashCode()
        result = 31 * result + model.hashCode()
        result = 31 * result + dim
        return result
    }
}

@Entity(tableName = "topics", indices = [Index(value = ["name"], unique = true)])
data class TopicEntity(
    @PrimaryKey val name: String,
    /** Usage count, which is what orders the topic picker. */
    @ColumnInfo(name = "use_count") val useCount: Int = 0,
    @ColumnInfo(name = "last_used_at") val lastUsedAt: String? = null,
    /**
     * Pinned to the top of the inbox, whatever the sort is set to.
     *
     * A folder you reach for every day should not move because you renamed
     * something or because a different folder happened to gain an item.
     */
    val favourite: Boolean = false,
)

@Entity(tableName = "subtopics", primaryKeys = ["topic", "name"])
data class SubtopicEntity(
    val topic: String,
    val name: String,
    @ColumnInfo(name = "use_count") val useCount: Int = 0,
)

@Entity(tableName = "quarters")
data class QuarterEntity(
    @PrimaryKey val id: String,
    val start: String,
    val end: String,
    val weeks: Int,
    @ColumnInfo(name = "study_hours_total") val studyHoursTotal: Double,
    @ColumnInfo(name = "study_hours_per_week") val studyHoursPerWeek: Double,
    @ColumnInfo(name = "cut_level") val cutLevel: Int,
    @ColumnInfo(name = "overhead_pct") val overheadPct: Int,
    @ColumnInfo(name = "loaded_at") val loadedAt: String,
    @ColumnInfo(name = "raw_yaml") val rawYaml: String,
)

@Entity(
    tableName = "subjects",
    foreignKeys = [
        ForeignKey(
            entity = QuarterEntity::class,
            parentColumns = ["id"],
            childColumns = ["quarter_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("quarter_id")],
)
data class SubjectEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "quarter_id") val quarterId: String,
    val name: String,
    val share: Int,
    /**
     * An exam or hand-in date, ISO. Optional: most subjects only have the
     * quarter's own end, and inventing a deadline for those would put a
     * countdown on the widget that means nothing.
     */
    val deadline: String? = null,
)

@Entity(
    tableName = "milestones",
    foreignKeys = [
        ForeignKey(
            entity = SubjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["subject_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("subject_id"), Index("done_at")],
)
data class MilestoneEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "subject_id") val subjectId: String,
    val title: String,
    @ColumnInfo(name = "done_when") val doneWhen: String,
    @ColumnInfo(name = "est_hours") val estHours: Double,
    val month: Int,
    /**
     * The week of the quarter this milestone is due in, 1..weeks.
     *
     * `month` cannot express it. A month is four weeks, so a pace tick derived
     * from it jumps a quarter of the bar at a time and there is no way to say
     * "this one ends in week 5". Files that still carry only `month` are
     * converted at parse time, so both keep loading.
     */
    @ColumnInfo(name = "due_week") val dueWeek: Int,
    @ColumnInfo(name = "done_at") val doneAt: String? = null,
)

/**
 * A block in the week. `state` follows the machine in §5.3; `missed` and
 * `snoozed` stay distinct because three of each mean two different things —
 * a wrong slot versus a task that is too big.
 */
@Entity(
    tableName = "blocks",
    indices = [Index("week"), Index("day"), Index("state"), Index("ref"), Index(value = ["date"])],
)
data class BlockEntity(
    @PrimaryKey val id: String,
    val week: String,
    /** Concrete date, so a block survives the week rolling over. */
    val date: String,
    val day: String,
    val start: String,
    @ColumnInfo(name = "dur_min") val durMin: Int,
    val type: String,
    val ref: String?,
    val title: String,
    /** `default`, `off`, or `custom:<minutes>` — the third state is required (M9). */
    val notify: String,
    val state: String,
    @ColumnInfo(name = "state_changed_at") val stateChangedAt: String?,
    @ColumnInfo(name = "snooze_count") val snoozeCount: Int = 0,
    /**
     * Carried to a day with no time of its own.
     *
     * A snooze on a full day has nowhere to land, and inventing a slot at
     * 23:40 would be a lie. The block moves to tomorrow without a time and
     * waits at the top of it, where the user can place it or do it.
     */
    val unscheduled: Boolean = false,
    @ColumnInfo(name = "miss_count") val missCount: Int = 0,
    /**
     * How many midnights this block has survived undone.
     *
     * Distinct from `snooze_count`, which counts taps. A user can defer once and
     * then ignore the thing for a week; that is one snooze and six carries, and
     * only the second number says the task is too large to sit in one slot.
     */
    @ColumnInfo(name = "carry_count") val carryCount: Int = 0,
    /** True for prayer blocks, which are computed and never read from a contract. */
    val computed: Boolean = false,
)

@Entity(tableName = "offplan_logs", indices = [Index("ts"), Index("category")])
data class OffplanLogEntity(
    @PrimaryKey val id: String,
    val ts: String,
    val date: String,
    @ColumnInfo(name = "duration_min") val durationMin: Int,
    val category: String,
    val ref: String?,
    val note: String?,
    /** The block this displaced, if any. */
    val displaced: String?,
    /** `live` or `retro` — the ratio between them is reported in the weekly review. */
    val entered: String,
    /**
     * When the logged time actually started, `HH:mm`.
     *
     * A live entry is the hour that just went by, so `ts` minus the duration is
     * right for it and this stays null. A retro entry is not: closing this
     * morning's gap at midnight would otherwise be recorded as the six hours
     * before midnight, marking the wrong part of the day as accounted for and
     * leaving the gap it was meant to close still open.
     */
    @ColumnInfo(name = "starts_at") val startsAt: String? = null,
)

@Entity(tableName = "week_reviews")
data class WeekReviewEntity(
    @PrimaryKey val week: String,
    @ColumnInfo(name = "adherence_pct") val adherencePct: Int,
    @ColumnInfo(name = "hours_worked") val hoursWorked: Double,
    @ColumnInfo(name = "retro_ratio_pct") val retroRatioPct: Int,
    @ColumnInfo(name = "export_text") val exportText: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
)

/**
 * A standing reminder: a sentence, on a window of the day, on a range of dates.
 *
 * Deliberately not a block. A block is a commitment the weekly review scores;
 * a reminder produces no milestone progress and never enters plan adherence, so
 * thirteen breathing nudges a day cannot drag the week's number down.
 */
@Entity(tableName = "reminders", indices = [Index("active")])
data class ReminderEntity(
    @PrimaryKey val id: String,
    /** Shown as the notification title. */
    val label: String,
    /** Shown as the body. This is the sentence the user actually reads. */
    val text: String,
    /** First day it fires, ISO. */
    @ColumnInfo(name = "start_date") val startDate: String,
    /** Last day it fires, inclusive, ISO. Null means it never stops. */
    @ColumnInfo(name = "end_date") val endDate: String? = null,
    /** Window within the day, `HH:mm`. */
    @ColumnInfo(name = "start_time") val startTime: String,
    @ColumnInfo(name = "end_time") val endTime: String,
    /** Minutes between firings inside the window. */
    @ColumnInfo(name = "interval_min") val intervalMin: Int,
    /**
     * Which weekdays it fires on, as `mon,tue,...`. Empty means every day.
     */
    val days: String = "",
    /** Silent reminders post on the quiet channel and never vibrate. */
    val silent: Boolean = false,
    val active: Boolean = true,
    @ColumnInfo(name = "created_at") val createdAt: String,
)

/**
 * One countdown widget instance.
 *
 * Kept in the projection rather than in widget options so that it survives a
 * reinstall: widget options live in the launcher's database, which a restore
 * does not bring back, and a countdown the user typed is theirs, not the
 * launcher's.
 */
@Entity(tableName = "countdowns")
data class CountdownEntity(
    @PrimaryKey val id: String,
    val label: String,
    /** ISO date. Local calendar days, no time of day. */
    @ColumnInfo(name = "target_date") val targetDate: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
)

/**
 * A day's prayer times as published, rather than as computed.
 *
 * The app works them out on the device from a latitude and a method, which is
 * right to within a minute or two and wrong for someone who prays to a printed
 * table: a plan that says 13:01 while the mosque says 13:09 is the app arguing
 * with the thing it is meant to be helping with. A row here wins over the
 * computation for that date, and days with no row fall back to it.
 *
 * Minutes from midnight, so the day screen and the windows need no parsing.
 */
@Entity(tableName = "prayer_times")
data class PrayerTimeEntity(
    /** ISO date, one row per day. */
    @PrimaryKey val date: String,
    val fajr: Int,
    val sunrise: Int,
    val dhuhr: Int,
    val asr: Int,
    val maghrib: Int,
    val isha: Int,
)

/** Key/value metadata: schema version, last fold hash, last decay sweep. */
@Entity(tableName = "meta")
data class MetaEntity(
    @PrimaryKey val key: String,
    val value: String,
)
