package com.tanisman.tracker.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The widget resizes continuously from 2×2 upwards and never scrolls, so
 * "which rows survive" is a decision made at every size the launcher allows.
 * These are the sizes where getting it wrong hides something that matters.
 */
class DayPlanLayoutTest {

    private fun row(
        id: String,
        section: DaySection,
        tone: RowTone = RowTone.PLAIN,
        time: String = "10:00",
    ) = WidgetRow(
        id = id,
        time = time,
        title = "Blok $id",
        type = "study",
        section = section,
        tone = tone,
        stateWord = "60 dk",
        glyph = "",
        minutesAway = 0,
        doneOnly = false,
    )

    /** The mocked-up day: two waiting, one running, four upcoming. */
    private val fullDay = listOf(
        row("a", DaySection.WAITING, RowTone.MISSED, "08:30"),
        row("b", DaySection.WAITING, RowTone.DEFERRED, "—"),
        row("c", DaySection.NOW, RowTone.ACTIVE, "14:00"),
        row("d", DaySection.NEXT, time = "16:50"),
        row("e", DaySection.NEXT, RowTone.FIXED, "18:00"),
        row("f", DaySection.NEXT, time = "21:30"),
        row("g", DaySection.NEXT, time = "21:45"),
    )

    @Test
    fun `a tall widget shows everything and no footer`() {
        val result = DayPlanLayout.fit(fullDay, widthDp = 330, heightDp = 400)
        assertEquals(7, result.slots.size)
        assertEquals(0, result.hidden)
        assertFalse(result.hasMore)
    }

    @Test
    fun `the running block survives at the smallest size`() {
        // 2x2. This is the assertion the whole layout exists for: whatever else
        // is dropped, "what am I supposed to be doing right now" stays.
        val result = DayPlanLayout.fit(fullDay, widthDp = 110, heightDp = 110)
        assertTrue(result.slots.any { it.row.id == "c" })
        assertTrue(result.hasMore)
    }

    @Test
    fun `waiting rows outrank upcoming ones when space runs out`() {
        val result = DayPlanLayout.fit(fullDay, widthDp = 330, heightDp = 160)
        val ids = result.slots.map { it.row.id }
        assertTrue("missed row must survive", "a" in ids)
        assertTrue("running row must survive", "c" in ids)
        // The 21:45 film is the first thing to go.
        assertFalse("g" in ids)
    }

    @Test
    fun `hidden count matches what was dropped`() {
        val result = DayPlanLayout.fit(fullDay, widthDp = 330, heightDp = 200)
        assertEquals(fullDay.size - result.slots.size, result.hidden)
    }

    @Test
    fun `rows stay in document order even when the running block was held back`() {
        val result = DayPlanLayout.fit(fullDay, widthDp = 330, heightDp = 150)
        val ids = result.slots.map { it.row.id }
        assertEquals(ids.sortedBy { fullDay.indexOfFirst { r -> r.id == it } }, ids)
    }

    @Test
    fun `section labels are dropped before rows are`() {
        val short = DayPlanLayout.fit(fullDay, widthDp = 330, heightDp = 200)
        val tall = DayPlanLayout.fit(fullDay, widthDp = 330, heightDp = 400)
        assertTrue(short.slots.all { it.sectionHeader == null })
        assertTrue(tall.slots.any { it.sectionHeader != null })
        // And dropping them buys rows, which is the point.
        assertTrue(short.slots.size >= 4)
    }

    @Test
    fun `a section header appears once per section`() {
        val result = DayPlanLayout.fit(fullDay, widthDp = 330, heightDp = 400)
        val headers = result.slots.mapNotNull { it.sectionHeader }
        assertEquals(listOf(DaySection.WAITING, DaySection.NOW, DaySection.NEXT), headers)
    }

    @Test
    fun `narrow rows are taller, so fewer fit`() {
        val wide = DayPlanLayout.fit(fullDay, widthDp = 330, heightDp = 220)
        val narrow = DayPlanLayout.fit(fullDay, widthDp = 150, heightDp = 220)
        assertTrue(narrow.slots.size < wide.slots.size)
    }

