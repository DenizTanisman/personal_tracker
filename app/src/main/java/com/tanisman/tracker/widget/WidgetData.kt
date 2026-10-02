package com.tanisman.tracker.widget

import android.content.Context
import com.tanisman.tracker.data.contracts.WeekParser
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.BlockEntity
import com.tanisman.tracker.data.repo.BlockState
import com.tanisman.tracker.data.repo.OffplanCategory
import com.tanisman.tracker.data.repo.PlanRepository
import com.tanisman.tracker.data.repo.ReminderRepository
import com.tanisman.tracker.data.repo.hhmmToMinutes
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Widgets run in a separate process, so they reach the graph through an
 * entry point rather than injection.
 *
 * Everything here reads the local database and nothing else. A widget that made
 * a network call would drain the battery invisibly and fail silently when
 * offline (M10.5). The weather in the hub's info section is no exception: it is
 * fetched by a worker and cached, and the widget reads the cache like
 * everything else.
 *
 * All four loaders run in `provideGlance`'s suspending half, before
 * `provideContent`. Nothing below is called from a composable: laying out a
 * widget is not a place to be running SQL, and Glance would not let it await
 * one anyway.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun planRepository(): PlanRepository
    fun reminderRepository(): ReminderRepository
    fun database(): TrackerDatabase
    fun widgetLayouts(): com.tanisman.tracker.data.repo.WidgetLayoutRepository
    fun moneyRepository(): com.tanisman.tracker.data.repo.MoneyRepository
    fun configRepository(): com.tanisman.tracker.data.repo.ConfigRepository
    fun weather(): com.tanisman.tracker.data.weather.WeatherRepository
}

internal fun entry(context: Context): WidgetEntryPoint =
    EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)

internal fun planRepo(context: Context): PlanRepository = entry(context).planRepository()

internal fun reminderRepo(context: Context): ReminderRepository = entry(context).reminderRepository()

// ---------------------------------------------------------------- day plan

/** Which section of the day plan a row belongs to. The order is fixed. */
enum class DaySection { WAITING, NOW, NEXT }

/** How a day-plan row is drawn. Never colour alone — each carries a glyph and a word. */
enum class RowTone {
    /** Its time passed with nothing done. */
    MISSED,

    /** Deferred by hand today, or carried here by midnight. */
    DEFERRED,

    /** Running right now. */
    ACTIVE,

    /** Somewhere the user has to be: class, dorm, meal. No actions. */
    FIXED,

    /** An ordinary upcoming block. */
    PLAIN,
}

data class WidgetRow(
    val id: String,
    /** `HH:mm`, or an em dash for a row that has no time of its own. */
    val time: String,
    val title: String,
    val type: String,
    val section: DaySection,
    val tone: RowTone,
    /** The state word shown beside the row. Never omitted for a coloured row. */
    val stateWord: String,
    val glyph: String,
    /** Minutes until it starts; negative once it has. */
    val minutesAway: Int,
    /** True when the row offers only `Tamam` — deferring it again changes nothing. */
    val doneOnly: Boolean,
)

data class DayPlanData(
    val rows: List<WidgetRow>,
    val dateLabel: String,
    val shortDateLabel: String,
    val clock: String,
    val hasPlan: Boolean,
)

/**
 * Today, in the order the widget must show it.
 *
 * Waiting items first — missed, then deferred — because the widget exists to
 * put them in front of the user. There is no scrolling anywhere in this widget,
 * so anything below the fold is invisible; a red row that scrolled out of sight
 * would defeat the whole point.
 */
