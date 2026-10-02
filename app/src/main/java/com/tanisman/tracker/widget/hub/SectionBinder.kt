package com.tanisman.tracker.widget.hub

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceModifier
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.tanisman.tracker.ui.common.Money
import com.tanisman.tracker.widget.ChartMath
import com.tanisman.tracker.widget.DayPlanLayout
import com.tanisman.tracker.widget.WidgetColors
import com.tanisman.tracker.widget.sp

/**
 * One section, drawn at the height the weights gave it (contract §6).
 *
 * Every section takes the same three things — its height, the widget's width
 * and the already-loaded data — and none of them reads anything. A section that
 * went back to the database at draw time would make the hub's cost depend on
 * how many sections it holds, which is exactly what the loader avoids.
 *
 * A section with no data does not disappear. It says why, because a gap where a
 * section used to be reads as a bug, and "takvim izni yok" is something the
 * user can act on.
 */
object SectionBinder {

    @Composable
    fun Render(
        section: HubLayout.Section,
        heightDp: Int,
        widthDp: Int,
        data: HubData.Loaded,
    ) {
        Box(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(heightDp.dp)
                .background(WidgetColors.SurfaceTint)
                .cornerRadius(12.dp)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            when (section.type) {
                SectionType.INFO -> InfoSection(data.info, widthDp)
                SectionType.APP_ROW -> AppRowSection(data.apps)
                SectionType.CATEGORY_ROW -> CategorySection(data)
                SectionType.DAY_PLAN -> DayPlanSection(data, heightDp, widthDp)
                SectionType.QUARTER -> QuarterSection(data)
                SectionType.WEEKLY -> WeekSection(data)
                SectionType.COUNTDOWN -> CountdownSection(data)
                SectionType.BUDGET -> BudgetSection(data)
            }
        }
        Spacer(GlanceModifier.height(4.dp))
    }

