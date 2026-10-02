package com.tanisman.tracker.data.contracts

import android.content.Context

/**
 * Week contracts that ship inside the APK.
 *
 * The normal path for a plan is: written in chat, saved as a file, picked from
 * storage. That path is fine and stays the primary one. This exists because
 * these weeks are already written, already validated, and asking the user to
 * copy nineteen YAML documents out of a chat and into a file picker to get their
 * own schedule into their own app is friction for no benefit.
 *
 * They go through **exactly the same parser and the same preview** as a file
 * from storage. A bundled plan is not trusted more than a typed one: if one of
 * these ever stopped validating, it would be rejected on screen with every rule
 * it broke, like anything else. The only thing being bundled changes is where
 * the bytes came from.
 */
object BundledPlans {

    /**
     * @param week the ISO week id, which is also the file name
     * @param label what the import screen shows
     * @param note the one line of context that is not derivable from the file
     */
    data class Entry(
        val week: String,
        val label: String,
        val note: String,
        val assetPath: String,
    )

    /**
     * Whatever YAML sits in `assets/plans/`, in file order.
     *
     * Discovered rather than listed: a week contract is personal — it is
     * someone's lectures, meals and commute — so none ship with the source.
     * Drop files in that folder and they appear here, through the same parser
     * and the same preview a file from storage goes through. A bundled plan is
     * not trusted more than a typed one.
     */
    fun all(context: Context): List<Entry> = runCatching {
        context.assets.list("plans").orEmpty()
            .filter { it.endsWith(".yaml") }
            .sorted()
            .map { name ->
                val week = name.removeSuffix(".yaml")
                Entry(week = week, label = week, note = "", assetPath = "plans/$name")
            }
    }.getOrDefault(emptyList())

    /** The line under the button: what the bundled set covers, if anything. */
    fun span(context: Context): String {
        val weeks = all(context)
        return if (weeks.isEmpty()) {
            "Hazır plan yok — assets/plans klasörüne YAML koyarak doldurulur"
        } else {
            "${weeks.first().week} – ${weeks.last().week}"
        }
    }

    /** @return the raw YAML, or null when the asset is missing from the build. */
    fun read(context: Context, entry: Entry): String? = runCatching {
        context.assets.open(entry.assetPath).use { it.readBytes().toString(Charsets.UTF_8) }
    }.getOrNull()
}