internal suspend fun loadDayPlan(
    context: Context,
    /**
     * The row inside its undo window, if any.
     *
     * A completed block leaves the list — except this one. `Tamam` writes the
     * event immediately, so by the time the widget re-renders the block is
     * already DONE and would vanish, taking `Geri al` with it before anyone
     * could reach it.
     */
    undoId: String? = null,
    now: LocalDateTime = LocalDateTime.now(),
): DayPlanData {
    val repo = planRepo(context)
    val today = now.toLocalDate()
    val nowMinutes = now.hour * 60 + now.minute

    // The clock is what moves a block into ACTIVE or MISSED. Running the sweep
    // here means a widget refreshed at a block boundary shows the boundary,
    // rather than waiting for the app to be opened.
    runCatching { repo.sweepBlockStates(now) }

    val blocks = repo.blocksForDateOnce(today)

    val rows = blocks.mapNotNull { block ->
        val state = BlockState.from(block.state)
        // A completed block leaves the list. The widget answers "what is
        // waiting and what is next", and finished work is neither — unless it
        // is the row whose undo window is still open.
        if (state == BlockState.DONE && block.id != undoId) return@mapNotNull null
        // Prayer is a constraint the planner already routed around, not a row
        // to tick off.
        if (block.computed) return@mapNotNull null

        val start = hhmmToMinutes(block.start)
        val end = start + block.durMin
        val fixed = block.type in WeekParser.UNPLANNABLE_TYPES
        val away = start - nowMinutes

        val section: DaySection
        val tone: RowTone
        val word: String
        val glyph: String

        when {
            // Placed in the waiting section for its ten seconds, so that it
            // inherits that section's priority when rows are cut. On a 2×2
            // widget a row further down could be dropped before the undo is
            // reachable, which would make `Geri al` an offer the widget could
            // not keep.
            block.id == undoId && state == BlockState.DONE -> {
                section = DaySection.WAITING
                tone = RowTone.PLAIN
                word = "tamamlandı"
                glyph = WidgetGlyphs.DONE
            }
            state.isDeferred -> {
                section = DaySection.WAITING
                tone = RowTone.DEFERRED
                // The two deferrals read differently on purpose: "ertelendi" is
                // something you did today, "dünden" is something that outlived
                // a day. Same colour, different word.
                word = if (state == BlockState.CARRIED) "dünden" else "ertelendi"
                glyph = WidgetGlyphs.DEFERRED
            }
            state == BlockState.MISSED -> {
                section = DaySection.WAITING
                tone = RowTone.MISSED
                word = "kaçtı"
                glyph = WidgetGlyphs.MISSED
            }
            state == BlockState.ACTIVE || (!fixed && nowMinutes in start until end) -> {
                section = DaySection.NOW
                tone = RowTone.ACTIVE
                word = "${minutesToClock(end)}'da biter"
                glyph = WidgetGlyphs.ACTIVE
            }
            fixed -> {
                section = DaySection.NEXT
                tone = RowTone.FIXED
                word = durationWord(block.durMin)
                glyph = ""
            }
            else -> {
                section = DaySection.NEXT
                tone = RowTone.PLAIN
                word = durationWord(block.durMin)
                glyph = ""
            }
        }

        WidgetRow(
            id = block.id,
            // A carried block has no time. Showing its old one would rank it
            // among today's hours at a slot nobody chose.
            time = if (block.unscheduled) "—" else block.start,
            title = block.title,
            type = block.type,
            section = section,
            tone = tone,
            stateWord = word,
            glyph = glyph,
            minutesAway = away,
            // Deferring an already-deferred row would change nothing, so the
            // expanded row offers only the action that would.
            doneOnly = state.isDeferred,
        )
    }

    val ordered = rows.sortedWith(
        compareBy(
            { it.section.ordinal },
            // Inside "waiting": missed before deferred. A block whose time went
            // by unnoticed is more urgent than one you consciously put off.
            { if (it.section == DaySection.WAITING) it.tone.ordinal else 0 },
            { if (it.time == "—") Int.MAX_VALUE else hhmmToMinutes(it.time) },
        ),
    )

    return DayPlanData(
        rows = ordered,
        dateLabel = "Bugün · " + com.tanisman.tracker.ui.common.Dates.shortDay(today),
        shortDateLabel = "Bugün",
        clock = "%02d:%02d".format(now.hour, now.minute),
        hasPlan = blocks.isNotEmpty(),
    )
}

private fun minutesToClock(minutes: Int): String {
    val wrapped = minutes.coerceIn(0, 24 * 60)
    return "%02d:%02d".format((wrapped / 60) % 24, wrapped % 60)
}

private fun durationWord(minutes: Int): String = when {
    minutes < 60 -> "$minutes dk"
    minutes % 60 == 0 -> "${minutes / 60} s"
    else -> "%,.1f s".format(minutes / 60.0).replace('.', ',')
}

// ----------------------------------------------------------------- quarter

data class SubjectRow(
    val name: String,
    val done: Int,
    val total: Int,
    val pace: ChartMath.SubjectPace,
    /** `25 Eki`, when the subject declares a deadline. */
    val deadlineLabel: String?,
    val daysToDeadline: Int?,
)

data class QuarterData(
    val quarterId: String?,
    val week: Int,
    val weeks: Int,
    val subjects: List<SubjectRow>,
    /** Hours worked in each week of the quarter; null for weeks not yet reached. */
    val weeklyHours: List<Double?>,
    val weeklyBudget: Double,
) {
    val behindCount: Int
        get() = subjects.count {
            it.pace.status == ChartMath.PaceStatus.BEHIND ||
                it.pace.status == ChartMath.PaceStatus.FAR_BEHIND
        }
}

