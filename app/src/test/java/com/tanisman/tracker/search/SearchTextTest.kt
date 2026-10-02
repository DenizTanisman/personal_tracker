package com.tanisman.tracker.search

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.search.ItemSearchText
import com.tanisman.tracker.data.search.TurkishFold
import org.junit.Test

/**
 * ÜR-02 — what the keyword pass could not find before.
 *
 * Two failures, both invisible until the day you search for your own note:
 * SQLite folds case for ASCII only, so "ÇALIŞMA" never matched "çalışma"; and
 * the query never looked at the note body at all.
 */
class SearchTextTest {

    private fun item(
        why: String = "başlık",
        note: String? = null,
        summary: String? = null,
        topic: String? = null,
        subtopic: String? = null,
        url: String? = null,
    ) = ItemEntity(
        id = "01J",
        createdAt = "2026-09-22T10:00:00+03:00",
        kind = "note",
        url = url,
        why = why,
        note = note,
        summary = summary,
        expiry = null,
        topic = topic,
        subtopic = subtopic,
        priority = null,
        outcome = null,
        triageState = "pending",
        enrichState = "raw",
        lastTouchedAt = "2026-09-22T10:00:00+03:00",
    )

    @Test
    fun `the four turkish i's fold to one`() {
        assertThat(TurkishFold.fold("İstanbul")).isEqualTo("istanbul")
        assertThat(TurkishFold.fold("ISPARTA")).isEqualTo("isparta")
        assertThat(TurkishFold.fold("ılık")).isEqualTo("ilik")
    }

    @Test
    fun `a query typed without turkish letters still matches`() {
        assertThat(TurkishFold.fold("ÇALIŞMA")).isEqualTo("calisma")
        assertThat(TurkishFold.fold("çalışma")).isEqualTo("calisma")
        assertThat(TurkishFold.fold("calisma")).isEqualTo("calisma")
        assertThat(TurkishFold.fold("Öğrenci Ünitesi")).isEqualTo("ogrenci unitesi")
    }

    @Test
    fun `folding never changes the length`() {
        // Offsets found in the folded text have to point at the same character
        // in the original, or a highlight drawn from them lands in the wrong
        // place. 'İ' is the trap: lowercasing it the ordinary way yields two
        // characters.
        for (s in listOf("İİİ", "ÇALIŞMA", "Ağrı Dağı", "kâr", "plain ascii", "")) {
            assertThat(TurkishFold.fold(s).length).isEqualTo(s.length)
        }
    }

    @Test
    fun `ascii and punctuation pass through untouched`() {
        assertThat(TurkishFold.fold("Rust 1.89 — https://a.b/c_d?e=1"))
            .isEqualTo("rust 1.89 — https://a.b/c_d?e=1")
    }

    @Test
    fun `the note body is searchable`() {
        val row = item(why = "kira", note = "Ev sahibi Temmuzda ZAM yapacak")
        assertThat(ItemSearchText.all(row)).contains("zam yapacak")
    }

    @Test
    fun `every text field reaches the search column`() {
        val row = item(
            why = "başlık",
            note = "gövde",
            summary = "özet",
            topic = "Konu",
            subtopic = "Alt",
            url = "https://example.org/Sayfa",
        )
        val all = ItemSearchText.all(row)
        for (part in listOf("baslik", "govde", "ozet", "konu", "alt", "example.org/sayfa")) {
            assertThat(all).contains(part)
        }
    }

    @Test
    fun `title and tag columns only carry their own fields`() {
        val row = item(why = "Kira", note = "zam", topic = "Ev", subtopic = "Fatura")
        assertThat(ItemSearchText.title(row)).isEqualTo("kira")
        assertThat(ItemSearchText.tags(row)).isEqualTo("ev fatura")
        // The ranking tiers depend on these staying separate: a hit in the
        // title is the item you meant, a hit in the body may be a coincidence.
        assertThat(ItemSearchText.title(row)).doesNotContain("zam")
    }

    @Test
    fun `indexing a row fills all three columns and leaves the text alone`() {
        val indexed = ItemSearchText.indexed(item(why = "ÇALIŞMA", note = "İzmir"))
        assertThat(indexed.searchTitle).isEqualTo("calisma")
        assertThat(indexed.searchText).contains("izmir")
        assertThat(indexed.why).isEqualTo("ÇALIŞMA")
        assertThat(indexed.note).isEqualTo("İzmir")
    }

    @Test
    fun `a blank field does not leave an empty line in the search column`() {
        val indexed = ItemSearchText.indexed(item(why = "tek", note = "", summary = null))
        assertThat(indexed.searchText).isEqualTo("tek")
    }
}
