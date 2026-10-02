package com.tanisman.tracker.ui.day

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tanisman.tracker.data.calendar.CalendarBridge
import com.tanisman.tracker.data.repo.BlockState
import com.tanisman.tracker.data.repo.OffplanCategory
import com.tanisman.tracker.data.repo.TimeWindow
import com.tanisman.tracker.ui.common.*
import com.tanisman.tracker.ui.common.rememberReorderState
import com.tanisman.tracker.ui.common.reorderable
import com.tanisman.tracker.ui.theme.MonoNumber
import com.tanisman.tracker.ui.theme.TrackerColors
import java.time.LocalDate
import kotlinx.coroutines.launch

/** CMD-001's threshold, mirrored from the watchdog so the two agree on screen. */
private const val COVERAGE_LEAD_DAYS = 2

/**
 * Today's program (C14).
 *
 * The colour rule is the same one the widgets use: past dimmed, active blue,
 * imminent outlined in red with the minutes remaining, everything else normal.
 * Keeping the two identical means a glance at the widget and a glance at the
 * screen say the same thing.
 */
@Composable
fun DayScreen(
    onOpenReview: () -> Unit,
    onOpenTriage: () -> Unit,
    onOpenImport: () -> Unit,
    viewModel: DayViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val gaps by viewModel.gaps.collectAsStateWithLifecycle()
    val undoable by viewModel.undoable.collectAsStateWithLifecycle()
    val refusal by viewModel.refusal.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    /*
     * The order as the finger has left it, which is not yet the order the day
     * has. A drag reorders this list immediately so the row follows the finger;
     * the repository is only asked once the finger lifts, and if it refuses,
     * this is dropped and the projection's order comes back.
     */
    var draftOrder by remember { mutableStateOf<List<String>?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    var editWindow by remember { mutableStateOf<TimeWindow?>(null) }

    val rows = remember(state.blocks, draftOrder) {
        val draft = draftOrder ?: return@remember state.blocks
        val byId = state.blocks.associateBy { it.block.id }
        draft.mapNotNull { byId[it] } + state.blocks.filter { it.block.id !in draft }
    }

    // A refusal is the whole point of the window rules, so it is said out loud
    // rather than the row silently springing back.
    LaunchedEffect(refusal) {
        val message = refusal ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        viewModel.clearRefusal()
    }

    /*
     * The reorder state is remembered once and keeps its callbacks for the life
     * of the screen, so those callbacks must not close over `rows` by value —
     * they would hold the list from the first composition, which is empty while
     * the day is still loading. That is not a hypothetical: it made the very
     * first drag after a cold start silently do nothing.
     */
    val currentRows by rememberUpdatedState(rows)

    val reorder = rememberReorderState(
        listState = listState,
        // Only block rows are drop targets. The buttons and the weekly-review
        // link are in the same list and would swallow a drop.
        canDrop = { key -> key is String && currentRows.any { it.block.id == key } },
        onMove = { from, to ->
            val current = (draftOrder ?: currentRows.map { it.block.id }).toMutableList()
            val info = listState.layoutInfo.visibleItemsInfo
            val fromKey = info.firstOrNull { it.index == from }?.key as? String ?: return@rememberReorderState
            val toKey = info.firstOrNull { it.index == to }?.key as? String ?: return@rememberReorderState
            val fromIndex = current.indexOf(fromKey)
            val toIndex = current.indexOf(toKey)
            if (fromIndex >= 0 && toIndex >= 0) {
                current.add(toIndex, current.removeAt(fromIndex))
                draftOrder = current
            }
        },
    )

    // A tap on ✓ or ⏸ is one pixel away from the row beside it, and there was
    // no way back. The offer stands for as long as the snackbar does.
    LaunchedEffect(undoable) {
        val pending = undoable ?: return@LaunchedEffect
        val label = when (pending.second) {
            BlockState.DONE -> "Bitti olarak işaretlendi"
            BlockState.SNOOZED -> "Ertelendi"
            else -> "Değiştirildi"
        }
        val result = snackbar.showSnackbar(
            message = label,
            actionLabel = "Geri al",
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) viewModel.undo() else viewModel.clearUndo()
    }

    var offplanFor by remember { mutableStateOf<String?>(null) }
    var showGaps by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        DateBar(
            date = state.date,
            onPrevious = { viewModel.shiftDay(-1) },
            onNext = { viewModel.shiftDay(1) },
            onToday = { viewModel.selectDate(LocalDate.now()) },
        )

        /*
         * CMD-001, in the app.
         *
         * Above the triage notice, because running out of plan outranks having
         * a pile to sort. It is shown whenever the condition holds — not only
         * when notifications are blocked — since the user is looking at the one
         * screen where the plan's absence is the thing they came to see. When
         * notifications *are* blocked this is the only warning there is, and
         * the body says so.
         */
        val daysLeft = state.coverageDaysLeft
        if (daysLeft != null && daysLeft <= COVERAGE_LEAD_DAYS) {
            WarningBanner(
                title = "Programsız kalma, programını düzenle.",
                body = when {
                    daysLeft <= 0 -> "Bugün için plan yok"
                    daysLeft == 1 -> "Yarından sonrası boş"
                    else -> "$daysLeft gün sonra program bitiyor"
                } + if (state.notificationsBlocked) " · bildirimler kapalı" else "",
                tone = TrackerColors.Imminent,
                action = { TextButton(onClick = onOpenImport) { Text("Yükle") } },
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 96.dp),
        ) {
            if (state.blocks.isEmpty() && !state.loading && state.subscriptions.isEmpty()) {
                item {
                    EmptyNote("Bu gün için blok yok.\nweek.yaml yükleyerek başla.")
                }
            }
            /*
             * The renewal decisions for this day, above the hours.
             *
             * Their own items, outside `rows`, so the reorder code never sees
             * them: this is a thing to answer, not an hour to move, and the
             * only honest way to say a row cannot be dragged is for it not to
             * be a draggable row.
             */
            /*
             * The phone's calendar, above the plan.
             *
             * Read-only and visibly not a block: no handle, no tick, no state.
             * A calendar event is somebody else's record that this app can only
             * look at — but looking at the plan without it is reading half the
             * day.
             */
            if (state.calendar.isNotEmpty()) {
                item { SectionHeader("Takvimde bugün", state.calendar.size) }
                items(state.calendar, key = { "cal:" + it.title + (it.startMin ?: -1) }) { event ->
                    CalendarEventRow(event)
                }
            }
            items(state.subscriptions, key = { "sub:" + it.journalId }) { sub ->
                SubscriptionDecisionRow(
                    decision = sub,
                    onCancel = { viewModel.cancelSubscription(sub.journalId) },
                    onRenew = { viewModel.renewSubscription(sub.journalId) },
                )
            }
            items(rows, key = { it.block.id }) { row ->
                val held = reorder.draggedKey == row.block.id
                BlockRow(
                    row = row,
                    held = held,
                    onDone = { viewModel.setState(row.block.id, BlockState.DONE) },
                    onSnooze = { viewModel.snooze(row.block.id) },
                    onOffplan = { offplanFor = row.block.id },
                    onEdit = {
                        editing = row.block.id
                        scope.launch { editWindow = viewModel.windowFor(row.block) }
                    },
                    modifier = Modifier
                        .zIndex(if (held) 1f else 0f)
                        .graphicsLayer { translationY = if (held) reorder.offsetY else 0f }
                        .reorderable(
                            state = reorder,
                            key = row.block.id,
                            // Every row can be picked up, including the ones
                            // that cannot move. A long-press that does nothing
                            // is indistinguishable from a broken gesture; the
                            // reason arrives on release instead.
                            onDropped = { key ->
                                val order = draftOrder
                                draftOrder = null
                                scope.launch {
                                    viewModel.applyOrder(
                                        orderedIds = order ?: currentRows.map { it.block.id },
                                        movedId = key as? String,
                                    )
                                }
                            },
                        ),
                )
            }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        // If something is running, this displaces it. Logging
                        // off-plan work without naming the block it took the
                        // time from is how an hour goes missing from both
                        // figures at once (C15).
                        onClick = {
                            offplanFor = state.blocks
                                .firstOrNull { it.state == BlockState.ACTIVE }
                                ?.block?.id
                                .orEmpty()
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Plan dışı kaydet") }
                    OutlinedButton(
                        onClick = { viewModel.loadGaps(); showGaps = true },
                        modifier = Modifier.weight(1f),
                    ) { Text("Günü kapat") }
                }
            }
            item {
                TextButton(onClick = onOpenReview, modifier = Modifier.padding(horizontal = 16.dp)) {
                    Text("Haftalık değerlendirme")
                }
            }
        }
    }

    SnackbarHost(
        snackbar,
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
    )
    }

    editing?.let { blockId ->
        val target = rows.firstOrNull { it.block.id == blockId }?.block
        if (target != null) {
            BlockEditSheet(
                block = target,
                window = editWindow,
                onDismiss = { editing = null; editWindow = null },
                onSave = { title, startMinutes, durationMinutes, type, notify ->
                    viewModel.editBlock(
                        blockId = blockId,
                        title = title,
                        startMinutes = startMinutes,
                        durationMinutes = durationMinutes,
                        type = type,
                        notify = notify,
                    ) { saved ->
                        // Left open on a refusal, with the values still in it,
                        // so the correction is one edit rather than a retype.
                        if (saved) { editing = null; editWindow = null }
                    }
                },
                // A computed prayer cannot be deleted: it would be back the
                // next time a week is loaded.
                onDelete = if (target.computed) {
                    null
                } else {
                    {
                        viewModel.deleteBlock(blockId) { editing = null; editWindow = null }
                    }
                },
            )
        }
    }

    if (offplanFor != null) {
        val displaced = state.blocks.firstOrNull { it.block.id == offplanFor }
        OffplanSheet(
            displacingBlockTitle = displaced?.block?.title,
            initialMinutes = displaced?.let { elapsedChip(it) } ?: 30,
            onDismiss = { offplanFor = null },
            onSave = { minutes, category, note ->
                viewModel.logOffplan(
                    durationMin = minutes,
                    category = category,
                    note = note,
                    displacedBlockId = offplanFor?.takeIf { it.isNotEmpty() },
                    retro = false,
                )
                offplanFor = null
            },
        )
    }

    if (showGaps) {
        GapFillSheet(
            gaps = gaps,
            onDismiss = { showGaps = false },
            onFill = { range, category ->
                viewModel.logOffplan(
                    durationMin = range.last - range.first + 1,
                    category = category,
                    note = null,
                    displacedBlockId = null,
                    retro = true,
                    // The gap's own hours, not the six before midnight.
                    startsAt = com.tanisman.tracker.data.repo.minutesToHhmm(range.first),
                )
            },
        )
    }
}