internal suspend fun loadQuarter(context: Context, now: LocalDateTime = LocalDateTime.now()): QuarterData {
    val db = entry(context).database()
    val quarter = db.quarters().currentOnce()
        ?: return QuarterData(null, 0, 0, emptyList(), emptyList(), 0.0)

    val start = runCatching { LocalDate.parse(quarter.start) }.getOrNull() ?: now.toLocalDate()
    val (week, fraction) = ChartMath.weekOfQuarter(start, quarter.weeks, now)

    val subjects = db.quarters().subjectsOnce(quarter.id)
    val milestones = db.quarters().milestonesOnce(quarter.id).groupBy { it.subjectId }

    val rows = subjects.map { subject ->
        val own = milestones[subject.id].orEmpty()
        val pace = ChartMath.pace(
            own.map { ChartMath.MilestonePace(it.estHours, it.dueWeek, it.doneAt != null) },
            week,
            fraction,
        )
        val deadline = subject.deadline?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        SubjectRow(
            name = subject.name,
            done = own.count { it.doneAt != null },
            total = own.size,
            pace = pace,
            deadlineLabel = deadline?.let { com.tanisman.tracker.ui.common.Dates.shortDate(it) },
            daysToDeadline = deadline?.let { (it.toEpochDay() - now.toLocalDate().toEpochDay()).toInt() },
        )
    }

    // Hours worked per week: completed blocks plus logged unplanned work. The
    // same definition the weekly review uses, so the strip and the retro cannot
    // disagree about a week.
    val weekly = (0 until quarter.weeks).map { index ->
        val monday = start.plusWeeks(index.toLong())
        if (monday > now.toLocalDate()) return@map null
        val blocks = db.blocks().between(monday.toString(), monday.plusDays(6).toString())
        val doneMinutes = blocks
            .filter { !it.computed && BlockState.from(it.state) == BlockState.DONE }
            .sumOf { it.durMin }
        val unplanned = db.offplan().between(monday.toString(), monday.plusDays(6).toString())
            .filter { it.category == OffplanCategory.UNPLANNED_WORK.wire }
            .sumOf { it.durationMin }
        (doneMinutes + unplanned) / 60.0
    }

    return QuarterData(
        quarterId = quarter.id,
        week = week,
        weeks = quarter.weeks,
        subjects = rows.take(MAX_SUBJECT_ROWS),
        weeklyHours = weekly,
        weeklyBudget = quarter.studyHoursPerWeek,
    )
}

// -------------------------------------------------------------------- week

data class DayColumn(
    val label: String,
    val doneMin: Int,
    val missedMin: Int,
    val plannedMin: Int,
    /** How many blocks left this day for the next one. Shown as a badge. */
    val carriedAway: Int,
    val isToday: Boolean,
)

data class WeekData(
    val label: String,
    val adherencePct: Int?,
    val adherenceDone: Int,
    val adherenceElapsed: Int,
    val plannedHours: Double,
    val unplannedHours: Double,
    val budgetHours: Double,
    val days: List<DayColumn>,
    /** At most one line, the highest-priority active signal. Null hides the row. */
    val signal: String?,
) {
    val maxColumnMinutes: Int
        get() = days.maxOfOrNull { it.doneMin + it.missedMin + it.plannedMin } ?: 0
}

internal suspend fun loadWeek(context: Context, now: LocalDateTime = LocalDateTime.now()): WeekData {
    val db = entry(context).database()
    val repo = planRepo(context)
    val today = now.toLocalDate()
    val weekId = WeekParser.weekIdOf(today)
    val monday = WeekParser.mondayOf(weekId) ?: today
    val nowMinutes = now.hour * 60 + now.minute

    val blocks = db.blocks().forWeekOnce(weekId)
    val plannable = blocks.filter { !it.computed && it.type !in WeekParser.UNPLANNABLE_TYPES }

    // Adherence counts only blocks whose end time has passed. Otherwise every
    // Monday morning reads close to zero, and a number that starts at failure
    // is one people stop looking at.
    val elapsed = plannable.filter { hasEnded(it, today, nowMinutes) }
    val done = elapsed.count { BlockState.from(it.state) == BlockState.DONE }

    val plannedMinutes = plannable
        .filter { BlockState.from(it.state) == BlockState.DONE }
        .sumOf { it.durMin }
    val unplannedMinutes = db.offplan().between(monday.toString(), monday.plusDays(6).toString())
        .filter { it.category == OffplanCategory.UNPLANNED_WORK.wire }
        .sumOf { it.durationMin }

    val labels = listOf("Pzt", "Sal", "Çar", "Per", "Cum", "Cmt", "Paz")
    val columns = (0..6).map { offset ->
        val date = monday.plusDays(offset.toLong())
        val ofDay = plannable.filter { it.date == date.toString() }
        DayColumn(
            label = labels[offset],
            doneMin = ofDay.filter { BlockState.from(it.state) == BlockState.DONE }.sumOf { it.durMin },
            missedMin = ofDay.filter { BlockState.from(it.state) == BlockState.MISSED }.sumOf { it.durMin },
            // Everything still to come, deferred included: those minutes are
            // still owed today.
            plannedMin = ofDay.filter { !BlockState.from(it.state).isSettled }.sumOf { it.durMin },
            // A block counts its minutes once, on the day it now lives. The day
            // it left shows a badge instead — otherwise a block carried three
            // times would be counted in four days' totals.
            carriedAway = blocks.count { it.carryCount > 0 && it.date == date.plusDays(1).toString() },
            isToday = date == today,
        )
    }

    val quarter = db.quarters().currentOnce()

    return WeekData(
        label = "Hafta ${weekId.substringAfter("W")} · " +
            "${com.tanisman.tracker.ui.common.Dates.shortDate(monday)}–" +
            com.tanisman.tracker.ui.common.Dates.shortDate(monday.plusDays(6)),
        adherencePct = ChartMath.adherencePct(done, elapsed.size),
        adherenceDone = done,
        adherenceElapsed = elapsed.size,
        plannedHours = plannedMinutes / 60.0,
        unplannedHours = unplannedMinutes / 60.0,
        budgetHours = quarter?.studyHoursPerWeek ?: DEFAULT_WEEKLY_BUDGET,
        days = columns,
        signal = runCatching { topSignal(repo, weekId) }.getOrNull(),
    )
}

