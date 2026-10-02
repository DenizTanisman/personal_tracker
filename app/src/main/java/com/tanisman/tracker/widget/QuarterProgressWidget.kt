package com.tanisman.tracker.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlin.math.abs

/**
 * The quarter widget.
 *
 * Answers *am I on pace for the twelve-week goals* — one row per subject, and a
 * strip of the twelve weeks below it at the taller size.
 *
 * The row is a meter with a tick on it. The filled part is what has been done,
 * the tick is what should have been done by today, and fill behind the tick is
 * the whole message. Two numbers side by side would say the same thing and be
 * read by nobody; a bar with a mark on it is legible at a glance from across a
 * desk, which is the only way a home-screen widget is ever read.
 *
 * Both are weighted by hours, not by milestone count. Four of ten done means
 * nothing if those four were the small ones — which is exactly the case the
 * unweighted version reported as "on track" right up until the last fortnight.
 */
class QuarterProgressWidget : GlanceAppWidget() {

    /**
     * Two sizes. The short one drops the twelve-week strip rather than
     * shrinking it: a 12-column chart squeezed into 20 dp of height is a
     * decoration, and the subject rows are what the widget is for.
     */
    override val sizeMode = SizeMode.Responsive(setOf(SHORT, TALL))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = loadQuarter(context)
        provideContent {
            val size = LocalSize.current
            GlanceTheme { Body(data, showStrip = size.height >= TALL.height) }
        }
    }

    @Composable
    private fun Body(data: QuarterData, showStrip: Boolean) {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(WidgetColors.Surface)
                .cornerRadius(18.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().clickable(
                    actionRunCallback<OpenDayAction>(),
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = data.quarterId?.let { "$it · Hafta ${data.week}/${data.weeks}" }
                        ?: "Çeyrek yok",
                    style = TextStyle(
                        color = WidgetColors.Ink,
                        fontSize = 12.sp(),
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                    modifier = GlanceModifier.defaultWeight(),
                )
                // The header carries the worst news on the widget. Nothing else
                // needs to be read for the user to know whether to look closer.
                if (data.subjects.isNotEmpty()) {
                    val behind = data.behindCount
                    Text(
                        text = if (behind > 0) {
                            "${WidgetGlyphs.BEHIND} $behind konu geride"
                        } else {
                            "${WidgetGlyphs.ON_TRACK} planda"
                        },
                        maxLines = 1,
                        style = TextStyle(
                            color = if (behind > 0) WidgetColors.Warning else WidgetColors.Good,
                            fontSize = 10.sp(),
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                }
            }

            if (data.subjects.isEmpty()) {
                Text(
                    text = "quarter.yaml yüklenmedi",
                    style = TextStyle(color = WidgetColors.InkFaint, fontSize = 12.sp()),
                    modifier = GlanceModifier.padding(top = 8.dp),
                )
                return@Column
            }

            Spacer(GlanceModifier.height(6.dp))
            // Grouped for the same reason as everything else here: the outer
            // column already holds a header, two spacers and the strip, so an
            // unbounded subject list is the child that tips it over ten.
            ChartMath.inEvenGroups(data.subjects).forEach { group ->
                Column(modifier = GlanceModifier.fillMaxWidth()) {
                    group.forEach { SubjectRowItem(it) }
                }
            }

            if (showStrip) {
                Spacer(GlanceModifier.height(4.dp))
                WeekStrip(data)
            }
        }
    }

    @Composable
    private fun SubjectRowItem(row: SubjectRow) {
        Column(modifier = GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Text(
                    text = row.name,
                    maxLines = 1,
                    style = TextStyle(
                        color = WidgetColors.Ink,
                        fontSize = 11.sp(),
                        fontWeight = FontWeight.Medium,
                    ),
                    modifier = GlanceModifier.defaultWeight(),
                )
                Text(
                    text = "${row.done}/${row.total}",
                    style = TextStyle(color = WidgetColors.InkMuted, fontSize = 10.sp()),
                )
            }
            Spacer(GlanceModifier.height(3.dp))
            Meter(actualPct = row.pace.actualPct, expectedPct = row.pace.expectedPct)
            Spacer(GlanceModifier.height(2.dp))
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                val (glyph, colour, word) = statusOf(row)
                Text(
                    text = "$glyph $word",
                    maxLines = 1,
                    style = TextStyle(color = colour, fontSize = 9.sp()),
                    modifier = GlanceModifier.defaultWeight(),
                )
                if (row.deadlineLabel != null && row.daysToDeadline != null) {
                    Text(
                        text = "${row.deadlineLabel} · ${row.daysToDeadline} gün",
                        style = TextStyle(color = WidgetColors.InkMuted, fontSize = 9.sp()),
                    )
                }
            }
        }
    }

    /**
     * The status word.
     *
     * Amber is below 3:1 against the light surface, so it is never allowed to
     * appear without the glyph and the word — which is why this returns all
     * three together and there is no path that renders only the colour.
     */
    private fun statusOf(row: SubjectRow): Triple<String, ColorProvider, String> {
        val hours = abs(row.pace.deltaHours)
        val hoursLabel = "%,.1f".format(hours).replace('.', ',')
        return when (row.pace.status) {
            ChartMath.PaceStatus.FAR_BEHIND ->
                Triple(WidgetGlyphs.BEHIND, WidgetColors.Critical, "$hoursLabel s çok geride")
            ChartMath.PaceStatus.BEHIND ->
                Triple(WidgetGlyphs.BEHIND, WidgetColors.Warning, "$hoursLabel s geride")
            ChartMath.PaceStatus.NOT_STARTED ->
                Triple(WidgetGlyphs.NOT_STARTED, WidgetColors.InkMuted, "W${row.pace.startsWeek}'da başlar")
            ChartMath.PaceStatus.ON_TRACK ->
                Triple(WidgetGlyphs.ON_TRACK, WidgetColors.Good, "planda")
        }
    }

    /**
     * A meter with a pace tick.
     *
     * Glance has no progress bar, and its `defaultWeight` splits a row evenly
     * rather than by an arbitrary ratio — so a percentage has to be drawn as N
     * equal cells with the first `N × pct` of them filled. Twenty cells puts
     * both the fill edge and the tick within 2.5% of true, which at widget
     * width is well under a pixel.
     *
     * The track is one rounded box underneath and the fill is painted over it,
     * so the meter has soft ends without every individual cell being rounded.
     */
    @Composable
    private fun Meter(actualPct: Int, expectedPct: Int) {
        val filled = cells(actualPct)
        val tickCell = cells(expectedPct)

        Box(modifier = GlanceModifier.fillMaxWidth().height(12.dp)) {
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .padding(top = 2.dp)
                    .background(WidgetColors.Track)
                    .cornerRadius(4.dp),
            ) {}
            // Twenty segments in groups of ten. A Row holds ten children, and
            // the eleventh does not lose a segment — it fails the whole widget
            // (ChartMath.MAX_CONTAINER_CHILDREN). Equal groups of equal weight
            // render identically to one flat row of twenty.
            Row(modifier = GlanceModifier.fillMaxWidth().height(8.dp).padding(top = 2.dp)) {
                var drawn = 0
                ChartMath.evenGroups(SEGMENTS).forEach { size ->
                    val start = drawn
                    drawn += size
                    Row(modifier = GlanceModifier.defaultWeight().fillMaxHeight()) {
                        repeat(size) { offset ->
                            Box(
                                modifier = GlanceModifier
                                    .defaultWeight()
                                    .fillMaxHeight()
                                    .then(
                                        if (start + offset < filled) {
                                            GlanceModifier.background(WidgetColors.Fill)
                                        } else {
                                            GlanceModifier
                                        },
                                    ),
                            ) {}
                        }
                    }
                }
            }
            // The tick sits proud of the bar in both directions so it stays
            // visible where fill and track meet — which is exactly where it
            // matters and exactly where a mark inside the bar would vanish.
            if (expectedPct in 1..99) {
                /*
                 * The tick rides in the same grid as the bar underneath it.
                 *
                 * It cannot be "a weighted spacer, the tick, another weighted
                 * spacer": Glance divides weight equally between children and
                 * has no proportional weight, so two spacers put the tick at
                 * the halfway mark wherever it belongs. Drawing it as one cell
                 * of the same twenty, grouped identically, keeps it where the
                 * arithmetic says — and keeps every container inside ten.
                 */
                Row(modifier = GlanceModifier.fillMaxWidth().fillMaxHeight()) {
                    var passed = 0
                    ChartMath.evenGroups(SEGMENTS).forEach { size ->
                        val start = passed
                        passed += size
                        Row(modifier = GlanceModifier.defaultWeight().fillMaxHeight()) {
                            repeat(size) { offset ->
                                if (start + offset == tickCell) {
                                    Box(
                                        modifier = GlanceModifier
                                            .defaultWeight()
                                            .fillMaxHeight()
                                            .background(WidgetColors.Tick)
                                            .cornerRadius(1.dp),
                                    ) {}
                                } else {
                                    Box(
                                        modifier = GlanceModifier
                                            .defaultWeight()
                                            .fillMaxHeight(),
                                    ) {}
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * The twelve-week strip: hours worked against the weekly budget.
     *
     * Over-budget weeks are capped and labelled rather than scaled, because the
     * strip's job is to compare weeks with each other. One 30-hour fortnight
     * setting the scale would flatten the other ten into nothing.
     */
    @Composable
    private fun WeekStrip(data: QuarterData) {
        Row(modifier = GlanceModifier.fillMaxWidth()) {
            Text(
                text = "Haftalık çalışılan",
                style = TextStyle(color = WidgetColors.InkMuted, fontSize = 9.sp()),
                modifier = GlanceModifier.defaultWeight(),
            )
            Text(
                text = "bütçe ${"%,.0f".format(data.weeklyBudget)} s",
                style = TextStyle(color = WidgetColors.InkMuted, fontSize = 9.sp()),
            )
        }
        Spacer(GlanceModifier.height(3.dp))
        // Grouped so no Row exceeds ten children: a quarter is eighteen weeks,
        // and the strip drew one child per week. Even groups, because each
        // group takes an equal share of the width — 10 and 8 would draw the
        // last eight weeks wider than the first ten (ChartMath.evenGroups).
        Row(modifier = GlanceModifier.fillMaxWidth().height(38.dp)) {
            ChartMath.inEvenGroups(data.weeklyHours.withIndex().toList()).forEach { group ->
                Row(modifier = GlanceModifier.defaultWeight().fillMaxHeight()) {
                group.forEach { (index, hours) ->
                    Column(
                        modifier = GlanceModifier.defaultWeight().fillMaxHeight()
                            .padding(horizontal = 1.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val fraction = ChartMath.barFraction(hours ?: 0.0, data.weeklyBudget)
                        val filled = (fraction * STRIP_UNITS).toInt().coerceIn(0, STRIP_UNITS)
                        repeat(STRIP_UNITS - filled) {
                            Box(
                                modifier = GlanceModifier
                                    .defaultWeight()
                                    .fillMaxWidth()
                                    .background(
                                        // A week not yet reached shows nothing at
                                        // all, so the strip reads as "so far" and
                                        // not as "eight weeks of failure".
                                        if (hours == null) WidgetColors.Surface else WidgetColors.Track,
                                    ),
                            ) {}
                        }
                        repeat(filled) {
                            Box(
                                modifier = GlanceModifier
                                    .defaultWeight()
                                    .fillMaxWidth()
                                    .background(WidgetColors.Fill),
                            ) {}
                        }
                        Text(
                            text = "${index + 1}",
                            style = TextStyle(
                                color = if (index + 1 == data.week) WidgetColors.Ink else WidgetColors.InkFaint,
                                fontSize = 8.sp(),
                                fontWeight = if (index + 1 == data.week) FontWeight.Bold else FontWeight.Normal,
                            ),
                        )
                    }
                }
            }
        }
    }
}

    private companion object {
        /**
         * Resolution of a weighted meter. Twenty units puts the tick within
         * 2.5% of its true position, which at widget width is under a pixel.
         */
        const val SEGMENTS = 20

        /** Vertical resolution of a strip column. */
        /**
         * Cells in one week's bar.
         *
         * One fewer than the container limit, because the week number sits in
         * the same column: ten cells plus a label is eleven children, which is
         * the crash this is here to avoid.
         */
        const val STRIP_UNITS = ChartMath.MAX_CONTAINER_CHILDREN - 1

        val SHORT = DpSize(250.dp, 110.dp)
        val TALL = DpSize(250.dp, 180.dp)

        /** Percentage to cell index, rounded to nearest rather than truncated. */
        fun cells(pct: Int): Int =
            ((pct.coerceIn(0, 100) * SEGMENTS + 50) / 100).coerceIn(0, SEGMENTS)
    }
}

class QuarterProgressReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = QuarterProgressWidget()
}
