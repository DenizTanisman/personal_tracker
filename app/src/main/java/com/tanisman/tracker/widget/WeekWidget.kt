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

/**
 * The week widget.
 *
 * Answers *how is this week being executed* with two numbers and seven columns.
 *
 * The two numbers are **never combined**. Plan adherence and hours worked
 * measure different things and a week can score well on one and badly on the
 * other — forty percent adherence with forty-five logged hours is a real week,
 * and averaging it into a single "productivity" figure destroys the only two
 * facts that were worth having. They sit side by side, each with its own units.
 *
 * Adherence counts only blocks whose end time has passed. A denominator of
 * "every block this week" reads near zero every Monday morning, and a number
 * that begins at failure is one people stop looking at by Wednesday.
 */
class WeekWidget : GlanceAppWidget() {

    /** The small size keeps the two tiles and drops the columns. */
    override val sizeMode = SizeMode.Responsive(setOf(TILES_ONLY, FULL))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = loadWeek(context)
        provideContent {
            val size = LocalSize.current
            GlanceTheme { Body(data, showColumns = size.width >= FULL.width) }
        }
    }

    @Composable
    private fun Body(data: WeekData, showColumns: Boolean) {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(WidgetColors.Surface)
                .cornerRadius(18.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .clickable(actionRunCallback<OpenDayAction>()),
        ) {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = data.label,
                    maxLines = 1,
                    style = TextStyle(
                        color = WidgetColors.Ink,
                        fontSize = 12.sp(),
                        fontWeight = FontWeight.Bold,
                    ),
                    modifier = GlanceModifier.defaultWeight(),
                )
                Text(
                    text = "şu ana kadar",
                    style = TextStyle(color = WidgetColors.InkMuted, fontSize = 9.sp()),
                )
            }
            Spacer(GlanceModifier.height(6.dp))

            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Tile(
                    label = "Plana uyum",
                    // A dash, not "0%". On Monday at 09:00 nothing has ended,
                    // and zero would be a lie in the direction that makes the
                    // widget useless.
                    value = data.adherencePct?.let { "%$it" } ?: "—",
                    detail = if (data.adherenceElapsed == 0) {
                        "henüz blok bitmedi"
                    } else {
                        "${data.adherenceDone}/${data.adherenceElapsed} blok"
                    },
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(GlanceModifier.width(10.dp))
                Column(modifier = GlanceModifier.defaultWeight()) {
                    val total = data.plannedHours + data.unplannedHours
                    Tile(
                        label = "Çalışılan saat",
                        value = hours(total),
                        detail = "/ ${hours(data.budgetHours)} s",
                        modifier = GlanceModifier.fillMaxWidth(),
                    )
                    Spacer(GlanceModifier.height(3.dp))
                    // Two segments of the same blue ramp: planned work in the
                    // fill colour, unplanned in a lighter step. Both are work
                    // that happened, which is why neither is a warning colour.
                    SplitMeter(data.plannedHours, data.unplannedHours, data.budgetHours)
                }
            }

            if (showColumns) {
                Spacer(GlanceModifier.height(8.dp))
                DayColumns(data)
                Spacer(GlanceModifier.height(4.dp))
                Legend()
            }

            // At most one line, and only when there is something to say. No
            // signal means the columns get the space rather than a placeholder
            // reading "everything is fine".
            data.signal?.let { signal ->
                Spacer(GlanceModifier.height(5.dp))
                Row(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${WidgetGlyphs.SIGNAL} ",
                        style = TextStyle(color = WidgetColors.Warning, fontSize = 10.sp()),
                    )
                    Text(
                        text = signal,
                        maxLines = 2,
                        style = TextStyle(color = WidgetColors.Ink, fontSize = 10.sp()),
                    )
                }
            }
        }
    }

    @Composable
    private fun Tile(label: String, value: String, detail: String, modifier: GlanceModifier) {
        Column(modifier = modifier) {
            Text(
                text = label,
                style = TextStyle(color = WidgetColors.InkMuted, fontSize = 10.sp()),
            )
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = value,
                    style = TextStyle(
                        color = WidgetColors.Ink,
                        fontSize = 20.sp(),
                        fontWeight = FontWeight.Bold,
                    ),
                )
                Spacer(GlanceModifier.width(4.dp))
                Text(
                    text = detail,
                    maxLines = 1,
                    style = TextStyle(color = WidgetColors.InkMuted, fontSize = 10.sp()),
                )
            }
        }
    }

    @Composable
    private fun SplitMeter(planned: Double, unplanned: Double, budget: Double) {
        val plannedCells = cells(planned, budget)
        val unplannedCells = (cells(planned + unplanned, budget) - plannedCells).coerceAtLeast(0)
        Box(modifier = GlanceModifier.fillMaxWidth().height(6.dp)) {
            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(WidgetColors.Track)
                    .cornerRadius(3.dp),
            ) {}
            // Twenty segments in two groups of ten, because a Row holds ten
            // children and the eleventh fails the whole widget. Equal groups of
            // equal weight draw the same as one flat row of twenty.
            Row(modifier = GlanceModifier.fillMaxSize()) {
                var drawn = 0
                ChartMath.evenGroups(SEGMENTS).forEach { size ->
                    val start = drawn
                    drawn += size
                    Row(modifier = GlanceModifier.defaultWeight().fillMaxHeight()) {
                        repeat(size) { offset ->
                            val index = start + offset
                            Box(
                                modifier = GlanceModifier
                                    .defaultWeight()
                                    .fillMaxHeight()
                                    .then(
                                        when {
                                            index < plannedCells ->
                                                GlanceModifier.background(WidgetColors.Fill)
                                            index < plannedCells + unplannedCells ->
                                                GlanceModifier.background(WidgetColors.FillLight)
                                            else -> GlanceModifier
                                        },
                                    ),
                            ) {}
                        }
                    }
                }
            }
        }
    }

    /**
     * One stacked column per day, in minutes.
     *
     * Bottom to top: done, missed, still owed. A block that was carried counts
     * its minutes exactly once, on the day it now lives — the day it left shows
     * a `devretti` badge under the label instead of a segment, because counting
     * it in both places would let one block inflate a week by four days of
     * work.
     */
    @Composable
    private fun DayColumns(data: WeekData) {
        val max = data.maxColumnMinutes
        Row(modifier = GlanceModifier.fillMaxWidth().height(52.dp)) {
            data.days.forEach { day ->
                val (done, missed, planned) = ChartMath.columnFractions(
                    day.doneMin, day.missedMin, day.plannedMin, max,
                )
                Column(
                    modifier = GlanceModifier.defaultWeight().fillMaxHeight().padding(horizontal = 1.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val doneCells = (done * COLUMN_UNITS).toInt()
                    val missedCells = (missed * COLUMN_UNITS).toInt()
                    val plannedCells = (planned * COLUMN_UNITS).toInt()
                    val empty = (COLUMN_UNITS - doneCells - missedCells - plannedCells).coerceAtLeast(0)
                    repeat(empty) { Cell(null) }
                    repeat(plannedCells) { Cell(WidgetColors.Track) }
                    repeat(missedCells) { Cell(WidgetColors.Critical) }
                    repeat(doneCells) { Cell(WidgetColors.Fill) }
                }
            }
        }
        Row(modifier = GlanceModifier.fillMaxWidth().padding(top = 2.dp)) {
            data.days.forEach { day ->
                Column(
                    modifier = GlanceModifier.defaultWeight(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = day.label,
                        style = TextStyle(
                            color = if (day.isToday) WidgetColors.Ink else WidgetColors.InkFaint,
                            fontSize = 9.sp(),
                            fontWeight = if (day.isToday) FontWeight.Bold else FontWeight.Normal,
                        ),
                    )
                    if (day.carriedAway > 0) {
                        Text(
                            text = "${day.carriedAway} devretti",
                            maxLines = 1,
                            style = TextStyle(color = WidgetColors.Deferred, fontSize = 7.sp()),
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun Cell(colour: ColorProvider?) {
        Box(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(COLUMN_CELL_H.dp)
                .then(if (colour != null) GlanceModifier.background(colour) else GlanceModifier),
        ) {}
    }

    /** Always visible. A stacked chart whose key is somewhere else is a puzzle. */
    @Composable
    private fun Legend() {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LegendItem(WidgetColors.Fill, "yapıldı")
            LegendItem(WidgetColors.Critical, "kaçtı")
            LegendItem(WidgetColors.Track, "planlı")
            LegendItem(WidgetColors.FillLight, "plan dışı")
        }
    }

    @Composable
    private fun LegendItem(colour: ColorProvider, label: String) {
        Row(
            modifier = GlanceModifier.padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = GlanceModifier
                    .width(7.dp)
                    .height(7.dp)
                    .background(colour)
                    .cornerRadius(2.dp),
            ) {}
            Spacer(GlanceModifier.width(3.dp))
            Text(text = label, style = TextStyle(color = WidgetColors.InkMuted, fontSize = 8.sp()))
        }
    }

    private companion object {
        const val SEGMENTS = 20
        /**
         * Cells in one day's column.
         *
         * Ten, not thirteen, because a `RemoteViews` container holds ten
         * children and the eleventh fails the whole widget. Ten cells is a 10%
         * resolution on a bar that is 52dp tall — a difference nobody can see,
         * against a widget that did not draw at all.
         */
        const val COLUMN_UNITS = ChartMath.MAX_CONTAINER_CHILDREN
        const val COLUMN_CELL_H = 4

        val TILES_ONLY = DpSize(140.dp, 110.dp)
        val FULL = DpSize(250.dp, 110.dp)

        fun cells(value: Double, budget: Double): Int =
            (ChartMath.barFraction(value, budget) * SEGMENTS).toInt().coerceIn(0, SEGMENTS)

        fun hours(value: Double): String = "%,.1f".format(value).replace('.', ',')
    }
}

class WeekReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = WeekWidget()
}
