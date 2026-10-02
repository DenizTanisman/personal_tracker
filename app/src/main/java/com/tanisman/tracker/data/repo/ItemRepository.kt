package com.tanisman.tracker.data.repo

import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import com.tanisman.tracker.data.log.Ulid
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The four triage outcomes (C6). */
/**
 * How long a title may be.
 *
 * Fifty characters is about what fits on one line of a list row at a readable
 * size. Past that the row truncates and the title stops doing the one job it
 * has, which is to be recognised at a glance.
 */
const val TITLE_MAX = 50

enum class Outcome(val wire: String) {
    TASK("task"), REFERENCE("reference"), EVENT("event"), IDEA("idea");

    companion object {
        fun from(wire: String?) = entries.firstOrNull { it.wire == wire }
    }
}

enum class Priority(val wire: String) {
    HIGH("high"), MEDIUM("medium"), LOW("low");

    companion object {
        fun from(wire: String?) = entries.firstOrNull { it.wire == wire }
    }
}

const val SOURCE_SHARE = "share"
const val SOURCE_BUBBLE = "bubble"
const val SOURCE_MANUAL = "manual"
const val SOURCE_BACKLOG = "backlog"

/**
 * Timestamps are stored as `OffsetDateTime.toString()` and compared as text by
 * SQLite. A cut-off written any other way sorts against a different shape - a
 * `LocalDateTime` carries no offset and produces a shorter string, and the
 * comparison then depends on where the boundary happens to fall.
 */
internal fun startOfDay(date: LocalDate): String =
    date.atStartOfDay(ZoneId.systemDefault()).toOffsetDateTime().toString()

/** What happens when the high-priority quota is already full (M3). */
sealed interface CaptureQuota {
    data object Fine : CaptureQuota
    data class Exceeded(val current: List<ItemEntity>, val quota: Int) : CaptureQuota
}

