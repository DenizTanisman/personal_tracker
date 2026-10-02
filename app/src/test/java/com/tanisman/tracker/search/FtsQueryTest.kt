package com.tanisman.tracker.search

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.search.FtsQuery
import com.tanisman.tracker.data.search.SearchQueryParser
import org.junit.Test

/**
 * ÜR-04 — what a search box is allowed to contain.
 *
 * FTS5 reads its match expression as a small language: quotes, `*`, `AND`, `-`
 * and `:` all mean something. A search box contains none of that on purpose —
 * it contains whatever someone typed, including an apostrophe in a Turkish
 * possessive and a hyphen in a file name. Every term is therefore quoted into a
 * literal, and the test is here because the failure mode is a syntax error
 * thrown at someone who typed an ordinary sentence.
 */
class FtsQueryTest {

    @Test
    fun `a single word becomes a quoted literal`() {
        assertThat(FtsQuery.of("çalışma").expression).isEqualTo("\"calisma\"")
    }

    @Test
    fun `words are required together, not alternatives`() {
        // Both words have to appear. Either-or would widen a query the user
        // typed in order to narrow.
        assertThat(FtsQuery.of("kira zammı").expression).isEqualTo("\"kira\" AND \"zammi\"")
    }

    @Test
    fun `quotes in the query cannot end the literal`() {
        assertThat(FtsQuery.of("\"kira\"").expression).isEqualTo("\"\"\"kira\"\"\"")
    }

    @Test
    fun `fts operators are matched as text`() {
        for (query in listOf("kira-sozlesmesi", "a*b*c", "NEAR", "ali:veli")) {
            val built = FtsQuery.of(query).expression
            assertThat(built).isNotNull()
            assertThat(built!!).startsWith("\"")
            assertThat(built).endsWith("\"")
        }
    }

    @Test
    fun `a query of nothing but short words falls back to a scan`() {
        // Null is the signal to scan with LIKE instead: two letters have no
        // trigram to look up, and returning nothing would make the search box
        // look broken while a word is being typed.
        for (query in listOf("a", "ev", "", "   ")) {
            assertThat(FtsQuery.of(query).expression).isNull()
        }
    }

    @Test
    fun `a short word beside a long one is checked after the index, not dropped`() {
        // "ev sahibi": the index answers "sahibi", and "ev" is handed back to
        // be checked against the rows it returned. Dropping it would answer a
        // different question than the one asked.
        val match = FtsQuery.of("ev sahibi")

        assertThat(match.expression).isEqualTo("\"sahibi\"")
        assertThat(match.contains).containsExactly("ev")
    }

    @Test
    fun `an exclusion becomes a NOT`() {
        val query = SearchQueryParser.parse("kira -zammi")

        assertThat(FtsQuery.of(query).expression).isEqualTo("\"kira\" NOT \"zammi\"")
    }

    @Test
    fun `a phrase keeps its spaces`() {
        assertThat(FtsQuery.phrase("Ev Sahibi")).isEqualTo("\"ev sahibi\"")
        assertThat(FtsQuery.phrase("ev")).isNull()
    }

    @Test
    fun `line breaks and tabs are word separators`() {
        assertThat(FtsQuery.of("kira\nzam").expression).isEqualTo("\"kira\" AND \"zam\"")
    }
}
