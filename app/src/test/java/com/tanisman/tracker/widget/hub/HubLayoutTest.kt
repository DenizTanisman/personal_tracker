package com.tanisman.tracker.widget.hub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Heights at every grid size, and what a drag does to the lists.
 *
 * These are the two parts of the hub that cannot be checked by looking at a
 * screenshot: a height that is a few dp out only shows up on one launcher, and
 * a reorder that loses a section only shows up after the user has already lost
 * it.
 */
class HubLayoutTest {

    private fun section(id: String, weight: Int, order: Int = 0) =
        HubLayout.Section(id, SectionType.DAY_PLAN, weight, order)

    @Test
    fun `weights divide the space in proportion`() {
        val sections = listOf(section("a", 1), section("b", 2), section("c", 3))
        assertEquals(listOf(50, 100, 150), HubLayout.heights(sections, 300))
    }

    @Test
    fun `the heights always add up to what was available`() {
        // The remainder goes to the last section rather than being dropped.
        // Dropped, it leaves dead space at the bottom that grows with the
        // section count and reads as a misaligned widget, not as rounding.
        for (available in 0..400) {
            for (weights in listOf(listOf(1), listOf(1, 1), listOf(1, 2, 3), listOf(2, 3, 5, 1))) {
                val sections = weights.mapIndexed { i, w -> section("s$i", w) }
                val heights = HubLayout.heights(sections, available)
                assertEquals("available $available weights $weights", available, heights.sum())
            }
        }
    }

    @Test
    fun `a layout with no room gives every section nothing rather than a negative`() {
        val sections = listOf(section("a", 1), section("b", 2))
        assertEquals(listOf(0, 0), HubLayout.heights(sections, 0))
        assertEquals(listOf(0, 0), HubLayout.heights(sections, -50))
    }

    @Test
    fun `an empty layout has no heights`() {
        assertEquals(emptyList<Int>(), HubLayout.heights(emptyList(), 300))
    }

    @Test
    fun `reordering moves one section and renumbers the rest`() {
        val sections = listOf(section("a", 1, 0), section("b", 1, 1), section("c", 1, 2))
        val moved = HubLayout.reorder(sections, "c", 0)
        assertEquals(listOf("c", "a", "b"), moved.map { it.id })
        assertEquals(listOf(0, 1, 2), moved.map { it.order })
    }

    @Test
    fun `reordering past the end lands at the end`() {
        val sections = listOf(section("a", 1, 0), section("b", 1, 1))
        assertEquals(listOf("b", "a"), HubLayout.reorder(sections, "a", 99).map { it.id })
    }

    @Test
    fun `reordering an id that is not there changes nothing`() {
        val sections = listOf(section("a", 1, 0), section("b", 1, 1))
        assertEquals(sections, HubLayout.reorder(sections, "zzz", 0))
    }

    @Test
    fun `splitting takes the section out and closes the gap`() {
        val sections = listOf(section("a", 1, 0), section("b", 2, 1), section("c", 3, 2))
        val (left, taken) = HubLayout.split(sections, "b")
        assertEquals(listOf("a", "c"), left.map { it.id })
        assertEquals(listOf(0, 1), left.map { it.order })
        assertEquals("b", taken?.id)
        // The gap closing is the recalculation, not an effect: what is left
        // simply divides the same space between fewer weights.
        assertEquals(listOf(75, 225), HubLayout.heights(left, 300))
    }

    @Test
    fun `merging inserts at the index asked for`() {
        val target = listOf(section("x", 1, 0), section("y", 1, 1))
        val incoming = section("b", 2)
        val merged = HubLayout.merge(target, incoming, 1)
        assertEquals(listOf("x", "b", "y"), merged.map { it.id })
        assertEquals(listOf(0, 1, 2), merged.map { it.order })
    }

    @Test
    fun `split then merge is a round trip`() {
        val source = listOf(section("a", 1, 0), section("b", 2, 1), section("c", 3, 2))
        val (left, taken) = HubLayout.split(source, "b")
        val back = HubLayout.merge(left, taken!!, 1)
        assertEquals(source.map { it.id }, back.map { it.id })
        assertEquals(source.map { it.order }, back.map { it.order })
    }

    @Test
    fun `a single section layout offers no split`() {
        // It is already its own layout; offering the gesture would ask the user
        // to confirm a move that changes nothing.
        assertFalse(HubLayout.canSplit(listOf(section("a", 1))))
        assertTrue(HubLayout.canSplit(listOf(section("a", 1), section("b", 1))))
    }

    @Test
    fun `splitting something that is not there yields nothing`() {
        val sections = listOf(section("a", 1, 0))
        val (left, taken) = HubLayout.split(sections, "zzz")
        assertNull(taken)
        assertEquals(sections, left)
    }

    @Test
    fun `every section type survives a round trip through its wire name`() {
        // The wire name is in the log and in Room, so it is part of the data
        // format: renaming one is a migration rather than a rename.
        SectionType.entries.forEach {
            assertEquals(it, SectionType.from(it.wire))
        }
        assertNull(SectionType.from("nope"))
        assertNull(SectionType.from(null))
    }
}
