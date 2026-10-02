package com.tanisman.tracker.widget.hub

/**
 * What a section shows (widget contract §4).
 *
 * A closed set, stored by name. The name is what goes in the log and in Room,
 * so it is part of the data format: renaming one of these is a migration, not
 * a rename.
 */
enum class SectionType(val wire: String, val label: String) {
    /** Clock, weather and calendar, three slots to a page. */
    INFO("info", "Bilgi"),

    /** The five apps reached for most, with a self-expiring removal. */
    APP_ROW("app_row", "Uygulamalar"),

    /** Folders of apps, three to a page. */
    CATEGORY_ROW("category_row", "Kategoriler"),

    QUARTER("quarter", "Çeyrek"),
    WEEKLY("weekly", "Hafta"),
    COUNTDOWN("countdown", "Geri sayım"),
    DAY_PLAN("day_plan", "Gün planı"),
    BUDGET("budget", "Bütçe"),
    ;

    companion object {
        fun from(wire: String?): SectionType? = entries.firstOrNull { it.wire == wire }
    }
}
