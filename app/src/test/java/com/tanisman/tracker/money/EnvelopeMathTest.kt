package com.tanisman.tracker.money

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bill-allowance arithmetic, worked through the example that defined it
 * (D-073).
 *
 * The repository does the same sum against the ledger; this pins the rule
 * itself, which is the part that is easy to get subtly wrong — particularly the
 * release at the end, which is the whole reason the envelope exists rather than
 * three separate budgets.
 */
class EnvelopeMathTest {

    /** What [com.tanisman.tracker.data.repo.MoneyRepository.envelopeState] computes. */
    private fun reserved(monthly: Long, spentByMember: Map<String, Long>, members: List<String>): Long {
        val paid = spentByMember.filterValues { it > 0 }.keys
        val settled = members.isNotEmpty() && members.all { it in paid }
        val spent = spentByMember.values.sum()
        return if (settled) 0L else (monthly - spent).coerceAtLeast(0L)
    }

    private val members = listOf("su", "elektrik", "gaz")

    @Test
    fun `the month starts holding the whole allowance`() {
        assertEquals(150_000L, reserved(150_000L, emptyMap(), members))
    }

    @Test
    fun `each bill that arrives comes out of it`() {
        // 1500 − 400 = 1100
        assertEquals(110_000L, reserved(150_000L, mapOf("su" to 40_000L), members))
        // − 350 = 750
        assertEquals(
            75_000L,
            reserved(150_000L, mapOf("su" to 40_000L, "elektrik" to 35_000L), members),
        )
    }

    @Test
    fun `when the last one arrives the rest is released`() {
        // 400 + 350 + 200 = 950, so 550 is still held — and then is not, because
        // there is nothing left to pay it for. Holding it would hide money the
        // user actually has, which is the opposite of what the envelope is for.
        val spent = mapOf("su" to 40_000L, "elektrik" to 35_000L, "gaz" to 20_000L)
        assertEquals(95_000L, spent.values.sum())
        assertEquals(0L, reserved(150_000L, spent, members))
    }

    @Test
    fun `a month that overspends holds nothing rather than going negative`() {
        // The envelope is an allowance, not a limit: if the bills come to more
        // than it, the excess is simply spent. A negative reservation would add
        // money to the balance out of nowhere.
        val spent = mapOf("su" to 90_000L, "elektrik" to 80_000L)
        assertEquals(0L, reserved(150_000L, spent, members))
    }

    @Test
    fun `two paid and one still missing keeps holding`() {
        val spent = mapOf("su" to 10_000L, "gaz" to 10_000L)
        val paid = spent.keys
        assertFalse(members.all { it in paid })
        assertEquals(130_000L, reserved(150_000L, spent, members))
    }

    @Test
    fun `a bill of exactly the allowance settles nothing on its own`() {
        // Spending the whole 1500 on water leaves zero reserved by arithmetic,
        // but the month is not settled — electricity and gas have not arrived.
        // The two states differ, and only the second one releases.
        val spent = mapOf("su" to 150_000L)
        assertEquals(0L, reserved(150_000L, spent, members))
        assertTrue(members.any { it !in spent.keys })
    }
}