    @Test
    fun `an expanded row costs its action buttons`() {
        val plain = DayPlanLayout.fit(fullDay, widthDp = 330, heightDp = 220)
        val expanded = DayPlanLayout.fit(fullDay, widthDp = 330, heightDp = 220, expandedId = "a")
        assertTrue(expanded.slots.size < plain.slots.size)
        assertTrue(expanded.slots.any { it.row.id == "a" })
    }

    @Test
    fun `a day with only upcoming blocks still fills the widget`() {
        val quiet = fullDay.filter { it.section == DaySection.NEXT }
        val result = DayPlanLayout.fit(quiet, widthDp = 330, heightDp = 400)
        assertEquals(quiet.size, result.slots.size)
        assertEquals(0, result.hidden)
    }

    @Test
    fun `an empty day produces nothing rather than a footer`() {
        val result = DayPlanLayout.fit(emptyList(), widthDp = 330, heightDp = 400)
        assertTrue(result.slots.isEmpty())
        assertEquals(0, result.hidden)
    }

    @Test
    fun `a widget too short for even one row still keeps the running block`() {
        val result = DayPlanLayout.fit(fullDay, widthDp = 110, heightDp = 60)
        assertEquals(listOf("c"), result.slots.map { it.row.id })
        assertEquals(6, result.hidden)
    }

    /**
     * The framework limit that used to blank the whole widget.
     *
     * `RemoteViews` containers take ten children and Glance throws on the
     * eleventh — and the throw does not drop one row, it fails the widget, so
     * the home screen shows an empty rectangle and the reason appears only in
     * logcat. The rows are grouped into nested columns to get past it, and this
     * is the arithmetic that says the grouping is enough: every group is inside
     * the limit, and so is the outer column that holds them.
     */
    @Test
    fun `no container is ever asked for more children than it holds`() {
        val many = (1..60).map { row("r$it", DaySection.NEXT, time = "%02d:00".format(it % 24)) }
        for (height in listOf(300, 420, 560, 900, 1400, 4000)) {
            val result = DayPlanLayout.fit(many, widthDp = 320, heightDp = height)
            val groups = result.slots.chunked(DayPlanLayout.SLOT_CHUNK)
            groups.forEach { group ->
                val children = group.size + group.count { it.sectionHeader != null }
                assertTrue(
                    "a group at height $height held $children children",
                    children <= DayPlanLayout.MAX_CHILDREN,
                )
            }
            val outer = 1 + groups.size + if (result.hasMore) 1 else 0
            assertTrue(
                "the outer column at height $height held $outer children",
                outer <= DayPlanLayout.MAX_CHILDREN,
            )
        }
    }

    @Test
    fun `grouping does not cost the day any rows`() {
        // The whole point of nesting rather than trimming: a tall widget still
        // shows everything that fits by height.
        val result = DayPlanLayout.fit(fullDay, widthDp = 330, heightDp = 400)
        assertEquals(fullDay.size, result.slots.size)
        assertFalse(result.hasMore)
    }

    @Test
    fun `the running block survives even past the ceiling`() {
        val many = buildList {
            addAll((1..DayPlanLayout.MAX_SLOTS + 6).map { row("w$it", DaySection.WAITING, RowTone.MISSED) })
            add(row("now", DaySection.NOW, RowTone.ACTIVE, "14:00"))
        }
        val result = DayPlanLayout.fit(many, widthDp = 320, heightDp = 6000)
        assertTrue("the running block was dropped", result.slots.any { it.row.id == "now" })
        assertTrue(result.slots.size <= DayPlanLayout.MAX_SLOTS)
    }

    @Test
    fun `what did not fit is still counted`() {
        val many = (1..60).map { row("r$it", DaySection.NEXT) }
        val result = DayPlanLayout.fit(many, widthDp = 320, heightDp = 1200)
        assertEquals(60, result.slots.size + result.hidden)
        assertTrue(result.hasMore)
    }
}
