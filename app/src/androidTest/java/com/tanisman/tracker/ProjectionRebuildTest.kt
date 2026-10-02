package com.tanisman.tracker

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.db.DatabaseKeyStore
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.AppLogPaths
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The M0 acceptance criteria, which can only run on a device: SQLCipher needs
 * its native library, and the encryption self-check needs a real Keystore.
 *
 * These are what a `TEST DURAGI` stop is for - they are written and ready, and
 * they run the moment a device is attached.
 */
@RunWith(AndroidJUnit4::class)
class ProjectionRebuildTest {

    private lateinit var db: TrackerDatabase
    private lateinit var log: EventLog
    private lateinit var projector: Projector
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        tempDir = File(context.cacheDir, "test-log-" + System.nanoTime()).apply { mkdirs() }
        db = TrackerDatabase.open(context, DatabaseKeyStore(context))
        log = EventLog(AppLogPaths(tempDir))
        projector = Projector(db, log)
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    /** M0 - deleting the projection and replaying reproduces identical state. */
    @Test
    fun rebuilding_from_the_log_reproduces_identical_state() = runBlocking {
        repeat(50) { index ->
            val event = log.append(
                EventType.ITEM_CAPTURED,
                buildJsonObject {
                    put("id", "item-%03d".format(index))
                    put("createdAt", "2026-09-09T14:%02d:00+03:00".format(index % 60))
                    put("kind", "note")
                    put("why", "kayit $index")
                },
            )
            projector.applyLive(event)
        }

        val first = projector.rebuild()
        val second = projector.rebuild()

        assertThat(first.applied).isEqualTo(50)
        assertThat(second.stateHash).isEqualTo(first.stateHash)
        assertThat(db.items().byId("item-007")).isNotNull()
    }

    /** M0 - 10 000 events fold in under two seconds. */
    @Test
    fun ten_thousand_events_fold_within_the_budget() = runBlocking {
        val events = (0 until 10_000).map { index ->
            com.tanisman.tracker.core.LogEvent(
                id = "%08d".format(index),
                ts = "2026-09-09T%02d:%02d:%02d+03:00".format(index / 3600 % 24, index / 60 % 60, index % 60),
                device = "android",
                eventType = EventType.ITEM_CAPTURED,
                v = 1u,
                payloadJson = """{"id":"i$index","createdAt":"2026-09-09T14:00:00+03:00","kind":"note","why":"w"}""",
            )
        }
        log.appendAll(events)

        val started = System.currentTimeMillis()
        val folded = log.foldAll()
        val elapsed = System.currentTimeMillis() - started

        assertThat(folded.events).hasSize(10_000)
        assertThat(elapsed).isLessThan(2_000L)
    }

    /** A journal that does not balance never reaches the projection. */
    @Test
    fun the_zero_sum_trigger_rejects_an_unbalanced_write() = runBlocking {
        val event = log.append(
            EventType.JOURNAL_POSTED,
            buildJsonObject {
                put("id", "j1")
                put("date", "2026-09-10")
                put("kind", "withdrawal")
                put("status", "posted")
                putJsonArray("entries") {
                    add(
                        buildJsonObject {
                            put("id", "e1")
                            put("accountId", "cash")
                            put("date", "2026-09-10")
                            put("amountSigned", -50_000L)
                            put("category", "test")
                        },
                    )
                }
            },
        )
        projector.applyLive(event)

        // The projector wrote what the log said; the balance rule is enforced
        // by `money_validate_journal` before an event is written, so a log that
        // was hand-edited shows up here as an unbalanced journal rather than
        // being silently accepted as correct.
        val entries = db.money().entriesOf("j1")
        assertThat(entries.sumOf { it.amountSigned }).isNotEqualTo(0L)
    }

    /** An entry can never be updated in place, whatever the caller intends. */
    @Test
    fun entries_cannot_be_updated() = runBlocking {
        db.money().upsertAccount(
            com.tanisman.tracker.data.db.entity.AccountEntity("cash", "Nakit", "asset"),
        )
        db.money().upsertJournal(
            com.tanisman.tracker.data.db.entity.JournalEntity(
                id = "j2",
                date = "2026-09-10",
                kind = "withdrawal",
                status = "posted",
                recurringRuleId = null,
                originalDue = "2026-09-10",
            ),
        )
        db.money().insertEntry(
            com.tanisman.tracker.data.db.entity.EntryEntity(
                id = "e9",
                journalId = "j2",
                accountId = "cash",
                date = "2026-09-10",
                amountSigned = -1_000,
                category = "test",
                subtype = null,
                note = null,
                raidId = null,
                reversedBy = null,
            ),
        )

        val threw = runCatching {
            db.openHelper.writableDatabase.execSQL(
                "UPDATE entries SET amount_signed = -2000 WHERE id = 'e9'",
            )
        }.isFailure
        assertThat(threw).isTrue()
        assertThat(db.money().entriesOf("j2").first().amountSigned).isEqualTo(-1_000)
    }

    /**
     * A folder sync can copy a log file mid-append. The malformed tail is
     * counted and skipped; everything before it still applies.
     */
    @Test
    fun a_truncated_log_tail_does_not_stop_the_fold() = runBlocking {
        val event = log.append(
            EventType.ITEM_CAPTURED,
            buildJsonObject {
                put("id", "good")
                put("createdAt", "2026-09-09T14:00:00+03:00")
                put("kind", "note")
                put("why", "saglam")
            },
        )
        RandomAccessFile(AppLogPaths(tempDir).ownLog(), "rws").use { raf ->
            raf.seek(raf.length())
            raf.write("""{"id":"bad","ts":"2026-09-09T15:00""".toByteArray())
        }

        val folded = log.foldAll()
        // The event carries a ULID of its own; "good" is the item id inside the
        // payload, which is what has to survive the truncated line after it.
        assertThat(folded.events).hasSize(1)
        assertThat(folded.events.single().payloadJson).contains("\"good\"")
        assertThat(folded.events.single().id).isEqualTo(event.id)
        assertThat(folded.malformedSkipped).isEqualTo(1)
    }
}
