package com.tanisman.tracker.data.assistant

import android.util.Base64
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The raw layer: what each source said, kept encrypted, appended never edited
 * (ÜR-03).
 *
 * The index is a projection of this. That is not symmetry for its own sake —
 * it is what makes the schema changeable: when the document table gains a
 * column or the ranking changes what it needs, the answer is to rebuild from
 * these files, not to spend an evening re-downloading two years of mail over a
 * phone connection.
 *
 * **Why encrypted, when the app's own directory is already private.** Because
 * this is the one place on the phone that holds a readable copy of a mailbox.
 * Android's app sandbox protects it from other apps, not from a backup tool, a
 * file manager with all-files access, or a device handed to someone for a
 * minute. The database gets SQLCipher for the same reason; this is the same
 * decision applied to the files beside it.
 *
 * Each line is its own sealed box — nonce and ciphertext, base64 — so a record
 * can be appended without rewriting the file, and a line that somehow becomes
 * unreadable costs one record rather than a day of them.
 */
class RawStore(
    private val root: File,
    private val key: ByteArray,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val writeLock = Mutex()

    private val dayFormat: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.systemDefault())

    fun dir(source: String): File = File(root, source).apply { mkdirs() }

    /** Every raw file, oldest first, across every source. */
    fun files(): List<File> =
        root.listFiles()?.filter { it.isDirectory }
            ?.flatMap { it.listFiles()?.toList().orEmpty() }
            ?.filter { it.isFile && it.name.endsWith(SUFFIX) }
            ?.sortedBy { it.path }
            .orEmpty()

    /**
     * Append one record.
     *
     * Flushed before the call returns. A collector that reported success for a
     * message still sitting in a buffer would lose exactly the messages that
     * arrive as the process is being killed, which on Android is most of them.
     */
    suspend fun append(record: RawRecord) = appendAll(listOf(record))

    suspend fun appendAll(records: List<RawRecord>) = withContext(Dispatchers.IO) {
        if (records.isEmpty()) return@withContext
        val bySource = records.groupBy { it.source }
        writeLock.withLock {
            for ((source, batch) in bySource) {
                val file = File(dir(source), fileNameFor(clock()))
                val text = batch.joinToString("") { seal(it.toLine()) + "\n" }
                RandomAccessFile(file, "rws").use { raf ->
                    raf.seek(raf.length())
                    raf.write(text.toByteArray(Charsets.UTF_8))
                }
            }
        }
    }

    /**
     * Read everything back, in file order.
     *
     * A line that cannot be opened is counted and skipped rather than thrown:
     * one damaged record must not make the rest of the archive unreadable.
     */
    suspend fun readAll(): ReadResult = withContext(Dispatchers.IO) {
        val records = mutableListOf<RawRecord>()
        var damaged = 0
        for (file in files()) {
            for (line in file.readLines()) {
                if (line.isBlank()) continue
                val record = runCatching { RawRecord.fromLine(open(line)) }.getOrNull()
                if (record == null) damaged++ else records += record
            }
        }
        ReadResult(records, damaged)
    }

    /** Bytes on disk, for the diagnostics screen. */
    fun size(): Long = files().sumOf { it.length() }

    data class ReadResult(val records: List<RawRecord>, val damaged: Int)

    private fun fileNameFor(atMillis: Long): String =
        dayFormat.format(Instant.ofEpochMilli(atMillis)) + SUFFIX

    private fun seal(plaintext: String): String {
        val nonce = ByteArray(NONCE_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        val sealed = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(nonce + sealed, Base64.NO_WRAP)
    }

    private fun open(line: String): String {
        val raw = Base64.decode(line, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, raw, 0, NONCE_BYTES),
        )
        val plain = cipher.doFinal(raw, NONCE_BYTES, raw.size - NONCE_BYTES)
        return String(plain, Charsets.UTF_8)
    }

    private companion object {
        const val SUFFIX = ".jsonl.enc"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
    }
}
