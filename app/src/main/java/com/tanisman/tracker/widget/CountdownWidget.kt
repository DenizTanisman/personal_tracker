package com.tanisman.tracker.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle

/**
 * A countdown to a date the user typed.
 *
 * One instance per date, so several can sit side by side — Sınav on one, a
 * hand-in on another. The date lives in the event log rather than in the
 * launcher's widget options, because a countdown someone typed is theirs and a
 * restore does not bring widget options back.
 *
 * **Neutral colours only.** A countdown is not a status: nineteen days is
 * neither good nor bad, and it depends entirely on how much work is left, which
 * this widget does not know. Turning it red at some arbitrary threshold would
 * be the widget inventing an opinion — and would spend the one colour that has
 * to keep meaning "something is wrong" everywhere else.
 *
 * Days are local calendar days with no time-of-day component, so a countdown
 * does not tick from 2 to 1 because it happens to be the evening.
 */
class CountdownWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(TINY, WIDE, LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val stored = runCatching {
            androidx.glance.appwidget.state.getAppWidgetState(
                context,
                androidx.glance.state.PreferencesGlanceStateDefinition,
                id,
            )[KEY_COUNTDOWN_ID]
        }.getOrNull()
        val data = loadCountdown(context, stored)
        provideContent {
            val size = LocalSize.current
            val countdownId = currentState<Preferences>()[KEY_COUNTDOWN_ID]
            GlanceTheme {
                Body(
                    data = data,
                    countdownId = countdownId,
                    compact = size.width < WIDE.width,
                    tall = size.height >= LARGE.height,
                )
            }
        }
    }

    @Composable
    private fun Body(data: CountdownData, countdownId: String?, compact: Boolean, tall: Boolean) {
        val open = actionStartActivity<CountdownConfigActivity>()

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(WidgetColors.Surface)
                .cornerRadius(18.dp)
                .padding(8.dp)
                .clickable(open),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (data.unconfigured || countdownId == null) {
                Text(
                    text = "Tarih seç",
                    style = TextStyle(color = WidgetColors.InkMuted, fontSize = 12.sp()),
                )
                return@Column
            }

            val (number, unit) = label(data.days)

            if (tall) {
                Text(
                    text = data.label,
                    maxLines = 1,
                    style = TextStyle(color = WidgetColors.InkMuted, fontSize = 12.sp()),
                )
                Spacer(GlanceModifier.height(2.dp))
            }
            Text(
                text = number,
                style = TextStyle(
                    color = WidgetColors.Ink,
                    fontSize = (if (tall) 46 else if (compact) 24 else 28).sp(),
                    fontWeight = FontWeight.Bold,
                ),
            )
            Text(
                text = if (tall) "$unit · ${data.targetLabel}" else unit,
                maxLines = 1,
                style = TextStyle(color = WidgetColors.InkFaint, fontSize = (if (compact) 9 else 10).sp()),
            )
            // The 2×1 size has room for the label beside the number; the 1×1
            // does not, and a truncated label is worse than none.
            if (!tall && !compact) {
                Text(
                    text = data.label,
                    maxLines = 1,
                    style = TextStyle(color = WidgetColors.InkMuted, fontSize = 11.sp()),
                )
            }
        }
    }

    /**
     * The last three days read as words rather than numbers.
     *
     * "1 gün" and "Yarın" are the same fact, and the second is the one a person
     * actually thinks in. Past the date it says `Bitti` rather than counting
     * negative days at the user.
     */
    private fun label(days: Int): Pair<String, String> = when {
        days > 1 -> "$days" to "gün kaldı"
        days == 1 -> "Yarın" to ""
        days == 0 -> "Bugün" to ""
        else -> "Bitti" to "${-days} gün önce"
    }

    companion object {
        val KEY_COUNTDOWN_ID: Preferences.Key<String> = stringPreferencesKey("countdown_id")

        val TINY = DpSize(60.dp, 60.dp)
        val WIDE = DpSize(130.dp, 60.dp)
        val LARGE = DpSize(130.dp, 130.dp)

        /**
         * Bind a widget instance to a countdown row, from the configuration
         * activity which knows the `appWidgetId` but not the `GlanceId`.
         */
        suspend fun bind(context: Context, appWidgetId: Int, countdownId: String) {
            val glanceId = GlanceAppWidgetManager(context).getGlanceIdBy(appWidgetId)
            updateAppWidgetState(context, glanceId) { it[KEY_COUNTDOWN_ID] = countdownId }
            CountdownWidget().update(context, glanceId)
        }

        /** The countdown a widget instance is already showing, if any. */
        suspend fun boundId(context: Context, appWidgetId: Int): String? = runCatching {
            val glanceId = GlanceAppWidgetManager(context).getGlanceIdBy(appWidgetId)
            androidx.glance.appwidget.state.getAppWidgetState(
                context,
                androidx.glance.state.PreferencesGlanceStateDefinition,
                glanceId,
            )[KEY_COUNTDOWN_ID]
        }.getOrNull()
    }
}

class CountdownReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CountdownWidget()

    /**
     * A removed instance takes its binding with it, but not the countdown row.
     *
     * Deleting the stored countdown here would lose a date the user typed
     * because they dragged a widget off the screen. The row stays and is
     * offered again next time a countdown widget is added.
     */
    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
    }
}

/** The `AppWidgetManager` extra, spelled out where the configuration activity needs it. */
internal const val EXTRA_APPWIDGET_ID = AppWidgetManager.EXTRA_APPWIDGET_ID
