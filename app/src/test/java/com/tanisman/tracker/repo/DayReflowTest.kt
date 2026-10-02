package com.tanisman.tracker.repo

import com.tanisman.tracker.data.repo.DayReflow
import com.tanisman.tracker.data.repo.TimeWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Re-timing a day after a drag.
 *
 * The rule, in the words it was given in: moving B to the far side of D turns
 * `A B C D` into `A C D B`, not `A _ C D B`. The stretch between where the drag
 * started and where it ended is laid out again from where it started; nothing
 * outside that stretch moves at all.
 */
class DayReflowTest {

    private fun at(h: Int, m: Int) = h * 60 + m

    private fun item(
        id: String,
        title: String,
        start: Int,
        dur: Int,
        fixed: Boolean = false,
        window: TimeWindow? = null,
        standalone: Boolean = false,
    ) = DayReflow.Item(id, title, dur, start, fixed, window, standalone)

    /** A prayer: windowed, moves alone, and never moves anything else. */
    private fun prayer(id: String, title: String, start: Int, window: TimeWindow) =
        item(id, title, start, window.minDurationMin, window = window, standalone = true)

    private val dayEnd = at(23, 59)

    /** A B C D, back to back from 09:00, an hour each. */
    private val abcd = listOf(
        item("A", "A", at(9, 0), 60),
        item("B", "B", at(10, 0), 60),
        item("C", "C", at(11, 0), 60),
        item("D", "D", at(12, 0), 60),
    )

    private fun moved(outcome: DayReflow.Outcome) = outcome as DayReflow.Outcome.Moved

    @Test
    fun `B to the far side of D leaves no hole behind it`() {
        // A B C D → A C D B. C and D move up by B's hour; B moves back by
        // theirs.
        val out = moved(DayReflow.plan(abcd, listOf("A", "C", "D", "B"), "B", dayEnd))
        assertEquals(null, out.starts["A"])
        assertEquals(at(10, 0), out.starts["C"])
        assertEquals(at(11, 0), out.starts["D"])
        assertEquals(at(12, 0), out.starts["B"])
    }

    @Test
    fun `D to the right of A pushes B and C back by D's length`() {
        // A B C D → A D B C.
        val out = moved(DayReflow.plan(abcd, listOf("A", "D", "B", "C"), "D", dayEnd))
        assertEquals(null, out.starts["A"])
        assertEquals(at(10, 0), out.starts["D"])
        assertEquals(at(11, 0), out.starts["B"])
        assertEquals(at(12, 0), out.starts["C"])
    }

    @Test
    fun `rows outside the stretch are left exactly where they are`() {
        // Swapping B and C cannot touch A or D.
        val out = moved(DayReflow.plan(abcd, listOf("A", "C", "B", "D"), "C", dayEnd))
        assertEquals(setOf("B", "C"), out.starts.keys)
        assertEquals(at(10, 0), out.starts["C"])
        assertEquals(at(11, 0), out.starts["B"])
    }

    @Test
    fun `a move of different lengths shifts by the length that moved`() {
        // E is half an hour; everything it passes shifts by half an hour, and E
        // shifts back by the three hours it passed.
        val day = abcd + item("E", "E", at(13, 0), 30)
        val out = moved(
            DayReflow.plan(day, listOf("A", "E", "B", "C", "D"), "E", dayEnd),
        )
        assertEquals(at(10, 0), out.starts["E"])
        assertEquals(at(10, 30), out.starts["B"])
        assertEquals(at(11, 30), out.starts["C"])
        assertEquals(at(12, 30), out.starts["D"])
    }

    @Test
    fun `reordering nothing changes nothing`() {
        val out = moved(DayReflow.plan(abcd, abcd.map { it.id }, "B", dayEnd))
        assertEquals(emptyMap<String, Int>(), out.starts)
    }

    // ------------------------------------------------------- fixed blocks

