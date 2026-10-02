package com.tanisman.tracker.capture

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * C1 - what a share sheet actually hands over.
 *
 * Every case here is a real payload shape from a real app. The bracket case is
 * the one that failed on a device: a Turkish Wikipedia article whose title ends
 * in a disambiguation bracket, cut short into a 404.
 */
class SharedTextTest {

    @Test
    fun `youtube sends a title then the short link`() {
        val p = SharedText.parse("Rust in 100 Seconds\nhttps://youtu.be/5C_HPTJg5ek")
        assertThat(p.url).isEqualTo("https://youtu.be/5C_HPTJg5ek")
        assertThat(p.why).isEqualTo("Rust in 100 Seconds")
    }

    @Test
    fun `chrome sends a bare url`() {
        val p = SharedText.parse("https://example.org/article")
        assertThat(p.url).isEqualTo("https://example.org/article")
        assertThat(p.why).isEmpty()
    }

    @Test
    fun `a subject is folded into the reason`() {
        val p = SharedText.parse("https://example.org/a", subject = "Bir baslik")
        assertThat(p.why).isEqualTo("Bir baslik")
    }

    @Test
    fun `a repeated subject is not doubled`() {
        val p = SharedText.parse("Ayni metin\nhttps://example.org/a", subject = "Ayni metin")
        assertThat(p.why).isEqualTo("Ayni metin")
    }

    /** The device failure: the closing bracket belongs to the address. */
    @Test
    fun `a balanced bracket is part of the url`() {
        val p = SharedText.parse("https://tr.wikipedia.org/wiki/Rust_(programlama_dili)")
        assertThat(p.url).isEqualTo("https://tr.wikipedia.org/wiki/Rust_(programlama_dili)")
    }

    @Test
    fun `an unbalanced bracket is sentence punctuation`() {
        val p = SharedText.parse("su adrese bak (https://example.org/a)")
        assertThat(p.url).isEqualTo("https://example.org/a")
    }

    @Test
    fun `a trailing full stop is not part of the url`() {
        assertThat(SharedText.parse("Bak buna https://example.org/a.").url)
            .isEqualTo("https://example.org/a")
    }

    @Test
    fun `several trailing marks are all removed`() {
        assertThat(SharedText.parse("Sahi mi https://example.org/a?!").url)
            .isEqualTo("https://example.org/a")
    }

    @Test
    fun `a query string survives`() {
        val url = "https://example.org/s?q=rust&lang=tr"
        assertThat(SharedText.parse(url).url).isEqualTo(url)
    }

    @Test
    fun `a fragment survives`() {
        val url = "https://example.org/a#bolum-2"
        assertThat(SharedText.parse(url).url).isEqualTo(url)
    }

    @Test
    fun `nested brackets stay balanced`() {
        val url = "https://example.org/a_(b_(c))"
        assertThat(SharedText.parse(url).url).isEqualTo(url)
    }

    @Test
    fun `text with no url is all reason`() {
        val p = SharedText.parse("sadece bir not")
        assertThat(p.url).isNull()
        assertThat(p.why).isEqualTo("sadece bir not")
    }

    @Test
    fun `the first url wins when there are several`() {
        val p = SharedText.parse("https://example.org/a ve https://example.org/b")
        assertThat(p.url).isEqualTo("https://example.org/a")
        assertThat(p.why).contains("https://example.org/b")
    }

    @Test
    fun `an over-long reason is capped`() {
        val p = SharedText.parse("x".repeat(900) + " https://example.org/a")
        assertThat(p.why.length).isAtMost(500)
    }

    @Test
    fun `empty input yields nothing`() {
        val p = SharedText.parse("")
        assertThat(p.url).isNull()
        assertThat(p.why).isEmpty()
    }
}
