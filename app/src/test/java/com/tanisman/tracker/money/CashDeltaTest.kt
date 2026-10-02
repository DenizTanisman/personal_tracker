package com.tanisman.tracker.money

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.db.entity.EntryEntity
import com.tanisman.tracker.data.repo.cashDeltaOf
import com.tanisman.tracker.ui.common.Money
import org.junit.Test

/**
 * The direction of a journal.
 *
 * This exists because the obvious implementation - the sign of the sum of a
 * journal's entries - is always zero. Double entry guarantees it. That bug made
 * D6 report no commitments and every ledger row display 0,00, and it survived
 * until a second implementation needed the same figure.
 */
class CashDeltaTest {

    private val kinds = mapOf(
        "cash" to "asset",
        "expense" to "expense",
        "revenue" to "revenue",
        "savings" to "asset",
    )

    private fun entry(account: String, amount: Long) = EntryEntity(
        id = account + amount,
        journalId = "j1",
        accountId = account,
        date = "2026-09-10",
        amountSigned = amount,
        category = "test",
        subtype = null,
        note = null,
        raidId = null,
        reversedBy = null,
    )

    @Test
    fun `an outflow is negative even though the journal sums to zero`() {
        val journal = listOf(entry("cash", -50_000), entry("expense", 50_000))
        assertThat(journal.sumOf { it.amountSigned }).isEqualTo(0)
        assertThat(cashDeltaOf(journal, kinds)).isEqualTo(-50_000)
    }

    @Test
    fun `an inflow is positive`() {
        val journal = listOf(entry("cash", 400_000), entry("revenue", -400_000))
        assertThat(cashDeltaOf(journal, kinds)).isEqualTo(400_000)
    }

    @Test
    fun `a split across several expense accounts still reads as one outflow`() {
        val journal = listOf(
            entry("cash", -90_000),
            entry("expense", 60_000),
            entry("revenue", 30_000),
        )
        assertThat(cashDeltaOf(journal, kinds)).isEqualTo(-90_000)
    }

    @Test
    fun `a transfer between two asset accounts nets to zero and falls back`() {
        // Moving money between two accounts the user owns changes no headroom,
        // so the fallback has to produce something rather than crashing - the
        // negative leg names which account it left.
        val journal = listOf(entry("cash", -25_000), entry("savings", 25_000))
        assertThat(cashDeltaOf(journal, kinds)).isEqualTo(-25_000)
    }

    @Test
    fun `a journal whose accounts are unknown still yields a direction`() {
        // Accounts are created by their own event. A journal folded before that
        // event arrived would otherwise vanish from the ledger entirely.
        val journal = listOf(entry("mystery", -10_000), entry("other", 10_000))
        assertThat(cashDeltaOf(journal, emptyMap())).isEqualTo(-10_000)
    }

    @Test
    fun `an empty journal is zero rather than an exception`() {
        assertThat(cashDeltaOf(emptyList(), kinds)).isEqualTo(0)
    }
}

/**
 * Money formatting is the single place kurus becomes text, so a figure can
 * never be shown at the wrong scale by accident.
 */
class MoneyFormatTest {

    @Test
    fun `kurus render as lira with two decimals`() {
        assertThat(Money.format(123_456)).isEqualTo("1.234,56 \u20BA")
        assertThat(Money.format(100)).isEqualTo("1,00 \u20BA")
        assertThat(Money.format(5)).isEqualTo("0,05 \u20BA")
    }

    @Test
    fun `thousands are grouped from the right`() {
        assertThat(Money.format(1_234_567_800)).isEqualTo("12.345.678,00 \u20BA")
    }

    @Test
    fun `a negative amount uses a minus sign not a hyphen`() {
        assertThat(Money.format(-50_000)).startsWith("\u2212")
    }

    @Test
    fun `an explicit plus is only added when asked for`() {
        assertThat(Money.format(50_000)).doesNotContain("+")
        assertThat(Money.format(50_000, withSign = true)).startsWith("+")
    }

    @Test
    fun `zero has no sign`() {
        assertThat(Money.format(0)).isEqualTo("0,00 \u20BA")
    }

    @Test
    fun `a comma means Turkish notation`() {
        assertThat(Money.parse("1234,56")).isEqualTo(123_456)
        assertThat(Money.parse("1.234,56")).isEqualTo(123_456)
        assertThat(Money.parse("1.234.567,89")).isEqualTo(123_456_789)
    }

    @Test
    fun `a lone dot before one or two digits is a decimal point`() {
        // The same person on an English keyboard types this and means the same
        // amount. Reading it as thousands would be a hundredfold error on the
        // figure they are about to commit.
        assertThat(Money.parse("1234.56")).isEqualTo(123_456)
        assertThat(Money.parse("1234.5")).isEqualTo(123_450)
    }

    @Test
    fun `a dot before three digits is a thousands separator`() {
        assertThat(Money.parse("1.234")).isEqualTo(123_400)
        assertThat(Money.parse("1.234.567")).isEqualTo(123_456_700)
    }

    @Test
    fun `whitespace and the currency sign are ignored`() {
        assertThat(Money.parse(" 250 \u20BA ")).isEqualTo(25_000)
    }

    @Test
    fun `input rounds rather than truncating`() {
        // 10.005 lira is 1000.5 kurus; truncating would quietly lose half a kurus
        // on every entry, which over a year is a visible drift.
        assertThat(Money.parse("10,005")).isEqualTo(1_001)
    }

    @Test
    fun `nonsense input parses to nothing`() {
        assertThat(Money.parse("")).isNull()
        assertThat(Money.parse("abc")).isNull()
        assertThat(Money.parse("--")).isNull()
    }

    @Test
    fun `a formatted figure survives a round trip`() {
        listOf(0L, 1L, 999L, 123_456L, 100_000_000L).forEach { minor ->
            assertThat(Money.parse(Money.format(minor).removePrefix("\u2212"))).isEqualTo(minor)
        }
    }

    @Test
    fun `the compact form is for widgets only`() {
        assertThat(Money.compact(123_456_700)).isEqualTo("1.2M \u20BA")
        assertThat(Money.compact(1_250_000)).isEqualTo("12.5k \u20BA")
        assertThat(Money.compact(25_000)).isEqualTo("250 \u20BA")
    }
}