@Singleton
class ItemRepository @Inject constructor(
    private val db: TrackerDatabase,
    private val log: EventLog,
    private val projector: Projector,
    private val config: ConfigRepository,
) {
    private val json = Json { encodeDefaults = true }

    // ------------------------------------------------------------- capture

    /**
     * C1/C2/C3 — capture an item.
     *
     * `why` is mandatory and is checked here as well as in the UI. A link with
     * no reason is exactly what the archive is meant not to accumulate, and a
     * second caller (the bubble) must not be able to bypass the rule.
     */
    suspend fun capture(
        kind: String,
        url: String?,
        why: String,
        source: String = SOURCE_SHARE,
        /** The sharing app and whoever sent it — the context that decays. */
        from: String? = null,
        /** The long text, when the sheet collected one. */
        note: String? = null,
        /** Anything the capture sheet's details section already decided. */
        topic: String? = null,
        subtopic: String? = null,
        priority: Priority? = null,
        expiry: LocalDate? = null,
        /**
         * What the thing is, when the capture sheet asked.
         *
         * Its presence together with a topic and a priority is what makes a
         * capture *decided*: an item that arrives with all three never joins a
         * pile of undecided ones, because there is nothing left to decide.
         */
        outcome: Outcome? = null,
    ): Result<String> {
        val trimmed = why.trim().take(TITLE_MAX)
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("why is required"))
        }
        val id = Ulid.generate()
        val now = OffsetDateTime.now().toString()
        val event = log.append(
            EventType.ITEM_CAPTURED,
            buildJsonObject {
                put("id", id)
                put("createdAt", now)
                put("kind", kind)
                if (url != null) put("url", url)
                put("why", trimmed)
                note?.trim()?.takeIf { it.isNotEmpty() }?.let { put("note", it) }
                put("source", source)
                from?.trim()?.takeIf { it.isNotEmpty() }?.let { put("from", it) }
                topic?.let { put("topic", it) }
                subtopic?.let { put("subtopic", it) }
                priority?.let { put("priority", it.wire) }
                expiry?.let { put("expiry", it.toString()) }
                outcome?.let { put("outcome", it.wire) }
                // Decided at capture, so it is filed rather than queued. The
                // undecided pile exists for captures that answered nothing; one
                // that answered everything has no business in it.
                if (outcome != null && topic != null && priority != null) {
                    put("triaged", true)
                }
            },
        )
        projector.applyLive(event)
        return Result.success(id)
    }

    // --------------------------------------------------------------- triage

    suspend fun triage(
        id: String,
        outcome: Outcome,
        topic: String?,
        subtopic: String?,
        priority: Priority,
        expiry: LocalDate?,
        keepLink: Boolean,
    ) {
        val event = log.append(
            EventType.ITEM_TRIAGED,
            buildJsonObject {
                put("id", id)
                put("outcome", outcome.wire)
                topic?.let { put("topic", it) }
                subtopic?.let { put("subtopic", it) }
                put("priority", priority.wire)
                expiry?.let { put("expiry", it.toString()) }
                put("keepLink", keepLink)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * M3 — the high-priority quota.
     *
     * Returns the current high items when adding one more would exceed the
     * quota, so the caller can ask which one drops rather than silently
     * refusing or silently exceeding.
     */
    suspend fun checkHighPriorityQuota(excludingItemId: String? = null): CaptureQuota {
        val quota = config.current().highPriorityQuota
        val current = db.items().highPriorityItems().filter { it.id != excludingItemId }
        return if (current.size >= quota) CaptureQuota.Exceeded(current, quota) else CaptureQuota.Fine
    }

    suspend fun changePriority(id: String, priority: Priority) {
        val event = log.append(
            EventType.ITEM_PRIORITY_CHANGED,
            buildJsonObject {
                put("id", id)
                put("priority", priority.wire)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * Rewrite a title, a note, or both.
     *
     * Sends only what changed. The log keeps the previous wording, because an
     * edit is appended rather than applied in place.
     */
    suspend fun edit(id: String, why: String? = null, note: String? = null) {
        val title = why?.trim()?.take(TITLE_MAX)?.takeIf { it.isNotEmpty() }
        val body = note?.trim()
        if (title == null && body == null) return
        val event = log.append(
            EventType.ITEM_EDITED,
            buildJsonObject {
                put("id", id)
                title?.let { put("why", it) }
                body?.let { put("note", it) }
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * Create a folder before anything is in it.
     *
     * Topics used to exist only as a side effect of filing something under
     * them, which means you could not make a place to put things — only
     * discover you had made one. [parent] names a subtopic's topic.
     */
    suspend fun createTopic(name: String, parent: String? = null) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val event = log.append(
            EventType.TOPIC_CREATED,
            buildJsonObject {
                put("name", trimmed)
                parent?.trim()?.takeIf { it.isNotEmpty() }?.let { put("parent", it) }
            },
        )
        projector.applyLive(event)
    }

    suspend fun touch(id: String) {
        val event = log.append(
            EventType.ITEM_TOUCHED,
            buildJsonObject {
                put("id", id)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    suspend fun delete(id: String) {
        val event = log.append(
            EventType.ITEM_DELETED,
            buildJsonObject {
                put("id", id)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    // ---------------------------------------------------------------- decay

    /**
     * C9 — high-priority items untouched for `decay_days` drop to medium and
     * are flagged for re-confirmation.
     *
     * Idempotent across repeated app opens on the same day: the projector only
     * applies a decay whose `from` still matches the item's current priority,
     * and an already-decayed item is no longer `high`.
     */
    /**
     * Pin a folder to the top of the inbox, or unpin it.
     *
     * An event rather than a column write, like everything else: which folders
     * matter to someone is exactly the kind of thing that should survive the
     * projection being dropped and replayed.
     */
    /** Items whose title carries a marker — used to take demo rows back out. */
    suspend fun taggedItems(tag: String): List<ItemEntity> =
        db.items().all().first().filter { it.why.contains(tag) }

    /** Topic names, most-used first — what a compact picker should offer. */
    suspend fun frequentTopics(limit: Int = 6): List<String> =
        db.topics().byFrequencyOnce().filter { !it.name.isBlank() }.take(limit).map { it.name }

    suspend fun setTopicFavourite(name: String, favourite: Boolean) {
        val event = log.append(
            EventType.TOPIC_FAVOURITED,
            buildJsonObject {
                put("name", name)
                put("favourite", favourite)
                put("at", java.time.OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    suspend fun runDecaySweep(today: LocalDate = LocalDate.now()): Int {
        val days = config.current().decayDays
        val cutoff = startOfDay(today.minusDays(days.toLong()))
        val candidates = db.items().decayCandidates(cutoff, today.toString())
        if (candidates.isEmpty()) return 0
        val now = OffsetDateTime.now().toString()
        val events = candidates.map { item ->
            buildJsonObject {
                put("id", item.id)
                put("from", Priority.HIGH.wire)
                put("to", Priority.MEDIUM.wire)
                put("at", now)
            }
        }
        for (payload in events) {
            val event = log.append(EventType.ITEM_DECAYED, payload)
            projector.applyLive(event)
        }
        return candidates.size
    }

    // --------------------------------------------------------------- queries

    fun pendingTriage(): Flow<List<ItemEntity>> = db.items().pendingTriage()
    fun pendingTriageCount(): Flow<Int> = db.items().pendingTriageCount()
    fun triaged(): Flow<List<ItemEntity>> = db.items().triaged()
    fun all(): Flow<List<ItemEntity>> = db.items().all()
    fun upcoming(today: LocalDate = LocalDate.now()): Flow<List<ItemEntity>> =
        db.items().upcoming(today.toString())

    suspend fun byId(id: String): ItemEntity? = db.items().byId(id)

    suspend fun awaitingEnrichment(limit: Int): List<ItemEntity> = db.items().awaitingEnrichment(limit)

    suspend fun allForReenrichment(limit: Int): List<ItemEntity> = db.items().allForReenrichment(limit)

    suspend fun longUntouched(limit: Int, today: LocalDate = LocalDate.now()): List<ItemEntity> =
        db.items().longUntouched(startOfDay(today.minusDays(60)), limit)

    suspend fun capturedThisWeek(today: LocalDate = LocalDate.now()): List<ItemEntity> =
        db.items().capturedSince(startOfDay(today.minusDays(7)))

    /** C7 — record that an import happened, and what it produced. */
    suspend fun recordBacklogImport(
        source: String,
        messages: Int,
        candidates: Int,
        imported: Int,
        skippedDuplicate: Int,
        skippedNoReason: Int,
    ) {
        val event = log.append(
            EventType.BACKLOG_IMPORTED,
            buildJsonObject {
                put("source", source)
                put("messages", messages)
                put("candidates", candidates)
                put("imported", imported)
                put("skippedDuplicate", skippedDuplicate)
                put("skippedNoReason", skippedNoReason)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /** Records enrichment output. Called by the worker, never by the UI. */
    suspend fun recordEnrichment(payload: JsonObject) {
        val event = log.append(EventType.ITEM_ENRICHED, payload)
        projector.applyLive(event)
    }

    suspend fun recordEnrichmentFailure(id: String, reason: String) {
        val event = log.append(
            EventType.ITEM_ENRICH_FAILED,
            buildJsonObject {
                put("id", id)
                // The reason is a fixed class name, never a raw exception
                // message: those can carry a URL or a page fragment.
                put("reason", reason)
            },
        )
        projector.applyLive(event)
    }
}
