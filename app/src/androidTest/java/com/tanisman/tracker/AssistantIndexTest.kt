package com.tanisman.tracker

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.assistant.AssistantDatabase
import com.tanisman.tracker.data.assistant.AssistantIndex
import com.tanisman.tracker.data.assistant.RawRecord
import com.tanisman.tracker.data.assistant.RawStore
import com.tanisman.tracker.data.db.DatabaseKeyStore
import com.tanisman.tracker.data.search.FtsQuery
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ÜR-03 — the promise that the index can be thrown away.
 *
 * Everything the phone collects is a cache of something that exists elsewhere,
 * and the whole design rests on being able to delete the database and get the
 * same rows back from the raw files. This is the test that keeps that true:
 * without it the raw layer is a second copy nobody has ever read back.
 *
 * It runs on a device because SQLCipher needs its native library and the keys
 * come from the real Keystore — the same reason the projection rebuild test
 * lives here.
 */
@RunWith(AndroidJUnit4::class)
class AssistantIndexTest {

    private lateinit var db: AssistantDatabase
    private lateinit var raw: RawStore
    private lateinit var index: AssistantIndex
    private lateinit var tempDir: File

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val keyStore = DatabaseKeyStore(context)
        tempDir = File(context.cacheDir, "assistant-" + System.nanoTime()).apply { mkdirs() }
        db = AssistantDatabase.open(context, keyStore)
        raw = RawStore(tempDir, keyStore.keyFor(DatabaseKeyStore.RAW_STORE))
        index = AssistantIndex(db, raw)
        db.documents().clear()
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    private fun record(
        sourceId: String,
        title: String,
        body: String,
        source: String = "gmail",
    ) = RawRecord(
        source = source,
        sourceId = sourceId,
        kind = "message",
        ts = 1_758_500_000_000,
        title = title,
        body = body,
    )

    @Test
    fun a_record_lands_in_the_index_and_can_be_found() = runBlocking {
        index.ingest(record("1", "Kira sözleşmesi", "Ev sahibi ZAM yapacak"))

        val match = FtsQuery.of("zam").expression!!
        val hits = db.documents().search(match, 10)

        assertThat(hits).hasSize(1)
        assertThat(hits.single().title).isEqualTo("Kira sözleşmesi")
    }

    @Test
    fun turkish_capitals_find_the_row_here_too() = runBlocking {
        index.ingest(record("2", "ÇALIŞMA planı", "eylülde çıkacak"))

        for (query in listOf("çalışma", "CALISMA", "calisma")) {
            val match = FtsQuery.of(query).expression!!
            assertThat(db.documents().search(match, 10)).hasSize(1)
        }
    }

    @Test
    fun dropping_the_database_loses_nothing() = runBlocking {
        index.ingest(record("1", "Bir", "birinci gövde"))
        index.ingest(record("2", "İki", "ikinci gövde"))
        index.ingest(record("3", "Üç", "üçüncü gövde", source = "sms"))
        val before = db.documents().count()

        db.documents().clear()
        assertThat(db.documents().count()).isEqualTo(0)
        val report = index.rebuild()

        assertThat(report.indexed).isEqualTo(before)
        assertThat(db.documents().count()).isEqualTo(before)
        assertThat(report.damaged).isEqualTo(0)
        // And it is searchable again, which is the part a rebuild can silently
        // lose: the index is a separate table kept by triggers.
        assertThat(db.documents().search(FtsQuery.of("ikinci").expression!!, 10)).hasSize(1)
    }

    @Test
    fun the_same_row_sent_twice_is_one_document() = runBlocking {
        index.ingest(record("1", "Bir", "gövde"))
        val changed = index.ingest(record("1", "Bir", "gövde"))

        assertThat(changed).isFalse()
        assertThat(db.documents().count()).isEqualTo(1)
    }

    @Test
    fun changed_text_is_reported_as_changed() = runBlocking {
        index.ingest(record("1", "Bir", "eski gövde"))

        val changed = index.ingest(record("1", "Bir", "yeni gövde"))

        assertThat(changed).isTrue()
        assertThat(db.documents().search(FtsQuery.of("yeni").expression!!, 10)).hasSize(1)
        assertThat(db.documents().search(FtsQuery.of("eski").expression!!, 10)).isEmpty()
    }

    @Test
    fun the_raw_files_are_not_readable_as_text() = runBlocking {
        index.ingest(record("1", "Gizli konu", "okunmaması gereken gövde"))

        val onDisk = raw.files().joinToString("\n") { it.readText() }

        // The sandbox is not the only reader of this directory: a backup tool
        // or a file manager with all-files access sees it too.
        assertThat(onDisk).doesNotContain("Gizli konu")
        assertThat(onDisk).doesNotContain("okunmaması")
        assertThat(onDisk).isNotEmpty()
    }

    @Test
    fun a_damaged_line_costs_one_record_and_not_the_archive() = runBlocking {
        index.ingest(record("1", "Sağlam", "gövde"))
        index.ingest(record("2", "İkinci", "gövde"))
        val file = raw.files().first()
        file.appendText("bu satır şifreli değil\n")

        val report = index.rebuild()

        assertThat(report.damaged).isEqualTo(1)
        assertThat(report.indexed).isEqualTo(2)
    }
}
