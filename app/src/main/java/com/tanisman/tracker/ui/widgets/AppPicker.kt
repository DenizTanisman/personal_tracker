package com.tanisman.tracker.ui.widgets

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * The apps on the phone that can actually be opened.
 *
 * Queried rather than stored: an app list cached in the database is a list that
 * is wrong the first time something is installed, and the only thing worse than
 * a folder missing an app is a folder holding one that is gone.
 */
object AppPicker {

    data class Installed(val packageName: String, val label: String)

    fun installed(context: Context): List<Installed> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val manager = context.packageManager
        return manager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { resolved ->
                val name = resolved.activityInfo?.packageName ?: return@mapNotNull null
                if (name == context.packageName) return@mapNotNull null
                Installed(
                    packageName = name,
                    label = runCatching {
                        resolved.loadLabel(manager).toString()
                    }.getOrDefault(name.substringAfterLast('.')),
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }
}