/**
 * Has this block's window closed — that is, does it belong in the adherence
 * denominator yet?
 *
 * Three cases, and the middle one is the subtle one:
 *
 * - **Carried at least once**: yes, whatever its state now. Midnight has
 *   already moved it, which means there was a day it was owed and not done, and
 *   that day counts against the week. Excluding it would let a user raise their
 *   adherence by deferring everything, which is precisely backwards.
 * - **Deferred today, not yet carried**: no. The day is not over and it can
 *   still be done; counting it now would score the week on a decision the user
 *   is still in the middle of making.
 * - **Anything else**: its end time has passed.
 */
private fun hasEnded(block: BlockEntity, today: LocalDate, nowMinutes: Int): Boolean {
    if (block.carryCount > 0) return true
    if (BlockState.from(block.state).isDeferred) return false
    val date = runCatching { LocalDate.parse(block.date) }.getOrNull() ?: return false
    if (date < today) return true
    if (date > today) return false
    return nowMinutes >= hhmmToMinutes(block.start) + block.durMin
}

/**
 * One line, the highest-priority signal, or nothing.
 *
 * Priority order matters because the four signals recommend four different
 * actions, and showing two at once means the user picks whichever is easier.
 * The order is the one the weekly review uses.
 */
private suspend fun topSignal(repo: PlanRepository, weekId: String): String? {
    val signals = repo.weekSignals(weekId)
    signals.wrongSlot.firstOrNull()?.let {
        return "${it.title.take(28)} ${it.missCount}. kez kaçtı — saat yanlış"
    }
    signals.tooLarge.firstOrNull()?.let {
        val count = maxOf(it.snoozeCount, it.carryCount)
        return "${it.title.take(28)} $count. kez ertelendi — milestone bölünsün"
    }
    val worked = signals.hoursWorked
    if (worked > 0) {
        val unplannedShare = 1.0 - (signals.plannedHours.coerceAtMost(worked) / worked)
        if (unplannedShare > UNPLANNED_SHARE_LIMIT) {
            return "Plan dışı iş %${(unplannedShare * 100).toInt()} — tahminler gözden geçirilsin"
        }
    }
    return null
}

// --------------------------------------------------------------- countdown

data class CountdownData(
    val label: String,
    val targetLabel: String,
    val days: Int,
    /** Present but not yet configured. */
    val unconfigured: Boolean = false,
)

internal suspend fun loadCountdown(
    context: Context,
    id: String?,
    today: LocalDate = LocalDate.now(),
): CountdownData {
    val countdown = id?.let { reminderRepo(context).countdown(it) }
        ?: return CountdownData("Sayaç", "", 0, unconfigured = true)
    val target = runCatching { LocalDate.parse(countdown.targetDate) }.getOrNull()
        ?: return CountdownData(countdown.label, "", 0, unconfigured = true)
    return CountdownData(
        label = countdown.label,
        targetLabel = com.tanisman.tracker.ui.common.Dates.shortDate(target),
        // Local calendar days, no time of day: "2 days" should not become "1"
        // because it is currently the evening.
        days = (target.toEpochDay() - today.toEpochDay()).toInt(),
    )
}

/** The window in which a block is drawn with the red border. */
const val IMMINENT_MINUTES = 30

/** Five subjects is what a 4×3 widget can show without shrinking the text. */
private const val MAX_SUBJECT_ROWS = 5

/** Used only until a quarter is loaded and can say what the budget really is. */
private const val DEFAULT_WEEKLY_BUDGET = 22.0

/** Above this share, the estimates are wrong rather than the week. */
private const val UNPLANNED_SHARE_LIMIT = 0.40
