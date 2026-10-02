package com.tanisman.tracker.log

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import com.tanisman.tracker.data.log.LogPaths
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What a restore from the vault folder must not do: shorten a log.
 *
 * The folder is shared. This device mirrors its own log out; the Mac writes its
 * own alongside. A restore used to copy each file over the local one, on the
 * reasoning that a log only ever grows — true right up to the case restore
 * exists for, where this device has written since its last mirror and the
 * folder's copy is the *older, shorter* one.
 *
 * `LogVault` itself needs SAF and a real `Context`, so what is checked here is
 * the property the merge rests on: the log is a set, the fold drops duplicates
 * and orders by ULID, and therefore appending a file's lines to a copy that
 * already holds some of them folds to exactly the union.
 */
class LogMergeTest {

    @get:Rule val temp = TemporaryFolder()

    private class TempPaths(private val dir: File) : LogPaths {
        override fun logDir(): File = dir.apply { mkdirs() }
        override fun ownLog(): File = File(logDir(), "events-${EventLog.DEVICE}.jsonl")
        override fun allLogs(): List<File> =
            logDir().listFiles { f -> f.isFile && f.name.startsWith("events-") }?.sortedBy { it.name }
                ?: emptyList()
    }

    private fun log(dir: File) = EventLog(TempPaths(dir))

    private suspend fun EventLog.note(id: String) =
        append(
            EventType.TOPIC_CREATED,
            buildJsonObject { put("name", id) },
        )

    @Test
    fun `appending a stale copy over a longer log keeps the newer events`() = runTest {
        val dir = temp.newFolder("log")
        val log = log(dir)

        // Three events, then a mirror — so the folder's copy stops here.
        log.note("bir")
        log.note("iki")
        val mirrored = TempPaths(dir).ownLog().readLines()

        // Two more written afterwards. This is the state the old restore
        // destroyed: the local file is now longer than the folder's copy.
        log.note("üç")
        val beforeRestore = log.foldAll().events.size
        assertThat(beforeRestore).isEqualTo(3)

        // The merge: every line from the folder whose id is not already here.
        val own = TempPaths(dir).ownLog()
        val known = own.readLines().mapNotNull(::idOf).toHashSet()
        val fresh = mirrored.filter { idOf(it) !in known }
        if (fresh.isNotEmpty()) own.appendText(fresh.joinToString("\n", postfix = "\n"))

        // Nothing was new, and nothing was lost. The old behaviour — writing
        // the folder's copy over this one — would leave two.
        assertThat(fresh).isEmpty()
        assertThat(log.foldAll().events.size).isEqualTo(3)
    }

    @Test
    fun `a line appended twice folds once`() = runTest {
        val dir = temp.newFolder("log")
        val log = log(dir)
        log.note("bir")
        log.note("iki")

        val own = TempPaths(dir).ownLog()
        // The pathological case for a merge that does not check ids: the whole
        // file appended to itself.
        own.appendText(own.readText())

        val folded = log.foldAll()
        assertThat(folded.events.size).isEqualTo(2)
        assertThat(folded.duplicatesDropped).isEqualTo(2)
    }

    @Test
    fun `another device's events merge in without displacing this one's`() = runTest {
        val dir = temp.newFolder("log")
        val log = log(dir)
        log.note("telefon-1")
        log.note("telefon-2")

        // What the Mac's file looks like when it arrives: a different device,
        // its own ids, folded into the same sequence.
        val mac = File(dir, "events-mac.jsonl")
        mac.writeText(
            """
            {"device":"mac","id":"01J0000000000000000000000A","payload":{"name":"mac-1"},"ts":"2026-09-01T09:00:00+03:00","type":"topic_created","v":1}
            {"device":"mac","id":"01J0000000000000000000000B","payload":{"name":"mac-2"},"ts":"2026-09-01T09:01:00+03:00","type":"topic_created","v":1}
            """.trimIndent() + "\n",
        )

        val folded = log.foldAll()
        assertThat(folded.events.size).isEqualTo(4)
        assertThat(folded.malformedSkipped).isEqualTo(0)
    }

    /** The same id reader `LogVault` uses, kept here so the test is honest. */
    private fun idOf(line: String): String? {
        val key = "\"id\":\""
        val start = line.indexOf(key)
        if (start < 0) return null
        val from = start + key.length
        val end = line.indexOf('"', from)
        return if (end > from) line.substring(from, end) else null
    }
}
