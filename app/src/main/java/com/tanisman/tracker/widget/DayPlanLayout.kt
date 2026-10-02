package com.tanisman.tracker.widget

/**
 * How many rows fit, and which ones.
 *
 * Separate from the widget and free of Android, because this is the part that
 * has to be right at every size the launcher allows and the part that cannot be
 * checked by looking at one screenshot. The widget is resizable in both
 * directions from 2×2 upwards, which is a continuum, not four fixed sizes.
 *
 * The rule that drives all of it: **the widget never scrolls.** A scrolled list
 * can hide a red row below the fold, and a widget whose entire purpose is to put
 * waiting items in front of you must not be able to hide one. So instead of
 * scrolling, rows are dropped from the bottom in priority order and the count of
 * what did not fit is stated.
 */
object DayPlanLayout {

    /** A row that made the cut, and whether it opens a new section. */
    data class Slot(val row: WidgetRow, val sectionHeader: DaySection?)

    data class Result(val slots: List<Slot>, val hidden: Int) {
        val hasMore: Boolean get() = hidden > 0
    }

    /** Heights in dp, matched to what the composable actually draws. */
    const val HEADER_H = 26
    const val ROW_H = 34
    const val ROW_TALL_H = 42
    const val SECTION_H = 16
    const val MORE_H = 18
    const val ACTIONS_H = 40
    const val PADDING_H = 16

    /**
     * Below this width a row cannot hold time, title and state on one line, so
     * it wraps to two and gets taller.
     */
    const val NARROW_WIDTH = 200

    /** Below this height the section labels are dropped before any row is. */
    const val SECTION_LABEL_MIN_HEIGHT = 250

    /**
     * How many children a `Column` may hold.
     *
     * A framework limit, not a design one: `RemoteViews` containers take ten
     * children and Glance throws `IllegalArgumentException` on the eleventh —
     * which does not fail the row, it fails the **whole widget**, leaving the
     * user with a blank rectangle on their home screen and an error only in
     * logcat. Fitting by pixel height alone reached eleven on any tall widget
     * with three sections, which is exactly the size someone who wants to see
     * their day would choose.
     */
    const val MAX_CHILDREN = 10

    /**
     * How many slots go into one nested `Column`.
     *
     * A slot costs at most two children — its section header and the row — so
     * five is the most that fits in a container of ten. Nesting is what keeps
     * the framework limit from deciding how much of the day the widget may
     * show: the outer column holds the header, up to eight of these groups and
     * the footer, which is forty rows, far more than any height allows.
     */
    const val SLOT_CHUNK = 5

    /**
     * The most rows the nested structure can hold: eight groups of five.
     *
     * A ceiling that no real day reaches. It exists so that the limit is a
     * number in this file rather than a crash on someone's home screen.
     */
    const val MAX_SLOTS = SLOT_CHUNK * 8

    /**
     * @param expandedId the row showing its inline actions, if any
     * @param undoId the row showing the ten-second undo, if any
     */
    fun fit(
        rows: List<WidgetRow>,
        widthDp: Int,
        heightDp: Int,
        expandedId: String? = null,
        undoId: String? = null,
    ): Result {
        if (rows.isEmpty()) return Result(emptyList(), 0)

        val showSections = heightDp >= SECTION_LABEL_MIN_HEIGHT
        val rowHeight = if (widthDp < NARROW_WIDTH) ROW_TALL_H else ROW_H
        val available = heightDp - HEADER_H - PADDING_H

        // The running block is never dropped. On a 2×2 widget it takes the last
        // free row, ahead of anything upcoming: "what am I supposed to be doing
        // right now" is the one question a glance has to answer.
        val nowRow = rows.firstOrNull { it.section == DaySection.NOW }

        // Two passes, because whether the "+N daha" footer is needed depends on
        // whether everything fitted, and reserving space for it unconditionally
        // would drop a row that would otherwise have fitted exactly.
        val withoutFooter = select(rows, nowRow, available, rowHeight, showSections, expandedId, undoId)
        if (withoutFooter.size == rows.size && rows.size <= MAX_SLOTS) {
            return Result(toSlots(rows, withoutFooter, showSections), 0)
        }
        val withFooter = select(
            rows, nowRow, available - MORE_H, rowHeight, showSections, expandedId, undoId,
        )
        val kept = capSlots(rows, withFooter, nowRow)
        return Result(toSlots(rows, kept, showSections), rows.size - kept.size)
    }

