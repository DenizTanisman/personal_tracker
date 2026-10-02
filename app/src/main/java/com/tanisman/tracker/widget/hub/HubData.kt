package com.tanisman.tracker.widget.hub

import android.content.Context
import com.tanisman.tracker.data.db.entity.WidgetCategoryEntity
import com.tanisman.tracker.widget.CountdownData
import com.tanisman.tracker.widget.DayPlanData
import com.tanisman.tracker.widget.QuarterData
import com.tanisman.tracker.widget.WeekData
import com.tanisman.tracker.widget.entry
import com.tanisman.tracker.widget.loadCountdown
import com.tanisman.tracker.widget.loadDayPlan
import com.tanisman.tracker.widget.loadQuarter
import com.tanisman.tracker.widget.loadWeek
import java.time.LocalDate

/**
 * Everything the hub draws, loaded before anything is drawn.
 *
 * The widget holds no business logic (contract §2): every figure on screen is
 * prepared here, in `provideGlance`'s suspending half, and handed to the
 * renderer. Laying out a widget is not a place to be running SQL, and Glance
 * would not let it await one anyway.
 *
 * **Only what is on screen is loaded.** A layout with no quarter section does
 * not pay for the quarter query. This matters more here than in the single
 * widgets: the hub can hold eight sections, and loading all of them regardless
 * would make an info-only widget as expensive as a full one.
 */
object HubData {

    data class Money(val cash: Long, val committed: Long, val headroom: Long)

    data class Loaded(
        val dayPlan: DayPlanData? = null,
        val quarter: QuarterData? = null,
        val week: WeekData? = null,
        val countdown: CountdownData? = null,
        val money: Money? = null,
        val info: InfoData? = null,
        val apps: List<AppEntry> = emptyList(),
        val categories: List<WidgetCategoryEntity> = emptyList(),
    )

    /** One app in the row, with what the ranking knows about it. */
    data class AppEntry(val packageName: String, val label: String, val launches: Int)

    suspend fun load(context: Context, sections: List<HubLayout.Section>): Loaded {
        val types = sections.map { it.type }.toSet()
        return Loaded(
            dayPlan = if (SectionType.DAY_PLAN in types) {
                runCatching { loadDayPlan(context, null) }.getOrNull()
            } else {
                null
            },
            quarter = if (SectionType.QUARTER in types) {
                runCatching { loadQuarter(context) }.getOrNull()
            } else {
                null
            },
            week = if (SectionType.WEEKLY in types) {
                runCatching { loadWeek(context) }.getOrNull()
            } else {
                null
            },
            countdown = if (SectionType.COUNTDOWN in types) {
                runCatching { loadCountdown(context, countdownIdOf(sections)) }.getOrNull()
            } else {
                null
            },
            money = if (SectionType.BUDGET in types) loadMoney(context) else null,
            info = if (SectionType.INFO in types) InfoData.load(context) else null,
            apps = if (SectionType.APP_ROW in types) AppRanking.visible(context) else emptyList(),
            categories = if (SectionType.CATEGORY_ROW in types) {
                runCatching { entry(context).widgetLayouts().let { _ ->
                    entry(context).database().widgets().categoriesOnce()
                } }.getOrDefault(emptyList())
            } else {
                emptyList()
            },
        )
    }

    /** The countdown a section was configured with, if it names one. */
    private fun countdownIdOf(sections: List<HubLayout.Section>): String? = null

    private suspend fun loadMoney(context: Context): Money? = runCatching {
        val state = entry(context).moneyRepository().state(LocalDate.now())
        Money(cash = state.cash, committed = state.commitments, headroom = state.headroom)
    }.getOrNull()
}
