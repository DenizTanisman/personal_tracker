package com.tanisman.tracker.money

import com.tanisman.tracker.data.repo.FixedItemText
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pasting a list of fixed items, in the shapes one actually gets written in. */
class FixedItemTextTest {

    @Test
    fun `an income with a day, a start and an end`() {
        val item = FixedItemText.parse("gelir | KYK | 4000 | 6 | 2026-10-06 | 2027-05-31")
            .items.single()
        assertTrue(item.income)
        assertEquals("KYK", item.name)
        assertEquals("KYK", item.category)
        assertEquals(400_000L, item.amount)
        assertNull(item.currency)
        assertEquals(FixedItemText.Period.MONTHLY_DAY, item.period)
        assertEquals(6, item.dayOfMonth)
        assertEquals(LocalDate.of(2026, 10, 6), item.start)
        assertEquals(LocalDate.of(2027, 5, 31), item.end)
    }

    @Test
    fun `a dot groups thousands and a comma is the decimal point`() {
        // "4.000" is four thousand lira. Read as an English decimal it is four,
        // which is the kind of mistake nobody notices until the forecast is
        // nonsense.
        assertEquals(400_000L, FixedItemText.parse("gider | X | 4.000 | 1").items.single().amount)
        assertEquals(123_450L, FixedItemText.parse("gider | X | 1.234,50 | 1").items.single().amount)
        assertEquals(17_000L, FixedItemText.parse("gider | X | 170 | 7").items.single().amount)
    }

    @Test
    fun `a price quoted in dollars keeps its currency`() {
        val item = FixedItemText.parse("gider | Claude | 120 USD | 24").items.single()
        assertEquals("USD", item.currency)
        assertEquals(12_000L, item.amount)
        assertEquals(24, item.dayOfMonth)
    }

    @Test
    fun `the dollar sign works as well as the word`() {
        assertEquals("USD", FixedItemText.parse("gider | Claude | 120$ | 24").items.single().currency)
        assertEquals("EUR", FixedItemText.parse("gider | X | 9 euro | 3").items.single().currency)
        // Lira is said explicitly by some people and means "no foreign currency".
        assertNull(FixedItemText.parse("gider | X | 250 TL | 20").items.single().currency)
    }

    @Test
    fun `the period column takes words as well as a day`() {
        fun periodOf(cell: String) = FixedItemText.parse("gider | X | 10 | $cell").items.single()
        assertEquals(FixedItemText.Period.DAILY, periodOf("günlük").period)
        assertEquals(FixedItemText.Period.WEEKLY, periodOf("haftalık").period)
        assertEquals(FixedItemText.Period.YEARLY, periodOf("yıllık").period)
        assertEquals(FixedItemText.Period.MONTHLY_END, periodOf("ay sonu").period)
        assertEquals(FixedItemText.Period.MONTHLY_DAY, periodOf("29").period)
        assertEquals(29, periodOf("29").dayOfMonth)
    }

    @Test
    fun `a seventh column groups the item under a category`() {
        // Rent, the phone bill and the building charge are three things that
        // all total into "Faturalar". Without this they would either be three
        // rows called Faturalar or three categories that never add up.
        val item = FixedItemText.parse("gider | kira | 14750 | 6 | | | Faturalar").items.single()
        assertEquals("kira", item.name)
        assertEquals("Faturalar", item.category)
    }

    @Test
    fun `with no seventh column the name is its own category`() {
        val item = FixedItemText.parse("gider | Duolingo | 170 | 7").items.single()
        assertEquals("Duolingo", item.name)
        assertEquals("Duolingo", item.category)
    }

    @Test
    fun `start and end are optional`() {
        val item = FixedItemText.parse("gider | Duolingo | 170 | 7").items.single()
        assertNull(item.start)
        assertNull(item.end)
    }

    @Test
    fun `a line that does not parse is kept so it can be shown`() {
        val parsed = FixedItemText.parse(
            """
            # bir yorum satırı
            gelir | KYK | 4000 | 6
            bunun hiçbir anlamı yok
            gider | X | abc | 5
            gider | Y | 100 | 47
            """.trimIndent(),
        )
        assertEquals(1, parsed.items.size)
        assertEquals(3, parsed.skipped.size)
        assertTrue(parsed.skipped.any { it.startsWith("gider | Y") })
    }

    @Test
    fun `an end before the start is refused rather than silently swapped`() {
        val parsed = FixedItemText.parse("gelir | X | 100 | 6 | 2027-05-31 | 2026-10-06")
        assertTrue(parsed.items.isEmpty())
        assertEquals(1, parsed.skipped.size)
    }

    @Test
    fun `a whole list comes back in the order it was written`() {
        val parsed = FixedItemText.parse(
            """
            gelir | KYK | 4000 | 6 | | 2027-05-31
            gelir | Hacı Mehmet | 12000 | 19 | 2026-10-19 | 2027-05-31
            gider | Proton VPN | 250 | 20 | | 2027-05-31
            """.trimIndent(),
        )
        assertEquals(0, parsed.skipped.size)
        assertEquals(listOf("KYK", "Hacı Mehmet", "Proton VPN"), parsed.items.map { it.name })
        assertEquals(listOf(true, true, false), parsed.items.map { it.income })
    }

    @Test
    fun `a budget line is not a transaction`() {
        // Same list, different kind. "What comes in, what goes out and what I
        // expect to spend" is one thing in the user's head and one paste; only
        // the first two schedule anything.
        val item = FixedItemText.parse("bütçe | Yemek | 350 | günlük").items.single()
        assertEquals(FixedItemText.Kind.BUDGET, item.kind)
        assertEquals("Yemek", item.category)
        assertEquals(35_000L, item.amount)
        assertEquals(FixedItemText.Period.DAILY, item.period)
    }

    @Test
    fun `a monthly budget is distinguishable from a daily one`() {
        val monthly = FixedItemText.parse("bütçe | Giyim | 1200 | ay sonu").items.single()
        assertEquals(FixedItemText.Kind.BUDGET, monthly.kind)
        assertEquals(FixedItemText.Period.MONTHLY_END, monthly.period)
    }

    @Test
    fun `the three kinds are told apart`() {
        val parsed = FixedItemText.parse(
            """
            gelir | KYK | 4000 | 6
            gider | Duolingo | 170 | 7
            bütçe | Su | 20 | günlük
            """.trimIndent(),
        )
        assertEquals(
            listOf(FixedItemText.Kind.INCOME, FixedItemText.Kind.EXPENSE, FixedItemText.Kind.BUDGET),
            parsed.items.map { it.kind },
        )
    }
}
