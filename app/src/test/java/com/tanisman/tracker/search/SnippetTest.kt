package com.tanisman.tracker.search

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.search.SnippetBuilder
import org.junit.Test

/**
 * ÜR-06 — the line under a result, with the match marked.
 *
 * The whole point is that the snippet is cut from what the user wrote, not from
 * the folded copy the index matched. That only works because folding keeps
 * length, and these tests are what stops someone from "simplifying" the fold
 * into a normaliser that does not.
 */
class SnippetTest {

    @Test
    fun `the match is marked in the original spelling`() {
        val snippet = SnippetBuilder.of("Bu ay ÇALIŞMA planı çıkacak", listOf("calisma"))

        assertThat(snippet).isNotNull()
        assertThat(snippet!!.marked()).isEqualTo("Bu ay [ÇALIŞMA] planı çıkacak")
    }

    @Test
    fun `turkish letters do not shift the marked range`() {
        val snippet = SnippetBuilder.of("İzmir'de ığdır şubesi", listOf("igdir"))

        assertThat(snippet!!.marked()).isEqualTo("İzmir'de [ığdır] şubesi")
    }

    @Test
    fun `every occurrence is marked`() {
        val snippet = SnippetBuilder.of("kira ve yine kira", listOf("kira"))

        assertThat(snippet!!.highlights).hasSize(2)
        assertThat(snippet.marked()).isEqualTo("[kira] ve yine [kira]")
    }

    @Test
    fun `overlapping terms are one mark`() {
        // "kira" and "kiralık" both match the same run. Two overlapping spans
        // get painted twice and read as a different colour.
        val snippet = SnippetBuilder.of("kiralık daire", listOf("kira", "kiralik"))

        assertThat(snippet!!.highlights).hasSize(1)
        assertThat(snippet.marked()).isEqualTo("[kiralık] daire")
    }

    @Test
    fun `a long text is cut around the match`() {
        val text = "a".repeat(400) + " sözleşme " + "b".repeat(400)

        val snippet = SnippetBuilder.of(text, listOf("sozlesme"))!!

        assertThat(snippet.text.length).isAtMost(140)
        assertThat(snippet.text).contains("sözleşme")
        assertThat(snippet.startsMidText).isTrue()
        assertThat(snippet.endsMidText).isTrue()
    }

    @Test
    fun `a match at the start does not claim to be cut`() {
        val snippet = SnippetBuilder.of("sözleşme burada", listOf("sozlesme"))!!

        assertThat(snippet.startsMidText).isFalse()
        assertThat(snippet.endsMidText).isFalse()
    }

    @Test
    fun `no match means no snippet, so the caller can try another field`() {
        assertThat(SnippetBuilder.of("kira sözleşmesi", listOf("fatura"))).isNull()
        assertThat(SnippetBuilder.of("", listOf("kira"))).isNull()
        assertThat(SnippetBuilder.of("kira", emptyList())).isNull()
    }

    @Test
    fun `the window starts on a word, not inside one`() {
        val text = "birinci ikinci üçüncü dördüncü beşinci altıncı yedinci sekizinci " +
            "dokuzuncu onuncu sözleşme sonrası"

        val snippet = SnippetBuilder.of(text, listOf("sozlesme"))!!

        assertThat(snippet.text.first().isWhitespace()).isFalse()
        assertThat(text).contains(snippet.text)
    }
}