@Composable
private fun DateBar(
    date: LocalDate,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrevious) { Icon(Icons.Default.ChevronLeft, "Önceki gün") }
        Column(
            Modifier.weight(1f).clickable(onClick = onToday),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(Dates.dayLabel(date), style = MaterialTheme.typography.titleMedium)
            Text(
                Dates.weekdayFull(date),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onNext) { Icon(Icons.Default.ChevronRight, "Sonraki gün") }
    }
}

@Composable
private fun BlockRow(
    row: DayViewModel.DayBlock,
    /** True while the finger is holding it. */
    held: Boolean,
    onDone: () -> Unit,
    onSnooze: () -> Unit,
    onOffplan: () -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tone = when {
        row.state == BlockState.DONE -> TrackerColors.Dimmed
        row.state == BlockState.MISSED -> TrackerColors.Missed
        row.state == BlockState.SNOOZED -> TrackerColors.Snoozed
        row.isNow -> TrackerColors.Active
        row.isImminent -> TrackerColors.Imminent
        else -> MaterialTheme.colorScheme.onSurface
    }
    val border = when {
        row.isImminent && row.state != BlockState.DONE -> BorderStroke(1.dp, TrackerColors.Imminent)
        row.isNow -> BorderStroke(1.dp, TrackerColors.Active)
        else -> null
    }

    Surface(
        color = if (row.isNow || held) {
            MaterialTheme.colorScheme.surfaceVariant
        } else {
            MaterialTheme.colorScheme.surface
        },
        shape = RoundedCornerShape(12.dp),
        border = border,
        // Lifted off the page while it is being carried, so it is obvious which
        // row the finger has and that the list is in a different mode.
        shadowElevation = if (held) 8.dp else 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            // Tap to edit; long-press to pick it up. A prayer opens the sheet
            // too — its time is computed, but its duration is the user's.
            .clickable(onClick = onEdit)
            // An hour that has gone recedes, whatever happened in it. Done,
            // missed or untouched, it is no longer something to act on, and a
            // full-strength row competes with the ones that are (WGT-08).
            .alpha(if (row.isPast) 0.5f else 1f),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(52.dp)) {
                if (row.block.unscheduled) {
                    // No time, because it was not given one. Showing the hour it
                    // used to have would put it in a slot it no longer holds.
                    Icon(
                        Icons.Default.Schedule,
                        contentDescription = "Saatsiz",
                        tint = TrackerColors.Snoozed,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        "saatsiz",
                        style = MaterialTheme.typography.labelSmall,
                        color = TrackerColors.Snoozed,
                    )
                } else {
                    Text(
                        row.block.start,
                        style = MonoNumber.copy(fontWeight = FontWeight.SemiBold),
                        color = tone,
                    )
                }
                Text(
                    minutesToLabel(row.block.durMin),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(10.dp))
            /*
             * The handle is the answer to "why can't I move this".
             *
             * It appears only on rows a drag can actually change, so the
             * question is answered before it is asked. Rows without one are
             * fixed — a lecture, a meal, a prayer, an hour already spent — and
             * saying so on release, after the row has sprung back, is a worse
             * place to say it.
             */
            if (row.immovable == null) {
                Icon(
                    Icons.Default.DragIndicator,
                    contentDescription = "Basılı tutup taşı",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            } else {
                Spacer(Modifier.width(16.dp))
            }
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier
                    .width(3.dp)
                    .height(34.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(typeColor(row.block.type)),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                OneLine(
                    row.block.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = tone,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        typeLabel(row.block.type),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (row.isImminent && row.state == BlockState.PLANNED) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "${row.minutesAway} dk",
                            style = MaterialTheme.typography.labelSmall,
                            color = TrackerColors.Imminent,
                        )
                    }
                    // Three of either is a signal, so both counters stay visible.
                    if (row.block.missCount > 0) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "kaçan ${row.block.missCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TrackerColors.Missed,
                        )
                    }
                    if (row.block.snoozeCount > 0) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "ertelenen ${row.block.snoozeCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TrackerColors.Snoozed,
                        )
                    }
                }
            }

            if (row.block.type != "prayer" && row.state != BlockState.DONE) {
                IconButton(onClick = onDone) {
                    Icon(Icons.Default.Check, "Bitti", tint = TrackerColors.Done)
                }
                IconButton(onClick = onSnooze) {
                    Icon(Icons.Default.Pause, "Ertele", tint = TrackerColors.Snoozed)
                }
            } else if (row.state == BlockState.DONE) {
                Icon(Icons.Default.Check, "Bitti", tint = TrackerColors.Done)
            }
        }
    }
}

