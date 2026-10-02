package com.tanisman.tracker.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pushes a widget update after any state change that a widget shows.
 *
 * Called from the action receivers and the day screen rather than on a timer:
 * M10's acceptance criterion is an update within five seconds of a state
 * change, and polling for that would keep the process awake all day.
 *
 * The countdown is deliberately absent from [refreshAll]. Nothing a block event
 * does can change how many days are left until an exam, and re-rendering four
 * widgets when three of them cannot have changed is three wake-ups bought for
 * nothing. It is refreshed by the midnight rollover, which is the only thing
 * that moves it.
 */
@Singleton
class WidgetRefresher @Inject constructor() {

    suspend fun refreshAll(context: Context) {
        // The hub first, because it can hold every one of the others as a
        // section: a refresh that reached the four single widgets and not the
        // container would redraw the small copies of a figure and leave the
        // large one showing yesterday's.
        runCatching { com.tanisman.tracker.widget.hub.HubWidget().updateAll(context) }
        runCatching { DayPlanWidget().updateAll(context) }
        runCatching { QuarterProgressWidget().updateAll(context) }
        runCatching { WeekWidget().updateAll(context) }
        runCatching { CountdownWidget().updateAll(context) }
    }

    suspend fun hasWidgets(context: Context): Boolean {
        val manager = GlanceAppWidgetManager(context)
        return manager.getGlanceIds(
            com.tanisman.tracker.widget.hub.HubWidget::class.java,
        ).isNotEmpty() ||
            manager.getGlanceIds(DayPlanWidget::class.java).isNotEmpty() ||
            manager.getGlanceIds(QuarterProgressWidget::class.java).isNotEmpty() ||
            manager.getGlanceIds(WeekWidget::class.java).isNotEmpty() ||
            manager.getGlanceIds(CountdownWidget::class.java).isNotEmpty()
    }
}
