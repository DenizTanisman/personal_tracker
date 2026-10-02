package com.tanisman.tracker.widget

import android.content.Context
import android.os.SystemClock
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.tanisman.tracker.R
import com.tanisman.tracker.data.repo.BlockState

/**
 * The day plan widget.
 *
 * Answers one question — *what is waiting, and what is next* — and is built
 * around three rules that each cost something to honour:
 *
 * 1. **Fixed order.** Waiting items first (missed in red, then deferred in
 *    orange), then the block running now, then what is upcoming. A widget that
 *    sorted purely by time would put this morning's missed block above a row
 *    the user has already dealt with and below one they have not.
 * 2. **No scrolling, ever.** See [DayPlanLayout]. Rows are dropped and counted
 *    rather than hidden below a fold.
 * 3. **State is never colour alone.** Every tinted row carries a glyph and a
 *    word. Red (`kaçtı`) and orange (`ertelendi`) are close enough under
 *    deuteranopia that colour cannot separate them.
 *
 * `SizeMode.Exact` rather than `Responsive`: the layout is recomputed at
 * whatever size the launcher gives it, so shrinking the widget by one cell
 * adapts instead of snapping to the next canned size down.
 */
class DayPlanWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // Read here, in the suspending half. `provideContent` is a composable
        // scope and cannot await a database read.
        //
        // The stored state is read twice: once here, because the loader needs
        // to know which completed block to keep, and once inside the content
        // where the composable can observe it.
        val stored = runCatching {
            androidx.glance.appwidget.state.getAppWidgetState(
                context,
                androidx.glance.state.PreferencesGlanceStateDefinition,
                id,
            )
        }.getOrNull()
        val pendingUndo = stored?.get(KEY_UNDO_ROW)?.takeIf {
            SystemClock.elapsedRealtime() < (stored[KEY_UNDO_UNTIL] ?: 0L)
        }
        val data = loadDayPlan(context, undoId = pendingUndo)
        provideContent {
            val size = LocalSize.current
            val prefs = currentState<Preferences>()
            val expanded = prefs[KEY_EXPANDED]
            val undoRow = prefs[KEY_UNDO_ROW]
            val undoUntil = prefs[KEY_UNDO_UNTIL] ?: 0L
            // The stored undo may have expired while the widget sat idle — a
            // process death loses the alarm but not the preference.
            val undoLive = undoRow?.takeIf { SystemClock.elapsedRealtime() < undoUntil }

            GlanceTheme {
                Body(
                    context = context,
                    data = data,
                    widthDp = size.width.value.toInt(),
                    heightDp = size.height.value.toInt(),
                    expandedId = expanded,
                    undoId = undoLive,
                    undoUntil = undoUntil,
                )
            }
        }
    }

    @Composable
    private fun Body(
        context: Context,
        data: DayPlanData,
        widthDp: Int,
        heightDp: Int,
        expandedId: String?,
        undoId: String?,
        undoUntil: Long,
    ) {
        val narrow = widthDp < DayPlanLayout.NARROW_WIDTH
        val layout = DayPlanLayout.fit(data.rows, widthDp, heightDp, expandedId, undoId)

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(WidgetColors.Surface)
                .cornerRadius(18.dp)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (narrow) data.shortDateLabel else data.dateLabel,
                    style = TextStyle(
                        color = WidgetColors.Ink,
                        fontSize = 13.sp(),
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                    modifier = GlanceModifier.defaultWeight().clickable(
                        actionRunCallback<OpenDayAction>(),
                    ),
                )
                if (!narrow) {
                    Text(
                        text = data.clock,
                        style = TextStyle(color = WidgetColors.InkMuted, fontSize = 11.sp()),
                    )
                }
            }

            if (data.rows.isEmpty()) {
                Text(
                    text = if (data.hasPlan) "Bugün için kalan blok yok" else "Bu hafta yüklenmemiş",
                    style = TextStyle(color = WidgetColors.InkFaint, fontSize = 12.sp()),
                    modifier = GlanceModifier.padding(top = 6.dp),
                )
                return@Column
            }

            /*
             * Grouped, not emitted flat.
             *
             * A `RemoteViews` container takes ten children and Glance throws on
             * the eleventh — and the throw fails the entire widget, so the home
             * screen shows an empty rectangle and the reason appears only in
             * logcat. A slot costs up to two children (its section header and
             * the row), so five to a group keeps every container inside the
             * limit while letting the day be as long as the height allows.
             */
            layout.slots.chunked(DayPlanLayout.SLOT_CHUNK).forEach { group ->
                Column(modifier = GlanceModifier.fillMaxWidth()) {
                    group.forEach { slot ->
                        slot.sectionHeader?.let { section ->
                            Text(
                                text = DayPlanLayout.label(section),
                                style = TextStyle(color = WidgetColors.InkFaint, fontSize = 9.sp()),
                                modifier = GlanceModifier.padding(start = 2.dp, top = 4.dp, bottom = 1.dp),
                            )
                        }
                        if (slot.row.id == undoId) {
                            UndoRow(context, slot.row, undoUntil)
                        } else {
                            RowItem(slot.row, narrow, expanded = slot.row.id == expandedId)
                        }
                    }
                }
            }

            if (layout.hasMore) {
                Text(
                    text = "+${layout.hidden} daha",
                    style = TextStyle(color = WidgetColors.InkMuted, fontSize = 10.sp()),
                    modifier = GlanceModifier
                        .padding(start = 2.dp, top = 3.dp)
                        .clickable(actionRunCallback<OpenDayAction>()),
                )
            }
        }
    }

    @Composable
    private fun RowItem(row: WidgetRow, narrow: Boolean, expanded: Boolean) {
        val accent = when (row.tone) {
            RowTone.MISSED -> WidgetColors.Critical
            RowTone.DEFERRED -> WidgetColors.Deferred
            RowTone.ACTIVE -> WidgetColors.Fill
            RowTone.FIXED -> WidgetColors.InkFaint
            RowTone.PLAIN -> WidgetColors.Ink
        }
        val tint = when (row.tone) {
            RowTone.MISSED -> WidgetColors.CriticalTint
            RowTone.DEFERRED -> WidgetColors.DeferredTint
            RowTone.ACTIVE -> WidgetColors.ActiveTint
            else -> WidgetColors.Surface
        }
        // A class, dorm or meal row has no actions at all — there is nothing to
        // mark done about being somewhere you have to be — so it is not
        // clickable, rather than clickable and offering nothing.
        val tappable = row.tone != RowTone.FIXED

        Column(modifier = GlanceModifier.fillMaxWidth()) {
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .background(tint)
                    .cornerRadius(8.dp)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .then(
                        if (tappable) {
                            GlanceModifier.clickable(
                                actionRunCallback<ExpandRowAction>(
                                    actionParametersOf(ExpandRowAction.rowIdKey to row.id),
                                ),
                            )
                        } else {
                            GlanceModifier
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The 3 dp bar is the colour; the glyph and the word beside it
                // are what actually carry the state.
                Box(
                    modifier = GlanceModifier
                        .width(3.dp)
                        .height(if (narrow) 30.dp else 22.dp)
                        .background(accent)
                        .cornerRadius(2.dp),
                ) {}
                Spacer(GlanceModifier.width(6.dp))

                if (narrow) {
                    Column(modifier = GlanceModifier.defaultWeight()) {
                        Text(
                            text = listOf(row.time.takeIf { it != "—" }, row.stateWord)
                                .filterNotNull()
                                .joinToString(" · "),
                            maxLines = 1,
                            style = TextStyle(color = WidgetColors.InkMuted, fontSize = 9.sp()),
                        )
                        Text(
                            text = "${row.glyph}${if (row.glyph.isEmpty()) "" else " "}${row.title}",
                            maxLines = 1,
                            style = TextStyle(
                                color = if (row.tone == RowTone.FIXED) {
                                    WidgetColors.InkFaint
                                } else {
                                    WidgetColors.Ink
                                },
                                fontSize = 11.sp(),
                            ),
                        )
                    }
                } else {
                    Text(
                        text = row.time,
                        style = TextStyle(color = WidgetColors.InkMuted, fontSize = 10.sp()),
                        modifier = GlanceModifier.width(36.dp),
                    )
                    Text(
                        text = "${row.glyph}${if (row.glyph.isEmpty()) "" else " "}${row.title}",
                        maxLines = 1,
                        style = TextStyle(
                            color = if (row.tone == RowTone.FIXED) {
                                WidgetColors.InkFaint
                            } else {
                                WidgetColors.Ink
                            },
                            fontSize = 12.sp(),
                        ),
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    Text(
                        text = row.stateWord,
                        maxLines = 1,
                        style = TextStyle(color = WidgetColors.InkMuted, fontSize = 9.sp()),
                    )
                }
            }

            if (expanded && tappable) {
                Row(modifier = GlanceModifier.fillMaxWidth().padding(start = 9.dp, top = 4.dp)) {
                    ActionChip(
                        label = "${WidgetGlyphs.DONE} Tamam",
                        primary = true,
                        action = actionRunCallback<CompleteRowAction>(
                            actionParametersOf(CompleteRowAction.rowIdKey to row.id),
                        ),
                    )
                    // An already-deferred row offers only Tamam. Deferring it
                    // again would change nothing and would inflate the counter
                    // that says the task is too large.
                    if (!row.doneOnly) {
                        Spacer(GlanceModifier.width(6.dp))
                        ActionChip(
                            label = "${WidgetGlyphs.DEFERRED} Ertele",
                            primary = false,
                            action = actionRunCallback<DeferRowAction>(
                                actionParametersOf(DeferRowAction.rowIdKey to row.id),
                            ),
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun ActionChip(label: String, primary: Boolean, action: androidx.glance.action.Action) {
        Text(
            text = label,
            style = TextStyle(
                color = if (primary) WidgetColors.OnFill else WidgetColors.Ink,
                fontSize = 12.sp(),
                fontWeight = FontWeight.Medium,
            ),
            modifier = GlanceModifier
                .background(if (primary) WidgetColors.Fill else WidgetColors.Button)
                .cornerRadius(8.dp)
                // 32 dp of height at the touch target, which is the smallest a
                // widget button can be and still be hit reliably.
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clickable(action),
        )
    }

    /**
     * The ten-second window after `Tamam`.
     *
     * The countdown is an `android.widget.Chronometer` in `setCountDown` mode,
     * embedded through `AndroidRemoteViews`. It ticks on its own inside the
     * launcher's process, so the widget is not re-rendered once a second to
     * move a number — which at ten seconds a tap would be ten full re-layouts
     * of the whole list.
     *
     * The event is already written by this point. The commit is **not** delayed
     * by ten seconds: a process kill during the delay would silently lose the
     * tap, and "I marked it done and it forgot" is a much worse failure than an
     * undo that has to write a compensating event.
     */
    @Composable
    private fun UndoRow(context: Context, row: WidgetRow, undoUntil: Long) {
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .background(WidgetColors.Button)
                .cornerRadius(8.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${WidgetGlyphs.DONE} ${row.title}",
                maxLines = 1,
                style = TextStyle(color = WidgetColors.InkMuted, fontSize = 11.sp()),
                modifier = GlanceModifier.defaultWeight(),
            )
            AndroidRemoteViews(
                remoteViews = RemoteViews(context.packageName, R.layout.widget_undo_chronometer).apply {
                    setChronometerCountDown(R.id.undo_chronometer, true)
                    setChronometer(R.id.undo_chronometer, undoUntil, null, true)
                },
                modifier = GlanceModifier.width(34.dp).height(20.dp),
            )
            Text(
                text = "Geri al",
                style = TextStyle(
                    color = WidgetColors.Fill,
                    fontSize = 12.sp(),
                    fontWeight = FontWeight.Medium,
                ),
                modifier = GlanceModifier
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .clickable(
                        actionRunCallback<UndoRowAction>(
                            actionParametersOf(UndoRowAction.rowIdKey to row.id),
                        ),
                    ),
            )
        }
    }

    companion object {
        val KEY_EXPANDED: Preferences.Key<String> = stringPreferencesKey("expanded_row")
        val KEY_UNDO_ROW: Preferences.Key<String> = stringPreferencesKey("undo_row")

        /**
         * The row as it was before `Tamam`, so undo can put it back exactly.
         *
         * Guessing the previous state from the clock is wrong for a deferred
         * row: an orange block has no time to compare against, and reconstructing
         * it as `planned` at its old start would hand it back a slot midnight
         * had already taken away. The app keeps the same thing in memory; a
         * widget has no memory, so it keeps it here.
         */
        val KEY_UNDO_PREV_STATE: Preferences.Key<String> = stringPreferencesKey("undo_prev_state")
        val KEY_UNDO_PREV_START: Preferences.Key<String> = stringPreferencesKey("undo_prev_start")
        val KEY_UNDO_PREV_DATE: Preferences.Key<String> = stringPreferencesKey("undo_prev_date")
        val KEY_UNDO_PREV_UNSCHEDULED: Preferences.Key<Boolean> =
            androidx.datastore.preferences.core.booleanPreferencesKey("undo_prev_unscheduled")

        /**
         * When the undo window closes, on the `elapsedRealtime` clock.
         *
         * That clock rather than wall time because it is the one `Chronometer`
         * counts against, and because a user changing the system clock should
         * not extend or cancel an undo window.
         */
        val KEY_UNDO_UNTIL: Preferences.Key<Long> = longPreferencesKey("undo_until")

        /** How long `Geri al` stays on offer. */
        const val UNDO_WINDOW_MS = 10_000L

        /** An expanded row closes itself, so a stray tap does not leave it open all day. */
        const val EXPAND_TIMEOUT_MS = 30_000L
    }
}

// ------------------------------------------------------------------ actions

/** Open one row's inline actions, or close it if it is the one already open. */
class ExpandRowAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val rowId = parameters[rowIdKey] ?: return
        var nowExpanded = false
        updateAppWidgetState(context, glanceId) { prefs ->
            // One row at a time. Two open rows on a 2×2 widget is the whole
            // widget, and tapping the same row again is how you close it.
            if (prefs[DayPlanWidget.KEY_EXPANDED] == rowId) {
                prefs.remove(DayPlanWidget.KEY_EXPANDED)
            } else {
                prefs[DayPlanWidget.KEY_EXPANDED] = rowId
                nowExpanded = true
            }
        }
        DayPlanWidget().update(context, glanceId)
        if (nowExpanded) {
            WidgetAlarms.scheduleCollapse(context, DayPlanWidget.EXPAND_TIMEOUT_MS)
        }
    }

    companion object {
        val rowIdKey = ActionParameters.Key<String>("rowId")
    }
}

/**
 * `Tamam`.
 *
 * Writes the event immediately and opens the undo window. The order matters:
 * the fact is recorded first, and the offer to take it back is a second fact
 * the user may or may not add.
 */
class CompleteRowAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val rowId = parameters[rowIdKey] ?: return
        val repo = planRepo(context)
        // Read before writing: this is the only moment the previous state
        // exists anywhere.
        val before = repo.block(rowId)
        repo.setBlockState(rowId, BlockState.DONE)
        updateAppWidgetState(context, glanceId) { prefs ->
            prefs.remove(DayPlanWidget.KEY_EXPANDED)
            prefs[DayPlanWidget.KEY_UNDO_ROW] = rowId
            prefs[DayPlanWidget.KEY_UNDO_UNTIL] =
                SystemClock.elapsedRealtime() + DayPlanWidget.UNDO_WINDOW_MS
            if (before != null) {
                prefs[DayPlanWidget.KEY_UNDO_PREV_STATE] = before.state
                prefs[DayPlanWidget.KEY_UNDO_PREV_START] = before.start
                prefs[DayPlanWidget.KEY_UNDO_PREV_DATE] = before.date
                prefs[DayPlanWidget.KEY_UNDO_PREV_UNSCHEDULED] = before.unscheduled
            }
        }
        DayPlanWidget().update(context, glanceId)
        WidgetAlarms.scheduleUndoExpiry(context, DayPlanWidget.UNDO_WINDOW_MS)
    }

    companion object {
        val rowIdKey = ActionParameters.Key<String>("rowId")
    }
}

/**
 * `Ertele`.
 *
 * No undo window, because an orange row can still be completed — the way back
 * from a mistaken defer is to tap `Tamam`, which is already on the row.
 */
class DeferRowAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val rowId = parameters[rowIdKey] ?: return
        planRepo(context).snoozeBlock(rowId)
        updateAppWidgetState(context, glanceId) { it.remove(DayPlanWidget.KEY_EXPANDED) }
        DayPlanWidget().update(context, glanceId)
    }

    companion object {
        val rowIdKey = ActionParameters.Key<String>("rowId")
    }
}

