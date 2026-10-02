package com.tanisman.tracker.data.backup

import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.MetaEntity
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.LogPaths
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The nightly archive (M2).
 *
 * Only the log files and the configuration are archived, never the projection
 * database. The projection is derived state, it is the largest thing on disk,
 * and restoring it would restore a cache rather than the truth. Restore replays
 * the log instead, which is also what proves the log is sufficient.
 */
@Singleton
class BackupManager @Inject constructor(
    private val logPaths: LogPaths,
    private val db: TrackerDatabase,
    private val projector: Projector,
    private val filesDir: File,
) {
    data class Archive(val file: File, val createdAt: String, val sizeBytes: Long)

    fun backupDir(): File = File(filesDir, "backup").apply { mkdirs() }

    suspend fun create(password: CharArray): Result<Archive> = withContext(Dispatchers.IO) {
        try {
            val stamp = LocalDateTime.now().format(STAMP)
            val target = File(backupDir(), "tracker-$stamp.ptbk")

            val zipped = ByteArrayOutputStream()
            ZipOutputStream(zipped).use { zip ->
                logPaths.allLogs().forEach { logFile ->
                    if (!logFile.exists()) return@forEach
                    zip.putNextEntry(ZipEntry("log/" + logFile.name))
                    logFile.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                val config = db.meta().get(Projector.KEY_CONFIG)
                if (config != null) {
                    zip.putNextEntry(ZipEntry("config.json"))
                    zip.write(config.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                val hash = db.meta().get(Projector.KEY_STATE_HASH)
                if (hash != null) {
                    // The hash travels with the archive so a restore can prove
                    // it rebuilt the same state, not merely a plausible one.
                    zip.putNextEntry(ZipEntry("state_hash.txt"))
                    zip.write(hash.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }

            target.outputStream().use { out ->
                ArchiveCrypto.encrypt(ByteArrayInputStream(zipped.toByteArray()), out, password)
            }
            rotate()
            Result.success(Archive(target, stamp, target.length()))
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            password.fill(' ')
        }
    }

    data class RestoreReport(
        val logFilesRestored: Int,
        val configRestored: Boolean,
        val expectedHash: String?,
        val actualHash: String,
    ) {
        /** False means the replay did not reproduce the archived state. */
        val verified: Boolean get() = expectedHash == null || expectedHash == actualHash
    }

    suspend fun restore(archive: InputStream, password: CharArray): Result<RestoreReport> =
        withContext(Dispatchers.IO) {
            try {
                val plain = ByteArrayOutputStream()
                ArchiveCrypto.decrypt(archive, plain, password)

                var restored = 0
                var configRestored = false
                var expectedHash: String? = null

                ZipInputStream(ByteArrayInputStream(plain.toByteArray())).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name
                        when {
                            // Reject any path that tries to escape the target
                            // directory: a Zip Slip in a restore would write
                            // wherever the archive said.
                            name.contains("..") || name.startsWith("/") -> Unit

                            name.startsWith("log/") && name.endsWith(".jsonl") -> {
                                val target = File(logPaths.logDir(), File(name).name)
                                target.outputStream().use { zip.copyTo(it) }
                                restored++
                            }

                            name == "config.json" -> {
                                val text = zip.readBytes().toString(Charsets.UTF_8)
                                db.meta().put(MetaEntity(Projector.KEY_CONFIG, text))
                                configRestored = true
                            }

                            name == "state_hash.txt" -> {
                                expectedHash = zip.readBytes().toString(Charsets.UTF_8).trim()
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }

                // Rebuilding from the restored log is the restore. Anything
                // else would be trusting a cache that came from outside.
                val report = projector.rebuild()
                Result.success(
                    RestoreReport(
                        logFilesRestored = restored,
                        configRestored = configRestored,
                        expectedHash = expectedHash,
                        actualHash = report.stateHash,
                    ),
                )
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                password.fill(' ')
            }
        }

    fun archives(): List<Archive> = backupDir()
        .listFiles { f -> f.isFile && f.name.endsWith(".ptbk") }
        ?.sortedByDescending { it.name }
        ?.map { Archive(it, it.name.removePrefix("tracker-").removeSuffix(".ptbk"), it.length()) }
        ?: emptyList()

    /** Keep the last eight; older ones are removed (M2.3). */
    private fun rotate() {
        archives().drop(KEEP).forEach { runCatching { it.file.delete() } }
    }

    private companion object {
        const val KEEP = 8
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}
