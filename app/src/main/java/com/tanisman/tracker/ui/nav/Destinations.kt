package com.tanisman.tracker.ui.nav

/** Every screen the app has. Route strings are stable; they appear in deep links. */
object Routes {
    const val DAY = "day"
    const val INBOX = "inbox"
    const val TRIAGE = "triage"
    const val SEARCH = "search"
    const val MONEY = "money"
    const val MONEY_ENTRY = "money/entry"
    const val ALLOCATION = "money/allocation"
    const val INVENTORY = "money/inventory"
    const val FORECAST = "money/forecast"
    const val PEOPLE = "money/people"
    const val PROJECTS = "money/projects"
    const val STATEMENT = "money/statement"
    const val MONEY_GUIDE = "money/guide"
    const val WEEK = "week"
    const val QUARTER = "quarter"
    const val REVIEW = "review"
    const val IMPORT = "import"
    const val SETTINGS = "settings"
    const val WIDGETS = "widgets"

    /**
     * Every route the graph knows.
     *
     * Used to check a route that came from outside — a notification or a
     * widget — before navigating to it. `navigate` on an unknown route throws,
     * and a widget built by an older version of the app is exactly the caller
     * that would pass one.
     */
    val ALL: Set<String> by lazy {
        Routes::class.java.declaredFields
            .filter { it.type == String::class.java }
            .mapNotNull { runCatching { it.isAccessible = true; it.get(Routes) as? String }.getOrNull() }
            .toSet()
    }
    const val DIAGNOSTICS = "settings/diagnostics"
    const val BACKUP = "settings/backup"
}

enum class TopLevel(val route: String, val label: String) {
    DAY(Routes.DAY, "Bugün"),
    INBOX(Routes.INBOX, "Kutu"),
    SEARCH(Routes.SEARCH, "Ara"),
    MONEY(Routes.MONEY, "Para"),
    SETTINGS(Routes.SETTINGS, "Ayarlar"),
}