/**
 * `Geri al` — a compensating event, and the counters roll back with it.
 *
 * The log is append-only, so an undo is a new fact naming the old one rather
 * than a deletion. What it names is the row exactly as it stood before the tap,
 * which the complete action stashed alongside the countdown.
 */
class UndoRowAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val rowId = parameters[rowIdKey] ?: return
        val repo = planRepo(context)
        val prefs = androidx.glance.appwidget.state.getAppWidgetState(
            context,
            androidx.glance.state.PreferencesGlanceStateDefinition,
            glanceId,
        )
        val block = repo.block(rowId)
        val previous = prefs[DayPlanWidget.KEY_UNDO_PREV_STATE]
        if (block != null && previous != null) {
            repo.revertBlock(
                block.copy(
                    state = previous,
                    start = prefs[DayPlanWidget.KEY_UNDO_PREV_START] ?: block.start,
                    date = prefs[DayPlanWidget.KEY_UNDO_PREV_DATE] ?: block.date,
                    unscheduled = prefs[DayPlanWidget.KEY_UNDO_PREV_UNSCHEDULED] ?: block.unscheduled,
                ),
                BlockState.DONE,
            )
        }
        updateAppWidgetState(context, glanceId) { editable ->
            editable.remove(DayPlanWidget.KEY_UNDO_ROW)
            editable.remove(DayPlanWidget.KEY_UNDO_UNTIL)
            editable.remove(DayPlanWidget.KEY_UNDO_PREV_STATE)
            editable.remove(DayPlanWidget.KEY_UNDO_PREV_START)
            editable.remove(DayPlanWidget.KEY_UNDO_PREV_DATE)
            editable.remove(DayPlanWidget.KEY_UNDO_PREV_UNSCHEDULED)
        }
        DayPlanWidget().update(context, glanceId)
    }

    companion object {
        val rowIdKey = ActionParameters.Key<String>("rowId")
    }
}

/** The header and the `+N daha` footer both open the full day in the app. */
class OpenDayAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        context.startActivity(
            android.content.Intent(context, com.tanisman.tracker.MainActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
        )
    }
}

class DayPlanReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DayPlanWidget()
}

/** Glance text sizes are TextUnit; this keeps the call sites readable. */
internal fun Int.sp() = androidx.compose.ui.unit.TextUnit(
    this.toFloat(),
    androidx.compose.ui.unit.TextUnitType.Sp,
)
