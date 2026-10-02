package com.tanisman.tracker.data.repo

/**
 * A range a block has to sit inside.
 *
 * Two kinds of block have one. A prayer's window runs from its own time to the
 * next prayer's — the afternoon prayer may be prayed from asr until maghrib and
 * not a minute either side — and a meal's is the part of the day that meal
 * belongs to. Everything else is free to sit anywhere.
 *
 * The end is exclusive **and** needs a minute of daylight: a block that finishes
 * at the exact moment the window closes has not fitted inside it.
 */
data class TimeWindow(
    val fromMin: Int,
    val toMin: Int,
    /** Shown in the refusal, so it names the thing that did not fit. */
    val label: String,
    val minDurationMin: Int,
) {
    val spanMin: Int get() = toMin - fromMin

    /** The last minute a block of [durMin] may start at and still fit. */
    fun latestStart(durMin: Int): Int = toMin - durMin - 1

    fun fits(startMin: Int, durMin: Int): Boolean =
        startMin >= fromMin && startMin <= latestStart(durMin)
}

/**
 * Re-times a day after its rows have been reordered.
 *
 * Pure, and separate from the screen, because this is the part that has to be
 * right and the part that cannot be checked by looking at it. Dragging a row is
 * one gesture; what it does to eleven start times is arithmetic with four ways
 * to be quietly wrong.
 *
 * ## The model: a stretch of the day is re-laid, and nothing else moves
 *
 * Moving B to the far side of D turns `A B C D` into `A C D B` — not `A _ C D
 * B`. The blocks between where the drag started and where it ended shift by the
 * moved block's own length, and the moved block shifts back by the total length
 * of everything it jumped over. Which is the same thing as saying: **the
 * stretch between the two positions is laid out again, back to back, starting
 * where it started before.** Everything outside that stretch keeps its time,
 * because nothing about it changed.
 *
 * ## What cannot move
 *
 * - **Fixed blocks** — a lecture, a course, the dorm evening, and anything
 *   already started or already finished. Somebody else set the time, or the
 *   time has passed. They keep their exact minutes and the rest of the stretch
 *   flows around them: a block that crosses to the other side of one shifts by
 *   its length too.
 * - **Windowed blocks** — prayers and meals — move like anything else, but only
 *   inside their window. Pushed out of it, the whole operation is refused and
 *   the message names the block that did not fit, rather than the block being
 *   quietly dropped somewhere it does not belong.
 */
object DayReflow {

    data class Item(
        val id: String,
        val title: String,
        val durMin: Int,
        /** Where it is now. For a fixed block this is where it stays. */
        val startMin: Int,
        /** Somebody else set this time, or the time has already passed. */
        val fixed: Boolean,
        /** The range it must stay inside, for a prayer or a meal. */
        val window: TimeWindow? = null,
        /**
         * It moves on its own, and nothing moves because of it.
         *
         * This is a prayer. Fifteen minutes observed *inside* whatever else is
         * happening — the week file puts the evening prayers inside the dorm
         * evening on purpose (D-028), and Saturday's inside a four-hour social
         * block. Treating one as a row in the queue meant that dragging it
         * asked the four-hour block to move, which put the rest of the evening
         * past midnight and refused the whole thing; and dragging anything else
         * dragged the prayer along with it.
         */
        val standalone: Boolean = false,
    ) {
        val endMin: Int get() = startMin + durMin
    }

    sealed interface Outcome {
        /** New start minute per block id. Only ids whose start actually changed. */
        data class Moved(val starts: Map<String, Int>) : Outcome

        /**
         * The move was refused, and why.
         *
         * Carries the block that could not be placed so the screen can point at
         * it rather than saying "that did not work".
         */
        data class Blocked(val blockId: String, val title: String, val message: String) : Outcome
    }