    /**
     * What an empty section looks like.
     *
     * It fills the section rather than sitting as one line at the top, so the
     * whole area is the tap target — the user reaches for the empty space, not
     * for the sentence in it — and the section does not read as a rendering
     * failure with text stranded in a corner.
     */
    @Composable
    private fun EmptyTap(text: String) {
        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .clickable(actionRunCallback<OpenEditorAction>()),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = TextStyle(color = WidgetColors.InkFaint, fontSize = 11.sp()),
                maxLines = 2,
            )
        }
    }

    // ------------------------------------------------------------------ info

    @Composable
    private fun InfoSection(info: InfoData?, widthDp: Int) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // The clock is a TextClock: the platform ticks it with no work from
            // the app, so the widget never has to refresh just to stay honest
            // about the time.
            Box(modifier = GlanceModifier.defaultWeight()) {
                androidx.glance.appwidget.AndroidRemoteViews(
                    remoteViews = android.widget.RemoteViews(
                        androidx.glance.LocalContext.current.packageName,
                        com.tanisman.tracker.R.layout.widget_clock,
                    ),
                )
            }
            Box(modifier = GlanceModifier.defaultWeight()) {
                Column {
                    Text(
                        text = info?.weather?.let {
                            "${it.look.glyph} ${"%.0f".format(it.temperatureC)}°"
                        } ?: "·",
                        style = TextStyle(
                            color = WidgetColors.Ink,
                            fontSize = 16.sp(),
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                    Text(
                        // Never the glyph alone: a sun and a haze are two
                        // yellow circles at this size.
                        text = info?.weather?.look?.label ?: info?.weatherNote.orEmpty(),
                        style = TextStyle(color = WidgetColors.InkFaint, fontSize = 9.sp()),
                        maxLines = 1,
                    )
                }
            }
            Box(modifier = GlanceModifier.defaultWeight()) {
                Column {
                    Text(
                        text = info?.nextEvent?.when_ ?: "—",
                        style = TextStyle(
                            color = WidgetColors.Ink,
                            fontSize = 13.sp(),
                            fontWeight = FontWeight.Medium,
                        ),
                        maxLines = 1,
                    )
                    Text(
                        text = info?.nextEvent?.title ?: "takvimde bir şey yok",
                        style = TextStyle(color = WidgetColors.InkFaint, fontSize = 9.sp()),
                        maxLines = 1,
                    )
                }
            }
        }
    }

    // --------------------------------------------------------------- app row

    @Composable
    private fun AppRowSection(apps: List<HubData.AppEntry>) {
        if (apps.isEmpty()) {
            EmptyTap("Kullanım izni yok — dokun, ayarla")
            return
        }
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            apps.forEach { app ->
                Box(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .clickable(
                            actionRunCallback<LaunchAppAction>(
                                androidx.glance.action.actionParametersOf(
                                    HubActions.PACKAGE to app.packageName,
                                ),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = app.label.take(8),
                        style = TextStyle(color = WidgetColors.Ink, fontSize = 10.sp()),
                        maxLines = 1,
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------- category

    @Composable
    private fun CategorySection(data: HubData.Loaded) {
        val categories = data.categories
        if (categories.isEmpty()) {
            EmptyTap("Kategori yok — dokun, uygulama seç")
            return
        }
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // Three to a page (§6.3); paging is by tap, because RemoteViews has
            // no pager and a swipe belongs to the launcher.
            categories.take(3).forEach { category ->
                Box(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .clickable(
                            actionRunCallback<OpenFolderAction>(
                                androidx.glance.action.actionParametersOf(
                                    HubActions.CATEGORY to category.id,
                                ),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = category.title.take(10),
                        style = TextStyle(color = WidgetColors.Ink, fontSize = 11.sp()),
                        maxLines = 1,
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------- day plan

    @Composable
    private fun DayPlanSection(data: HubData.Loaded, heightDp: Int, widthDp: Int) {
        val plan = data.dayPlan
        if (plan == null || plan.rows.isEmpty()) {
            EmptyTap(
                if (plan?.hasPlan == true) "Bugün için kalan blok yok" else "Bu hafta yüklenmemiş",
            )
            return
        }
        val layout = DayPlanLayout.fit(plan.rows, widthDp, heightDp)
        Column(modifier = GlanceModifier.fillMaxWidth()) {
            ChartMath.inEvenGroups(layout.slots).forEach { group ->
                Column(modifier = GlanceModifier.fillMaxWidth()) {
                    group.forEach { slot ->
                        Row(modifier = GlanceModifier.fillMaxWidth()) {
                            Text(
                                text = slot.row.time,
                                style = TextStyle(color = WidgetColors.InkMuted, fontSize = 10.sp()),
                            )
                            Spacer(GlanceModifier.height(1.dp))
                            Text(
                                text = "  ${slot.row.title}",
                                style = TextStyle(color = WidgetColors.Ink, fontSize = 11.sp()),
                                maxLines = 1,
                                modifier = GlanceModifier.defaultWeight(),
                            )
                        }
                    }
                }
            }
            if (layout.hasMore) {
                Text(
                    text = "+${layout.hidden} daha",
                    style = TextStyle(color = WidgetColors.InkFaint, fontSize = 9.sp()),
                )
            }
        }
    }

    // ---------------------------------------------------------- plan figures

    @Composable
    private fun QuarterSection(data: HubData.Loaded) {
        val quarter = data.quarter
        Column {
            Text(
                text = "Çeyrek",
                style = TextStyle(color = WidgetColors.InkFaint, fontSize = 9.sp()),
            )
            Text(
                text = if (quarter == null || quarter.subjects.isEmpty()) {
                    "quarter.yaml yüklenmedi"
                } else {
                    "${quarter.subjects.size} konu · ${quarter.behindCount} geride"
                },
                style = TextStyle(color = WidgetColors.Ink, fontSize = 13.sp()),
                maxLines = 1,
            )
        }
    }

    @Composable
    private fun WeekSection(data: HubData.Loaded) {
        val week = data.week
        Column {
            Text("Hafta", style = TextStyle(color = WidgetColors.InkFaint, fontSize = 9.sp()))
            Text(
                text = week?.let { "%d%% uyum".format(it.adherencePct) } ?: "—",
                style = TextStyle(color = WidgetColors.Ink, fontSize = 13.sp()),
                maxLines = 1,
            )
        }
    }

    @Composable
    private fun CountdownSection(data: HubData.Loaded) {
        val countdown = data.countdown
        Column {
            Text(
                text = countdown?.label ?: "Geri sayım",
                style = TextStyle(color = WidgetColors.InkFaint, fontSize = 9.sp()),
                maxLines = 1,
            )
            Text(
                text = when {
                    countdown == null || countdown.unconfigured -> "ayarlanmadı"
                    else -> "${countdown.days} gün"
                },
                style = TextStyle(
                    color = WidgetColors.Ink,
                    fontSize = 18.sp(),
                    fontWeight = FontWeight.Bold,
                ),
            )
        }
    }

    @Composable
    private fun BudgetSection(data: HubData.Loaded) {
        val money = data.money
        Column {
            Text(
                text = "Harcanabilir",
                style = TextStyle(color = WidgetColors.InkFaint, fontSize = 9.sp()),
            )
            Text(
                text = money?.let { Money.format(it.headroom) } ?: "—",
                style = TextStyle(
                    color = if ((money?.headroom ?: 0) < 0) WidgetColors.Critical else WidgetColors.Ink,
                    fontSize = 16.sp(),
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
        }
    }
}
