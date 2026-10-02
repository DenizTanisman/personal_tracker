package com.tanisman.tracker.data.assistant

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One thing from anywhere, in one shape (ÜR-03).
 *
 * A mail, a WhatsApp message, a file, a captured note: search has to rank them
 * against each other, so they have to be comparable, so they become rows of the
 * same table. What each source keeps that does not fit goes into [meta] as
 * JSON — the index has no opinion about it and never ranks by it.
 *
 * This table is a **cache**. The note you wrote is canonical in the event log;
 * a mail is canonical in your mailbox and in the raw store beside this
 * database. Nothing here is the only copy of anything, which is what makes it
 * safe to drop the whole file and rebuild.
 */
@Entity(
    tableName = "documents",
    indices = [
        Index(value = ["source", "source_id"], unique = true),
        Index("ts"),
        Index("source"),
        Index("person_id"),
        Index("thread_id"),
    ],
)
data class DocumentEntity(
    @PrimaryKey val id: String,
    /** gmail | whatsapp | sms | call | notif | note | file | photo | calendar | contact */
    val source: String,
    /** The id this thing has in its own source: a mail UID, a note's ULID, a file path. */
    @ColumnInfo(name = "source_id") val sourceId: String,
    /** The conversation it belongs to, when the source has such a thing. */
    @ColumnInfo(name = "thread_id") val threadId: String? = null,
    /** message | note | event | doc | image | person */
    val kind: String,
    /** When the thing happened, not when it was indexed. Epoch milliseconds. */
    val ts: Long,
    /** Who it is with — an entity id once people are resolved (ÜR-16). */
    @ColumnInfo(name = "person_id") val personId: String? = null,
    val title: String? = null,
    /** Plain text. HTML, quoting and signatures are stripped before it lands here. */
    val body: String? = null,
    /**
     * Hash of the text as it was indexed.
     *
     * Sources re-send the same row constantly — a label changes, a file is
     * touched, a sync window overlaps. Comparing the hash is what stops a
     * re-embedding and a card rebuild for a change that was not one.
     */
    @ColumnInfo(name = "body_hash") val bodyHash: String,
    val url: String? = null,
    /**
     * kendi | dis | karisik — who wrote this.
     *
     * Ranking trusts your own words more than a stranger's, and the safety
     * rules are stricter for text you did not write: it goes to the quarantine
     * model, never to the one holding the tools.
     */
    val trust: String,
    /** 0 ordinary, 1 sensitive (OTP, bank), 2 secret (never leaves the phone). */
    val sensitivity: Int = 0,
    /** hot | warm | cold — how much of this row is kept. */
    val tier: String = "hot",
    val lang: String? = null,
    /** Source-specific fields as JSON. Stored, never ranked by. */
    val meta: String? = null,
    /**
     * A tombstone rather than a missing row.
     *
     * A mail deleted in Gmail should stop appearing in search, but a card that
     * cited it last week has to be able to say the source is gone instead of
     * silently dropping the claim.
     */
    val deleted: Boolean = false,
    @ColumnInfo(name = "indexed_at") val indexedAt: Long,
    /** Turkish-folded copies, written on every upsert. See `ItemSearchText`. */
    @ColumnInfo(name = "search_title") val searchTitle: String = "",
    @ColumnInfo(name = "search_tags") val searchTags: String = "",
    @ColumnInfo(name = "search_text") val searchText: String = "",
)

/**
 * Where each source got to.
 *
 * One row per source, written only by that source's sync. A cursor means
 * different things in different places — a mail UID, a MediaStore generation, a
 * file offset — so it is stored as text and understood only by its own
 * collector.
 */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val source: String,
    val cursor: String? = null,
    @ColumnInfo(name = "last_ok") val lastOk: Long? = null,
    @ColumnInfo(name = "last_error") val lastError: String? = null,
    @ColumnInfo(name = "docs_total") val docsTotal: Int = 0,
    /**
     * Do not try again before this moment.
     *
     * A source that is failing — no network, a token that expired, a server
     * saying slow down — must not be retried every fifteen minutes for a day.
     */
    @ColumnInfo(name = "backoff_until") val backoffUntil: Long? = null,
)

/**
 * Work that is too expensive to do while the user is waiting.
 *
 * Embedding a document, running the night model over it, rebuilding a card.
 * The queue is a table rather than a list in memory because the phone will kill
 * the process halfway through and the work has to resume, not restart.
 */
@Entity(tableName = "jobs", indices = [Index("state"), Index("next_at")])
data class JobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** embed | extract | card | reindex */
    val kind: String,
    /** What to work on, as JSON — usually a document id. */
    val payload: String,
    /** Lower runs first. */
    val priority: Int = 100,
    val attempts: Int = 0,
    @ColumnInfo(name = "next_at") val nextAt: Long = 0,
    /** pending | running | done | failed */
    val state: String = "pending",
    @ColumnInfo(name = "last_error") val lastError: String? = null,
)
