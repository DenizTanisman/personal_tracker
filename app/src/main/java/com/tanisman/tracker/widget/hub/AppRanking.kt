package com.tanisman.tracker.widget.hub

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.tanisman.tracker.widget.entry

/**
 * The five apps actually reached for (contract §6.2).
 *
 * **Launch count, not foreground time.** Time promotes whatever stays open
 * longest — a video app, a book — which is not the same as what the user
 * reaches for. `ACTIVITY_RESUMED` counted over a week is the question the row
 * is asking.
 *
 * **Removal expires by itself.** Removing an app takes it out of the row and
 * promotes the sixth; when the removed app drops out of the top five on its own
 * merits, the removal lapses and the natural five return. Nothing has to be
 * un-hidden, because an explicit unhide is a list the user has to remember they
 * curated — and would have to curate again the next time their habits changed.
 *
 * **The ranking stays in memory.** Only the five visible package names reach
 * the cache, and no package name is ever written to a log: logcat output here
 * turns the ranking into a behaviour profile of the phone's owner (contract §8).
 */
object AppRanking {

    /** How many the row shows. */
    const val SLOTS = 5

    /**
     * The rule, with the platform taken out so it can be tested.
     *
     * @param ranked every launchable package, most reached for first
     * @param hidden the packages the user removed
     * @return the packages to show, and the removals that are still in force
     */
    fun apply(ranked: List<String>, hidden: Set<String>): Result {
        // A removal lapses the moment its package is no longer in the top five
        // it was removed from — that is what makes it self-expiring rather than
        // permanent.
        val stillHidden = hidden.filter { ranked.indexOf(it).let { i -> i in 0 until SLOTS } }.toSet()
        val visible = ranked.filterNot { it in stillHidden }.take(SLOTS)
        return Result(visible, stillHidden)
    }

    data class Result(val visible: List<String>, val hidden: Set<String>)

    /**
     * The row as it should be drawn now.
     *
     * Returns an empty list rather than throwing when the usage permission has
     * not been granted: the section says so on screen, which is a better answer
     * than a widget that fails to draw.
     */
    suspend fun visible(context: Context): List<HubData.AppEntry> = runCatching {
        val ranked = rankByLaunches(context)
        if (ranked.isEmpty()) return emptyList()
        val config = entry(context).configRepository().current()
        val result = apply(ranked.map { it.first }, config.widgetHiddenApps.toSet())

        // The lapsed removals are written back, so a removal that expired does
        // not sit in config for ever waiting to surprise someone.
        if (result.hidden != config.widgetHiddenApps.toSet()) {
            runCatching {
                entry(context).configRepository()
                    .save(config.copy(widgetHiddenApps = result.hidden.toList()))
            }
        }

        val packages = context.packageManager
        val counts = ranked.toMap()
        result.visible.map { name ->
            HubData.AppEntry(
                packageName = name,
                label = runCatching {
                    packages.getApplicationLabel(
                        packages.getApplicationInfo(name, 0),
                    ).toString()
                }.getOrDefault(name.substringAfterLast('.')),
                launches = counts[name] ?: 0,
            )
        }
    }.getOrDefault(emptyList())

    /** Launchable packages ordered by how often they were opened this week. */
    private fun rankByLaunches(context: Context): List<Pair<String, Int>> {
        val usage = context.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val now = System.currentTimeMillis()
        val events = usage.queryEvents(now - WINDOW_MS, now)
        val counts = mutableMapOf<String, Int>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                counts[event.packageName] = (counts[event.packageName] ?: 0) + 1
            }
        }
        if (counts.isEmpty()) return emptyList()

        val launchable = launchablePackages(context)
        return counts
            .filterKeys { it in launchable && it != context.packageName }
            .entries
            .sortedByDescending { it.value }
            .map { it.key to it.value }
    }

    private fun launchablePackages(context: Context): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return context.packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo?.packageName }
            .toSet()
    }

    /** A week. Long enough to be a habit, short enough to follow one changing. */
    private const val WINDOW_MS = 7L * 24 * 60 * 60 * 1000
}
