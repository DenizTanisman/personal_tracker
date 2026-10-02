package com.tanisman.tracker.widget.hub

/**
 * The layout arithmetic, free of Android (widget contract §5 and §7).
 *
 * Two things live here because they are the parts that have to be right at
 * every grid size and after every drag, and neither can be checked by looking
 * at one screenshot: how tall each section is, and what reorder, split and
 * merge do to the section lists.
 */
object HubLayout {

    /** A section as the layout maths sees it. */
    data class Section(val id: String, val type: SectionType, val weight: Int, val order: Int)

    /** Weights are in rows, and a row is a unit the launcher's height decides. */
    const val MIN_WEIGHT = 1
    const val MAX_WEIGHT = 6

    /**
     * Height in dp for each section, in the order given.
     *
     * ```
     * unit      = available / sum(weights)
     * height(s) = unit * weight(s)
     * ```
     *
     * The remainder is handed to the **last** section rather than dropped, so
     * the heights add up to exactly what was available. Dropping it leaves a
     * few dp of dead space at the bottom that grows with the number of
     * sections, which reads as a misaligned widget rather than as rounding.
     */
    fun heights(sections: List<Section>, availableDp: Int): List<Int> {
        if (sections.isEmpty()) return emptyList()
        val total = sections.sumOf { it.weight }.coerceAtLeast(1)
        val available = availableDp.coerceAtLeast(0)
        val unit = available / total
        val heights = sections.map { unit * it.weight }.toMutableList()
        heights[heights.lastIndex] += available - heights.sum()
        return heights
    }

    /**
     * Move a section to a new index inside the same layout.
     *
     * Pure list edit, which is what makes it undoable by keeping the previous
     * order for one step (contract §7).
     */
    fun reorder(sections: List<Section>, sectionId: String, toIndex: Int): List<Section> {
        val from = sections.indexOfFirst { it.id == sectionId }
        if (from < 0) return sections
        val moving = sections[from]
        val rest = sections.toMutableList().apply { removeAt(from) }
        val target = toIndex.coerceIn(0, rest.size)
        rest.add(target, moving)
        return reindex(rest)
    }

    /**
     * Take a section out of a layout.
     *
     * @return the layout that is left, and the section that was detached
     */
    fun split(sections: List<Section>, sectionId: String): Pair<List<Section>, Section?> {
        val taken = sections.firstOrNull { it.id == sectionId } ?: return sections to null
        return reindex(sections.filterNot { it.id == sectionId }) to taken.copy(order = 0)
    }

    /** Put a section into a layout at [index]. */
    fun merge(target: List<Section>, section: Section, index: Int): List<Section> {
        val list = target.toMutableList()
        list.add(index.coerceIn(0, list.size), section)
        return reindex(list)
    }

    /**
     * A layout holding one section offers no split: it is already its own
     * layout, and offering the gesture would ask the user to confirm a move
     * that changes nothing.
     */
    fun canSplit(sections: List<Section>): Boolean = sections.size > 1

    private fun reindex(sections: List<Section>): List<Section> =
        sections.mapIndexed { index, section -> section.copy(order = index) }
}