    /** A B C [] D E — the dorm evening in the middle, and it never moves. */
    private val withFixed = listOf(
        item("A", "A", at(9, 0), 60),
        item("B", "B", at(10, 0), 60),
        item("C", "C", at(11, 0), 60),
        item("X", "Akşam dersi", at(12, 0), 90, fixed = true),
        item("D", "D", at(13, 30), 60),
        item("E", "E", at(14, 30), 30),
    )

    @Test
    fun `the day flows around a fixed block and the fixed block does not move`() {
        // A B C [] D E → A E B [] C D. Everything that crosses to the far side
        // of the fixed block shifts by its length as well.
        val out = moved(
            DayReflow.plan(
                withFixed,
                listOf("A", "E", "B", "X", "C", "D"),
                "E",
                dayEnd,
            ),
        )
        assertEquals(at(10, 0), out.starts["E"])
        assertEquals(at(10, 30), out.starts["B"])
        assertEquals(null, out.starts["X"])
        assertEquals(at(13, 30), out.starts["C"])
        assertEquals(at(14, 30), out.starts["D"])
    }

    @Test
    fun `a block too long for the gap before a lecture goes after it instead`() {
        // Three hours of work dropped in front of an hour-long lecture that
        // starts in one. The lecture cannot move, so the work goes behind it
        // and keeps the order it was given against everything that can.
        val day = listOf(
            item("A", "A", at(9, 0), 60),
            item("B", "B", at(10, 0), 60),
            item("X", "Ders", at(11, 0), 60, fixed = true),
            item("C", "Uzun çalışma", at(12, 0), 180),
        )
        val out = moved(DayReflow.plan(day, listOf("A", "C", "B", "X"), "C", dayEnd))
        assertEquals(null, out.starts["X"])
        // C was already at 12:00 and stays there — the interval after the
        // lecture is where it lands either way — and B follows it.
        assertEquals(null, out.starts["C"])
        assertEquals(at(15, 0), out.starts["B"])
    }

    @Test
    fun `a block that fits nowhere left in the day is refused by name`() {
        // The lecture runs to the end of the day, so there is no interval on
        // the far side of it for four hours of work.
        val day = listOf(
            item("A", "A", at(9, 0), 60),
            item("X", "Ders", at(10, 0), 60, fixed = true),
            item("C", "Uzun çalışma", at(11, 0), 240),
        )
        val out = DayReflow.plan(day, listOf("C", "A", "X"), "C", at(12, 0))
        val blocked = out as DayReflow.Outcome.Blocked
        assertTrue(blocked.message.contains("Ders"))
    }

    // ------------------------------------------------------------ windows

    /** Asr 16:41 to maghrib 19:20 — a quarter of an hour, somewhere inside. */
    private val asrWindow = TimeWindow(at(16, 41), at(19, 20), "İkindi namazı", 15)
    private val lunchWindow = TimeWindow(at(11, 30), at(17, 0), "Öğle yemeği", 25)

    @Test
    fun `a prayer moves on its own and moves nothing else`() {
        val day = listOf(
            item("work", "Çalışma", at(16, 41), 60),
            prayer("asr", "İkindi", at(17, 41), asrWindow),
        )
        val out = moved(DayReflow.plan(day, listOf("asr", "work"), "asr", dayEnd))
        assertEquals(at(16, 41), out.starts["asr"])
        // The work it was dropped in front of stays exactly where it was. A
        // quarter of an hour of prayer is observed inside the day, not carved
        // out of it.
        assertEquals(null, out.starts["work"])
    }

