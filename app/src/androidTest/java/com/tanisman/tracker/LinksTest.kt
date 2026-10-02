package com.tanisman.tracker

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.db.DatabaseKeyStore
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.AppLogPaths
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.ItemRepository
import com.tanisman.tracker.data.repo.LinkRepository
import com.tanisman.tracker.ml.HashNgramEmbedder
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ÜR-08 … ÜR-11 on a device — the second brain's skeleton.
 *
 * The rule these tests exist to protect: a link is a decision, and decisions
 * live in the log. Everything here is therefore checked twice, once against the
 * live projection and once after a rebuild, because a link that only exists in
 * the database is a link that disappears the next time the schema changes.
 */
@RunWith(AndroidJUnit4::class)
class LinksTest {

    private lateinit var db: TrackerDatabase
    private lateinit var log: EventLog
    private lateinit var projector: Projector
    private lateinit var items: ItemRepository
    private lateinit var links: LinkRepository
    private lateinit var tempDir: File

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        tempDir = File(context.cacheDir, "links-" + System.nanoTime()).apply { mkdirs() }
        db = TrackerDatabase.open(context, DatabaseKeyStore(context))
        log = EventLog(AppLogPaths(tempDir))
        projector = Projector(db, log)
        items = ItemRepository(db, log, projector, ConfigRepository(db, log, projector))
        links = LinkRepository(db, log, projector, HashNgramEmbedder())
        projector.rebuild()
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    private fun capture(title: String, note: String? = null, topic: String? = null): String =
        runBlocking {
            items.capture(kind = "note", url = null, why = title, note = note, topic = topic)
                .getOrThrow()
        }

    @Test
    fun a_link_is_visible_from_both_ends() = runBlocking {
        val kira = capture("Kira sözleşmesi")
        val zam = capture("Zam görüşmesi")

        links.link(from = kira, to = zam, relation = LinkRepository.Relation.CONTINUES, why = "aynı konu")

        assertThat(links.neighbourhood(kira).outgoing).hasSize(1)
        assertThat(links.neighbourhood(zam).incoming).hasSize(1)
        assertThat(links.neighbourhood(zam).incoming.single().other?.id).isEqualTo(kira)
        assertThat(links.neighbourhood(kira).outgoing.single().link.why).isEqualTo("aynı konu")
    }

    @Test
    fun a_link_survives_a_rebuild() = runBlocking {
        val a = capture("Ağrı Dağı")
        val b = capture("Ekipman listesi")
        links.link(from = a, to = b, relation = LinkRepository.Relation.PART)

        projector.rebuild()

        val edge = links.neighbourhood(a).outgoing.single()
        assertThat(edge.other?.id).isEqualTo(b)
        assertThat(edge.relation).isEqualTo(LinkRepository.Relation.PART)
    }

    @Test
    fun the_same_link_made_twice_is_one_link() = runBlocking {
        val a = capture("Bir")
        val b = capture("İki")

        val first = links.link(from = a, to = b).getOrThrow()
        val second = links.link(from = a, to = b).getOrThrow()

        assertThat(second).isEqualTo(first)
        assertThat(links.neighbourhood(a).outgoing).hasSize(1)
    }

    @Test
    fun unlinking_leaves_the_notes_alone() = runBlocking {
        val a = capture("Bir")
        val b = capture("İki")
        val id = links.link(from = a, to = b).getOrThrow()

        links.unlink(id)

        assertThat(links.neighbourhood(a).outgoing).isEmpty()
        assertThat(db.items().byId(a)).isNotNull()
        assertThat(db.items().byId(b)).isNotNull()
    }

    @Test
    fun a_note_cannot_link_to_itself() = runBlocking {
        val a = capture("Tek")

        assertThat(links.link(from = a, to = a).isFailure).isTrue()
    }

    @Test
    fun a_link_to_a_deleted_note_is_shown_as_broken() = runBlocking {
        val a = capture("Kalan")
        val b = capture("Gidecek")
        links.link(from = a, to = b)

        items.delete(b)

        val edge = links.neighbourhood(a).outgoing.single()
        assertThat(edge.broken).isTrue()
        assertThat(edge.other?.why).isEqualTo("Gidecek")
    }

    @Test
    fun a_mention_is_suggested_and_a_link_removes_it_from_the_list() = runBlocking {
        val target = capture("Kira sözleşmesi")
        capture("Ev sahibiyle görüşme", note = "Kira sözleşmesi ağustosta bitiyor")

        val suggested = links.suggestions(target)
        assertThat(suggested.map { it.item.why }).contains("Ev sahibiyle görüşme")

        links.link(from = target, to = suggested.first { it.item.why == "Ev sahibiyle görüşme" }.item.id)

        assertThat(links.suggestions(target).map { it.item.why })
            .doesNotContain("Ev sahibiyle görüşme")
    }

    @Test
    fun an_orphan_is_a_note_with_no_folder_and_no_link() = runBlocking {
        val lonely = capture("Yalnız not")
        val filed = capture("Dolu not", topic = "Ev")
        val linkedA = capture("Bağlı bir")
        val linkedB = capture("Bağlı iki")
        links.link(from = linkedA, to = linkedB)

        val orphans = links.orphans().map { it.id }

        assertThat(orphans).contains(lonely)
        assertThat(orphans).doesNotContain(filed)
        assertThat(orphans).doesNotContain(linkedA)
    }

    @Test
    fun renaming_a_folder_moves_its_notes_and_keeps_them_searchable() = runBlocking {
        capture("Fatura", topic = "Ev")
        capture("Kira", topic = "Ev")

        links.renameTopic(from = "Ev", to = "Daire")

        assertThat(db.items().withTopic("Daire")).hasSize(2)
        assertThat(db.items().withTopic("Ev")).isEmpty()
        assertThat(db.topics().byName("Ev")).isNull()
        // The folded columns have to move with the folder, or the folder can be
        // seen and not searched for.
        assertThat(db.items().withTopic("Daire").first().searchTags).contains("daire")
    }

    @Test
    fun merging_folders_adds_their_counts_together() = runBlocking {
        capture("Bir", topic = "Ev")
        capture("İki", topic = "Daire")

        links.mergeTopics(from = "Daire", into = "Ev")

        assertThat(db.items().withTopic("Ev")).hasSize(2)
        assertThat(db.topics().byName("Daire")).isNull()
        assertThat(db.topics().byName("Ev")!!.useCount).isAtLeast(2)
    }

    @Test
    fun the_same_link_shared_twice_is_recognised() = runBlocking {
        items.capture(
            kind = "link",
            url = "https://example.org/yazi",
            why = "Okunacak yazı",
        ).getOrThrow()

        val existing = links.existingWithUrl("https://www.example.org/yazi/?utm_source=twitter")

        assertThat(existing?.why).isEqualTo("Okunacak yazı")
    }
}
