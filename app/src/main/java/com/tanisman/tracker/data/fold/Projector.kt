package com.tanisman.tracker.data.fold

import android.util.Base64
import android.util.Log
import androidx.room.withTransaction
import com.tanisman.tracker.core.LogEvent
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.*
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import com.tanisman.tracker.data.search.ItemSearchText
import com.tanisman.tracker.data.log.Payloads
import com.tanisman.tracker.data.repo.NEVER_POSTED
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Applies the folded event sequence to the projection tables.
 *
 * The core decides the order; this decides what each event means to a table.
 * The split is deliberate — see DECISIONS D-008.
 *
 * Every handler is idempotent. Replaying the whole log over a populated
 * database must produce the same state as replaying it over an empty one, or
 * the rebuild guarantee is worthless.
 */
@Singleton
class Projector @Inject constructor(
    private val db: TrackerDatabase,
    private val log: EventLog,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        encodeDefaults = true
    }

    private val rebuildLock = Mutex()

    data class Report(
        val applied: Int,
        val skipped: Int,
        val duplicatesDropped: Int,
        val malformedSkipped: Int,
        val stateHash: String,
        val durationMillis: Long,
    )

    /**
     * Drop the projection and replay the log into it.
     *
     * Called on first launch, after a schema bump, and by the diagnostics
     * screen. Deleting the database file and restarting must reproduce
     * byte-identical state — that is the M0 acceptance criterion, and this is
     * the code it tests.
     */
    suspend fun rebuild(): Report = rebuildLock.withLock {
        withContext(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            val folded = log.foldAll()

            // The append-only triggers refuse a delete unless this flag is set.
            db.meta().put(MetaEntity(KEY_REBUILDING, "1"))
            try {
                clearAll()
                var applied = 0
                var skipped = 0
                for (event in folded.events) {
                    if (applyOne(event)) applied++ else skipped++
                }
                db.meta().put(MetaEntity(KEY_STATE_HASH, folded.stateHash))
                db.meta().put(MetaEntity(KEY_SCHEMA_VERSION, TrackerDatabase.SCHEMA_VERSION.toString()))
                db.meta().put(MetaEntity(KEY_LAST_FOLD_AT, System.currentTimeMillis().toString()))
                db.meta().put(MetaEntity(KEY_SKIPPED, skipped.toString()))
                Report(
                    applied = applied,
                    skipped = skipped,
                    duplicatesDropped = folded.duplicatesDropped,
                    malformedSkipped = folded.malformedSkipped,
                    stateHash = folded.stateHash,
                    durationMillis = System.currentTimeMillis() - started,
                )
            } finally {
                db.meta().put(MetaEntity(KEY_REBUILDING, "0"))
            }
        }
    }

    /**
     * Apply a single freshly written event without replaying the log.
     *
     * Takes the same lock as [rebuild]. Between `foldAll()` and the last
     * `applyOne` the projection is a half-built thing: an event applied into
     * that window is either wiped by the `clearAll()` that follows it, or
     * dropped by a handler whose parent row has not been replayed yet. Either
     * way the row ends up in the log and nowhere else, and nothing says so.
     *
     * A writer waits instead. A rebuild happens on a schema bump, a restore and
     * an explicit request — rare, and measured in seconds; a caller held for
     * that long is cheaper than a payment that never reaches the ledger.
     *
     * The lock is not reentrant, so [rebuild] calls [applyOne] directly and
     * this stays the one door in from outside.
     */
    suspend fun applyLive(event: LogEvent) = rebuildLock.withLock {
        withContext(Dispatchers.IO) {
            applyOne(event)
        }
    }

    /** True when the stored schema version no longer matches the code. */
    suspend fun needsRebuild(): Boolean {
        val stored = db.meta().get(KEY_SCHEMA_VERSION)
        return stored != TrackerDatabase.SCHEMA_VERSION.toString()
    }

    suspend fun stateHash(): String? = db.meta().get(KEY_STATE_HASH)

    /** Events the last rebuild could not apply. Zero is the only good answer. */
    suspend fun skippedEvents(): Int = db.meta().get(KEY_SKIPPED)?.toIntOrNull() ?: 0

    private suspend fun clearAll() {
        db.money().clearEntries()
        db.money().clearJournals()
        db.money().clearAccounts()
        db.money().clearRules()
        db.money().clearFunds()
        db.money().clearDebts()
        db.money().clearBuckets()
        db.money().clearLimits()
        // Envelopes were the one table with no line here: a restored log left
        // the old ones behind as ghosts, and `syncEnvelopes` went on holding
        // money back for months that no event ever asked for.
        db.money().clearEnvelopes()
        db.money().clearCategories()
        db.money().clearTags()
        db.money().clearProjects()
        db.money().clearStatements()
        db.money().clearReconciled()
        db.embeddings().clear()
        db.links().clear()
        db.items().clear()
        db.topics().clearSub()
        db.topics().clear()
        db.blocks().clear()
        db.reminders().clear()
        db.countdowns().clear()
        db.offplan().clear()
        db.weekReviews().clear()
        db.quarters().clear()
        db.prayerTimes().clear()
        // Sections go with their layouts through the foreign key cascade.
        db.widgets().clearLayouts()
        db.widgets().clearCategories()
    }

    /**
     * @return true when the event was understood and applied.
     *
     * An unknown type is skipped rather than fatal: a log written by a newer
     * build has to remain readable, and refusing to start is a worse failure
     * than ignoring one row.
     */
    private suspend fun applyOne(event: LogEvent): Boolean {
        return try {
            when (event.eventType) {
                EventType.ITEM_CAPTURED -> itemCaptured(decode(event))
                EventType.ITEM_ENRICHED -> itemEnriched(decode(event))
                EventType.ITEM_ENRICH_FAILED -> itemEnrichFailed(decode(event))
                EventType.ITEM_TRIAGED -> itemTriaged(decode(event))
                EventType.ITEM_EDITED -> itemEdited(decode(event))
                EventType.ITEM_TOUCHED -> itemTouched(decode(event))
                EventType.ITEM_PRIORITY_CHANGED -> itemPriorityChanged(decode(event))
                EventType.ITEM_DECAYED -> itemDecayed(decode(event))
                EventType.ITEM_DELETED -> itemDeleted(decode(event))
                EventType.ITEM_LINKED -> itemLinked(decode(event))
                EventType.ITEM_UNLINKED -> itemUnlinked(decode(event))
                EventType.TOPIC_RENAMED -> topicRenamed(decode(event))
                EventType.TOPIC_MERGED -> topicMerged(decode(event))
                EventType.TOPIC_CREATED -> topicCreated(decode(event))
                EventType.TOPIC_FAVOURITED -> topicFavourited(decode(event))
                // Provenance only: it describes an import, it does not change a
                // table. Decoded so a malformed one is still counted as applied.
                EventType.BACKLOG_IMPORTED -> decode<Payloads.BacklogImported>(event)
                // Provenance only: a rejected file changed nothing, and that
                // is exactly what the event records.
                EventType.CONTRACT_REJECTED -> decode<Payloads.ContractRejected>(event)
                EventType.QUARTER_LOADED -> quarterLoaded(decode(event))
                EventType.MILESTONE_DONE -> milestoneDone(decode(event))
                EventType.WEEK_LOADED -> weekLoaded(decode(event))
                // Provenance only: the calendar is a projection of the plan, so
                // writing to it changes nothing here.
                EventType.CALENDAR_SYNCED -> decode<Payloads.CalendarSynced>(event)
                EventType.BLOCK_STATE_CHANGED -> blockStateChanged(decode(event))
                EventType.BLOCK_STATE_REVERTED -> blockStateReverted(decode(event))
                EventType.BLOCK_NOTIFY_CHANGED -> blockNotifyChanged(decode(event))
                EventType.BLOCK_EDITED -> blockEdited(decode(event))
                EventType.PRAYER_TIMES_SET -> prayerTimesSet(decode(event))
                EventType.BLOCKS_RESCHEDULED -> blocksRescheduled(decode(event))
                EventType.BLOCK_DELETED -> blockDeleted(decode(event))
                EventType.BLOCK_CARRIED -> blockCarried(decode(event))
                EventType.BLOCK_ABANDONED -> blockAbandoned(decode(event))
                EventType.OFFPLAN_LOGGED -> offplanLogged(decode(event))
                EventType.WEEK_REVIEWED -> weekReviewed(decode(event))

                EventType.REMINDER_CREATED,
                EventType.REMINDER_UPDATED,
                -> reminderWritten(decode(event))
                EventType.REMINDER_DELETED -> reminderDeleted(decode(event))
                EventType.COUNTDOWN_CREATED,
                EventType.COUNTDOWN_UPDATED,
                -> countdownWritten(decode(event))
                EventType.COUNTDOWN_DELETED -> countdownDeleted(decode(event))

                EventType.ACCOUNT_CREATED -> accountCreated(decode(event))
                EventType.JOURNAL_POSTED,
                EventType.JOURNAL_SCHEDULED,
                EventType.JOURNAL_REVERSED,
                -> journalWritten(decode(event))
                EventType.JOURNAL_SNOOZED -> journalSnoozed(decode(event))
                EventType.JOURNAL_SKIPPED -> journalSkipped(decode(event))
                EventType.JOURNAL_DELETED -> journalDeleted(decode(event))
                EventType.RECURRING_RULE_SET -> ruleSet(decode(event))
                EventType.LEDGER_RESET -> ledgerReset(decode(event))
                EventType.WIDGET_LAYOUT_SET -> widgetLayoutSet(decode(event))
                EventType.WIDGET_LAYOUT_DELETED -> widgetLayoutDeleted(decode(event))
                EventType.WIDGET_CATEGORY_SET -> widgetCategorySet(decode(event))
                EventType.WIDGET_CATEGORY_DELETED -> widgetCategoryDeleted(decode(event))
                EventType.ENVELOPE_SET -> envelopeSet(decode(event))
                EventType.ENVELOPE_REMOVED -> envelopeRemoved(decode(event))
                EventType.JOURNAL_TAGS_SET -> journalTagsSet(decode(event))
                EventType.PROJECT_SET -> projectSet(decode(event))
                EventType.STATEMENT_RECONCILED -> statementReconciled(decode(event))
                // Both names fold to the same handler: the log is append-only,
                // so the old one keeps working forever.
                EventType.RECURRING_RULE_DEACTIVATED,
                EventType.RECURRING_RULE_DELETED,
                -> ruleDeleted(decode(event))
                EventType.MONEY_CATEGORY_SET -> moneyCategorySet(decode(event))
                EventType.MONEY_CATEGORY_ARCHIVED -> moneyCategoryArchived(decode(event))
                EventType.BUCKET_SET -> bucketSet(decode(event))
                EventType.BUCKET_ADJUSTED -> bucketAdjusted(decode(event))
                EventType.SINKING_CREATED -> sinkingCreated(decode(event))
                EventType.SINKING_ACCRUED -> sinkingAccrued(decode(event))
                EventType.SINKING_PAID,
                EventType.SINKING_CANCELLED,
                -> sinkingClosed(decode(event))
                EventType.RAID_PERFORMED -> raidPerformed(decode(event))
                EventType.DEBT_REPAID -> debtRepaid(decode(event))
                EventType.MONTH_CLOSED -> monthClosed(decode(event))
                EventType.CATEGORY_LIMIT_SET -> categoryLimitSet(decode(event))
                EventType.CONFIG_UPDATED -> configUpdated(decode(event))
                else -> return false
            }
            true
        } catch (c: CancellationException) {
            // Cancellation is not a failure, and it must not be counted as one.
            // The event is already in the log; the caller simply went away —
            // `collectLatest` restarting, a screen closing mid-write. Swallowed
            // here it becomes a skipped event, which is to say a row that lives
            // in the log and never reaches the projection until the next
            // rebuild. Rethrown, the write is retried by whoever restarted it.
            throw c
        } catch (t: Throwable) {
            // One bad line must not stop the fold. It is counted as skipped and
            // the rest of the log still applies.
            //
            // Counted, and also said out loud. A fold that swallows its
            // failures in silence is one where a whole day's rows can vanish
            // from a rebuild and the only symptom is a screen that looks a
            // little emptier than it did — the type and the reason are the
            // difference between finding that in a minute and not finding it.
            Log.w(TAG, "skipped ${event.eventType}: ${t.javaClass.simpleName} ${t.message}")
            false
        }
    }

    private inline fun <reified T> decode(event: LogEvent): T =
        json.decodeFromString(event.payloadJson)

    // ------------------------------------------------------------- planning

    /**
     * Every write to `items` goes through here.
     *
     * The folded search columns are recomputed from the row being written
     * rather than by each caller, because a handler that forgot to update them
     * would leave a note that exists but cannot be found — a failure with no
     * symptom until the day you search for it.
     */
    private suspend fun upsertItem(item: ItemEntity) =
        db.items().upsert(ItemSearchText.indexed(item))

    private suspend fun itemCaptured(p: Payloads.ItemCaptured) {
        if (db.items().byId(p.id) != null) return
        upsertItem(
            ItemEntity(
                id = p.id,
                createdAt = p.createdAt,
                kind = p.kind,
                url = p.url,
                why = p.why,
                note = p.note,
                summary = null,
                // Whatever the capture sheet's "Detaylar" section filled in.
                // Enrichment will not overwrite these — it only fills blanks —
                // and triage opens with them already selected.
                expiry = p.expiry,
                topic = p.topic,
                subtopic = p.subtopic,
                priority = p.priority,
                outcome = p.outcome,
                triageState = if (p.triaged) "triaged" else "pending",
                enrichState = "raw",
                lastTouchedAt = p.createdAt,
                source = p.source,
                from = p.from,
            ),
        )
        // Naming a folder while filing something creates it. Otherwise a topic
        // typed at capture exists only as a string on one row, and the folder
        // it was meant to make never appears.
        p.topic?.let { bumpTopic(it, p.createdAt) }
        if (p.topic != null && p.subtopic != null) bumpSubtopic(p.topic, p.subtopic)
    }

    private suspend fun itemEnriched(p: Payloads.ItemEnriched) {
        val existing = db.items().byId(p.id) ?: return
        upsertItem(
            existing.copy(
                summary = p.summary ?: existing.summary,
                // Triage may already have set these by hand; the model never
                // overwrites a human decision.
                expiry = existing.expiry ?: p.expiry,
                topic = existing.topic ?: p.topic,
                subtopic = existing.subtopic ?: p.subtopic,
                enrichState = "enriched",
            ),
        )
        if (p.vector != null && p.vectorDim > 0 && p.model.isNotEmpty()) {
            db.embeddings().upsert(
                ItemEmbeddingEntity(
                    itemId = p.id,
                    vector = Base64.decode(p.vector, Base64.NO_WRAP),
                    model = p.model,
                    dim = p.vectorDim,
                ),
            )
        }
    }

    private suspend fun itemEnrichFailed(p: Payloads.ItemEnrichFailed) {
        val existing = db.items().byId(p.id) ?: return
        upsertItem(existing.copy(enrichState = "failed"))
    }

    private suspend fun itemTriaged(p: Payloads.ItemTriaged) {
        val existing = db.items().byId(p.id) ?: return
        upsertItem(
            existing.copy(
                outcome = p.outcome,
                topic = p.topic,
                subtopic = p.subtopic,
                priority = p.priority,
                expiry = p.expiry,
                url = if (p.keepLink) existing.url else null,
                triageState = "triaged",
                lastTouchedAt = p.at,
                decayFlagged = false,
            ),
        )
        p.topic?.let { bumpTopic(it, p.at) }
        if (p.topic != null && p.subtopic != null) bumpSubtopic(p.topic, p.subtopic)
    }

    private suspend fun topicFavourited(p: Payloads.TopicFavourited) {
        val existing = db.topics().byName(p.name) ?: return
        db.topics().upsert(existing.copy(favourite = p.favourite))
    }

    private suspend fun bumpTopic(name: String, at: String) {
        val existing = db.topics().byName(name)
        db.topics().upsert(
            TopicEntity(
                name = name,
                useCount = (existing?.useCount ?: 0) + 1,
                lastUsedAt = at,
            ),
        )
    }

    private suspend fun bumpSubtopic(topic: String, name: String) {
        val subs = db.topics().subtopicsOf(topic)
        val existing = subs.firstOrNull { it.name == name }
        db.topics().upsertSub(
            SubtopicEntity(topic = topic, name = name, useCount = (existing?.useCount ?: 0) + 1),
        )
    }

    /**
     * Rewriting a title or a note.
     *
     * A null field means "leave it alone", not "clear it" — the sheet sends
     * only what changed, and an edit that silently emptied the other half
     * would be a data loss dressed up as a save.
     */
    private suspend fun itemEdited(p: Payloads.ItemEdited) {
        val existing = db.items().byId(p.id) ?: return
        upsertItem(
            existing.copy(
                why = p.why?.takeIf { it.isNotBlank() } ?: existing.why,
                note = p.note ?: existing.note,
                lastTouchedAt = p.at,
            ),
        )
    }

    private suspend fun itemTouched(p: Payloads.ItemTouched) {
        val existing = db.items().byId(p.id) ?: return
        upsertItem(existing.copy(lastTouchedAt = p.at))
    }

    private suspend fun itemPriorityChanged(p: Payloads.ItemPriorityChanged) {
        val existing = db.items().byId(p.id) ?: return
        upsertItem(existing.copy(priority = p.priority, lastTouchedAt = p.at, decayFlagged = false))
    }

    private suspend fun itemDecayed(p: Payloads.ItemDecayed) {
        val existing = db.items().byId(p.id) ?: return
        // Only decay what is still at the level the event moved away from, so a
        // replayed sweep cannot demote an item twice.
        if (existing.priority != p.from) return
        upsertItem(existing.copy(priority = p.to, decayFlagged = true))
    }

    private suspend fun itemDeleted(p: Payloads.ItemDeleted) {
        val existing = db.items().byId(p.id) ?: return
        upsertItem(existing.copy(deleted = true, lastTouchedAt = p.at))
    }

    /**
     * A link made by hand, or a suggestion accepted (ÜR-08).
     *
     * Idempotent twice over: the same link id replays to the same row, and the
     * unique index on (from, to, rel) means a link made twice from two devices
     * is still one link. Both notes are touched, because linking is a decision
     * about both of them and decay measures decisions.
     */
    private suspend fun itemLinked(p: Payloads.ItemLinked) {
        if (p.from == p.to) return
        db.links().upsert(
            ItemLinkEntity(
                id = p.id,
                fromId = p.from,
                toId = p.to,
                rel = p.rel,
                why = p.why?.takeIf { it.isNotBlank() },
                origin = p.origin,
                createdAt = p.at,
            ),
        )
        for (id in listOf(p.from, p.to)) {
            db.items().byId(id)?.let { upsertItem(it.copy(lastTouchedAt = p.at)) }
        }
    }

    private suspend fun itemUnlinked(p: Payloads.ItemUnlinked) {
        db.links().deleteById(p.id)
    }

    /**
     * A folder renamed everywhere at once (ÜR-11).
     *
     * The name is the key — items carry the text, not an id — so a rename has
     * to walk the rows. Done in the fold rather than as a bulk `UPDATE` so the
     * search columns are rewritten with it; a folder renamed behind search's
     * back is a folder that can no longer be searched for.
     */
    private suspend fun topicRenamed(p: Payloads.TopicRenamed) {
        if (p.from == p.to || p.to.isBlank()) return
        moveTopic(from = p.from, to = p.to, at = p.at, merge = false)
    }

    private suspend fun topicMerged(p: Payloads.TopicMerged) {
        if (p.from == p.into || p.into.isBlank()) return
        moveTopic(from = p.from, to = p.into, at = p.at, merge = true)
    }

    private suspend fun moveTopic(from: String, to: String, at: String, merge: Boolean) {
        val moved = db.items().withTopic(from)
        for (item in moved) upsertItem(item.copy(topic = to))

        val old = db.topics().byName(from)
        val target = db.topics().byName(to)
        val count = (target?.useCount ?: 0) + (old?.useCount ?: 0)
        db.topics().upsert(
            TopicEntity(
                name = to,
                useCount = if (merge) count else (old?.useCount ?: 0),
                lastUsedAt = at,
                favourite = target?.favourite ?: old?.favourite ?: false,
            ),
        )
        for (sub in db.topics().subtopicsOf(from)) {
            db.topics().upsertSub(SubtopicEntity(topic = to, name = sub.name, useCount = sub.useCount))
        }
        db.topics().deleteSubtopicsOf(from)
        db.topics().deleteByName(from)
    }

    private suspend fun topicCreated(p: Payloads.TopicCreated) {
        if (p.parent == null) {
            if (db.topics().byName(p.name) == null) db.topics().upsert(TopicEntity(name = p.name))
        } else {
            db.topics().upsertSub(SubtopicEntity(topic = p.parent, name = p.name))
        }
    }

    private suspend fun quarterLoaded(p: Payloads.QuarterLoaded) {
        db.quarters().upsertQuarter(
            QuarterEntity(
                id = p.id,
                start = p.start,
                end = p.end,
                weeks = p.weeks,
                studyHoursTotal = p.studyHoursTotal,
                studyHoursPerWeek = p.studyHoursPerWeek,
                cutLevel = p.cutLevel,
                overheadPct = p.overheadPct,
                loadedAt = p.loadedAt,
                rawYaml = p.rawYaml,
            ),
        )
        db.quarters().upsertSubjects(
            p.subjects.map {
                SubjectEntity(
                    id = it.id,
                    quarterId = p.id,
                    name = it.name,
                    share = it.share,
                    deadline = it.deadline,
                )
            },
        )
        db.quarters().upsertMilestones(
            p.subjects.flatMap { s ->
                s.milestones.map { m ->
                    MilestoneEntity(
                        id = m.id,
                        subjectId = s.id,
                        title = m.title,
                        doneWhen = m.doneWhen,
                        estHours = m.estHours,
                        month = m.month,
                        // A log written before `due_week` existed carries only
                        // `month`. Four weeks to a month is the conversion the
                        // parser uses, applied here too so the two paths agree.
                        dueWeek = if (m.dueWeek > 0) m.dueWeek else (m.month - 1) * 4 + 1,
                    )
                }
            },
        )
    }

    private suspend fun milestoneDone(p: Payloads.MilestoneDone) {
        db.quarters().markDone(p.id, p.doneAt)
    }

    /**
     * Materialise a week (C13).
     *
     * Re-importing mid-week is expected — a plan that cannot be corrected on
     * Wednesday is a plan nobody keeps. What must not happen is the correction
     * erasing the week so far. The file owns the *shape* of a block: when it
     * runs, for how long, what it is called, what it points at. The device owns
     * what **happened** to it: done, missed, snoozed, and the counters the
     * weekly review reads. So an existing block keeps its state and its
     * counters and takes everything else from the new file.
     */
    private suspend fun weekLoaded(p: Payloads.WeekLoaded) {
        val existing = db.blocks().forWeekOnce(p.week).associateBy { it.id }
        val incoming = p.blocks.map {
            val was = existing[it.id]
            BlockEntity(
                id = it.id,
                week = p.week,
                date = it.date,
                day = it.day,
                start = it.start,
                durMin = it.durMin,
                type = it.type,
                ref = it.ref,
                title = it.title,
                notify = it.notify,
                state = was?.state ?: "planned",
                stateChangedAt = was?.stateChangedAt,
                missCount = was?.missCount ?: 0,
                snoozeCount = was?.snoozeCount ?: 0,
                computed = it.computed,
            )
        }
        // A block the new file dropped goes too, unless something already
        // happened to it — see `deleteUndeclaredPlanned`.
        db.blocks().deleteUndeclaredPlanned(p.week, incoming.map { it.id })
        db.blocks().upsertAll(incoming)
    }

    private suspend fun blockStateChanged(p: Payloads.BlockStateChanged) {
        val b = db.blocks().byId(p.id) ?: return
        val rescheduled = p.state == "snoozed" && (p.newStart != null || p.newDate != null)
        db.blocks().upsert(
            b.copy(
                // Only reachable for log lines written before M20, when a
                // snooze searched for a free slot and the projection had to
                // record it as planned again at that slot. The log is
                // append-only, so this path stays forever even though nothing
                // writes it any more; a deferral today carries no new time and
                // simply stays `snoozed` until midnight carries it.
                state = if (rescheduled) "planned" else p.state,
                stateChangedAt = p.at,
                start = p.newStart ?: b.start,
                date = p.newDate ?: b.date,
                // Absent means unchanged. Marking a carried block done must
                // not hand it back the start time it lost at midnight — the
                // undo needs that fact to restore it.
                unscheduled = p.unscheduled ?: b.unscheduled,
                // The two counters stay separate: three misses mean the slot is
                // wrong, three snoozes mean the task is too big (§5.3).
                snoozeCount = if (p.state == "snoozed") b.snoozeCount + 1 else b.snoozeCount,
                missCount = if (p.state == "missed") b.missCount + 1 else b.missCount,
            ),
        )
    }

    /**
     * Put a block back where it was, counters included.
     *
     * Leaving the counter raised would make an undone snooze count towards
     * "three snoozes means the task is too large" — a signal built out of taps
     * the user took back is not a signal.
     */
    private suspend fun blockStateReverted(p: Payloads.BlockStateReverted) {
        val b = db.blocks().byId(p.id) ?: return
        db.blocks().upsert(
            b.copy(
                state = p.state,
                start = p.start,
                date = p.date,
                unscheduled = p.unscheduled,
                stateChangedAt = p.at,
                snoozeCount = if (p.undo == "snoozed") {
                    (b.snoozeCount - 1).coerceAtLeast(0)
                } else {
                    b.snoozeCount
                },
                missCount = if (p.undo == "missed") {
                    (b.missCount - 1).coerceAtLeast(0)
                } else {
                    b.missCount
                },
            ),
        )
    }

    /**
     * Midnight moved a deferred block to the next day, with no time of its own.
     *
     * `unscheduled` is set rather than a start being invented: the block has
     * lost its slot, and giving it one the planner never chose would put it in
     * front of work that does have a time.
     */
    private suspend fun blockCarried(p: Payloads.BlockCarried) {
        val b = db.blocks().byId(p.id) ?: return
        db.blocks().upsert(
            b.copy(
                state = "carried",
                date = p.date,
                day = p.day,
                unscheduled = true,
                stateChangedAt = p.at,
                // Absolute, not incremented: replaying the log must not inflate
                // the counter the "task is too large" signal reads.
                carryCount = p.carryCount,
            ),
        )
    }

    /** Seven carries in, the block leaves the plan. The item it became is its own row. */
    private suspend fun blockAbandoned(p: Payloads.BlockAbandoned) {
        db.blocks().deleteById(p.id)
    }

    private suspend fun reminderWritten(p: Payloads.ReminderWritten) {
        db.reminders().upsert(
            ReminderEntity(
                id = p.id,
                label = p.label,
                text = p.text,
                startDate = p.startDate,
                endDate = p.endDate,
                startTime = p.startTime,
                endTime = p.endTime,
                intervalMin = p.intervalMin,
                days = p.days,
                silent = p.silent,
                active = p.active,
                createdAt = p.createdAt,
            ),
        )
    }

    private suspend fun reminderDeleted(p: Payloads.ReminderDeleted) {
        db.reminders().delete(p.id)
    }

    private suspend fun countdownWritten(p: Payloads.CountdownWritten) {
        db.countdowns().upsert(
            CountdownEntity(
                id = p.id,
                label = p.label,
                targetDate = p.targetDate,
                createdAt = p.createdAt,
            ),
        )
    }

    private suspend fun countdownDeleted(p: Payloads.CountdownDeleted) {
        db.countdowns().delete(p.id)
    }

    /**
     * A hand edit. Shape only — state and both counters are left alone, because
     * renaming a block does not un-miss it.
     */
    private suspend fun blockEdited(p: Payloads.BlockEdited) {
        val b = db.blocks().byId(p.id) ?: return
        db.blocks().upsert(
            b.copy(
                title = p.title,
                start = p.start,
                durMin = p.durMin,
                type = p.type,
                notify = p.notify,
                // An edited block has a time again, whatever it had before.
                unscheduled = false,
            ),
        )
    }

    private suspend fun blockDeleted(p: Payloads.BlockDeleted) {
        db.blocks().deleteById(p.id)
    }

    /** A whole day re-timed at once. Times only; nothing else about the blocks moves. */
    private suspend fun blocksRescheduled(p: Payloads.BlocksRescheduled) {
        for (move in p.moves) {
            val b = db.blocks().byId(move.id) ?: continue
            db.blocks().upsert(b.copy(start = move.start))
        }
    }

    private suspend fun blockNotifyChanged(p: Payloads.BlockNotifyChanged) {
        val b = db.blocks().byId(p.id) ?: return
        db.blocks().upsert(b.copy(notify = p.notify))
    }

    private suspend fun offplanLogged(p: Payloads.OffplanLogged) {
        db.offplan().upsert(
            OffplanLogEntity(
                id = p.id,
                ts = p.ts,
                date = p.date,
                durationMin = p.durationMin,
                category = p.category,
                ref = p.ref,
                note = p.note,
                displaced = p.displaced,
                entered = p.entered,
                startsAt = p.startsAt,
            ),
        )
    }

    private suspend fun weekReviewed(p: Payloads.WeekReviewed) {
        db.weekReviews().upsert(
            WeekReviewEntity(
                week = p.week,
                adherencePct = p.adherencePct,
                hoursWorked = p.hoursWorked,
                retroRatioPct = p.retroRatioPct,
                exportText = p.exportText,
                createdAt = p.createdAt,
            ),
        )
    }

    // ---------------------------------------------------------------- money

    private suspend fun accountCreated(p: Payloads.AccountCreated) {
        db.money().upsertAccount(AccountEntity(id = p.id, name = p.name, kind = p.kind))
    }

    private suspend fun journalWritten(p: Payloads.JournalWritten) = db.withTransaction {
        val existing = db.money().journal(p.id)
        /*
         * Re-stating a journal that never posted replaces its entries.
         *
         * Insert-and-ignore alone is not enough here, and the gap it leaves is
         * a money bug rather than a tidiness one: confirming a charge scheduled
         * for Friday sends the same entry ids back with today's date, the
         * insert ignores them, and the entry keeps Friday's date while the
         * journal says posted. D1 counts posted entries **dated up to today**,
         * so the payment leaves the commitments without ever leaving the cash —
         * the app shows money that is already gone.
         *
         * The entries go before the journal's status changes, because the
         * append-only guard only lets them go while the journal still says it
         * never posted. Which is also the rule: a plan can be re-stated, a
         * posted entry cannot.
         */
        if (existing != null && existing.status in NEVER_POSTED && p.entries.isNotEmpty()) {
            db.money().deleteEntriesOf(p.id)
        }
        db.money().upsertJournal(
            JournalEntity(
                id = p.id,
                date = p.date,
                kind = p.kind,
                status = p.status,
                // Absent means unchanged, not cleared. Confirming a charge
                // re-states the journal, and an event that only cared about the
                // status was severing the link to the rule that created it —
                // so a subscription stopped being a subscription the moment it
                // was paid, and the day it renews had nothing to show.
                recurringRuleId = p.recurringRuleId ?: existing?.recurringRuleId,
                snoozeCount = existing?.snoozeCount ?: 0,
                originalDue = p.originalDue ?: existing?.originalDue ?: p.date,
                reversesJournalId = p.reversesJournalId,
                note = p.note,
                flexible = p.flexible,
            ),
        )
        // Entries are insert-only and ignore conflicts, which is what makes a
        // replay idempotent without any update path existing.
        db.money().insertEntries(
            p.entries.map {
                EntryEntity(
                    id = it.id,
                    journalId = p.id,
                    accountId = it.accountId,
                    date = it.date,
                    amountSigned = it.amountSigned,
                    category = it.category,
                    subtype = it.subtype,
                    note = it.note,
                    raidId = it.raidId,
                    reversedBy = null,
                )
            },
        )
    }

    private suspend fun prayerTimesSet(p: Payloads.PrayerTimesSet) {
        fun minutes(hhmm: String) = hhmm.trim().let {
            it.substring(0, 2).toInt() * 60 + it.substring(3, 5).toInt()
        }
        db.prayerTimes().upsert(
            PrayerTimeEntity(
                date = p.date,
                fajr = minutes(p.fajr),
                sunrise = minutes(p.sunrise),
                dhuhr = minutes(p.dhuhr),
                asr = minutes(p.asr),
                maghrib = minutes(p.maghrib),
                isha = minutes(p.isha),
            ),
        )
    }

    private suspend fun journalSnoozed(p: Payloads.JournalSnoozed) {
        val j = db.money().journal(p.id) ?: return
        db.money().upsertJournal(
            j.copy(date = p.newDue, snoozeCount = p.snoozeCount, originalDue = j.originalDue ?: j.date),
        )
    }

    private suspend fun journalDeleted(p: Payloads.JournalDeleted) {
        val journal = db.money().journal(p.id) ?: return
        // Only a journal that never reached the ledger. The repository refuses
        // anything else before the event is written, and this is the second
        // half of the same rule: an event asking for a posted journal to
        // disappear — from an older log, or a bug — is ignored rather than
        // obeyed, because the fold must never be the thing that erases history.
        if (journal.status !in NEVER_POSTED) return
        // Entries first, then the journal. The cascade would take them anyway,
        // but the append-only guard only lets them go while the journal is
        // still present to vouch for their status; doing it in this order is
        // what makes the delete succeed instead of aborting silently.
        db.withTransaction {
            db.money().deleteEntriesOf(p.id)
            db.money().deleteJournal(p.id)
        }
    }

    private suspend fun journalSkipped(p: Payloads.JournalSkipped) {
        val j = db.money().journal(p.id) ?: return
        db.money().upsertJournal(j.copy(status = "skipped"))
    }

    private suspend fun ruleSet(p: Payloads.RecurringRuleSet) {
        db.money().upsertRule(
            RecurringRuleEntity(
                id = p.id,
                direction = p.direction,
                category = p.category,
                amount = p.amount,
                rrule = p.rrule,
                nextOccurrence = p.nextOccurrence,
                lastMaterialized = p.lastMaterialized,
                flexible = p.flexible,
                active = p.active,
                // The event wins when it says so; otherwise a rule that was
                // already given an end keeps it, so re-saving a rule does not
                // quietly make a bounded subscription run for ever.
                activeUntil = p.activeUntil ?: db.money().rule(p.id)?.activeUntil,
                // Absent means unchanged, for the same reason as `activeUntil`
                // above and the same reason as D-056: the rule is re-stated on
                // every materialisation, and a payload that simply did not
                // mention the currency would otherwise turn a dollar
                // subscription into a lira one on the first occurrence.
                fxCurrency = p.fxCurrency ?: db.money().rule(p.id)?.fxCurrency,
                fxAmount = p.fxAmount ?: db.money().rule(p.id)?.fxAmount,
                name = p.name ?: db.money().rule(p.id)?.name,
            ),
        )
    }

    /**
     * Deactivation, never deletion. The rule row stays and every journal it
     * already produced stays with it — a cancelled subscription still happened
     * for the months it ran (P2).
     */
    private suspend fun ruleDeleted(p: Payloads.RecurringRuleDeleted) {
        val r = db.money().rule(p.id) ?: return
        // `active` means "not finished yet". A rule with an end date in the
        // future is still active — that is the point of giving it one — and
        // `activeUntil` is what stops the occurrences. Without an end date it
        // stops now.
        db.money().upsertRule(
            r.copy(active = p.activeUntil != null, activeUntil = p.activeUntil),
        )
    }

    private suspend fun moneyCategorySet(p: Payloads.MoneyCategorySet) {
        val existing = db.money().categoryByName(p.name)
        db.money().upsertCategory(
            MoneyCategoryEntity(
                name = p.name,
                direction = p.direction,
                // The event carries the count so a replay lands on the same
                // number; a "+1 each time" fold would inflate it every rebuild.
                useCount = maxOf(p.useCount, existing?.useCount ?: 0),
                archived = false,
            ),
        )
    }

    private suspend fun moneyCategoryArchived(p: Payloads.MoneyCategoryArchived) {
        val existing = db.money().categoryByName(p.name) ?: return
        db.money().upsertCategory(existing.copy(archived = p.archived))
    }

    private suspend fun bucketSet(p: Payloads.BucketSet) {
        db.money().upsertBucket(
            ReserveBucketEntity(
                id = p.id,
                name = p.name,
                kind = p.kind,
                pct = p.pct,
                // A sinking bucket is a container; the trigger enforces this too.
                held = if (p.kind == "sinking") 0 else p.held,
            ),
        )
    }

    private suspend fun bucketAdjusted(p: Payloads.BucketAdjusted) {
        val b = db.money().bucket(p.id) ?: return
        if (b.kind == "sinking") return
        db.money().upsertBucket(b.copy(held = (b.held + p.delta).coerceAtLeast(0)))
    }

    /**
     * Forget every journal written before this point, and open at a balance.
     *
     * The append-only rules everywhere else in this file exist so that the fold
     * can never quietly erase what happened. This is the one event whose
     * *meaning* is that the user has declared the earlier ledger void — a
     * ledger full of entries made while the app was being built, against a real
     * balance they can read off their bank in a second.
     *
     * It stays honest because the log is untouched: every one of those events
     * is still there, still replayable, and a rebuild lands in exactly this
     * state because this event is replayed in its own place in the order. What
     * is discarded is the projection, which was only ever a cache.
     *
     * The `rebuilding` flag is the same escape hatch [rebuild] uses, and for
     * the same reason: the triggers refuse to delete a posted entry, and
     * without it the wipe would abort silently and leave the balance unchanged.
     */
    private suspend fun ledgerReset(p: Payloads.LedgerReset) {
        val wasRebuilding = db.meta().get(KEY_REBUILDING) == "1"
        if (!wasRebuilding) db.meta().put(MetaEntity(KEY_REBUILDING, "1"))
        try {
            db.withTransaction {
                db.money().clearEntries()
                db.money().clearJournals()
            }
        } finally {
            if (!wasRebuilding) db.meta().put(MetaEntity(KEY_REBUILDING, "0"))
        }
        if (p.openingBalance == 0L) return
        db.money().upsertAccount(AccountEntity("cash", "Nakit", "asset"))
        db.money().upsertAccount(AccountEntity("revenue", "Açılış", "revenue"))
        val journalId = "opening-${p.date}"
        db.money().upsertJournal(
            JournalEntity(
                id = journalId,
                date = p.date,
                kind = "deposit",
                status = "posted",
                recurringRuleId = null,
                originalDue = null,
                note = "Açılış bakiyesi",
            ),
        )
        db.money().insertEntries(
            listOf(
                EntryEntity(
                    id = "$journalId-cash",
                    journalId = journalId,
                    accountId = "cash",
                    date = p.date,
                    amountSigned = p.openingBalance,
                    category = "Açılış",
                    subtype = null,
                    note = "Açılış bakiyesi",
                    raidId = null,
                    reversedBy = null,
                ),
                EntryEntity(
                    id = "$journalId-revenue",
                    journalId = journalId,
                    accountId = "revenue",
                    date = p.date,
                    amountSigned = -p.openingBalance,
                    category = "Açılış",
                    subtype = null,
                    note = "Açılış bakiyesi",
                    raidId = null,
                    reversedBy = null,
                ),
            ),
        )
    }

    /**
     * A layout and its whole section list, replacing whatever was there.
     *
     * The sections are cleared and rewritten rather than merged, because the
     * event carries the list as a list: reorder, split and merge are all edits
     * to the order, and merging by id would leave a section the edit removed
     * still sitting in the table.
     */
    private suspend fun widgetLayoutSet(p: Payloads.WidgetLayoutSet) {
        db.widgets().upsertLayout(
            WidgetLayoutEntity(
                id = p.id,
                appWidgetId = p.appWidgetId,
                name = p.name,
                order = p.order,
            ),
        )
        db.widgets().clearSections(p.id)
        db.widgets().upsertSections(
            p.sections.map {
                WidgetSectionEntity(
                    id = it.id,
                    layoutId = p.id,
                    type = it.type,
                    weight = it.weight,
                    order = it.order,
                    page = it.page,
                    config = it.config,
                )
            },
        )
    }

    private suspend fun widgetLayoutDeleted(p: Payloads.WidgetLayoutDeleted) {
        db.widgets().deleteLayout(p.id)
    }

    private suspend fun widgetCategorySet(p: Payloads.WidgetCategorySet) {
        db.widgets().upsertCategory(
            WidgetCategoryEntity(
                id = p.id,
                title = p.title,
                iconPath = p.iconPath,
                packages = p.packages.joinToString(","),
                order = p.order,
            ),
        )
    }

    private suspend fun widgetCategoryDeleted(p: Payloads.WidgetCategoryDeleted) {
        db.widgets().deleteCategory(p.id)
    }

    private suspend fun envelopeSet(p: Payloads.EnvelopeSet) {
        db.money().upsertEnvelope(
            EnvelopeEntity(
                id = p.id,
                name = p.name,
                monthly = p.monthly,
                members = p.members.joinToString(","),
                active = p.active,
            ),
        )
    }

    private suspend fun journalTagsSet(p: Payloads.JournalTagsSet) {
        db.withTransaction {
            db.money().clearTagsOf(p.journalId)
            db.money().insertTags(p.tags.distinct().map { JournalTagEntity(p.journalId, it) })
        }
    }

    private suspend fun statementReconciled(p: Payloads.StatementReconciled) {
        db.money().upsertStatement(
            StatementEntity(p.id, p.from, p.to, p.lines, p.matched, p.added, p.confirmed, p.difference, p.corrected, p.at),
        )
        db.money().upsertReconciled(p.journalIds.distinct().map { ReconciledJournalEntity(it, p.id) })
    }

    private suspend fun projectSet(p: Payloads.ProjectSet) {
        db.money().upsertProject(ProjectEntity(p.tag, p.name, p.budget, p.endsOn, p.closedAt))
    }

    private suspend fun envelopeRemoved(p: Payloads.EnvelopeRemoved) {
        val e = db.money().envelope(p.id) ?: return
        db.money().upsertEnvelope(e.copy(active = false))
    }

    private suspend fun sinkingCreated(p: Payloads.SinkingCreated) {
        db.money().upsertFund(
            SinkingFundEntity(
                id = p.id,
                bucketId = p.bucketId,
                name = p.name,
                total = p.total,
                months = p.months,
                monthsPaid = 0,
                accrued = 0,
                dueDate = p.dueDate,
                status = "open",
                renewsYearly = p.renewsYearly,
            ),
        )
    }

    private suspend fun sinkingAccrued(p: Payloads.SinkingAccrued) {
        val f = db.money().fund(p.id) ?: return
        // The event carries the absolute month index, so replaying it twice
        // lands on the same figure rather than accruing twice.
        db.money().upsertFund(f.copy(accrued = p.amount, monthsPaid = p.monthsPaid))
    }

    private suspend fun sinkingClosed(p: Payloads.SinkingClosed) {
        val f = db.money().fund(p.id) ?: return
        db.money().upsertFund(
            f.copy(
                status = p.status,
                // Cancelling refunds the accrual; the fund keeps nothing.
                accrued = if (p.status == "cancelled") 0 else f.accrued,
            ),
        )
    }

    /**
     * A raid writes its journal, its bucket movements and its debt rows under
     * one `raid_id`, so reverting one reverts all (M14).
     */
    private suspend fun raidPerformed(p: Payloads.RaidPerformed) {
        for (step in p.steps) {
            when (step.source) {
                "sinking" -> {
                    val fundId = step.fundId ?: continue
                    val f = db.money().fund(fundId) ?: continue
                    db.money().upsertFund(f.copy(accrued = (f.accrued - step.amount).coerceAtLeast(0)))
                }
                else -> {
                    val b = db.money().bucket(step.bucketId) ?: continue
                    db.money().upsertBucket(b.copy(held = (b.held - step.amount).coerceAtLeast(0)))
                }
            }
            db.money().upsertDebt(
                InternalDebtEntity(
                    id = step.debtId,
                    raidId = p.raidId,
                    bucketId = step.bucketId,
                    fundId = step.fundId,
                    amount = step.amount,
                    openedAt = p.at,
                    repaidAt = null,
                    reason = p.reason,
                ),
            )
        }
    }

    private suspend fun debtRepaid(p: Payloads.DebtRepaid) {
        val all = db.money().debtsOnce()
        val d = all.firstOrNull { it.id == p.debtId } ?: return
        val remaining = (d.amount - p.amount).coerceAtLeast(0)
        db.money().upsertDebt(
            d.copy(amount = remaining, repaidAt = if (remaining == 0L) p.at else null),
        )
        val b = db.money().bucket(d.bucketId)
        if (b != null && b.kind != "sinking") {
            db.money().upsertBucket(b.copy(held = b.held + p.amount))
        } else if (d.fundId != null) {
            val f = db.money().fund(d.fundId)
            if (f != null) db.money().upsertFund(f.copy(accrued = f.accrued + p.amount))
        }
    }

    /**
     * A ceiling, not a result.
     *
     * `spent`, `overrun` and `closed` belong to [monthClosed] — they say what
     * happened in a month that is over. This event only says what the limit
     * was, so it keeps whatever the close already recorded. That also makes the
     * order of the two events irrelevant during a replay, which matters because
     * the one-shot migration writes its events at the end of the log, long
     * after the closes they sit next to.
     */
    private suspend fun categoryLimitSet(p: Payloads.CategoryLimitSet) {
        val existing = db.money().limit(p.category, p.month)
        db.money().upsertLimit(
            CategoryLimitEntity(
                category = p.category,
                month = p.month,
                limit = p.limit,
                spent = existing?.spent ?: 0,
                overrun = existing?.overrun ?: 0,
                closed = existing?.closed ?: false,
            ),
        )
    }

    private suspend fun monthClosed(p: Payloads.MonthClosed) {
        val nextMonth = nextMonthOf(p.month)
        for (c in p.categories) {
            db.money().upsertLimit(
                CategoryLimitEntity(
                    category = c.category,
                    month = p.month,
                    limit = c.limit,
                    spent = c.spent,
                    overrun = c.overrun,
                    closed = true,
                ),
            )
            db.money().upsertLimit(
                CategoryLimitEntity(
                    category = c.category,
                    month = nextMonth,
                    limit = c.nextLimit,
                    spent = 0,
                    overrun = 0,
                    closed = false,
                ),
            )
        }
    }

    private fun nextMonthOf(month: String): String {
        val year = month.substring(0, 4).toInt()
        val m = month.substring(5, 7).toInt()
        return if (m == 12) "${year + 1}-01" else "%04d-%02d".format(year, m + 1)
    }

    private suspend fun configUpdated(p: Payloads.ConfigUpdated) {
        db.meta().put(MetaEntity(KEY_CONFIG, p.json))
    }

    companion object {
        private const val TAG = "Projector"

        const val KEY_REBUILDING = "rebuilding"
        const val KEY_STATE_HASH = "state_hash"
        const val KEY_SCHEMA_VERSION = "schema_version"
        const val KEY_LAST_FOLD_AT = "last_fold_at"

        /**
         * Events the last rebuild could not apply.
         *
         * Counted since the first fold and never shown, which is the same as
         * not counted: a handler that throws takes its row with it, and the
         * only symptom is a screen that looks slightly emptier than it should.
         * Diagnostics reads this.
         */
        const val KEY_SKIPPED = "skipped_events"
        const val KEY_CONFIG = "config_json"
    }
}