    /**
     * Never ask for more rows than the nested structure can hold.
     *
     * Pixels are the real constraint and [MAX_SLOTS] is a backstop, but it is
     * the kind of backstop that matters: exceeding a `RemoteViews` container
     * does not drop a row, it fails the whole widget and leaves an empty
     * rectangle on the home screen with the reason only in logcat.
     *
     * The running block is never the row dropped, here as everywhere else.
     */
    private fun capSlots(
        rows: List<WidgetRow>,
        chosen: Set<String>,
        nowRow: WidgetRow?,
    ): Set<String> {
        if (chosen.size <= MAX_SLOTS) return chosen
        val ordered = rows.filter { it.id in chosen }
        val kept = linkedSetOf<String>()
        nowRow?.takeIf { it.id in chosen }?.let { kept += it.id }
        for (row in ordered) {
            if (kept.size >= MAX_SLOTS) break
            kept += row.id
        }
        return kept
    }

    /**
     * Greedy fill in priority order, with the running block held back as a
     * reservation so that it survives no matter how far down the list it sits.
     */
    private fun select(
        rows: List<WidgetRow>,
        nowRow: WidgetRow?,
        available: Int,
        rowHeight: Int,
        showSections: Boolean,
        expandedId: String?,
        undoId: String?,
    ): Set<String> {
        if (available <= 0) return nowRow?.let { setOf(it.id) } ?: emptySet()

        var budget = available
        val chosen = linkedSetOf<String>()
        val sectionsSeen = mutableSetOf<DaySection>()

        // Hold back exactly what the running block will cost, before anything
        // else is allowed to spend the budget.
        val nowCost = nowRow?.let {
            rowHeight + (if (showSections && it.section !in sectionsSeen) SECTION_H else 0) +
                extraFor(it, expandedId, undoId)
        } ?: 0
        budget -= nowCost

        for (row in rows) {
            if (row.id == nowRow?.id) continue
            val header = if (showSections && row.section !in sectionsSeen) SECTION_H else 0
            val cost = rowHeight + header + extraFor(row, expandedId, undoId)
            if (cost > budget) break
            budget -= cost
            if (header > 0) sectionsSeen += row.section
            chosen += row.id
        }

        nowRow?.let { if (nowCost <= available) chosen += it.id }
        return chosen
    }

    /** An expanded row also draws its action buttons; an undo row does not grow. */
    private fun extraFor(row: WidgetRow, expandedId: String?, undoId: String?): Int = when (row.id) {
        expandedId -> if (row.id == undoId) 0 else ACTIONS_H
        else -> 0
    }

    /**
     * Put the chosen rows back into document order and work out where the
     * section headers land.
     *
     * Recomputed here rather than carried from [select] because holding the
     * running block back can change which row is first in its section.
     */
    private fun toSlots(
        rows: List<WidgetRow>,
        chosen: Set<String>,
        showSections: Boolean,
    ): List<Slot> {
        var last: DaySection? = null
        return rows.filter { it.id in chosen }.map { row ->
            val header = if (showSections && row.section != last) row.section else null
            last = row.section
            Slot(row, header)
        }
    }

    /** The Turkish label for each section, in the fixed order they appear. */
    fun label(section: DaySection): String = when (section) {
        DaySection.WAITING -> "BEKLEYEN"
        DaySection.NOW -> "ŞİMDİ"
        DaySection.NEXT -> "SIRADAKİ"
    }
}
