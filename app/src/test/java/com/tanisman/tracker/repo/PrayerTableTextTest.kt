package com.tanisman.tracker.repo

import com.tanisman.tracker.data.repo.PrayerTableText
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pasting a published timetable, in the shapes it actually gets pasted in. */
class PrayerTableTextTest {

    @Test
    fun `a Diyanet line with a Turkish date and dotted times`() {
        val parsed = PrayerTableText.parse("12.09.2026 05:07 06:41 13:00 16:34 19:19 20:47")
        assertEquals(0, parsed.skipped)
        val row = parsed.rows.single()
        assertEquals(LocalDate.of(2026, 9, 12), row.date)
        assertEquals("05:07", row.fajr)
        assertEquals("06:41", row.sunrise)
        assertEquals("13:00", row.dhuhr)
        assertEquals("16:34", row.asr)
        assertEquals("19:19", row.maghrib)
        assertEquals("20:47", row.isha)
    }

    @Test
    fun `the date's own digits are not read as times`() {
        // "12.09.2026" holds 12:09 and 20:26 if you let it, which would shunt
        // every column one to the right and put dawn at noon.
        val parsed = PrayerTableText.parse("12.09.2026 05.07 06.41 13.00 16.34 19.19 20.47")
        assertEquals("05:07", parsed.rows.single().fajr)
    }

    @Test
    fun `weekday names and Hijri columns are ignored`() {
        val text = "12 Eylül 2026 Cumartesi | 20 Rebiülevvel | 05:07 06:41 13:00 16:34 19:19 20:47"
        val row = PrayerTableText.parse(text).rows.single()
        assertEquals(LocalDate.of(2026, 9, 12), row.date)
        assertEquals("05:07", row.fajr)
    }

    @Test
    fun `an ISO date works too`() {
        val row = PrayerTableText.parse("2026-09-12,05:07,06:41,13:00,16:34,19:19,20:47")
            .rows.single()
        assertEquals(LocalDate.of(2026, 9, 12), row.date)
    }

    @Test
    fun `a month printed without the year takes the one it is given`() {
        val row = PrayerTableText.parse("12.09 05:07 06:41 13:00 16:34 19:19 20:47", 2027)
            .rows.single()
        assertEquals(LocalDate.of(2027, 9, 12), row.date)
    }

    @Test
    fun `a line that is not six times is skipped and counted`() {
        val parsed = PrayerTableText.parse(
            """
            Eylül 2026 İmsak Güneş Öğle İkindi Akşam Yatsı
            12.09.2026 05:07 06:41 13:00 16:34 19:19 20:47
            13.09.2026 05:08 06:42 13:00
            """.trimIndent(),
        )
        assertEquals(1, parsed.rows.size)
        assertEquals(2, parsed.skipped)
    }

    @Test
    fun `a day pasted twice keeps the later line`() {
        val parsed = PrayerTableText.parse(
            """
            12.09.2026 05:07 06:41 13:00 16:34 19:19 20:47
            12.09.2026 05:09 06:43 13:02 16:36 19:21 20:49
            """.trimIndent(),
        )
        assertEquals(1, parsed.rows.size)
        assertEquals("05:09", parsed.rows.single().fajr)
    }

    @Test
    fun `a whole month comes back in date order`() {
        val text = (1..30).joinToString("\n") { day ->
            "%02d.09.2026 05:07 06:41 13:00 16:34 19:19 20:47".format(day)
        }
        val parsed = PrayerTableText.parse(text)
        assertEquals(30, parsed.rows.size)
        assertEquals(LocalDate.of(2026, 9, 1), parsed.rows.first().date)
        assertEquals(LocalDate.of(2026, 9, 30), parsed.rows.last().date)
    }
}
