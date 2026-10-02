package com.tanisman.tracker.money

import com.tanisman.tracker.data.db.entity.EntryEntity
import com.tanisman.tracker.data.repo.SplitPart
import com.tanisman.tracker.data.repo.partsOf
import com.tanisman.tracker.data.repo.rescaleLines
import com.tanisman.tracker.data.repo.splitLines
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * D-086 — one payment filed under more than one category.
 *
 * Each part is a funding line and a counter line of its own, because the
 * funding lines are what the month's report sums by category.
 */
class SplitLinesTest {

    @Test
    fun `each part is a pair of lines under its own category`() {
        val lines = splitLines("cash", "expense", listOf(SplitPart("Market", 30_000), SplitPart("Temizlik", 20_000)), income = false, note = null)
        assertEquals(listOf("cash", "expense", "cash", "expense"), lines.map { it.accountId })
        assertEquals(listOf(-30_000L, 30_000L, -20_000L, 20_000L), lines.map { it.amountSigned })
        assertEquals(listOf("Market", "Market", "Temizlik", "Temizlik"), lines.map { it.category })
        assertEquals(0L, lines.sumOf { it.amountSigned })
    }

    @Test
    fun `parts under the same category are one pair`() {
        val lines = splitLines("cash", "expense", listOf(SplitPart("Market", 100), SplitPart("Market ", 50)), income = false, note = null)
        assertEquals(listOf(-150L, 150L), lines.map { it.amountSigned })
    }

    @Test
    fun `income runs the other way`() {
        val lines = splitLines("cash", "revenue", listOf(SplitPart("Maaş", 900), SplitPart("Prim", 100)), income = true, note = null)
        assertEquals(listOf(900L, -900L, 100L, -100L), lines.map { it.amountSigned })
    }

    @Test
    fun `the parts come back from the entries, and survive a rescale`() {
        val lines = splitLines("cash", "expense", listOf(SplitPart("Market", 30_000), SplitPart("Temizlik", 20_000)), income = false, note = null)
        val entries = lines.mapIndexed { i, l ->
            EntryEntity("e$i", "j", l.accountId, "2026-09-22", l.amountSigned, l.category, null, null, null, null)
        }
        assertEquals(listOf(SplitPart("Market", 30_000), SplitPart("Temizlik", 20_000)), partsOf(entries))

        val half = rescaleLines(entries, 25_000)!!.mapIndexed { i, l ->
            EntryEntity("h$i", "j", l.accountId, "2026-09-22", l.amountSigned, l.category, null, null, null, null)
        }
        assertEquals(listOf(SplitPart("Market", 15_000), SplitPart("Temizlik", 10_000)), partsOf(half))
    }
}
