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
import com.tanisman.tracker.data.search.TurkishFold
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ÜR-02 on a device — the half of the fix a JVM test cannot reach.
 *
 * The folding itself is unit-tested. What needs SQLCipher and a real query
 * planner is the part that actually failed in use: whether a folded query
 * finds a folded row through `LIKE`, whether the note body is inside the
 * column at all, and whether a projection rebuilt from the log comes back with
 * its search columns filled rather than empty.
 */
@RunWith(AndroidJUnit4::class)
class SearchPathTest {

    private lateinit var db: TrackerDatabase
    private lateinit var log: EventLog
    private lateinit var projector: Projector
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        tempDir = File(context.cacheDir, "test-search-" + System.nanoTime()).apply { mkdirs() }
        db = TrackerDatabase.open(context, DatabaseKeyStore(context))
        log = EventLog(AppLogPaths(tempDir))
        projector = Projector(db, log)
        runBlocking { projector.rebuild() }
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    private fun capture(id: String, why: String, note: String? = null, topic: String? = null) =
        runBlocking {
            val event = log.append(
                EventType.ITEM_CAPTURED,
                buildJsonObject {
                    put("id", id)
                    put("createdAt", "2026-09-22T10:00:00+03:00")
                    put("kind", "note")
                    put("why", why)
                    if (note != null) put("note", note)
                    if (topic != null) put("topic", topic)
                },
            )
            projector.applyLive(event)
        }

    private fun search(query: String): List<String> = runBlocking {
        db.items().keywordSearch(TurkishFold.fold(query.trim()), 50).map { it.id }
    }

    /** Typed in capitals, in lower case, or with no Turkish letters at all. */
    @Test
    fun a_turkish_word_is_found_however_it_is_typed() {
        capture("s-1", why = "Çalışma planı")

        for (query in listOf("çalışma", "ÇALIŞMA", "Çalışma", "calisma", "CALISMA")) {
            assertThat(search(query)).contains("s-1")
        }
    }

    /** The dotted and dotless i, which is where ASCII folding gives up. */
    @Test
    fun the_dotted_and_dotless_i_are_the_same_letter_to_search() {
        capture("s-2", why = "İstanbul bileti")
        capture("s-3", why = "ılık su")

        assertThat(search("istanbul")).contains("s-2")
        assertThat(search("ISTANBUL")).contains("s-2")
        assertThat(search("ilik")).contains("s-3")
    }

    /** The field the old query never looked at. */
    @Test
    fun the_note_body_is_searchable() {
        capture("s-4", why = "kira", note = "Ev sahibi temmuzda ZAM yapacak")

        assertThat(search("zam")).contains("s-4")
        assertThat(search("ZAM")).contains("s-4")
        assertThat(search("ev sahibi")).contains("s-4")
    }

    /** A hit in the title outranks a hit in the body: C10, still true. */
    @Test
    fun a_title_match_ranks_above_a_body_match() {
        capture("s-5", why = "not defteri", note = "alışveriş listesi")
        capture("s-6", why = "alışveriş", note = "bir şey yok")

        val results = search("alışveriş")
        assertThat(results).containsAtLeast("s-6", "s-5")
        assertThat(results.indexOf("s-6")).isLessThan(results.indexOf("s-5"))
    }

    /** A folder name ranks between the two. */
    @Test
    fun a_folder_match_is_found_too() {
        capture("s-7", why = "fatura", topic = "Ödemeler")

        assertThat(search("ödemeler")).contains("s-7")
        assertThat(search("odemeler")).contains("s-7")
    }

    /**
     * The columns are derived data, so a rebuild has to fill them.
     *
     * This is the failure that would be invisible: the notes are all there,
     * the app looks healthy, and search returns nothing because every search
     * column came back empty.
     */
    @Test
    fun a_rebuilt_projection_can_still_be_searched() = runBlocking {
        capture("s-8", why = "Ağrı Dağı", note = "yürüyüş notları")

        projector.rebuild()

        assertThat(search("agri")).contains("s-8")
        assertThat(search("yürüyüş")).contains("s-8")
        val row = db.items().byId("s-8")
        assertThat(row?.searchTitle).isEqualTo("agri dagi")
        assertThat(row?.searchText).contains("yuruyus")
    }

    /** An edit rewrites the columns; the old wording stops matching. */
    @Test
    fun editing_a_note_updates_what_search_sees() = runBlocking {
        capture("s-9", why = "eski başlık", note = "eski gövde")

        val edit = log.append(
            EventType.ITEM_EDITED,
            buildJsonObject {
                put("id", "s-9")
                put("why", "yeni başlık")
                put("note", "yeni gövde")
                put("at", "2026-09-22T11:00:00+03:00")
            },
        )
        projector.applyLive(edit)

        assertThat(search("yeni")).contains("s-9")
        assertThat(search("eski")).doesNotContain("s-9")
    }

    /** A deleted note leaves the results, as it always did. */
    @Test
    fun a_deleted_note_is_not_returned() = runBlocking {
        capture("s-10", why = "silinecek şey")

        val deletion = log.append(
            EventType.ITEM_DELETED,
            buildJsonObject {
                put("id", "s-10")
                put("at", "2026-09-22T11:00:00+03:00")
            },
        )
        projector.applyLive(deletion)

        assertThat(search("silinecek")).doesNotContain("s-10")
    }
}
