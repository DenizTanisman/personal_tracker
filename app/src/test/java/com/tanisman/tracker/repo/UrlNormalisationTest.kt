package com.tanisman.tracker.repo

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.repo.LinkRepository
import org.junit.Test

/**
 * ÜR-11 — the same page, shared twice, two different ways.
 *
 * Share sheets rewrite links: Instagram adds `igshid`, a campaign adds `utm_*`,
 * one app sends `https://www.` and another sends `http://`. Comparing the
 * strings would miss every one of those, and a duplicate warning that misses
 * duplicates is worse than none — it teaches you to ignore it.
 *
 * What is *not* dropped matters as much: a query string can be the page.
 */
class UrlNormalisationTest {

    private fun normalise(url: String?) = LinkRepository.normaliseUrl(url)

    @Test
    fun `scheme and www do not make two pages`() {
        val canonical = normalise("https://www.example.org/yazi")

        assertThat(normalise("http://example.org/yazi")).isEqualTo(canonical)
        assertThat(normalise("https://example.org/yazi")).isEqualTo(canonical)
        assertThat(normalise("HTTPS://WWW.EXAMPLE.ORG/yazi")).isEqualTo(canonical)
    }

    @Test
    fun `a trailing slash and a fragment are not part of the page`() {
        val canonical = normalise("https://example.org/yazi")

        assertThat(normalise("https://example.org/yazi/")).isEqualTo(canonical)
        assertThat(normalise("https://example.org/yazi#bolum-2")).isEqualTo(canonical)
    }

    @Test
    fun `tracking parameters are dropped`() {
        val canonical = normalise("https://example.org/yazi")

        assertThat(normalise("https://example.org/yazi?utm_source=twitter&utm_medium=social"))
            .isEqualTo(canonical)
        assertThat(normalise("https://example.org/yazi?fbclid=abc")).isEqualTo(canonical)
        assertThat(normalise("https://instagram.com/p/xyz?igshid=1")).isEqualTo(normalise("https://instagram.com/p/xyz"))
    }

    @Test
    fun `a query that is the page is kept`() {
        // youtube.com/watch?v=… is the video. Dropping the query would make
        // every video on the site the same link.
        assertThat(normalise("https://www.youtube.com/watch?v=abc123"))
            .isNotEqualTo(normalise("https://www.youtube.com/watch?v=zzz999"))
    }

    @Test
    fun `parameter order does not make two pages`() {
        assertThat(normalise("https://example.org/a?x=1&y=2"))
            .isEqualTo(normalise("https://example.org/a?y=2&x=1"))
    }

    @Test
    fun `nothing in, nothing out`() {
        assertThat(normalise(null)).isNull()
        assertThat(normalise("")).isNull()
        assertThat(normalise("   ")).isNull()
    }

    @Test
    fun `an unknown relation reads as the plainest one`() {
        // A log written by a newer build may carry a relation this one does not
        // know. Refusing to fold it would lose the link; the safest reading is
        // the weakest claim.
        assertThat(LinkRepository.Relation.from("something-new"))
            .isEqualTo(LinkRepository.Relation.RELATED)
        assertThat(LinkRepository.Relation.from(null)).isEqualTo(LinkRepository.Relation.RELATED)
        assertThat(LinkRepository.Relation.from("contradicts"))
            .isEqualTo(LinkRepository.Relation.CONTRADICTS)
    }
}
