package com.tanisman.tracker.fold

import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import com.tanisman.tracker.data.log.LogPaths
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The two promises the projection makes, checked against a real database.
 *
 * 1. **Idempotence** — replaying the log over a populated projection lands
 *    where replaying it over an empty one does. A handler that adds instead of
 *    setting inflates its number on every rebuild, and the only symptom is a
 *    figure that drifts.
 * 2. **Parity** — the live chain (`applyLive` after each write) lands where a
 *    rebuild from the same log does. When these disagree, one of them is wrong
 *    and the screen shows whichever ran last.
 *
 * Both are stated in the class comment on `Projector`; neither was checked
 * until now, because `TrackerDatabase.open` loads SQLCipher and a JVM test
 * cannot. The whole repository layer sat behind that gap and four silent
 * data-loss bugs lived in it.
 */
// Robolectric 4.13 ships images up to 34 and the app targets 35. The fold is
// plain SQLite and Kotlin, so the API level it runs against says nothing about
// what is being checked here — pinning it is cheaper than holding the whole
// project back a version.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProjectorContractTest {

    @get:Rule val temp = TemporaryFolder()

    private lateinit var logDir: File
    private lateinit var db: TrackerDatabase
    private lateinit var log: EventLog
    private lateinit var projector: Projector

    private class TempPaths(private val dir: File) : LogPaths {
        override fun logDir(): File = dir.apply { mkdirs() }
        override fun ownLog(): File = File(logDir(), "events-${EventLog.DEVICE}.jsonl")
        override fun allLogs(): List<File> =
            logDir().listFiles { f -> f.isFile && f.name.startsWith("events-") }?.sortedBy { it.name }
                ?: emptyList()
    }

    @Before
    fun setUp() {
        db = TrackerDatabase.inMemory(ApplicationProvider.getApplicationContext())
        logDir = temp.newFolder("log")
        log = EventLog(TempPaths(logDir))
        projector = Projector(db, log)
    }

    @After
    fun tearDown() {
        db.close()
    }

    /**
     * A log with one of everything this contract needs to see.
     *
     * Written through the log rather than through the repositories on purpose:
     * the contract is about what the *fold* does with an event, and going
     * through a repository would test the repository's opinion of it instead.
     */
    private suspend fun writeSampleLog() {
        log.append(
            EventType.ACCOUNT_CREATED,
            buildJsonObject {
                put("id", "cash")
                put("name", "Nakit")
                put("kind", "asset")
            },
        )
        log.append(
            EventType.MONEY_CATEGORY_SET,
            buildJsonObject {
                put("name", "Market")
                put("direction", "out")
                put("useCount", 3)
                put("at", AT)
            },
        )
        // The event this package exists for: the one write in the app that used
        // to go straight to the table and vanish at the first rebuild.
        log.append(
            EventType.CATEGORY_LIMIT_SET,
            buildJsonObject {
                put("category", "Market")
                put("month", "2026-09")
                put("limit", 400_000L)
                put("at", AT)
            },
        )
        log.append(
            EventType.ENVELOPE_SET,
            buildJsonObject {
                put("id", "env-1")
                put("name", "Kira")
                put("monthly", 1_500_000L)
                putJsonArray("members") { add("Kira") }
            },
        )
        log.append(EventType.TOPIC_CREATED, buildJsonObject { put("name", "Okul") })
        log.append(
            EventType.ITEM_CAPTURED,
            buildJsonObject {
                put("id", "item-1")
                put("createdAt", AT)
                put("kind", "note")
                put("why", "Sözleşme testi")
                put("note", "gövde")
                put("topic", "Okul")
            },
        )
    }

    /** What the projection holds, in a form two runs can be compared by. */
    private suspend fun snapshot(): Map<String, String> = buildMap {
        put(
            "limits",
            db.money().limitsFor("2026-09")
                .joinToString(";") { "${it.category}=${it.limit}/${it.spent}/${it.closed}" },
        )
        put("envelopes", db.money().envelopesOnce().joinToString(";") { "${it.id}=${it.name}:${it.monthly}" })
        put("categories", db.money().categoriesOnce().joinToString(";") { "${it.name}=${it.useCount}" })
        put("accounts", db.money().accountsOnce().joinToString(";") { "${it.id}=${it.name}" })
        put("items", items().joinToString(";") { "${it.id}=${it.why}" })
    }

    private suspend fun items() = db.items().allForReenrichment(limit = 1_000)

    @Test
    fun `replaying the log over a populated projection changes nothing`() = runTest {
        writeSampleLog()

        // Once into an empty database, which is what a fresh install does.
        projector.rebuild()
        val once = snapshot()

        // And again over the full one, which is what a schema bump does.
        // `clearAll()` is the only thing standing between the two, so a table
        // missing from it shows up here as a row that survived, and a handler
        // that adds rather than sets shows up as a number that grew.
        projector.rebuild()
        assertThat(snapshot()).isEqualTo(once)
    }

    @Test
    fun `the live chain lands where a rebuild does`() = runTest {
        writeSampleLog()

        // The live path: every event applied as it was written.
        for (event in log.foldAll().events) projector.applyLive(event)
        val live = snapshot()

        // The rebuild path: the same log, replayed from scratch.
        projector.rebuild()
        assertThat(snapshot()).isEqualTo(live)
    }

    @Test
    fun `a rebuild drops the rows the new log does not mention`() = runTest {
        writeSampleLog()
        projector.rebuild()
        assertThat(db.money().envelopesOnce()).hasSize(1)
        assertThat(db.money().limitsFor("2026-09")).hasSize(1)

        // A different log, holding none of the first one's rows: everything the
        // first created must be gone. Envelopes are what this catches — they
        // had no line in `clearAll()`, so a restored log left the old ones
        // behind as ghosts and `syncEnvelopes` went on holding money back for
        // months no event ever asked for.
        logDir.listFiles()?.forEach { it.delete() }
        log.append(
            EventType.ACCOUNT_CREATED,
            buildJsonObject {
                put("id", "cash")
                put("name", "Nakit")
                put("kind", "asset")
            },
        )
        projector.rebuild()

        assertThat(db.money().envelopesOnce()).isEmpty()
        assertThat(db.money().limitsFor("2026-09")).isEmpty()
        assertThat(items()).isEmpty()
    }

    @Test
    fun `a category limit survives a rebuild`() = runTest {
        // The regression the migration exists for: the figure used to be
        // written straight to the table, so the first rebuild erased it.
        writeSampleLog()
        projector.rebuild()

        val limit = db.money().limit("Market", "2026-09")
        assertThat(limit).isNotNull()
        assertThat(limit!!.limit).isEqualTo(400_000L)
    }

    @Test
    fun `a limit set after a close does not rewrite what the close recorded`() = runTest {
        // Order matters here and must not: the one-shot migration writes its
        // events at the end of the log, long after the closes they sit beside.
        // A limit event that reset `spent` would rewrite history on every
        // replay.
        log.append(
            EventType.MONTH_CLOSED,
            buildJsonObject {
                put("month", "2026-08")
                put("at", AT)
                putJsonArray("categories") {
                    addJsonObject {
                        put("category", "Market")
                        put("spent", 320_000L)
                        put("limit", 400_000L)
                        put("overrun", 0L)
                        put("nextLimit", 400_000L)
                    }
                }
            },
        )
        log.append(
            EventType.CATEGORY_LIMIT_SET,
            buildJsonObject {
                put("category", "Market")
                put("month", "2026-08")
                put("limit", 500_000L)
                put("at", AT)
            },
        )
        projector.rebuild()

        val august = db.money().limit("Market", "2026-08")
        assertThat(august).isNotNull()
        assertThat(august!!.limit).isEqualTo(500_000L)
        assertThat(august.spent).isEqualTo(320_000L)
        assertThat(august.closed).isTrue()
    }

    private companion object {
        const val AT = "2026-09-01T09:00:00+03:00"
    }
}
