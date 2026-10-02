package com.tanisman.tracker.widget

import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Everything the chart widgets compute, with no Android in sight.
 *
 * The widgets themselves lay out boxes. Pace, thresholds and bar heights live
 * here so they can be tested at a desk: "is this subject behind?" is the one
 * question the quarter widget exists to answer, and the answer must not depend
 * on being able to see the home screen.
 */
object ChartMath {

    /** One milestone, reduced to what pace actually depends on. */
    data class MilestonePace(val estHours: Double, val dueWeek: Int, val done: Boolean)

    /**
     * The four things a subject row can say.
     *
     * There is deliberately no `AHEAD`. A subject can only be ahead by taking
     * hours from another one, so rewarding it on the widget would push the user
     * to over-invest in whichever subject is easiest that week — which is the
     * failure the quarter plan exists to prevent. Being ahead reads as `planda`.
     */
    enum class PaceStatus { NOT_STARTED, ON_TRACK, BEHIND, FAR_BEHIND }

    data class SubjectPace(
        /** Hours-weighted completion, 0..100. */
        val actualPct: Int,
        /** Hours-weighted expectation for today, 0..100. */
        val expectedPct: Int,
        /** Negative means behind. In hours, because hours are what you can act on. */
        val deltaHours: Double,
        val totalHours: Double,
        val status: PaceStatus,
        /** For [PaceStatus.NOT_STARTED]: the week this subject begins. */
        val startsWeek: Int,
    )

    /**
     * Pace for one subject.
     *
     * Weighted by hours rather than by milestone count, because milestones are
     * not the same size: four of ten done means nothing when those four were the
     * two-hour ones and the remaining six are twelve-hour ones.
     *
     * @param currentWeek 1-based week of the quarter
     * @param weekFraction how much of the current week has elapsed, 0..1. This
     *   is what makes the tick move daily instead of jumping once a week.
     */
    fun pace(
        milestones: List<MilestonePace>,
        currentWeek: Int,
        weekFraction: Double,
    ): SubjectPace {
        val total = milestones.sumOf { it.estHours }
        if (total <= 0.0) {
            return SubjectPace(0, 0, 0.0, 0.0, PaceStatus.NOT_STARTED, currentWeek)
        }

        val doneHours = milestones.filter { it.done }.sumOf { it.estHours }
        val actual = doneHours / total

        val past = milestones.filter { it.dueWeek < currentWeek }.sumOf { it.estHours }
        val thisWeek = milestones.filter { it.dueWeek == currentWeek }.sumOf { it.estHours }
        val expected = (past + thisWeek * weekFraction.coerceIn(0.0, 1.0)) / total

        val delta = (actual - expected) * total
        val share = if (total <= 0.0) 0.0 else abs(delta) / total

        val firstWeek = milestones.minOfOrNull { it.dueWeek } ?: currentWeek
        val status = when {
            // Nothing is due yet and nothing has been done. The subject has not
            // started, which is not the same as being on track — saying "planda"
            // for a subject that begins in six weeks is technically true and
            // tells the user nothing.
            expected <= 0.0 && doneHours <= 0.0 -> PaceStatus.NOT_STARTED
            delta < 0 && share > FAR_BEHIND_SHARE -> PaceStatus.FAR_BEHIND
            delta < 0 && share > BEHIND_SHARE -> PaceStatus.BEHIND
            else -> PaceStatus.ON_TRACK
        }

        return SubjectPace(
            actualPct = (actual * 100).roundToInt().coerceIn(0, 100),
            expectedPct = (expected * 100).roundToInt().coerceIn(0, 100),
            deltaHours = delta,
            totalHours = total,
            status = status,
            startsWeek = firstWeek,
        )
    }

    /**
     * Which week of the quarter a date falls in, 1-based, and how far through it.
     *
     * Clamped to the quarter's own length: a date past the end reports the last
     * week rather than week 14 of 12, which would make every subject look
     * catastrophically behind on the day the quarter ended.
     */
    fun weekOfQuarter(start: LocalDate, weeks: Int, now: LocalDateTime): Pair<Int, Double> {
        val elapsedDays = now.toLocalDate().toEpochDay() - start.toEpochDay()
        if (elapsedDays < 0) return 1 to 0.0
        val week = (elapsedDays / 7).toInt() + 1
        if (week > weeks) return weeks.coerceAtLeast(1) to 1.0
        val dayInWeek = (elapsedDays % 7).toInt()
        val minuteOfDay = now.hour * 60 + now.minute
        val fraction = (dayInWeek * MINUTES_PER_DAY + minuteOfDay).toDouble() / (7 * MINUTES_PER_DAY)
        return week to fraction.coerceIn(0.0, 1.0)
    }

