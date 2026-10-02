package com.tanisman.tracker.widget.hub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule that makes removing an app from the row a temporary thing
 * (contract §6.2).
 *
 * The alternative — a permanent hidden list — needs an unhide action, and an
 * unhide action needs the user to remember a list they curated once and would
 * have to curate again the next time their habits changed. Expiry is what makes
 * the row stay honest without anyone maintaining it.
 */
class AppRankingTest {

    private val ranked = listOf("a", "b", "c", "d", "e", "f", "g")

    @Test
    fun `with nothing hidden the row is the top five`() {
        val result = AppRanking.apply(ranked, emptySet())
        assertEquals(listOf("a", "b", "c", "d", "e"), result.visible)
        assertTrue(result.hidden.isEmpty())
    }

    @Test
    fun `removing one promotes the sixth`() {
        val result = AppRanking.apply(ranked, setOf("c"))
        assertEquals(listOf("a", "b", "d", "e", "f"), result.visible)
        assertEquals(setOf("c"), result.hidden)
    }

    @Test
    fun `the removal lapses once the app falls out of the top five`() {
        // "c" was removed while it was third. It has since dropped to seventh
        // on its own, so the removal has done its job and stops applying — no
        // unhide action, nothing for the user to remember.
        val later = listOf("a", "b", "d", "e", "f", "g", "c")
        val result = AppRanking.apply(later, setOf("c"))
        assertEquals(listOf("a", "b", "d", "e", "f"), result.visible)
        assertTrue("the removal should have lapsed", result.hidden.isEmpty())
    }

    @Test
    fun `a removal stays while the app is still in the top five`() {
        val stillHigh = listOf("a", "c", "b", "d", "e", "f")
        val result = AppRanking.apply(stillHigh, setOf("c"))
        assertEquals(setOf("c"), result.hidden)
        assertEquals(listOf("a", "b", "d", "e", "f"), result.visible)
    }

    @Test
    fun `a removal for an app that is no longer ranked at all lapses`() {
        // Uninstalled, or simply not opened this week. Keeping it would leave
        // the config growing a name that means nothing.
        val result = AppRanking.apply(ranked, setOf("zzz"))
        assertTrue(result.hidden.isEmpty())
    }

    @Test
    fun `removing everything visible still fills the row from below`() {
        val result = AppRanking.apply(ranked, setOf("a", "b", "c", "d", "e"))
        assertEquals(listOf("f", "g"), result.visible)
        assertEquals(setOf("a", "b", "c", "d", "e"), result.hidden)
    }

    @Test
    fun `a short list is shown whole`() {
        val result = AppRanking.apply(listOf("a", "b"), emptySet())
        assertEquals(listOf("a", "b"), result.visible)
    }

    @Test
    fun `the row never shows more than five`() {
        for (size in 0..20) {
            val list = (1..size).map { "p$it" }
            assertTrue(AppRanking.apply(list, emptySet()).visible.size <= AppRanking.SLOTS)
        }
    }
}