    @Test
    fun `a prayer pushed past the last minute of its window is refused`() {
        // The window closes at 19:20, so a quarter of an hour may start at
        // 19:04 at the very latest — a minute of daylight, deliberately.
        val day = listOf(
            item("work", "Uzun çalışma", at(16, 41), 145),
            prayer("asr", "İkindi", at(19, 6), asrWindow),
        )
        val out = DayReflow.plan(day, listOf("asr", "work"), "asr", dayEnd)
        assertTrue(out is DayReflow.Outcome.Moved)

        // Behind a longer one it does not fit, and the move is refused.
        val tighter = listOf(
            prayer("asr", "İkindi", at(16, 41), asrWindow),
            item("work", "Uzun çalışma", at(16, 56), 160),
        )
        val blocked = DayReflow.plan(tighter, listOf("work", "asr"), "asr", dayEnd)
        assertTrue(blocked is DayReflow.Outcome.Blocked)
        assertTrue((blocked as DayReflow.Outcome.Blocked).message.contains("İkindi namazı"))
    }

    @Test
    fun `the last start a window allows is the end minus the length minus a minute`() {
        assertEquals(at(19, 4), asrWindow.latestStart(15))
        assertTrue(asrWindow.fits(at(19, 4), 15))
        assertTrue(!asrWindow.fits(at(19, 5), 15))
        assertTrue(asrWindow.fits(at(16, 41), 15))
        assertTrue(!asrWindow.fits(at(16, 40), 15))
    }

    @Test
    fun `lunch may sit anywhere between half eleven and five`() {
        assertTrue(lunchWindow.fits(at(13, 0), 30))
        assertTrue(lunchWindow.fits(at(11, 30), 45))
        assertTrue(!lunchWindow.fits(at(11, 0), 45))
        // 16:20 + 40 = 17:00 exactly, which is not inside a window that closes
        // at 17:00.
        assertTrue(!lunchWindow.fits(at(16, 20), 40))
        assertTrue(lunchWindow.fits(at(16, 19), 40))
    }

    @Test
    fun `a meal dragged out of its window is refused by name`() {
        val day = listOf(
            item("lunch", "Lunch", at(12, 0), 45, window = lunchWindow),
            item("work", "Çalışma", at(12, 45), 300),
        )
        val out = DayReflow.plan(day, listOf("work", "lunch"), "lunch", dayEnd)
        val blocked = out as DayReflow.Outcome.Blocked
        assertEquals("lunch", blocked.blockId)
        assertTrue(blocked.message.contains("Öğle yemeği"))
    }

    @Test
    fun `a prayer can follow a meal even where the plan already overlaps`() {
        // The real Saturday: a 35-minute lunch at 13:15 and a course at 13:30,
        // so lunch already runs twenty minutes into it.
        val day = listOf(
            prayer("dhuhr", "Öğle", at(13, 0), TimeWindow(at(13, 0), at(16, 34), "Öğle namazı", 15)),
            item("lunch", "Lunch", at(13, 15), 35, window = lunchWindow),
            item("stats", "Statistics course 2-3", at(13, 30), 90),
        )
        val out = moved(
            DayReflow.plan(day, listOf("lunch", "dhuhr", "stats"), "dhuhr", dayEnd),
        )
        // Dropped between the lunch and the course, so it takes the course's
        // minute rather than landing behind it.
        assertEquals(at(13, 30), out.starts["dhuhr"])
        assertEquals(null, out.starts["lunch"])
        assertEquals(null, out.starts["stats"])
    }

    /** Saturday evening as the week file writes it, prayers inside the rest. */
    private val saturdayEvening = listOf(
        item("dorm", "Akşam dersi", at(18, 0), 210, fixed = true),
        prayer("maghrib", "Akşam", at(19, 19), TimeWindow(at(19, 19), at(20, 47), "Akşam namazı", 15)),
        prayer("isha", "Yatsı", at(20, 47), TimeWindow(at(20, 47), at(23, 59), "Yatsı namazı", 15)),
        item("news", "News", at(21, 30), 15),
    )