/**
 * One calendar event.
 *
 * The time column says the hour, or says there isn't one. An all-day event is
 * not an event at 00:00 — it is a label on the day, and "saatsiz" is the honest
 * word for that rather than a midnight that would sort it above breakfast.
 */
@Composable
private fun CalendarEventRow(event: CalendarBridge.DayEvent) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.width(62.dp),
            ) {
                if (event.startMin == null) {
                    Text(
                        "saatsiz",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "%02d:%02d".format(event.startMin / 60, event.startMin % 60),
                        style = MonoNumber.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    event.endMin?.takeIf { it > event.startMin }?.let {
                        Text(
                            minutesToLabel(it - event.startMin),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier
                    .width(3.dp)
                    .height(30.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.secondary),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                OneLine(event.title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    listOfNotNull("takvim", event.calendar).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * "İptal <ad>" — the subscription decision, on the day it renews.
 *
 * Two answers and a record of which one was given. Cancelling skips this charge
 * and ends the rule, so the three days of warnings stop on their own; renewing
 * posts the fee today, which is what takes it out of the balance and leaves
 * next month's charge standing.
 *
 * No drag handle, no tick, no snooze — not because they are hidden, but because
 * this is not a block and never had them.
 */
@Composable
private fun SubscriptionDecisionRow(
    decision: com.tanisman.tracker.data.repo.MoneyRepository.SubscriptionDecision,
    onCancel: () -> Unit,
    onRenew: () -> Unit,
) {
    val answered = decision.answer !=
        com.tanisman.tracker.data.repo.MoneyRepository.SubscriptionAnswer.UNDECIDED
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = if (answered) null else BorderStroke(1.dp, TrackerColors.Imminent),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .alpha(if (answered) 0.6f else 1f),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .width(3.dp)
                        .height(34.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(TrackerColors.Imminent),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    OneLine(
                        "İptal ${decision.label}",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        when (decision.answer) {
                            com.tanisman.tracker.data.repo.MoneyRepository
                                .SubscriptionAnswer.CANCELLED -> "İptal edildi"
                            com.tanisman.tracker.data.repo.MoneyRepository
                                .SubscriptionAnswer.RENEWED ->
                                "+1 ay · ${Money.format(-decision.amount)} düşüldü"
                            else -> "Bugün yenileniyor · ${Money.format(-decision.amount)}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!answered) {
                Row(
                    Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onCancel) {
                        Text("İptal et", color = TrackerColors.Deficit)
                    }
                    Button(onClick = onRenew) { Text("+1 ay") }
                }
            }
        }
    }
}

/**
 * The stripe between the time and the title: **what kind of block this is**.
 *
 * Not its state — state is the row's text colour, its border and its words.
 * Every type in the contract has an entry here, including the two that were
 * added later; falling through to a default meant `meal` and `routine` drew a
 * stripe you could not see.
 */
internal fun typeColor(type: String): Color = when (type) {
    "study" -> TrackerColors.TypeStudy
    "task" -> TrackerColors.TypeTask
    "routine" -> TrackerColors.TypeRoutine
    "class" -> TrackerColors.TypeClass
    "dorm" -> TrackerColors.TypeDorm
    "prayer" -> TrackerColors.TypePrayer
    "sport" -> TrackerColors.TypeSport
    "meal" -> TrackerColors.TypeMeal
    "social" -> TrackerColors.TypeSocial
    "film" -> TrackerColors.TypeFilm
    "buffer" -> TrackerColors.TypeBuffer
    else -> TrackerColors.Outline
}

internal fun typeLabel(type: String): String = when (type) {
    "study" -> "Çalışma"
    "class" -> "Ders"
    "dorm" -> "Yurt"
    "sport" -> "Spor"
    "film" -> "Film"
    "social" -> "Sosyal"
    "prayer" -> "Namaz"
    "task" -> "İş"
    "buffer" -> "Tampon"
    "meal" -> "Yemek"
    "routine" -> "Rutin"
    else -> type
}

/**
 * How long a block has been running, snapped to the off-plan chip values.
 *
 * A block that has only just started still means fifteen minutes: the chips are
 * the vocabulary, and rounding to nothing is not one of the options.
 */
private fun elapsedChip(row: DayViewModel.DayBlock): Int {
    // `minutesAway` is start minus now, so a running block's is negative and
    // its negation is how long it has been going. A block that is not running
    // is being displaced whole.
    val minutes = if (row.isNow) (-row.minutesAway).coerceAtLeast(0) else row.block.durMin
    return CHIPS.minBy { kotlin.math.abs(it - minutes) }
}

private val CHIPS = listOf(15, 30, 45, 60, 90, 120)
