package com.tanisman.tracker.widget.hub

import android.content.Context
import android.content.Intent
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import com.tanisman.tracker.widget.entry

/**
 * The parameters a tap carries.
 *
 * The callbacks themselves are **top-level classes below**, not members of this
 * object. Glance resolves a callback by name through `Class.forName`, and a
 * nested class's canonical name separates the outer and inner names with a dot
 * where the JVM wants a `$` — so a nested callback compiles, ships, and then
 * throws `ClassNotFoundException` the first time anybody taps it.
 */
object HubActions {
    val PACKAGE = ActionParameters.Key<String>("package")
    val CATEGORY = ActionParameters.Key<String>("category")
    val SLOT = ActionParameters.Key<String>("slot")
}

/** Open another app by package name. */
class LaunchAppAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val name = parameters[HubActions.PACKAGE] ?: return
        DeepLinkResolver.launchPackage(context, name)
    }
}

/** Open a folder of apps as a transparent activity over the launcher. */
class OpenFolderAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val id = parameters[HubActions.CATEGORY] ?: return
        runCatching {
            context.startActivity(
                FolderActivity.intentFor(context, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/** Open whatever an info slot points at. */
class OpenSlotAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        DeepLinkResolver.open(context, parameters[HubActions.SLOT] ?: return)
    }
}

/**
 * Open the widget editor.
 *
 * What an empty section does when tapped. A section that says "kategori yok"
 * and then ignores the tap is a dead end: the user is looking at the thing they
 * want to change, and the gesture they reach for is touching it.
 */
class OpenEditorAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.putExtra(
            com.tanisman.tracker.notify.Notifications.EXTRA_OPEN_ROUTE,
            com.tanisman.tracker.ui.nav.Routes.WIDGETS,
        )
        runCatching { context.startActivity(intent) }
    }
}

/**
 * Where a slot goes.
 *
 * Two of the three have a standard action and need no configuration. Weather
 * has none — Android has no weather intent and the target is a user setting —
 * so it falls back to the app's own screen rather than failing silently
 * (contract §6.1).
 */
object DeepLinkResolver {

    const val SLOT_CLOCK = "clock"
    const val SLOT_WEATHER = "weather"
    const val SLOT_CALENDAR = "calendar"

    suspend fun open(context: Context, slot: String) {
        when (slot) {
            SLOT_CLOCK -> start(context, Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS))
            SLOT_CALENDAR -> start(
                context,
                Intent(Intent.ACTION_VIEW).apply {
                    data = android.net.Uri.parse(
                        "content://com.android.calendar/time/${System.currentTimeMillis()}",
                    )
                },
            )
            SLOT_WEATHER -> {
                val chosen = runCatching {
                    entry(context).configRepository().current().widgetDeepLinks[SLOT_WEATHER]
                }.getOrNull()
                if (chosen != null) launchPackage(context, chosen) else openApp(context)
            }
            else -> openApp(context)
        }
    }

    fun launchPackage(context: Context, packageName: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (intent == null) {
            // Uninstalled since it was chosen. Opening this app's own screen is
            // a worse answer than the right app and a much better one than a
            // tile that does nothing.
            openApp(context)
            return
        }
        start(context, intent)
    }

    private fun openApp(context: Context) {
        context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.let { start(context, it) }
    }

    private fun start(context: Context, intent: Intent) {
        runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