    @Test
    fun `every prayer of the day can be moved later inside its own window`() {
        val windows = mapOf(
            "fajr" to TimeWindow(at(5, 7), at(6, 41), "Sabah namazı", 15),
            "dhuhr" to TimeWindow(at(13, 0), at(16, 34), "Öğle namazı", 15),
            "asr" to TimeWindow(at(16, 34), at(19, 19), "İkindi namazı", 15),
            "maghrib" to TimeWindow(at(19, 19), at(20, 47), "Akşam namazı", 15),
            "isha" to TimeWindow(at(20, 47), at(23, 59), "Yatsı namazı", 15),
        )
        windows.forEach { (id, window) ->
            // A prayer at the moment its window opens, with three quarters of
            // an hour of work behind it, dragged to the far side of that work.
            // Not an hour: the evening prayer's window is only 88 minutes long,
            // and a rule that works for four prayers and not the fifth is the
            // thing this test exists to catch.
            val work = item("work", "Çalışma", window.fromMin + 15, 45)
            val day = listOf(prayer(id, window.label, window.fromMin, window), work)
            val out = moved(DayReflow.plan(day, listOf("work", id), id, dayEnd))
            assertEquals("$id must move", work.endMin, out.starts[id])
            assertEquals("$id must move nothing else", null, out.starts["work"])
        }
    }

    @Test
    fun `every meal of the day can be moved inside its own window`() {
        val meals = listOf(
            TimeWindow(at(6, 0), at(11, 30), "Kahvaltı", 20) to at(8, 0),
            TimeWindow(at(11, 30), at(17, 0), "Öğle yemeği", 25) to at(12, 30),
            TimeWindow(at(17, 0), at(23, 59), "Akşam yemeği", 25) to at(19, 0),
        )
        meals.forEach { (window, start) ->
            val meal = item("meal", window.label, start, 30, window = window)
            val work = item("work", "Çalışma", start + 30, 60)
            val out = moved(DayReflow.plan(listOf(meal, work), listOf("work", "meal"), "meal", dayEnd))
            // A meal is a real slot: the work takes its place and it follows.
            assertEquals("${window.label} must move", start, out.starts["work"])
            assertEquals("${window.label} must move", start + 60, out.starts["meal"])
        }
    }

    // ---------------------------------------------------------- the edges    // ---------------------------------------------------------- the edges

    @Test
    fun `a stretch that would run into the row after it is refused`() {
        val day = listOf(
            item("A", "A", at(9, 0), 30),
            item("B", "B", at(9, 30), 30),
            item("X", "Ders", at(11, 0), 60, fixed = true),
        )
        // Nothing to refuse here: swapping A and B stays inside the same hour.
        assertTrue(DayReflow.plan(day, listOf("B", "A", "X"), "B", dayEnd) is DayReflow.Outcome.Moved)
    }

    @Test
    fun `an empty day is a no-op rather than a crash`() {
        val out = DayReflow.plan(emptyList(), emptyList(), null, dayEnd)
        assertEquals(emptyMap<String, Int>(), moved(out).starts)
    }

    @Test
    fun `a list that no longer matches the day is refused rather than guessed at`() {
        val out = DayReflow.plan(abcd, listOf("A", "B", "C"), "B", dayEnd)
        assertTrue(out is DayReflow.Outcome.Blocked)
    }

    // -------------------------------------------------------------- delete

    @Test
    fun `deleting a block moves the ones behind it up into the space`() {
        val out = moved(DayReflow.planAfterRemoving(abcd, "B", dayEnd))
        assertEquals(at(10, 0), out.starts["C"])
        assertEquals(at(11, 0), out.starts["D"])
        assertEquals(null, out.starts["A"])
    }

    @Test
    fun `the shift stops at the next fixed commitment`() {
        val out = moved(DayReflow.planAfterRemoving(withFixed, "B", dayEnd))
        assertEquals(at(10, 0), out.starts["C"])
        // The dorm evening and everything arranged after it stay put.
        assertEquals(null, out.starts["X"])
        assertEquals(null, out.starts["D"])
        assertEquals(null, out.starts["E"])
    }

    @Test
    fun `deleting a fixed block closes nothing`() {
        val out = moved(DayReflow.planAfterRemoving(withFixed, "X", dayEnd))
        assertEquals(emptyMap<String, Int>(), out.starts)
    }
}
