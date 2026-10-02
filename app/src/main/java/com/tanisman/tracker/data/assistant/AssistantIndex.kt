package com.tanisman.tracker.data.assistant

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The index, and the promise that it can be thrown away (ÜR-03).
 *
 * Everything a collector produces goes through [ingest]: the record is written
 * to the raw store first and projected into the database second, in that order,
 * so a process killed between the two loses the row from the index and not from
 * the archive — and the next rebuild puts it back. The other order would lose
 * it for good.
 *
 * [rebuild] is the acceptance criterion for the whole design: delete the
 * database, replay the raw files, arrive at the same rows. It is what makes a
 * schema change cost a minute instead of a mailbox.
 */
@Singleton
class AssistantIndex @Inject constructor(
    private val db: AssistantDatabase,
    private val raw: RawStore,
) {
    private val rebuildLock = Mutex()

    data class Report(
        val indexed: Int,
        val skipped: Int,
        val damaged: Int,
        val durationMillis: Long,
    )

    /**
     * Take one record in.
     *
     * A record whose text is unchanged updates the row's metadata and stops
     * there: no reindex, no embedding, no card rebuilt. Sources re-send the
     * same thing constantly — a label moved, a sync window overlapped — and
     * treating every re-send as a change is how a phone spends its night doing
     * nothing.
     *
     * @return true when the text was new or different.
     */
    suspend fun ingest(record: RawRecord, at: Long = System.currentTimeMillis()): Boolean =
        rebuildLock.withLock {
            withContext(Dispatchers.IO) {
                raw.append(record)
                val document = record.toDocument(at)
                val existing = db.documents().byId(document.id)
                val changed = existing == null || existing.bodyHash != document.bodyHash ||
                    existing.deleted != document.deleted
                db.documents().upsert(document)
                changed
            }
        }

    suspend fun ingestAll(records: List<RawRecord>, at: Long = System.currentTimeMillis()): Int =
        rebuildLock.withLock {
            withContext(Dispatchers.IO) {
                if (records.isEmpty()) return@withContext 0
                raw.appendAll(records)
                val documents = records.map { it.toDocument(at) }
                db.documents().upsertAll(documents)
                documents.size
            }
        }

    /** Drop the index and project the raw store into it again. */
    suspend fun rebuild(): Report = rebuildLock.withLock {
        withContext(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            val read = raw.readAll()
            db.documents().clear()
            db.jobs().clear()

            // Newest wins when a source sent the same thing twice: the later
            // line is the later truth, and it is the one that carries the
            // deletion when something was withdrawn.
            val latest = LinkedHashMap<String, RawRecord>()
            for (record in read.records) {
                latest[RawRecord.idOf(record.source, record.sourceId)] = record
            }
            val documents = latest.values.map { it.toDocument(started) }
            documents.chunked(CHUNK).forEach { db.documents().upsertAll(it) }

            Report(
                indexed = documents.size,
                skipped = read.records.size - documents.size,
                damaged = read.damaged,
                durationMillis = System.currentTimeMillis() - started,
            )
        }
    }

    /** What the diagnostics screen shows: rows per source, and the bytes behind them. */
    suspend fun status(): Status = withContext(Dispatchers.IO) {
        Status(
            documents = db.documents().count(),
            pendingJobs = db.jobs().pending(),
            rawBytes = raw.size(),
            sources = db.syncState().all().associate { it.source to it.docsTotal },
        )
    }

    data class Status(
        val documents: Int,
        val pendingJobs: Int,
        val rawBytes: Long,
        val sources: Map<String, Int>,
    )

    private companion object {
        /** Upserts are batched, because a rebuild of a mailbox is not a hundred thousand transactions. */
        const val CHUNK = 500
    }
}
