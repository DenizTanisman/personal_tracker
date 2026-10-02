package com.tanisman.tracker.data.log

import com.tanisman.tracker.core.LogEvent
import com.tanisman.tracker.core.logFold
import com.tanisman.tracker.core.logParseLine
import com.tanisman.tracker.core.logToLine
import java.io.File
import java.io.RandomAccessFile
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

/**
 * The canonical store: one append-only JSONL file per device.
 *
 * Nothing here ever rewrites a line. A correction is a new event, a deletion is
 * an `item_deleted` event, and the projection database is a cache that can be
 * dropped and rebuilt from this file at any time.
 *
 * Writes go through a mutex and are flushed to disk before the call returns.
 * Capture has to survive the process being killed the instant the share sheet
 * dismisses, so a buffered write that might still be in memory is not enough.
 */
@Singleton
class EventLog @Inject constructor(
    private val paths: LogPaths,
) {
    private val writeLock = Mutex()

    private val timestampFormat: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    /** Append one event and return it. */
    suspend fun append(type: String, payload: JsonObject): LogEvent =
        append(type, payload, OffsetDateTime.now())

    suspend fun append(type: String, payload: JsonObject, at: OffsetDateTime): LogEvent {
        val event = LogEvent(
            id = Ulid.generate(),
            ts = at.format(timestampFormat),
            device = DEVICE,
            eventType = type,
            v = EventType.VERSION.toUInt(),
            payloadJson = payload.toString(),
        )
        appendRaw(event)
        return event
    }

    suspend fun appendRaw(event: LogEvent) = withContext(Dispatchers.IO) {
        val line = logToLine(event)
        writeLock.withLock {
            val file = paths.ownLog()
            file.parentFile?.mkdirs()
            // Append and fsync. A capture that reached `finish()` but not the
            // disk would be a note the user believes they saved.
            RandomAccessFile(file, "rws").use { raf ->
                raf.seek(raf.length())
                raf.write((line + "\n").toByteArray(Charsets.UTF_8))
            }
        }
    }

    /** Append several events atomically with respect to other writers. */
    suspend fun appendAll(events: List<LogEvent>) = withContext(Dispatchers.IO) {
        if (events.isEmpty()) return@withContext
        val text = buildString {
            events.forEach { append(logToLine(it)).append('\n') }
        }
        writeLock.withLock {
            val file = paths.ownLog()
            file.parentFile?.mkdirs()
            RandomAccessFile(file, "rws").use { raf ->
                raf.seek(raf.length())
                raf.write(text.toByteArray(Charsets.UTF_8))
            }
        }
    }

    /**
     * Read every log file — this device's and any synced in from another — and
     * fold them into one canonically ordered sequence.
     */
    suspend fun foldAll(): FoldedLog = withContext(Dispatchers.IO) {
        val lines = paths.allLogs().flatMap { file ->
            if (file.exists()) file.readLines() else emptyList()
        }
        val result = logFold(lines)
        FoldedLog(
            events = result.events,
            duplicatesDropped = result.duplicatesDropped.toInt(),
            malformedSkipped = result.malformedSkipped.toInt(),
            stateHash = result.stateHash,
        )
    }

    /** Line count across every log file, for the diagnostics screen. */
    suspend fun size(): Long = withContext(Dispatchers.IO) {
        paths.allLogs().filter { it.exists() }.sumOf { it.length() }
    }

    companion object {
        const val DEVICE = "android"

        /** Parse a single line, for tests and the restore path. */
        fun parse(line: String): LogEvent = logParseLine(line)

        fun emptyPayload(): JsonObject = buildJsonObject { }
    }
}

data class FoldedLog(
    val events: List<LogEvent>,
    val duplicatesDropped: Int,
    val malformedSkipped: Int,
    val stateHash: String,
)

/**
 * Where the log files live. Kept behind an interface so tests can point it at a
 * temporary directory without touching app storage.
 */
interface LogPaths {
    /** The file this device appends to. Never written by anything else. */
    fun ownLog(): File

    /** Every log file visible, including ones synced in from the Mac. */
    fun allLogs(): List<File>

    /** The directory holding them, used by backup. */
    fun logDir(): File
}

@Singleton
class AppLogPaths @Inject constructor(
    private val filesDir: File,
) : LogPaths {
    override fun logDir(): File = File(filesDir, "log").apply { mkdirs() }

    override fun ownLog(): File = File(logDir(), "events-${EventLog.DEVICE}.jsonl")

    override fun allLogs(): List<File> =
        logDir().listFiles { f -> f.isFile && f.name.startsWith("events-") && f.name.endsWith(".jsonl") }
            ?.sortedBy { it.name }
            ?: emptyList()
}
