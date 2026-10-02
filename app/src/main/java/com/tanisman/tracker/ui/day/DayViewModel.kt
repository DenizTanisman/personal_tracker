package com.tanisman.tracker.ui.day

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.calendar.CalendarBridge
import com.tanisman.tracker.data.db.entity.BlockEntity
import com.tanisman.tracker.data.repo.*
import com.tanisman.tracker.notify.Notifications
import com.tanisman.tracker.widget.WidgetRefresher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/**
 * The day screen (C14).
 *
 * `now` ticks once a minute rather than continuously: the only thing that
 * depends on it is which block is active and how many minutes remain, and a
 * per-second recomposition of the whole list to move a countdown is not worth
 * the battery.
 */
@HiltViewModel
class DayViewModel @Inject constructor(
    private val plan: PlanRepository,
    private val items: ItemRepository,
    private val money: MoneyRepository,
    private val widgets: WidgetRefresher,
    private val notifications: Notifications,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    data class DayBlock(
        val block: BlockEntity,
        val startMinutes: Int,
        val endMinutes: Int,
        val state: BlockState,
        val isNow: Boolean,
        val isImminent: Boolean,
        val minutesAway: Int,
        /** Its window has closed. Rendered dimmed, whatever its state (WGT-08). */
        val isPast: Boolean,
        /**
         * Why this row cannot be dragged, or null if it can.
         *
         * On the row itself rather than looked up on drop, because the useful
         * moment to know a row is fixed is *before* reaching for it. The rows
         * that can move carry a handle; the rest do not.
         */
        val immovable: String? = null,
    )

    data class State(
        val date: LocalDate = LocalDate.now(),
        val blocks: List<DayBlock> = emptyList(),
        val pendingTriage: Int = 0,
        val prayerFallback: Boolean = false,
        val loading: Boolean = true,
        val gaps: List<IntRange> = emptyList(),
        /**
         * CMD-001 in the app itself.
         *
         * The command's notification is the primary channel, but a device that
         * denied `POST_NOTIFICATIONS` would then get no warning at all — so the
         * same message appears here, on the screen the user opens to see their
         * day, for as long as the condition holds.
         */
        val coverageDaysLeft: Int? = null,
        val notificationsBlocked: Boolean = false,
        /**
         * Subscriptions renewing today, as decisions rather than blocks.
         *
         * Deliberately not part of [blocks]. A renewal is a thing to answer on
         * a given day, not an hour of it: it has no time, no duration and
         * nothing to reorder around, and making it a block would have meant a
         * row that can be picked up, dragged, re-timed and marked done — four
         * gestures that mean nothing here. Keeping it a separate structure is
         * what makes it unmovable, rather than a flag asking the drag code to
         * please not touch it.
         */
        val subscriptions: List<MoneyRepository.SubscriptionDecision> = emptyList(),
        /**
         * What the phone's calendar says is on today.
         *
         * Not blocks and never mixed in with them: a block is something this
         * app placed and follows, a calendar event is somebody else's record
         * that it can only read. Shown above the day so the plan is read in the
         * light of what is already on it.
         */
        val calendar: List<CalendarBridge.DayEvent> = emptyList(),
    )

    private val date = MutableStateFlow(LocalDate.now())
    private val tick = MutableStateFlow(nowMinutes())

    /**
     * The renewals falling on the shown day.
     *
     * Driven by the journals table rather than by the minute tick: seeding a
     * sample, cancelling a subscription or posting its fee all write a journal,
     * and Room's invalidation is what makes the row appear or change wording
     * straight away. Hanging it off the tick instead meant a decision that
     * showed up a minute late, or — when the screen had already computed a day
     * without it — not until the app was restarted.
     */
    /**
     * The day's calendar events, re-read on every tick.
     *
     * There is no change notification worth subscribing to here — the calendar
     * belongs to another app and is edited there — so it is read again with the
     * clock. A single day's query is a handful of rows.
     */
    private val calendarEvents = combine(date, tick) { day, _ -> day }
        .mapLatest { day -> runCatching { plan.calendarEvents(day) }.getOrDefault(emptyList()) }

    private val renewals = date.flatMapLatest { day ->
        money.journalsBetween(day, day).map {
            runCatching { money.subscriptionsOn(day) }.getOrDefault(emptyList())
        }
    }
    private val coverage = MutableStateFlow<PlanRepository.PlanCoverage?>(null)

    val state: StateFlow<State> = combine(
        date,
        date.flatMapLatest { plan.blocksForDate(it) },
        items.pendingTriageCount(),
        combine(tick, renewals, calendarEvents) { minutes, subs, events ->
            Triple(minutes, subs, events)
        },
        coverage,
    ) { day, blocks, pending, (minutes, subs, events), cover ->
        State(
            date = day,
            coverageDaysLeft = cover?.daysLeft,
            notificationsBlocked = !notifications.canPost(),
            subscriptions = subs,
            calendar = events,
            blocks = blocks
                // Carried blocks have no time, so they wait at the top rather
                // than sorting to an hour they were never given.
                .sortedWith(compareBy({ !it.unscheduled }, { hhmmToMinutes(it.start) }))
                .map { toDayBlock(it, minutes, day) },
            pendingTriage = pending,
            loading = false,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), State())

    init {
        viewModelScope.launch {
            // A minute is the finest granularity anything on this screen shows.
            while (true) {
                // The clock is what moves a block into ACTIVE or MISSED, so the
                // sweep rides the same tick rather than needing its own timer.
                plan.sweepBlockStates()
                // Coverage changes with the date, and the day screen is the one
                // place the user can act on it without leaving the app.
                coverage.value = runCatching { plan.planCoverage() }.getOrNull()
                kotlinx.coroutines.delay(30_000)
                tick.value = nowMinutes()
            }
        }
        viewModelScope.launch { items.runDecaySweep() }
    }

    private fun toDayBlock(block: BlockEntity, nowMin: Int, day: LocalDate): DayBlock {
        val start = hhmmToMinutes(block.start)
        val end = start + block.durMin
        val today = day == LocalDate.now()
        val running = today && nowMin in start until end
        return DayBlock(
            block = block,
            startMinutes = start,
            endMinutes = end,
            state = BlockState.from(block.state),
            isNow = running,
            // Mutually exclusive with `isNow`. On the exact start minute both
            // were true, so the row read "running" in its text and "about to
            // start" in its border — the two halves of the same row disagreeing
            // about what the user is looking at. A block that has started is no
            // longer imminent.
            isImminent = !running && today && (start - nowMin) in 0..IMMINENT_WINDOW,
            minutesAway = start - nowMin,
            // Yesterday is past in its entirety; today only up to now. A block
            // with no time of its own is never past — it is waiting, not late.
            isPast = !block.unscheduled && when {
                day < LocalDate.now() -> true
                today -> nowMin >= end
                else -> false
            },
            immovable = immovableReason(block, LocalDateTime.now()),
        )
    }

    /**
     * Stop a subscription: this charge is skipped and the rule ends with it.
     *
     * The pending warnings go quiet without being hunted down — they are built
     * from the charges still scheduled, and this one no longer is — and the
     * occurrences the rule had already written ahead are withdrawn by the same
     * sweep that clears any stopped rule.
     */
    fun cancelSubscription(journalId: String) {
        viewModelScope.launch {
            money.cancelSubscription(journalId)
            money.pruneStoppedRules()
        }
    }

    /** Keep it another month: the fee is posted today and next month stands. */
    fun renewSubscription(journalId: String) {
        viewModelScope.launch {
            money.confirm(journalId)
        }
    }

    fun selectDate(newDate: LocalDate) {
        date.value = newDate
    }

    fun shiftDay(days: Long) {
        date.value = date.value.plusDays(days)
    }

    /**
     * The row as it stood before the last tap, and what that tap did.
     *
     * A single slot: undo is for the tap you just made by accident, not a
     * history. Anything older is a decision, and decisions are corrected by
     * making a new one.
     */
    private val _undoable = MutableStateFlow<Pair<BlockEntity, BlockState>?>(null)
    val undoable: StateFlow<Pair<BlockEntity, BlockState>?> = _undoable.asStateFlow()

    fun setState(blockId: String, newState: BlockState) {
        viewModelScope.launch {
            val before = plan.block(blockId)
            plan.setBlockState(blockId, newState)
            if (before != null) _undoable.value = before to newState
            widgets.refreshAll(context)
        }
    }

    /**
     * Defer a block: it keeps its day, gives up its time and waits in orange
     * until it is done or midnight carries it (C14, revised in M20).
     */
    fun snooze(blockId: String) {
        viewModelScope.launch {
            val before = plan.block(blockId)
            plan.snoozeBlock(blockId)
            if (before != null) _undoable.value = before to BlockState.SNOOZED
            widgets.refreshAll(context)
        }
    }

    fun undo() {
        val (before, undone) = _undoable.value ?: return
        _undoable.value = null
        viewModelScope.launch {
            plan.revertBlock(before, undone)
            widgets.refreshAll(context)
        }
    }

    fun clearUndo() {
        _undoable.value = null
    }

    /**
     * What the last drag or edit refused to do, and why.
     *
     * A refusal has to say which block it was about — "that did not work" sends
     * the user hunting through eleven rows for the one that did not fit.
     */
    private val _refusal = MutableStateFlow<String?>(null)
    val refusal: StateFlow<String?> = _refusal.asStateFlow()

    fun clearRefusal() {
        _refusal.value = null
    }

    /**
     * Commit a reorder.
     *
     * The screen has already moved the row under the user's finger; this either
     * confirms it by re-timing the day, or refuses and lets the screen fall
     * back to what the projection says.
     *
     * @return true when the day was re-timed
     */
    suspend fun applyOrder(orderedIds: List<String>, movedId: String?): Boolean {
        val before = state.value.blocks.map { it.block.id }
        val outcome = plan.reorderDay(date.value, orderedIds, movedId)
        return when (outcome) {
            is DayReflow.Outcome.Blocked -> {
                _refusal.value = outcome.message
                false
            }
            is DayReflow.Outcome.Moved -> {
                when {
                    outcome.starts.isNotEmpty() -> widgets.refreshAll(context)
                    // The row was dropped somewhere new and came back with
                    // nothing to show for it. That happens when everything it
                    // was dragged past is fixed — a running block, a lecture, a
                    // meal — so the sequence it belongs to never changed. Say
                    // which one, because "nothing happened" is what made the
                    // gesture feel broken in the first place.
                    before != orderedIds ->
                        _refusal.value = blockedBy(before, orderedIds, movedId)
                    else -> Unit
                }
                true
            }
        }
    }

    /**
     * The fixed row that stopped a reorder from changing anything.
     *
     * Looks only at what the dragged row passed over: naming a fixed block
     * somewhere else in the day would be true and useless.
     */
    private fun blockedBy(before: List<String>, after: List<String>, movedId: String?): String {
        val from = before.indexOf(movedId)
        val to = after.indexOf(movedId)
        if (movedId == null || from < 0 || to < 0) return "Sıra değişti ama saatler aynı kaldı"
        val passed = if (to < from) after.subList(to + 1, from + 1) else before.subList(from + 1, to + 1)
        val rows = state.value.blocks.associateBy { it.block.id }
        val blocker = passed.firstNotNullOfOrNull { id -> rows[id]?.takeIf { it.immovable != null } }
            ?: return "Sıra değişti ama saatler aynı kaldı"
        return blocker.immovable.orEmpty()
    }

    fun deleteBlock(blockId: String, onDone: () -> Unit) {
        viewModelScope.launch {
            val error = plan.deleteBlock(blockId)
            if (error != null) _refusal.value = error else widgets.refreshAll(context)
            onDone()
        }
    }

    /**
     * The window the edit sheet has to show for this block, if it has one.
     *
     * Stated before the user types rather than after: a sheet that accepts
     * 22:00 for lunch and then refuses it has wasted the typing.
     */
    suspend fun windowFor(block: BlockEntity): TimeWindow? = when {
        block.computed -> plan.prayerWindows(LocalDate.parse(block.date))[
            block.id.substringAfterLast('-'),
        ]
        block.type == "meal" -> plan.mealWindowFor(hhmmToMinutes(block.start), block.durMin)
        else -> null
    }

    fun editBlock(
        blockId: String,
        title: String,
        startMinutes: Int,
        durationMinutes: Int,
        type: String,
        notify: String,
        onDone: (Boolean) -> Unit,
    ) {
        viewModelScope.launch {
            val error = plan.editBlock(
                id = blockId,
                title = title,
                startMin = startMinutes,
                durMin = durationMinutes,
                type = type,
                notify = notify,
            )
            if (error != null) {
                _refusal.value = error
            } else {
                widgets.refreshAll(context)
            }
            onDone(error == null)
        }
    }

    /** C16 — the end-of-day gap list, computed on demand. */
    fun loadGaps() {
        viewModelScope.launch {
            val gaps = plan.unloggedGaps(date.value)
            _gaps.value = gaps
        }
    }

    private val _gaps = MutableStateFlow<List<IntRange>>(emptyList())
    val gaps: StateFlow<List<IntRange>> = _gaps.asStateFlow()

    fun logOffplan(
        durationMin: Int,
        category: OffplanCategory,
        note: String?,
        displacedBlockId: String?,
        retro: Boolean,
        startsAt: String? = null,
    ) {
        viewModelScope.launch {
            plan.logOffplan(
                durationMin = durationMin,
                category = category,
                note = note,
                displacedBlockId = displacedBlockId,
                retro = retro,
                date = date.value,
                startsAt = startsAt,
            )
            widgets.refreshAll(context)
            loadGaps()
        }
    }

    private fun nowMinutes(): Int = LocalTime.now().let { it.hour * 60 + it.minute }

    private companion object {
        const val IMMINENT_WINDOW = 30
    }
}
