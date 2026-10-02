package com.tanisman.tracker.search

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.search.SearchQueryParser
import java.time.LocalDate
import org.junit.Test

/**
 * ÜR-05 — the query language, which is also the language the assistant will
 * write in.
 *
 * Two rules are worth more than the rest: a filter never eats text it does not
 * understand, and a word that merely looks like a filter is searched for
 * literally. A search box that refuses what was typed is worse than one that
 * takes it at face value.
 */
class SearchQueryParserTest {

    private val today = LocalDate.of(2026, 9, 22)

    @Test
    fun `plain words stay plain words`() {
        val query = SearchQueryParser.parse("kira sözleşmesi", today)

        assertThat(query.terms).containsExactly("kira", "sözleşmesi").inOrder()
        assertThat(query.filters.isEmpty).isTrue()
    }

    @Test
    fun `a hash is a folder`() {
        assertThat(SearchQueryParser.parse("#ev kira", today).filters.topic).isEqualTo("ev")
    }

    @Test
    fun `turkish filter values reach the database in its own words`() {
        val query = SearchQueryParser.parse("öncelik:yüksek sonuç:iş tür:link", today)

        assertThat(query.filters.priority).isEqualTo("high")
        assertThat(query.filters.outcome).isEqualTo("task")
        assertThat(query.filters.kind).isEqualTo("link")
        assertThat(query.terms).isEmpty()
    }

    @Test
    fun `a filter written without turkish letters still works`() {
        val query = SearchQueryParser.parse("oncelik:dusuk sonuc:kaynak", today)

        assertThat(query.filters.priority).isEqualTo("low")
        assertThat(query.filters.outcome).isEqualTo("reference")
    }

    @Test
    fun `an unknown filter is searched for, not swallowed`() {
        // "saat:14" is not a filter. Dropping it would silently answer a
        // different question; treating it as text finds the note that says it.
        val query = SearchQueryParser.parse("saat:14 toplantı", today)

        assertThat(query.terms).containsExactly("saat:14", "toplantı")
        assertThat(query.filters.isEmpty).isTrue()
    }

    @Test
    fun `an unknown value leaves the filter alone`() {
        val query = SearchQueryParser.parse("öncelik:acil", today)

        assertThat(query.filters.priority).isNull()
        assertThat(query.terms).containsExactly("öncelik:acil")
    }

    @Test
    fun `a bare filter name is just a word`() {
        assertThat(SearchQueryParser.parse("kimden:", today).terms).containsExactly("kimden:")
    }

    @Test
    fun `quotes hold a phrase together`() {
        val query = SearchQueryParser.parse("\"ev sahibi\" zam", today)

        assertThat(query.phrases).containsExactly("ev sahibi")
        assertThat(query.terms).containsExactly("zam")
    }

    @Test
    fun `a minus excludes`() {
        val query = SearchQueryParser.parse("kira -zam", today)

        assertThat(query.terms).containsExactly("kira")
        assertThat(query.exclusions).containsExactly("zam")
    }

    @Test
    fun `an explicit date is a single day`() {
        val query = SearchQueryParser.parse("tarih:2026-09-01", today)

        assertThat(query.filters.after).isEqualTo(LocalDate.of(2026, 9, 1))
        assertThat(query.filters.before).isEqualTo(LocalDate.of(2026, 9, 1))
    }

    @Test
    fun `greater and less than set one bound each`() {
        val after = SearchQueryParser.parse("tarih:>2026-09-01", today).filters
        val before = SearchQueryParser.parse("tarih:<2026-09-01", today).filters

        assertThat(after.after).isEqualTo(LocalDate.of(2026, 9, 1))
        assertThat(after.before).isNull()
        assertThat(before.before).isEqualTo(LocalDate.of(2026, 9, 1))
        assertThat(before.after).isNull()
    }

    @Test
    fun `a month name is the whole month`() {
        val query = SearchQueryParser.parse("tarih:eylül", today)

        assertThat(query.filters.after).isEqualTo(LocalDate.of(2026, 9, 1))
        assertThat(query.filters.before).isEqualTo(LocalDate.of(2026, 9, 30))
    }

    @Test
    fun `a month still to come means last year`() {
        // Notes are in the past. In September, "aralık" is December of last
        // year, not a December that has not happened.
        val query = SearchQueryParser.parse("tarih:aralık", today)

        assertThat(query.filters.after).isEqualTo(LocalDate.of(2025, 12, 1))
    }

    @Test
    fun `yesterday and today are days`() {
        assertThat(SearchQueryParser.parse("tarih:bugün", today).filters.after).isEqualTo(today)
        assertThat(SearchQueryParser.parse("tarih:dün", today).filters.before)
            .isEqualTo(today.minusDays(1))
    }

    @Test
    fun `last N days counts back from today`() {
        assertThat(SearchQueryParser.parse("son:7g", today).filters.after)
            .isEqualTo(today.minusDays(7))
        assertThat(SearchQueryParser.parse("son:2hafta", today).filters.after)
            .isEqualTo(today.minusDays(14))
    }

    @Test
    fun `filters and text live together`() {
        val query = SearchQueryParser.parse("#ev kimden:Ömer \"kira artışı\" -eski son:30g", today)

        assertThat(query.filters.topic).isEqualTo("ev")
        assertThat(query.filters.from).isEqualTo("Ömer")
        assertThat(query.filters.after).isEqualTo(today.minusDays(30))
        assertThat(query.phrases).containsExactly("kira artışı")
        assertThat(query.exclusions).containsExactly("eski")
        assertThat(query.terms).isEmpty()
    }

    @Test
    fun `an empty query says so`() {
        assertThat(SearchQueryParser.parse("   ", today).isEmpty).isTrue()
        assertThat(SearchQueryParser.parse("#ev", today).isEmpty).isFalse()
    }
}
