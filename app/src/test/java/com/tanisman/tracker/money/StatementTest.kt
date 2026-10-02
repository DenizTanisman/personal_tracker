package com.tanisman.tracker.money

import com.tanisman.tracker.data.repo.LedgerCandidate
import com.tanisman.tracker.data.repo.StatementLine
import com.tanisman.tracker.data.repo.guessCategory
import com.tanisman.tracker.data.repo.merchantKey
import com.tanisman.tracker.data.repo.merchantName
import com.tanisman.tracker.data.repo.parseSignedMinor
import com.tanisman.tracker.data.repo.parseStatement
import com.tanisman.tracker.data.repo.reconcile
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** D-090 — a bank statement, read and set against the ledger. */
class StatementTest {

    private fun d(s: String) = LocalDate.parse(s)

    @Test
    fun `amounts in either notation, signed however the bank signs them`() {
        assertEquals(-123_456L, parseSignedMinor("-1.234,56"))
        assertEquals(123_456L, parseSignedMinor("1,234.56"))
        assertEquals(-25_000L, parseSignedMinor("(250,00)"))
        assertEquals(50_000L, parseSignedMinor("+500 TL"))
        assertEquals(-14_999L, parseSignedMinor("149,99-"))
        assertEquals(120_000L, parseSignedMinor("1.200"))
        assertEquals(5L, parseSignedMinor("0,05"))
        assertNull(parseSignedMinor("abc"))
    }

    @Test
    fun `a Turkish bank's semicolon file with a signed amount and a balance`() {
        val csv = """
            Tarih;Açıklama;Tutar;Bakiye
            20.09.2026;POS HARCAMA MIGROS 4521 ISTANBUL TR;-245,90;19.754,10
            21.09.2026;"MAAŞ; EYLÜL";32.000,00;51.754,10
        """.trimIndent()
        val s = parseStatement(csv)
        assertEquals(2, s.lines.size)
        assertEquals(-24_590L, s.lines[0].amount)
        assertEquals("MAAŞ; EYLÜL", s.lines[1].description)
        assertEquals(5_175_410L, s.closingBalance)
        assertEquals(d("2026-09-20"), s.from)
    }

    @Test
    fun `separate debit and credit columns, newest first`() {
        val csv = """
            İşlem Tarihi,Valör Tarihi,Açıklama,Borç,Alacak,Bakiye
            2026-09-21,2026-09-22,Kira,"12,000.00",,"8,000.00"
            2026-09-19,2026-09-19,Harçlık,,"2,000.00","20,000.00"
        """.trimIndent()
        val s = parseStatement(csv)
        assertEquals(listOf(200_000L, -1_200_000L), s.lines.map { it.amount })
        assertEquals(d("2026-09-21"), s.lines.last().date)
        assertEquals(800_000L, s.closingBalance)
    }

    @Test
    fun `unreadable rows are reported, not guessed`() {
        val s = parseStatement("Tarih;Açıklama;Tutar\n20.09.2026;Market;-10,00\nbozuk satır;;\n")
        assertEquals(1, s.lines.size)
        assertEquals(1, s.skipped.size)
    }

    @Test
    fun `a merchant is its name, without the bank's words`() {
        assertEquals("migros", merchantKey("POS HARCAMA MIGROS 4521 ISTANBUL TR"))
        assertEquals("Netflix", merchantName("NETFLIX.COM 866-579-7172"))
        assertEquals("Market", guessCategory("POS HARCAMA MIGROS 4521"))
        assertEquals("Abonelik", guessCategory("SPOTIFY P1234"))
        assertNull(guessCategory("ACME LTD"))
    }

    @Test
    fun `lines pair with the nearest journal of the same amount`() {
        val lines = listOf(
            StatementLine(d("2026-09-20"), "MIGROS", -24_590),
            StatementLine(d("2026-09-21"), "NETFLIX", -14_999),
            StatementLine(d("2026-09-21"), "GETIR", -18_250),
        )
        val candidates = listOf(
            LedgerCandidate("m", d("2026-09-18"), -24_590, posted = true, label = "Market"),
            LedgerCandidate("n", d("2026-09-24"), -14_999, posted = false, label = "Netflix"),
            LedgerCandidate("far", d("2026-09-01"), -18_250, posted = true, label = "Getir, eski"),
            LedgerCandidate("cash", d("2026-09-20"), -8_500, posted = true, label = "Simit"),
        )
        val plan = reconcile(lines, candidates)
        assertEquals(listOf("m"), plan.matched.map { it.candidate.journalId })
        assertEquals(listOf("n"), plan.paid.map { it.candidate.journalId })
        assertEquals(listOf("GETIR"), plan.missing.map { it.description })
        assertEquals(listOf("cash"), plan.notOnStatement.map { it.journalId })
    }

    @Test
    fun `one journal pairs with one line`() {
        val lines = listOf(
            StatementLine(d("2026-09-20"), "A", -1_000),
            StatementLine(d("2026-09-20"), "B", -1_000),
        )
        val plan = reconcile(lines, listOf(LedgerCandidate("x", d("2026-09-20"), -1_000, true, "x")))
        assertEquals(1, plan.matched.size)
        assertEquals(1, plan.missing.size)
    }
}
