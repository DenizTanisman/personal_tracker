package com.tanisman.tracker.money

import com.tanisman.tracker.data.db.entity.EntryEntity
import com.tanisman.tracker.data.repo.rescaleLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * D-083 — a plan's lines scaled to a new amount.
 *
 * The journal has to balance afterwards and a split has to keep its shape; a
 * rounding kuruş that goes missing is a journal the core refuses to write.
 */
class RescaleLinesTest {

    private fun entry(id: String, account: String, amount: Long, category: String = "Kira") =
        EntryEntity(id, "j", account, "2026-10-01", amount, category, null, null, null, null)

    @Test
    fun `a two-line payment takes the new amount on both sides`() {
        val lines = rescaleLines(listOf(entry("a", "cash", -1_200_000), entry("b", "expense", 1_200_000)), 1_350_000)!!
        assertEquals(listOf(-1_350_000L, 1_350_000L), lines.map { it.amountSigned })
        assertEquals(listOf("cash", "expense"), lines.map { it.accountId })
    }

    @Test
    fun `a split keeps its proportions and still balances`() {
        val split = listOf(
            entry("a", "cash", -30_000, "Market"),
            entry("b", "cash", -10_000, "Ev"),
            entry("c", "expense", 30_000, "Market"),
            entry("d", "expense", 10_000, "Ev"),
        )
        val lines = rescaleLines(split, 60_000)!!
        assertEquals(listOf(-45_000L, -15_000L, 45_000L, 15_000L), lines.map { it.amountSigned })
        assertEquals(0L, lines.sumOf { it.amountSigned })
        assertEquals(listOf("Market", "Ev", "Market", "Ev"), lines.map { it.category })
    }

    @Test
    fun `the rounding remainder goes to the last line of each side`() {
        val split = listOf(
            entry("a", "cash", -1, "A"),
            entry("b", "cash", -1, "B"),
            entry("c", "cash", -1, "C"),
            entry("d", "expense", 3, "A"),
        )
        val lines = rescaleLines(split, 100)!!
        assertEquals(listOf(-33L, -33L, -34L, 100L), lines.map { it.amountSigned })
    }

    @Test
    fun `a line that rounds to nothing is dropped, not written as zero`() {
        val split = listOf(
            entry("a", "cash", -99_990, "A"),
            entry("b", "cash", -10, "B"),
            entry("c", "expense", 99_990, "A"),
            entry("d", "expense", 10, "B"),
        )
        val lines = rescaleLines(split, 50)!!
        assertEquals(0L, lines.sumOf { it.amountSigned })
        assertEquals(true, lines.none { it.amountSigned == 0L })
    }

    @Test
    fun `nothing to scale answers null`() {
        assertNull(rescaleLines(emptyList(), 100))
        assertNull(rescaleLines(listOf(entry("a", "cash", -100), entry("b", "expense", 100)), 0))
    }
}
