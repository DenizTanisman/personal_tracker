package com.tanisman.tracker.data.repo

import java.time.LocalDate

/**
 * Reading a published prayer timetable the way it is actually copied.
 *
 * Nobody types a month of prayer times into six fields a day. They copy the
 * table — from the Diyanet page, from a mosque's PDF, from a message — and
 * paste it, and what arrives is one line per day with a date and six times in
 * the order every such table prints them: imsak, güneş, öğle, ikindi, akşam,
 * yatsı.
 *
 * So the parser is deliberately forgiving about everything except that shape.
 * Separators, extra columns of Hijri dates and weekday names, `.` or `:`
 * between the hours and minutes — all of it is noise around six times and a
 * date. A line that does not hold six times is skipped and counted, so a paste
 * that half worked says so rather than looking like it worked.
 */
object PrayerTableText {

    data class Row(
        val date: LocalDate,
        val fajr: String,
        val sunrise: String,
        val dhuhr: String,
        val asr: String,
        val maghrib: String,
        val isha: String,
    )

    data class Parsed(val rows: List<Row>, val skipped: Int)

    private val TIME = Regex("""\b([01]?\d|2[0-3])[:.]([0-5]\d)\b""")
    private val ISO_DATE = Regex("""\b(\d{4})-(\d{2})-(\d{2})\b""")
    private val LOCAL_DATE = Regex("""\b(\d{1,2})[./](\d{1,2})(?:[./](\d{2,4}))?\b""")

    /**
     * "12 Eylül 2026", because that is how the Diyanet page prints it.
     *
     * The year is required, which is also what keeps the Hijri column out: "20
     * Rebiülevvel" has no year after it, and the month name would not be
     * recognised even if it had.
     */
    private val NAMED_DATE = Regex(
        """\b(\d{1,2})\s+([A-Za-zÇĞİÖŞÜÂçğıöşü]{3,12})\s+(\d{4})\b""",
    )

    private val TR_MONTHS = mapOf(
        "ocak" to 1, "şubat" to 2, "subat" to 2, "mart" to 3, "nisan" to 4,
        "mayıs" to 5, "mayis" to 5, "haziran" to 6, "temmuz" to 7,
        "ağustos" to 8, "agustos" to 8, "eylül" to 9, "eylul" to 9,
        "ekim" to 10, "kasım" to 11, "kasim" to 11, "aralık" to 12, "aralik" to 12,
    )

    /**
     * @param defaultYear used when a line's date has no year, which is how most
     *   tables print a single month
     */
    fun parse(text: String, defaultYear: Int = LocalDate.now().year): Parsed {
        val rows = mutableListOf<Row>()
        var skipped = 0
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val date = dateOf(line, defaultYear)
            // The date is found first and its own digits removed, so that
            // "12.09.2026" cannot be read as the times 12:09 and 20:26.
            val rest = date?.second ?: line
            val times = TIME.findAll(rest)
                .map { "%02d:%s".format(it.groupValues[1].toInt(), it.groupValues[2]) }
                .toList()
            if (date == null || times.size < 6) {
                skipped++
                continue
            }
            rows += Row(
                date = date.first,
                fajr = times[0],
                sunrise = times[1],
                dhuhr = times[2],
                asr = times[3],
                maghrib = times[4],
                isha = times[5],
            )
        }
        // Later lines win, the same way a later event does: pasting a corrected
        // month over an old one should correct it.
        return Parsed(rows.associateBy { it.date }.values.sortedBy { it.date }, skipped)
    }

    /** The date on this line, and the line with that date cut out of it. */
    private fun dateOf(line: String, defaultYear: Int): Pair<LocalDate, String>? {
        ISO_DATE.find(line)?.let { m ->
            val date = runCatching {
                LocalDate.of(
                    m.groupValues[1].toInt(),
                    m.groupValues[2].toInt(),
                    m.groupValues[3].toInt(),
                )
            }.getOrNull() ?: return null
            return date to line.removeRange(m.range)
        }
        NAMED_DATE.find(line)?.let { m ->
            val month = TR_MONTHS[m.groupValues[2].lowercase()]
            if (month != null) {
                val date = runCatching {
                    LocalDate.of(m.groupValues[3].toInt(), month, m.groupValues[1].toInt())
                }.getOrNull() ?: return null
                return date to line.removeRange(m.range)
            }
        }
        LOCAL_DATE.find(line)?.let { m ->
            val day = m.groupValues[1].toInt()
            val month = m.groupValues[2].toInt()
            val yearText = m.groupValues[3]
            val year = when {
                yearText.isEmpty() -> defaultYear
                yearText.length == 2 -> 2000 + yearText.toInt()
                else -> yearText.toInt()
            }
            val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return null
            return date to line.removeRange(m.range)
        }
        return null
    }
}