    /**
     * @param current the day as it stands, in time order
     * @param order the ids in the order the user has just put them in
     * @param movedId the row the user actually dragged — it decides which
     *   stretch of the day is affected, and everything outside it is left alone
     * @param latestEndMin the last minute the day may run to
     */
    fun plan(
        current: List<Item>,
        order: List<String>,
        movedId: String?,
        latestEndMin: Int,
    ): Outcome {
        if (current.isEmpty()) return Outcome.Moved(emptyMap())
        val byId = current.associateBy { it.id }
        if (order.size != current.size || order.any { byId[it] == null }) {
            return Outcome.Blocked("", "", "Gün değişti, tekrar dene")
        }
        val before = current.map { it.id }
        if (order == before) return Outcome.Moved(emptyMap())

        val from = before.indexOf(movedId)
        val to = order.indexOf(movedId)
        if (from < 0 || to < 0) return Outcome.Blocked("", "", "Gün değişti, tekrar dene")

        val moving = byId.getValue(movedId!!)
        if (moving.standalone) return moveAlone(moving, order, to, byId)

        // Only the stretch between where the row came from and where it went.
        val lo = minOf(from, to)
        val hi = maxOf(from, to)
        val slice = order.subList(lo, hi + 1).map { byId.getValue(it) }

        // The stretch begins where it began before. The rows before it did not
        // move, so its first minute did not either.
        val anchor = current[lo].startMin
        /*
         * And it may not run further into the day than it already does.
         *
         * Normally that is the start of the row after it, which did not move.
         * But a plan can arrive already overlapping — the bundled Saturday has
         * a 35-minute lunch at 13:15 and a course at 13:30 — and measuring
         * against the next row alone then refuses a reorder for breaking a rule
         * the day was already breaking. A reorder must not make the day worse;
         * it is not required to fix what was wrong before it (D-046).
         */
        val ceiling = maxOf(
            // The first row after the stretch that this can actually run into.
            // A prayer is not one: it keeps its own time and is not in the way.
            current.drop(hi + 1).firstOrNull { !it.standalone }?.startMin ?: latestEndMin,
            slice.maxOf { it.endMin },
        )

        val placed = layOut(slice, anchor, ceiling) ?: return refusalForOverrun(slice, ceiling)

        // Every rule, checked on the result rather than during it, so a refusal
        // can name the block that actually broke it.
        for (item in slice) {
            val start = placed.getValue(item.id)
            item.window?.let { window ->
                if (!window.fits(start, item.durMin)) {
                    return Outcome.Blocked(item.id, item.title, refusal(window, item.durMin))
                }
            }
        }
        return Outcome.Moved(
            placed.filter { (id, start) -> byId.getValue(id).startMin != start },
        )
    }

    /**
     * A prayer moved, and nothing else.
     *
     * It takes the boundary it was dropped at: the end of the row it now
     * follows, or — when that row runs past the next one, as a four-hour social
     * block does — the start of the row it now precedes, so that "dropped
     * before the news" does not come out after it.
     *
     * The window is the only thing that can refuse it, which is the rule as
     * stated: a prayer may be moved anywhere inside the time between its own
     * call and the next one.
     */
    private fun moveAlone(
        item: Item,
        order: List<String>,
        to: Int,
        byId: Map<String, Item>,
    ): Outcome {
        val prev = order.getOrNull(to - 1)?.let(byId::getValue)
        val next = order.getOrNull(to + 1)?.let(byId::getValue)
        var start = prev?.endMin ?: next?.startMin ?: item.startMin
        if (next != null && start > next.startMin) start = next.startMin
        item.window?.let { window ->
            if (!window.fits(start, item.durMin)) {
                return Outcome.Blocked(item.id, item.title, refusal(window, item.durMin))
            }
        }
        if (start == item.startMin) return Outcome.Moved(emptyMap())
        return Outcome.Moved(mapOf(item.id to start))
    }

    /**
     * Where the day lands once one block is taken out of it.
     *
     * A delete that only removes the row leaves a hole the width of the block,
     * with the rest of the afternoon sitting behind it doing nothing. The blocks
     * behind it move up into the space — and the shift stops at the next fixed
     * commitment, because what sits after a lecture was arranged relative to the
     * lecture, not to the hole.
     */
    fun planAfterRemoving(
        current: List<Item>,
        removedId: String,
        latestEndMin: Int,
    ): Outcome {
        val index = current.indexOfFirst { it.id == removedId }
        if (index < 0) return Outcome.Moved(emptyMap())
        val removed = current[index]
        // Removing a fixed block closes nothing: the rows after it were placed
        // around it, not behind it.
        if (removed.fixed) return Outcome.Moved(emptyMap())

        val rest = current.drop(index + 1)
        val stop = rest.indexOfFirst { it.fixed }
        val tail = if (stop < 0) rest else rest.take(stop)
        if (tail.isEmpty()) return Outcome.Moved(emptyMap())

        val ceiling = (if (stop < 0) null else rest[stop].startMin) ?: latestEndMin
        val placed = layOut(tail, removed.startMin, ceiling)
            ?: return Outcome.Moved(emptyMap())

        for (item in tail) {
            val start = placed.getValue(item.id)
            item.window?.let { window ->
                if (!window.fits(start, item.durMin)) {
                    // A row that cannot follow the hole simply stays where it
                    // is; the delete itself is not in question.
                    return Outcome.Moved(emptyMap())
                }
            }
        }
        return Outcome.Moved(
            placed.filter { (id, start) -> tail.first { it.id == id }.startMin != start },
        )
    }

