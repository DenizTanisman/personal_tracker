package com.tanisman.tracker.data.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.tanisman.tracker.data.log.LogPaths
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A copy of the event log in a folder the user owns.
 *
 * The log is the canonical store, and it lives in the app's private files
 * directory — which Android deletes when the app is uninstalled, when its data
 * is cleared, and when a build is replaced by one signed with a different key.
 * The nightly archive lived there too, so the backup died with the thing it was
 * backing up.
 *
 * This mirrors the log into a directory the user picks once. That directory
 * survives every one of those, is visible in Files, and can be pointed at a
 * synced folder if the user wants it off the device as well. It is a plain copy
 * of the same JSONL: readable without this app, and enough to rebuild
 * everything, because rebuilding from the log is what the projection already
 * does on every schema change.
 *
 * The permission itself does not survive an uninstall — Android drops it with
 * the app — so a reinstall means picking the folder again. That is one tap, and
 * then the data is found rather than gone.
 */
@Singleton
class LogVault @Inject constructor(
    @ApplicationContext private val context: Context,
    private val logPaths: LogPaths,
) {
    data class Status(
        val configured: Boolean,
        val label: String?,
        val fileCount: Int,
        val bytes: Long,
    )

    /** The intent that asks for a folder. The result goes to [remember]. */
    fun pickIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        )
    }

    /**
     * Hold on to the folder across restarts.
     *
     * Without the persistable grant the permission lasts until the process
     * dies, which is exactly as long as it is useless for.
     */
    fun remember(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
    }

    /** True when the stored folder is still readable and writable. */
    fun usable(uri: Uri?): Boolean {
        if (uri == null) return false
        return context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
    }

    /**
     * Copy this device's log out to the folder, if it has changed.
     *
     * Nothing is compared byte by byte and nothing is scanned: a log file only
     * ever grows, so its length and its last-modified stamp settle the question
     * on their own.
     *
     * **Only this device's log.** The folder is shared — the mac companion
     * writes its own `events-*.jsonl` there, and [restore] copies those in. A
     * copy that has been restored from the folder is a *prefix* of what the
     * folder holds if the other device has written since, and truncating
     * ("wt") the target with that prefix throws away the difference. This
     * device is the only writer that can be sure its own file is the longer
     * one, so it is the only file it mirrors.
     *
     * @return how many files were actually written (0 or 1).
     */
    suspend fun mirror(uri: Uri?): Result<Int> = withContext(Dispatchers.IO) {
        if (!usable(uri)) return@withContext Result.failure(IllegalStateException("klasör seçilmedi"))
        runCatching {
            val marks = context.getSharedPreferences(MARKS, Context.MODE_PRIVATE)
            var written = 0
            val log = logPaths.ownLog()
            if (log.exists()) {
                val mark = "${log.length()}:${log.lastModified()}"
                if (marks.getString(log.name, null) != mark) {
                    val target = replaceChild(uri!!, log.name, MIME_JSONL)
                    context.contentResolver.openOutputStream(target, "wt")?.use { out ->
                        log.inputStream().use { it.copyTo(out) }
                    } ?: error("yazılamadı: ${log.name}")
                    marks.edit().putString(log.name, mark).apply()
                    written++
                }
            }
            written
        }
    }

    /**
     * Merge the folder's log files into the local ones.
     *
     * **Appends; never overwrites.** This used to copy each file over the local
     * one, on the reasoning that a log only grows so the folder's copy is the
     * same file or a longer one. That is true right up to the case restore
     * exists for: this device writes after its last mirror, and now the
     * folder's copy is *shorter*. Truncating the local file with it threw away
     * exactly the events that had not been copied out yet — a restore meant to
     * recover data losing the newest of it.
     *
     * Merging is safe because the log is a set, not a file: every line carries
     * a ULID, the fold drops duplicates and orders by id, so a line appended
     * twice or out of order folds to the same state. That makes the union of
     * the two copies the right answer, and it is what [EventLog.foldAll] would
     * have done anyway.
     *
     * @return how many lines were new.
     */
    suspend fun restore(uri: Uri?): Result<Int> = withContext(Dispatchers.IO) {
        if (!usable(uri)) return@withContext Result.failure(IllegalStateException("klasör seçilmedi"))
        runCatching {
            var added = 0
            for ((name, docUri) in children(uri!!)) {
                if (!name.startsWith("events-") || !name.endsWith(".jsonl")) continue
                val incoming = context.contentResolver.openInputStream(docUri)?.use { input ->
                    input.bufferedReader().readLines()
                } ?: error("okunamadı: $name")

                val target = File(logPaths.logDir(), name)
                target.parentFile?.mkdirs()
                val known = if (target.exists()) target.readLines().mapNotNull(::idOf).toHashSet() else hashSetOf()

                val fresh = incoming.filter { line ->
                    line.isNotBlank() && idOf(line)?.let { it !in known } ?: true
                }
                if (fresh.isEmpty()) continue
                target.appendText(fresh.joinToString("\n", postfix = "\n"))
                added += fresh.size
            }
            added
        }
    }

    /**
     * The ULID on a log line, without parsing the rest of it.
     *
     * A line whose id cannot be read is kept rather than dropped: the fold
     * counts malformed lines and says so, and silently discarding one here
     * would be a deletion nobody asked for.
     */
    private fun idOf(line: String): String? {
        val key = "\"id\":\""
        val start = line.indexOf(key)
        if (start < 0) return null
        val from = start + key.length
        val end = line.indexOf('"', from)
        return if (end > from) line.substring(from, end) else null
    }

    suspend fun status(uri: Uri?): Status = withContext(Dispatchers.IO) {
        if (!usable(uri)) return@withContext Status(false, null, 0, 0)
        val logs = runCatching { children(uri!!) }.getOrDefault(emptyList())
            .filter { it.first.startsWith("events-") && it.first.endsWith(".jsonl") }
        val bytes = logs.sumOf { (_, docUri) ->
            runCatching {
                context.contentResolver.openAssetFileDescriptor(docUri, "r")?.use { it.length }
            }.getOrNull() ?: 0L
        }
        Status(true, uri?.lastPathSegment, logs.size, bytes)
    }

    // ------------------------------------------------------------- internals

    private fun treeDocUri(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun children(tree: Uri): List<Pair<String, Uri>> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree),
        )
        val out = mutableListOf<Pair<String, Uri>>()
        context.contentResolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val name = cursor.getString(1)
                out += name to DocumentsContract.buildDocumentUriUsingTree(tree, id)
            }
        }
        return out
    }

    /**
     * A document with this name, emptied.
     *
     * SAF happily creates `events-android (1).jsonl` beside the original rather
     * than replacing it, so the old one is deleted first — otherwise the folder
     * fills with numbered copies and the restore picks whichever it sees first.
     */
    private fun replaceChild(tree: Uri, name: String, mime: String): Uri {
        children(tree).firstOrNull { it.first == name }?.let { (_, existing) ->
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, existing) }
        }
        return DocumentsContract.createDocument(context.contentResolver, treeDocUri(tree), mime, name)
            ?: error("oluşturulamadı: $name")
    }

    private companion object {
        const val MIME_JSONL = "application/x-ndjson"

        /** Length and mtime of each log as it was last written out. */
        const val MARKS = "log_vault_marks"
    }
}