    /**
     * A bar's height as a fraction of the track, 0..1.
     *
     * Over-budget is capped rather than scaled. Letting one 30-hour week set the
     * scale would squash the other eleven into nothing, and the widget's job is
     * to compare weeks with each other, not to render one outlier accurately.
     * The overflow is stated as a `+{h}` label instead.
     */
    fun barFraction(value: Double, budget: Double): Double =
        if (budget <= 0.0) 0.0 else (value / budget).coerceIn(0.0, 1.0)

    /** How far over budget, or zero. */
    fun overflow(value: Double, budget: Double): Double = (value - budget).coerceAtLeast(0.0)

    /**
     * Plan adherence, as a percentage — or null when nothing has elapsed yet.
     *
     * Null rather than zero, and the widget renders it as a dash. On Monday at
     * 09:00 no plannable block has finished, so "0%" is arithmetically true and
     * completely wrong: it says the week has been failed before it started, and
     * a number that starts at failure is one people learn to ignore.
     */
    fun adherencePct(done: Int, elapsed: Int): Int? =
        if (elapsed <= 0) null else (done * 100) / elapsed

    /**
     * Stack heights for one day column, as fractions of the tallest day.
     *
     * Scaled against the busiest day of the week rather than against 24 hours,
     * because at a 64 dp column height a four-hour day drawn to true scale is
     * ten pixels and every day looks identically empty.
     */
    fun columnFractions(
        doneMin: Int,
        missedMin: Int,
        plannedMin: Int,
        maxMin: Int,
    ): Triple<Double, Double, Double> {
        if (maxMin <= 0) return Triple(0.0, 0.0, 0.0)
        val scale = 1.0 / maxMin
        return Triple(doneMin * scale, missedMin * scale, plannedMin * scale)
    }

    private const val MINUTES_PER_DAY = 24 * 60

    /** Behind by more than a tenth of the subject's hours is worth a word. */
    private const val BEHIND_SHARE = 0.10

    /** Behind by more than a quarter is worth alarm. */
    private const val FAR_BEHIND_SHARE = 0.25

    /**
     * The most children a `RemoteViews` container holds.
     *
     * A framework limit, and a brutal one: Glance throws on the eleventh child,
     * and the throw fails the **entire widget** rather than the row that caused
     * it. The user sees an empty rectangle on their home screen and the reason
     * appears only in logcat. Three separate widgets were doing this — a
     * thirteen-cell day column, a twelve-cell week strip and a row with one
     * child per week of the quarter.
     */
    const val MAX_CONTAINER_CHILDREN = 10

    /**
     * Split [count] items into as few groups as the limit allows, evenly.
     *
     * Evenly matters because each group is laid out with an equal share of the
     * width: eighteen weeks split as 10 and 8 would draw the last eight wider
     * than the first ten. Split as 9 and 9 they are all the same size.
     *
     * One level of nesting holds a hundred: ten groups of ten. Every caller is
     * far inside that, and the one that could grow — the day's blocks — caps
     * itself at [DayPlanLayout.MAX_SLOTS] before it gets here.
     *
     * @return the size of each group, in order
     */
    fun evenGroups(count: Int, max: Int = MAX_CONTAINER_CHILDREN): List<Int> {
        if (count <= 0) return emptyList()
        if (count <= max) return listOf(count)
        val groups = (count + max - 1) / max
        val base = count / groups
        val remainder = count % groups
        return (0 until groups).map { base + if (it < remainder) 1 else 0 }
    }

    /** [evenGroups] applied to a list. */
    fun <T> inEvenGroups(items: List<T>, max: Int = MAX_CONTAINER_CHILDREN): List<List<T>> {
        var index = 0
        return evenGroups(items.size, max).map { size ->
            items.subList(index, index + size).also { index += size }
        }
    }
}