    /**
     * Lay a stretch out from [anchor], back to back, around whatever is fixed.
     *
     * The fixed blocks keep their exact minutes; everything else follows the one
     * before it, stepping over a fixed block when it runs into one. A block
     * that crosses to the far side of a lecture therefore shifts by its length
     * as well, which is the rule as stated — and it is why `A B C [] D E` with E
     * dragged to the front comes out `A E B [] C D` and not `A E B C [] D`,
     * which would need the lecture to move.
     *
     * The list the drag produced cannot say where a fixed block sits, because
     * the user cannot drag one. Its own time says.
     *
     * @return the new start of every block, or null when one of them does not
     *   fit in the stretch at all
     */
    private fun layOut(slice: List<Item>, anchor: Int, ceiling: Int): Map<String, Int>? {
        val fixed = slice.filter { it.fixed && !it.standalone }
        val starts = mutableMapOf<String, Int>()
        var cursor = anchor

        for (item in slice) {
            if (item.fixed || item.standalone) {
                starts[item.id] = item.startMin
                // Everything after it in the order continues on its far side —
                // except past a prayer, which the day runs straight through.
                if (item.fixed) cursor = maxOf(cursor, item.endMin)
                continue
            }
            /*
             * A fixed block is only in this block's way if it was not already
             * inside it.
             *
             * The evening prayers sit *inside* the dorm evening, and the dorm's
             * own dinner inside it too — deliberately (D-028), and that is how
             * the week file is written. Treating the dorm as an obstacle to
             * them meant every drag in the evening tried to push the prayer out
             * to 21:30 and was then refused for leaving its window: "yatsı
             * olmuyor, akşam olmuyor". A block that was already inside stays
             * able to be.
             */
            val obstacles = fixed.filter { block ->
                !overlaps(item.startMin, item.durMin, block.startMin, block.durMin)
            }.sortedBy { it.startMin }

            var start = cursor
            // Each step clears one obstacle, so this terminates.
            repeat(obstacles.size + 1) {
                val hit = obstacles.firstOrNull {
                    overlaps(start, item.durMin, it.startMin, it.durMin)
                } ?: return@repeat
                start = hit.endMin
            }
            if (start + item.durMin > ceiling) return null
            starts[item.id] = start
            cursor = start + item.durMin
        }
        return starts
    }

    private fun overlaps(aStart: Int, aDur: Int, bStart: Int, bDur: Int): Boolean =
        aStart < bStart + bDur && aStart + aDur > bStart

    private fun refusalForOverrun(slice: List<Item>, ceiling: Int): Outcome.Blocked {
        val blocker = slice.firstOrNull { it.fixed }
        return Outcome.Blocked(
            blocker?.id.orEmpty(),
            blocker?.title.orEmpty(),
            if (blocker != null) {
                "“${blocker.title}” saatini başkası belirledi — araya sığmıyor"
            } else {
                "Bu sıralama ${hhmm(ceiling)} öncesine sığmıyor"
            },
        )
    }

    /**
     * Why it did not fit, in the words the user thinks in.
     *
     * Two different failures wear the same sentence otherwise: a window with no
     * room left at all, and a window that has room but not enough of it.
     */
    private fun refusal(window: TimeWindow, durMin: Int): String {
        val span = window.spanMin
        return if (durMin >= span) {
            "${window.label} için ${hhmm(window.fromMin)}–${hhmm(window.toMin)} aralığı " +
                "zaten $durMin dakikayı almıyor"
        } else {
            "${window.label} kendi aralığının dışına çıkıyor · " +
                "${hhmm(window.fromMin)}–${hhmm(window.toMin)} arasında kalmalı"
        }
    }
}

/** `HH:mm` from a minute of the day. */
internal fun hhmm(minutes: Int): String {
    val m = ((minutes % 1440) + 1440) % 1440
    return "%02d:%02d".format(m / 60, m % 60)
}
