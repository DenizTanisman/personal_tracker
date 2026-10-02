package com.tanisman.tracker.money

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the card owes, and what must not count towards it (D-075).
 *
 * The settlement charge the app writes has a card leg of its own — that is what
 * paying the card *will* do. Counting it while it is still scheduled makes the
 * balance zero, which deletes the charge, which makes the balance non-zero
 * again: the money screen loops and renders nothing at all. It is also wrong on
 * its own terms. A scheduled settlement is a forecast; what is owed is what has
 * been spent.
 */
class CardBalanceTest {

    private data class Leg(val amount: Long, val status: String)

    /** The sum `cardState` performs. */
    private fun outstanding(legs: List<Leg>): Long =
        -legs.filter { it.status == "posted" }.sumOf { it.amount }

    @Test
    fun `a purchase is owed`() {
        assertEquals(25_000L, outstanding(listOf(Leg(-25_000L, "posted"))))
    }

    @Test
    fun `the scheduled settlement does not cancel it`() {
        val legs = listOf(Leg(-25_000L, "posted"), Leg(25_000L, "scheduled"))
        assertEquals(25_000L, outstanding(legs))
    }

    @Test
    fun `paying the card clears it`() {
        val legs = listOf(Leg(-25_000L, "posted"), Leg(25_000L, "posted"))
        assertEquals(0L, outstanding(legs))
    }

    @Test
    fun `several purchases add up`() {
        val legs = listOf(
            Leg(-25_000L, "posted"),
            Leg(-10_000L, "posted"),
            Leg(-4_050L, "posted"),
            Leg(39_050L, "scheduled"),
        )
        assertEquals(39_050L, outstanding(legs))
    }

    @Test
    fun `a skipped charge counts for nothing either way`() {
        val legs = listOf(Leg(-25_000L, "posted"), Leg(25_000L, "skipped"))
        assertEquals(25_000L, outstanding(legs))
    }
}

/**
 * Which leg of a journal gives the row its sign.
 *
 * "Whichever side is negative" is right for a cash purchase and wrong for
 * everything funded another way — most visibly a reversal, whose expense leg is
 * the negative one, so undoing a card purchase read as a second purchase.
 */
class CardRowSignTest {

    private fun delta(legs: List<Pair<String, Long>>): Long {
        val asset = legs.filter { it.first == "asset" }.sumOf { it.second }
        if (asset != 0L) return asset
        val liability = legs.filter { it.first == "liability" }.sumOf { it.second }
        if (liability != 0L) return liability
        val negative = legs.filter { it.second < 0 }.sumOf { it.second }
        return if (negative != 0L) negative else legs.sumOf { it.second }
    }

    @org.junit.Test
    fun `a cash purchase reads as money out`() {
        assertEquals(-25_000L, delta(listOf("asset" to -25_000L, "expense" to 25_000L)))
    }

    @org.junit.Test
    fun `a card purchase reads as money out too`() {
        assertEquals(-25_000L, delta(listOf("liability" to -25_000L, "expense" to 25_000L)))
    }

    @org.junit.Test
    fun `reversing a card purchase reads as money back`() {
        assertEquals(25_000L, delta(listOf("liability" to 25_000L, "expense" to -25_000L)))
    }

    @org.junit.Test
    fun `income still reads as money in`() {
        assertEquals(25_000L, delta(listOf("asset" to 25_000L, "revenue" to -25_000L)))
    }
}
