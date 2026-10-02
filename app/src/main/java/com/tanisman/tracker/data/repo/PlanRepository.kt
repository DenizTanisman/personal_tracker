package com.tanisman.tracker.data.repo

import com.tanisman.tracker.core.*
import com.tanisman.tracker.data.calendar.CalendarBridge
import com.tanisman.tracker.data.contracts.ContractBlock
import com.tanisman.tracker.data.contracts.ContractError
import com.tanisman.tracker.data.contracts.QuarterContract
import com.tanisman.tracker.data.contracts.WeekContract
import com.tanisman.tracker.data.contracts.WeekParser
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.*
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import com.tanisman.tracker.data.log.Ulid
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The block state machine of §5.3, as revised in M20.
 *
 * `SNOOZED` no longer means "moved to a new slot". It means the user deferred
 * the block and it is waiting, orange, on the day it was always on. Searching
 * for a free slot looked helpful and was not: it put the block back at a time
 * nobody chose, which the sweep then missed on the user's behalf a few hours
 * later. Deferring is a decision to do it *later today*, and the honest
 * rendering of that is a row with no time, not a fabricated one.
 *
 * `CARRIED` is what midnight does to a deferral that never happened.
 */
enum class BlockState(val wire: String) {
    PLANNED("planned"),
    ACTIVE("active"),
    DONE("done"),
    SNOOZED("snoozed"),
    MISSED("missed"),

    /**
     * Moved to a later day by the clock, with no time of its own.
     *
     * Distinct from `SNOOZED` because the two answer different questions: a
     * snooze is "not now", a carry is "not that day either". Only the second
     * accumulates into the signal that says the milestone is too large to sit
     * in one block.
     */
    CARRIED("carried"),
    ;

    /** Orange in every surface: deferred by hand, or deferred by the calendar. */
    val isDeferred: Boolean get() = this == SNOOZED || this == CARRIED

    /** Nothing more will happen to it today. */
    val isSettled: Boolean get() = this == DONE || this == MISSED

    companion object {
        fun from(wire: String?) = entries.firstOrNull { it.wire == wire } ?: PLANNED
    }
}

/** The four off-plan categories (C15). */
enum class OffplanCategory(val wire: String, val label: String) {
    REST("rest", "Dinlenme"),
    SOCIAL("social", "Sosyal"),
    UNPLANNED_WORK("unplanned_work", "Plansız iş"),
    LOST("lost", "Kayıp"),
}

@Singleton
class PlanRepository @Inject constructor(
    private val db: TrackerDatabase,
    private val log: EventLog,
    private val projector: Projector,
    private val config: ConfigRepository,
    private val calendar: CalendarBridge,
) {
    // ------------------------------------------------------------- contracts

    /**
     * C12 — record a contract file that failed validation.
     *
     * Nothing is committed, which is the whole point of the event: without it,
     * a rejected load leaves no trace at all, and "I loaded the file and
     * nothing happened" has no answer a week later. Every rule the file broke
     * goes in, not the first one.
     */
    suspend fun rejectContract(kind: String, errors: List<ContractError>) {
        val event = log.append(
            EventType.CONTRACT_REJECTED,
            buildJsonObject {
                put("kind", kind)
                putJsonArray("errors") {
                    errors.forEach {
                        add(
                            buildJsonObject {
                                put("field", it.field)
                                put("message", it.message)
                            },
                        )
                    }
                }
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /** C12 — commit a validated quarter contract. */
    suspend fun loadQuarter(contract: QuarterContract) {
        val event = log.append(
            EventType.QUARTER_LOADED,
            buildJsonObject {
                put("id", contract.quarter)
                put("start", contract.start)
                put("end", contract.end)
                put("weeks", contract.weeks)
                put("studyHoursTotal", contract.budget.studyHoursTotal)
                put("studyHoursPerWeek", contract.budget.studyHoursPerWeek)
                put("cutLevel", contract.budget.cutLevel)
                put("overheadPct", contract.budget.overheadPct)
                put("rawYaml", contract.rawYaml)
                put("loadedAt", OffsetDateTime.now().toString())
                putJsonArray("subjects") {
                    contract.subjects.forEach { s ->
                        add(
                            buildJsonObject {
                                put("id", s.id)
                                put("name", s.name)
                                put("share", s.share)
                                s.deadline?.let { put("deadline", it) }
                                putJsonArray("milestones") {
                                    s.milestones.forEach { m ->
                                        add(
                                            buildJsonObject {
                                                put("id", m.id)
                                                put("title", m.title)
                                                put("doneWhen", m.doneWhen)
                                                put("estHours", m.estHours)
                                                put("month", m.month)
                                                put("dueWeek", m.dueWeek)
                                            },
                                        )
                                    }
                                }
                            },
                        )
                    }
                }
            },
        )
        projector.applyLive(event)
    }

    /**
     * C13 — materialise a week.
     *
     * Declared blocks get a concrete date; prayer blocks are computed here from
     * the configured location and merged in. Any declared block that would sit
     * inside a prayer window is pushed after it — the contract cannot know
     * where the prayer falls, so the device resolves the collision rather than
     * silently double-booking.
     */
    suspend fun loadWeek(contract: WeekContract): Result<Int> = withContext(Dispatchers.IO) {
        val monday = WeekParser.mondayOf(contract.week)
            ?: return@withContext Result.failure(IllegalArgumentException("unparseable week id"))

        val declared = contract.blocks.map { block ->
            val date = monday.plusDays(WeekParser.dayIndex(block.day).toLong())
            block to date
        }

        val prayerBlocks = mutableListOf<Triple<String, LocalDate, PrayerSlot>>()
        for (offset in 0L..6L) {
            val date = monday.plusDays(offset)
            val times = prayerTimes(date) ?: continue
            for (slot in slotsOf(times, config.current().prayer.durationMin)) {
                prayerBlocks += Triple(WeekParser.dayName(offset.toInt()), date, slot)
            }
        }

        val payloadBlocks = mutableListOf<Map<String, Any?>>()
        val prayerWindows = prayerBlocks.groupBy { it.second }

        // M17.3 — busy time from the user's other calendars is a hard window
        // too. It was only ever pre-filling the `exceptions` lines in
        // WEEK INPUT, which tells the *planner* about the appointment and
        // leaves the device to schedule straight over it. Reading excludes this
        // app's own calendar, so a re-import never pushes blocks off the events
        // the last import wrote.
        val busyWindows = busyIntervals(monday, monday.plusDays(6)).groupBy { it.date }

        for ((block, date) in declared) {
            var start = block.startMinutes
            // A class, a shift or a dormitory block is somewhere the user has
            // to be at a time somebody else set. Pushing it past a prayer
            // window moves an eight-hour workday to nine in the evening —
            // which is what this did before the check existed. A prayer inside
            // one of these is observed inside it; it is the *movable* work that
            // gets rearranged around a constraint.
            val movable = block.type !in FIXED_COMMITMENT_TYPES
            val windows = if (movable) {
                prayerWindows[date].orEmpty().map { it.third.startMin to it.third.durMin } +
                    busyWindows[date].orEmpty().map { it.startMin to (it.endMin - it.startMin) }
            } else {
                emptyList()
            }
            for ((windowStart, windowDur) in windows.sortedBy { it.first }) {
                val end = start + block.durMin
                if (start < windowStart + windowDur && end > windowStart) {
                    start = windowStart + windowDur
                }
            }
            payloadBlocks += mapOf(
                "id" to block.id,
                "date" to date.toString(),
                "day" to block.day,
                "start" to minutesToHhmm(start),
                "durMin" to block.durMin,
                "type" to block.type,
                "ref" to block.ref,
                "title" to block.title,
                "notify" to block.notify,
                "computed" to false,
            )
        }

        for ((day, date, slot) in prayerBlocks) {
            payloadBlocks += mapOf(
                "id" to "prayer-$date-${slot.name}",
                "date" to date.toString(),
                "day" to day,
                "start" to minutesToHhmm(slot.startMin),
                "durMin" to slot.durMin,
                "type" to "prayer",
                "ref" to null,
                "title" to slot.label,
                "notify" to config.current().notifyDefaults.prayer,
                "computed" to true,
            )
        }

        val event = log.append(
            EventType.WEEK_LOADED,
            buildJsonObject {
                put("week", contract.week)
                put("quarterRef", contract.quarterRef)
                put("cutLevel", contract.cutLevel)
                put("loadedAt", OffsetDateTime.now().toString())
                putJsonArray("blocks") {
                    payloadBlocks.forEach { b ->
                        add(
                            buildJsonObject {
                                put("id", b["id"] as String)
                                put("date", b["date"] as String)
                                put("day", b["day"] as String)
                                put("start", b["start"] as String)
                                put("durMin", b["durMin"] as Int)
                                put("type", b["type"] as String)
                                (b["ref"] as String?)?.let { put("ref", it) }
                                put("title", b["title"] as String)
                                put("notify", b["notify"] as String)
                                put("computed", b["computed"] as Boolean)
                            },
                        )
                    }
                }
            },
        )
        projector.applyLive(event)
        syncWeekToCalendar(contract.week, monday)
        Result.success(payloadBlocks.size)
    }

    /**
     * C19 — one-way write into a dedicated calendar.
     *
     * A calendar event cannot carry a `ref`, a block state or a notification
     * policy, so the calendar is a projection of the plan and never a source
     * for it. Editing an event in Google Calendar therefore changes nothing
     * here; the next scheduler run sees it only as busy time.
     */
    suspend fun syncWeekToCalendar(week: String, monday: LocalDate): Int {
        val cfg = config.current().calendar
        if (!cfg.writeEnabled || !calendar.canWrite()) return 0
        val calendarId = calendar.ensureCalendar(cfg.targetName) ?: return 0
        val blocks = db.blocks().forWeekOnce(week).filter { !it.computed }
        val written = calendar.writeBlocks(calendarId, blocks, monday, monday.plusDays(6))
        // A count and a week, nothing else. The calendar holds titles; the log
        // does not need them, and the threat model says it must not have them.
        val event = log.append(
            EventType.CALENDAR_SYNCED,
            buildJsonObject {
                put("week", week)
                put("written", written)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
        return written
    }

    /** C19 — busy intervals from every other calendar, unformatted. */
    suspend fun busyIntervals(from: LocalDate, to: LocalDate): List<CalendarBridge.BusyInterval> {
        val cfg = config.current().calendar
        if (!cfg.readBusyEnabled || !calendar.canRead()) return emptyList()
        val own = calendar.ensureCalendar(cfg.targetName)
        return calendar.readBusy(from, to, own)
    }

    /**
     * The day's calendar events, for showing rather than for scheduling.
     *
     * Read fresh each time the day is shown and never stored: the calendar is
     * somebody else's record, and copying it into the log would mean this app
     * holding a second, staler copy of it for ever.
     *
     * Gated on the same switch as the busy read — one calendar permission, one
     * decision — and the app's own calendar is excluded, or every block would
     * appear twice: once as itself and once as the event it wrote.
     */
    suspend fun calendarEvents(date: LocalDate): List<CalendarBridge.DayEvent> {
        val cfg = config.current().calendar
        if (!cfg.readBusyEnabled || !calendar.canRead()) return emptyList()
        val own = calendar.ensureCalendar(cfg.targetName)
        return runCatching { calendar.readEvents(date, own) }.getOrDefault(emptyList())
    }

    /** Whether the day screen may show events at all, and why not if it may not. */
    fun calendarReadable(): Boolean =
        config.current().calendar.readBusyEnabled && calendar.canRead()

    /** C19 — busy intervals from every other calendar, as exception lines. */
    suspend fun busyExceptions(from: LocalDate, to: LocalDate): List<String> {
        val cfg = config.current().calendar
        if (!cfg.readBusyEnabled || !calendar.canRead()) return emptyList()
        val own = calendar.ensureCalendar(cfg.targetName)
        return calendar.asExceptionLines(calendar.readBusy(from, to, own))
    }

    // -------------------------------------------------------------- coverage

    /**
     * How much plan is left, in calendar days (CMD-001).
     *
     * @param firstUncovered the first day from today that no loaded week covers
     * @param daysLeft how many days away that is; zero means today has no plan
     */
    data class PlanCoverage(val firstUncovered: LocalDate, val daysLeft: Int)

    /**
     * Coverage is a property of the **week file**, not of a day having
     * something in it.
     *
     * A deliberately empty Sunday inside a loaded week is planned — the plan
     * says to do nothing — and treating it as uncovered would fire the one
     * notification in this app that cannot be dismissed, for a day that is
     * exactly as the user intended. Only weeks that passed validation are ever
     * loaded, so "has blocks for this week id" and "was loaded and validated"
     * are the same question.
     */
    suspend fun planCoverage(
        today: LocalDate = LocalDate.now(),
    ): PlanCoverage = withContext(Dispatchers.IO) {
        val loaded = db.blocks().loadedWeeks().toSet()
        var date = today
        // Bounded: a horizon this long already means the answer is "plenty".
        val horizon = today.plusDays(COVERAGE_HORIZON_DAYS)
        while (date <= horizon) {
            if (WeekParser.weekIdOf(date) !in loaded) {
                return@withContext PlanCoverage(date, (date.toEpochDay() - today.toEpochDay()).toInt())
            }
            date = date.plusDays(1)
        }
        PlanCoverage(horizon.plusDays(1), COVERAGE_HORIZON_DAYS.toInt() + 1)
    }

    // ---------------------------------------------------------------- prayer

    data class PrayerSlot(val name: String, val label: String, val startMin: Int, val durMin: Int)

    /** How many days of published times are stored, and the range they cover. */
    data class PrayerTable(val days: Int, val from: String?, val to: String?)

    fun prayerTableCount(): Flow<Int> = db.prayerTimes().count()

    suspend fun prayerTable(): PrayerTable = withContext(Dispatchers.IO) {
        PrayerTable(
            days = db.prayerTimes().countOnce(),
            from = db.prayerTimes().firstDate(),
            to = db.prayerTimes().lastDate(),
        )
    }

    /**
     * How far the pasted timetable still reaches.
     *
     * @param present whether there is a list at all
     * @param daysLeft days from today until the first day the list does not
     *   cover; zero means today is already past the end of it
     * @param lastCovered the last day before that gap, null when there is no list
     */
    data class PrayerTableCoverage(
        val present: Boolean,
        val daysLeft: Int,
        val lastCovered: LocalDate?,
    )

    /**
     * Measured as "the first day from today the list does not cover", not as
     * "the last date in the list minus today".
     *
     * A month pasted with one line skipped has a hole in it, and the difference
     * between the two measures is the difference between finding that out now
     * and finding it out on the morning of the missing day. It is the same
     * question [planCoverage] asks of the week files, answered the same way.
     *
     * A list that has run out entirely is not an error and not a gap in the
     * app: prayer times are computed on the device, and the list only overrides
     * that computation where it has a line (D-063). This is why [present]
     * exists — there is nothing to warn about when the user never pasted one.
     */
    suspend fun prayerTableCoverage(
        today: LocalDate = LocalDate.now(),
    ): PrayerTableCoverage = withContext(Dispatchers.IO) {
        if (db.prayerTimes().countOnce() == 0) {
            return@withContext PrayerTableCoverage(present = false, daysLeft = 0, lastCovered = null)
        }
        val covered = db.prayerTimes().datesFrom(today.toString()).toSet()
        var date = today
        while (date.toString() in covered) date = date.plusDays(1)
        PrayerTableCoverage(
            present = true,
            daysLeft = (date.toEpochDay() - today.toEpochDay()).toInt(),
            lastCovered = date.minusDays(1).takeIf { it >= today },
        )
    }

    /**
     * Put the day's prayer blocks back on the times the day's list says.
     *
     * A prayer block gets its minute when the week is loaded, so a table
     * entered afterwards would move the notification and the window and leave
     * the block itself sitting on the old computed time — the plan saying 13:01
     * while everything else said 13:09. This is the check the list is for, and
     * it runs whenever the list changes and once a day at the rollover.
     *
     * A block the user has moved by hand is moved too. The list is not a
     * suggestion: if the mosque says 13:09, 13:09 is when the prayer is, and a
     * block sitting elsewhere is out of date rather than deliberate. What it
     * does **not** touch is a day already spent — a prayer marked done keeps
     * the hour it actually happened in.
     *
     * @return how many blocks were moved
     */
    suspend fun syncPrayerBlocks(date: LocalDate): Int = withContext(Dispatchers.IO) {
        val times = prayerTimes(date) ?: return@withContext 0
        val byName = mapOf(
            "fajr" to times.fajr.toInt(),
            "dhuhr" to times.dhuhr.toInt(),
            "asr" to times.asr.toInt(),
            "maghrib" to times.maghrib.toInt(),
            "isha" to times.isha.toInt(),
        )
        var moved = 0
        for (block in db.blocks().forDateOnce(date.toString())) {
            if (!block.computed) continue
            if (BlockState.from(block.state).isSettled) continue
            val want = byName[block.id.substringAfterLast('-')] ?: continue
            if (hhmmToMinutes(block.start) == want) continue
            val event = log.append(
                EventType.BLOCK_EDITED,
                buildJsonObject {
                    put("id", block.id)
                    put("title", block.title)
                    put("start", minutesToHhmm(want))
                    put("durMin", block.durMin)
                    put("type", block.type)
                    put("notify", block.notify)
                    put("at", OffsetDateTime.now().toString())
                },
            )
            projector.applyLive(event)
            moved++
        }
        moved
    }

    /**
     * Record one day's published times.
     *
     * Written as an event like everything else, so a table entered by hand
     * survives a rebuild and travels with the log to a new phone. Re-entering a
     * date replaces it: the later event is simply folded over the earlier one.
     */
    suspend fun setPrayerTimes(
        date: LocalDate,
        fajr: String,
        sunrise: String,
        dhuhr: String,
        asr: String,
        maghrib: String,
        isha: String,
    ) {
        val event = log.append(
            EventType.PRAYER_TIMES_SET,
            buildJsonObject {
                put("date", date.toString())
                put("fajr", fajr)
                put("sunrise", sunrise)
                put("dhuhr", dhuhr)
                put("asr", asr)
                put("maghrib", maghrib)
                put("isha", isha)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * The day's prayer times: the published table first, the computation after.
     *
     * The device works them out from a latitude and a method, which is right to
     * within a minute or two — and wrong for someone who prays to a printed
     * table, because a plan that says 13:01 while the mosque says 13:09 is the
     * app arguing with the thing it is supposed to be helping with. Where a
     * day's times have been entered, they win; where they have not, the
     * computation stands in, so an unentered day is never a blank day.
     */
    suspend fun prayerTimes(date: LocalDate): PrayerTimes? = withContext(Dispatchers.Default) {
        db.prayerTimes().forDate(date.toString())?.let { row ->
            return@withContext PrayerTimes(
                date = date.toString(),
                fajr = row.fajr.toUInt(),
                sunrise = row.sunrise.toUInt(),
                dhuhr = row.dhuhr.toUInt(),
                asr = row.asr.toUInt(),
                maghrib = row.maghrib.toUInt(),
                isha = row.isha.toUInt(),
                highLatitudeFallback = false,
            )
        }
        val cfg = config.current().prayer
        val offsetSeconds = ZoneId.systemDefault().rules
            .getOffset(date.atStartOfDay()).totalSeconds
        runCatching {
            prayerTimesFor(
                date = date.toString(),
                lat = cfg.lat,
                lon = cfg.lon,
                tzOffsetMinutes = offsetSeconds / 60,
                method = when (cfg.method.lowercase()) {
                    "mwl" -> PrayerMethod.MWL
                    "isna" -> PrayerMethod.ISNA
                    "egyptian" -> PrayerMethod.EGYPTIAN
                    "karachi" -> PrayerMethod.KARACHI
                    "ummalqura", "umm_al_qura" -> PrayerMethod.UMM_AL_QURA
                    else -> PrayerMethod.DIYANET
                },
                asr = if (cfg.asr.equals("hanafi", true)) AsrMethod.HANAFI else AsrMethod.STANDARD,
                adjustments = PrayerAdjustments(
                    fajrMin = cfg.adjustments.fajr,
                    sunriseMin = cfg.adjustments.sunrise,
                    dhuhrMin = cfg.adjustments.dhuhr,
                    asrMin = cfg.adjustments.asr,
                    maghribMin = cfg.adjustments.maghrib,
                    ishaMin = cfg.adjustments.isha,
                ),
            )
        }.getOrNull()
    }

    private fun slotsOf(times: PrayerTimes, durationMin: Int): List<PrayerSlot> = listOf(
        PrayerSlot("fajr", "Sabah", times.fajr.toInt(), durationMin),
        PrayerSlot("dhuhr", "Öğle", times.dhuhr.toInt(), durationMin),
        PrayerSlot("asr", "İkindi", times.asr.toInt(), durationMin),
        PrayerSlot("maghrib", "Akşam", times.maghrib.toInt(), durationMin),
        PrayerSlot("isha", "Yatsı", times.isha.toInt(), durationMin),
    )

    // ------------------------------------------------- windows and reflow

    /**
     * The window each prayer of a day may be observed in.
     *
     * These are not configured because they are not preferences. Fajr runs from
     * fajr until sunrise, dhuhr from dhuhr until asr, asr until maghrib,
     * maghrib until isha — each window ends where the next prayer begins, which
     * is why `sunrise` is computed at all even though nothing is prayed at it.
     * Isha runs to the end of the day; the true end is the next fajr, but a
     * window that crosses midnight cannot be expressed in minutes-of-day and
     * nobody is scheduling work at 04:00 anyway.
     */
    suspend fun prayerWindows(
        date: LocalDate,
        dayEndMin: Int = hhmmToMinutes(config.current().planning.dayEnd),
    ): Map<String, TimeWindow> {
        val times = prayerTimes(date) ?: return emptyMap()
        val duration = config.current().prayer.durationMin
        fun window(name: String, label: String, from: Int, to: Int) =
            name to TimeWindow(from, to, label, duration)
        return mapOf(
            window("fajr", "Sabah namazı", times.fajr.toInt(), times.sunrise.toInt()),
            window("dhuhr", "Öğle namazı", times.dhuhr.toInt(), times.asr.toInt()),
            window("asr", "İkindi namazı", times.asr.toInt(), times.maghrib.toInt()),
            window("maghrib", "Akşam namazı", times.maghrib.toInt(), times.isha.toInt()),
            window("isha", "Yatsı namazı", times.isha.toInt(), maxOf(times.isha.toInt() + 60, dayEndMin)),
        )
    }

    /**
     * The meal window a block belongs to.
     *
     * By its name first: "Lunch" is lunch wherever it has been dragged to, and
     * looking the window up from the block's current position instead would let
     * a lunch dragged into the evening quietly become dinner and pass a rule it
     * had just broken. Only when the name says nothing does the position decide.
     *
     * A block that matches neither keeps no window at all — it is a meal the
     * plan put somewhere unusual on purpose, and inventing a constraint for it
     * would refuse a move the user never asked to be protected from.
     */
    fun mealWindowFor(startMin: Int, durMin: Int, title: String = ""): TimeWindow? {
        val meals = config.current().meals
        val named = title.lowercase().let { name ->
            meals.firstOrNull { meal ->
                MEAL_NAMES[meal.id]?.any { it in name } == true
            }
        }
        val meal = named ?: meals.firstOrNull {
            startMin >= hhmmToMinutes(it.from) && startMin < hhmmToMinutes(it.to)
        } ?: return null
        return TimeWindow(
            fromMin = hhmmToMinutes(meal.from),
            toMin = hhmmToMinutes(meal.to),
            label = meal.label,
            minDurationMin = minOf(meal.minMinutes, durMin),
        )
    }

    /** Build the reflow item for one block, with whatever window applies to it. */
    private suspend fun reflowItem(
        block: BlockEntity,
        windows: Map<String, TimeWindow>,
        now: java.time.LocalDateTime,
        today: LocalDate,
    ): DayReflow.Item {
        val start = hhmmToMinutes(block.start)
        val state = BlockState.from(block.state)
        val nowMinutes = now.hour * 60 + now.minute
        val isToday = block.date == today.toString()
        return DayReflow.Item(
            id = block.id,
            title = block.title,
            durMin = block.durMin,
            startMin = start,
            // Three reasons a row cannot move: somebody else set its time, it
            // has already happened, or it is happening now. Re-timing an hour
            // that is over would rewrite history the weekly review reads back.
            fixed = block.type in IMMOVABLE_TYPES ||
                state.isSettled ||
                (isToday && nowMinutes >= start),
            // A prayer and a meal move like anything else; what they cannot do
            // is leave their window. The afternoon prayer may be prayed any
            // time between asr and maghrib, and lunch is lunch between 11:30
            // and 17:00 — outside that they are something else.
            window = when {
                block.computed -> windows[block.id.substringAfterLast('-')]
                block.type == "meal" -> mealWindowFor(start, block.durMin, block.title)
                else -> null
            },
            // A prayer moves on its own and nothing moves because of it. A meal
            // does not: it is a slot in the day that really does take the time,
            // and the afternoon behind it moves when it moves.
            standalone = block.computed,
        )
    }

    /**
     * Re-time a day after the user has reordered it.
     *
     * @param orderedIds every block of the day, in the order the user put them
     * @return the outcome; nothing is written when it is [DayReflow.Outcome.Blocked]
     */
    suspend fun reorderDay(
        date: LocalDate,
        orderedIds: List<String>,
        /**
         * The row the user actually dragged.
         *
         * Needed so that "nothing happened" can say why. A block that cannot
         * move is skipped by the reflow, which is correct and completely
         * silent — the row springs back and the user is left guessing whether
         * the gesture failed or the app did.
         */
        movedId: String? = null,
        now: java.time.LocalDateTime = java.time.LocalDateTime.now(),
    ): DayReflow.Outcome = withContext(Dispatchers.IO) {
        val all = db.blocks().forDateOnce(date.toString())
        movedId?.let { id ->
            val dragged = all.firstOrNull { it.id == id }
            immovableReason(dragged, now)?.let { reason ->
                return@withContext DayReflow.Outcome.Blocked(id, dragged?.title.orEmpty(), reason)
            }
        }
        val blocks = all.filter { !it.unscheduled }.associateBy { it.id }
        if (blocks.isEmpty()) return@withContext DayReflow.Outcome.Moved(emptyMap())

        val windows = prayerWindows(date)
        val today = now.toLocalDate()

        val byTime = blocks.values
            .sortedBy { hhmmToMinutes(it.start) }
            .map { reflowItem(it, windows, now, today) }

        val cfg = config.current()
        val outcome = DayReflow.plan(
            current = byTime,
            order = orderedIds.filter { blocks.containsKey(it) },
            movedId = movedId,
            latestEndMin = hhmmToMinutes(cfg.planning.dayEnd),
        )
        if (outcome is DayReflow.Outcome.Moved && outcome.starts.isNotEmpty()) {
            val event = log.append(
                EventType.BLOCKS_RESCHEDULED,
                buildJsonObject {
                    put("date", date.toString())
                    put("at", OffsetDateTime.now().toString())
                    putJsonArray("moves") {
                        outcome.starts.forEach { (id, start) ->
                            add(
                                buildJsonObject {
                                    put("id", id)
                                    put("start", minutesToHhmm(start))
                                },
                            )
                        }
                    }
                },
            )
            projector.applyLive(event)
        }
        outcome
    }

    /**
     * Edit one block by hand.
     *
     * Validated against the same windows as a drag. A prayer moved outside its
     * window, or a lunch moved to midnight, is refused here too — otherwise the
     * edit sheet would be a way around the rule the drag enforces.
     *
     * @return null on success, or the reason it was refused.
     */
    suspend fun editBlock(
        id: String,
        title: String,
        startMin: Int,
        durMin: Int,
        type: String,
        notify: String,
        now: java.time.LocalDateTime = java.time.LocalDateTime.now(),
    ): String? = withContext(Dispatchers.IO) {
        val block = db.blocks().byId(id) ?: return@withContext "Blok bulunamadı"
        if (durMin <= 0) return@withContext "Süre sıfırdan büyük olmalı"
        val cfg = config.current()
        if (startMin + durMin > hhmmToMinutes(cfg.planning.dayEnd)) {
            return@withContext "Gün sonunu aşıyor"
        }

        val date = runCatching { LocalDate.parse(block.date) }.getOrNull()
        val window = when {
            block.computed -> date?.let { prayerWindows(it)[id.substringAfterLast('-')] }
            type == "meal" -> mealWindowFor(startMin, durMin, title)
            else -> null
        }
        window?.let {
            if (!it.fits(startMin, durMin)) {
                return@withContext "${it.label} ${hhmm(it.fromMin)}–${hhmm(it.toMin)} arasında olmalı"
            }
            if (durMin < it.minDurationMin) {
                return@withContext "${it.label} en az ${it.minDurationMin} dakika olmalı"
            }
        }

        // Overlap with anything else on the day is a contradiction the screen
        // cannot resolve, so it is named rather than silently allowed.
        val clash = db.blocks().forDateOnce(block.date)
            .filter { it.id != id && !it.unscheduled }
            .firstOrNull { other ->
                val otherStart = hhmmToMinutes(other.start)
                startMin < otherStart + other.durMin && startMin + durMin > otherStart
            }
        if (clash != null) return@withContext "${clash.start} ${clash.title} ile çakışıyor"

        val event = log.append(
            EventType.BLOCK_EDITED,
            buildJsonObject {
                put("id", id)
                put("title", title.trim().ifEmpty { block.title })
                put("start", minutesToHhmm(startMin))
                put("durMin", durMin)
                put("type", type)
                put("notify", notify)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
        null
    }

    /**
     * Remove a block from the plan.
     *
     * The way out of a situation D-022 creates on purpose: a re-imported week
     * keeps any block something has happened to, which is right — the week so
     * far is a fact, not a line in a file — but it means a block left over from
     * a week that was replaced can sit in the day for ever with nothing able to
     * remove it.
     *
     * A prayer block is refused. It is computed, so deleting it would only
     * remove it until the next time a week is loaded, and a delete that quietly
     * undoes itself is worse than a button that says no.
     *
     * @return null on success, or the reason it was refused.
     */
    /**
     * What clearing the plan through a date would remove.
     *
     * @param blocks how many plan blocks go
     * @param days how many days they are spread over
     * @param prayers how many computed prayer blocks stay
     */
    data class PlanClearPreview(val blocks: Int, val days: Int, val prayers: Int)

    suspend fun planClearPreview(
        through: LocalDate,
    ): PlanClearPreview = withContext(Dispatchers.IO) {
        val rows = db.blocks().through(through.toString())
        val (computed, plan) = rows.partition { it.computed }
        PlanClearPreview(
            blocks = plan.size,
            days = plan.map { it.date }.distinct().size,
            prayers = computed.size,
        )
    }

    /**
     * Abandon the plan up to and including [through] (D-069).
     *
     * A plan that has been overtaken — a week that did not happen, a stretch
     * given up on — leaves rows nothing removes. Deleting them one at a time is
     * the only way the app offered, and a day holds fifteen of them.
     *
     * **Prayer blocks stay.** They are computed rather than planned (D-010):
     * a prayer is a fact about the day, not something the user undertook to do,
     * and deleting one only removes it until the next week is loaded. This is
     * the same refusal [deleteBlock] makes, for the same reason.
     *
     * **The gap is not closed.** [deleteBlock] pulls the rest of the day up to
     * fill the hole a removed block leaves, which is right for one block and
     * wrong for all of them: there is nothing left to pull up, and the "hole"
     * is the point.
     *
     * One `block_deleted` event each rather than one bulk event, so a rebuild
     * from the log lands exactly here — and so a day cleared by hand and a day
     * cleared by this are the same thing to everything downstream.
     *
     * @return how many blocks were removed
     */
    suspend fun clearPlanThrough(through: LocalDate): Int = withContext(Dispatchers.IO) {
        val doomed = db.blocks().through(through.toString()).filterNot { it.computed }
        for (block in doomed) {
            val event = log.append(
                EventType.BLOCK_DELETED,
                buildJsonObject {
                    put("id", block.id)
                    put("at", OffsetDateTime.now().toString())
                },
            )
            projector.applyLive(event)
        }
        doomed.size
    }

    suspend fun deleteBlock(
        id: String,
        now: java.time.LocalDateTime = java.time.LocalDateTime.now(),
    ): String? = withContext(Dispatchers.IO) {
        val block = db.blocks().byId(id) ?: return@withContext "Blok bulunamadı"
        if (block.computed) {
            return@withContext "Namaz blokları cihazda hesaplanır, silinemez"
        }

        /*
         * Work out where everything else lands *before* the block goes.
         *
         * A delete that only removes the row leaves a hole the size of the
         * block, and the rest of the day sits behind it doing nothing — which
         * is exactly the complaint that prompted this. The blocks after it move
         * up to take the slot, keeping the transitions they had.
         *
         * It has to be computed first: once the row is gone, the gap it left is
         * indistinguishable from a gap somebody put there on purpose.
         */
        val date = runCatching { LocalDate.parse(block.date) }.getOrNull()
        val closing = date?.let { closeTheGap(it, id, now) }.orEmpty()

        val event = log.append(
            EventType.BLOCK_DELETED,
            buildJsonObject {
                put("id", id)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)

        if (closing.isNotEmpty() && date != null) {
            val moved = log.append(
                EventType.BLOCKS_RESCHEDULED,
                buildJsonObject {
                    put("date", date.toString())
                    put("at", OffsetDateTime.now().toString())
                    putJsonArray("moves") {
                        closing.forEach { (blockId, start) ->
                            add(
                                buildJsonObject {
                                    put("id", blockId)
                                    put("start", minutesToHhmm(start))
                                },
                            )
                        }
                    }
                },
            )
            projector.applyLive(moved)
        }
        null
    }

    /**
     * Where the day's blocks land once [removedId] is taken out of it.
     *
     * The blocks behind it move up into the space it leaves, and the shift
     * stops at the next fixed commitment: what sits after a lecture was
     * arranged relative to the lecture, not to the hole.
     *
     * @return the new start minute per block id, for blocks that actually moved
     */
    private suspend fun closeTheGap(
        date: LocalDate,
        removedId: String,
        now: java.time.LocalDateTime,
    ): Map<String, Int> {
        val windows = prayerWindows(date)
        val today = now.toLocalDate()
        val byTime = db.blocks().forDateOnce(date.toString())
            .filter { !it.unscheduled }
            .sortedBy { hhmmToMinutes(it.start) }
            .map { reflowItem(it, windows, now, today) }

        val outcome = DayReflow.planAfterRemoving(
            current = byTime,
            removedId = removedId,
            latestEndMin = hhmmToMinutes(config.current().planning.dayEnd),
        )
        // A compaction that cannot be laid out leaves the day alone. The block
        // still goes; only the tidying is skipped, and a hole is a smaller
        // problem than a refusal to delete.
        return (outcome as? DayReflow.Outcome.Moved)?.starts.orEmpty()
    }

    // ------------------------------------------------------- state machine

    /**
     * §5.3. `MISSED` and `SNOOZED` stay distinct: three misses mean the slot is
     * wrong and the scheduler should move it, three snoozes mean the task is
     * too large and should be split. Merging them destroys that signal.
     */
    suspend fun setBlockState(
        id: String,
        state: BlockState,
        newStart: String? = null,
        newDate: LocalDate? = null,
    ) {
        val event = log.append(
            EventType.BLOCK_STATE_CHANGED,
            buildJsonObject {
                put("id", id)
                put("state", state.wire)
                put("at", OffsetDateTime.now().toString())
                newStart?.let { put("newStart", it) }
                newDate?.let { put("newDate", it.toString()) }
            },
        )
        projector.applyLive(event)
    }

    /**
     * Undo a tap on a block.
     *
     * The caller passes the row as it was before the tap, because the log has
     * no previous row to consult — an undo in an append-only store is a new
     * fact that names the old one.
     */
    suspend fun revertBlock(before: BlockEntity, undoing: BlockState) {
        val event = log.append(
            EventType.BLOCK_STATE_REVERTED,
            buildJsonObject {
                put("id", before.id)
                put("state", before.state)
                put("start", before.start)
                put("date", before.date)
                put("unscheduled", before.unscheduled)
                put("undo", undoing.wire)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * C14 — defer a block, revised in M20.
     *
     * The previous implementation searched the rest of the day for a slot that
     * fitted and moved the block into it. That was wrong in a way that only
     * shows up in use: the block reappeared at a time nobody had chosen, sitting
     * in front of work that *had* been chosen, and when the user did not do it
     * at that invented time the sweep wrote it off as `MISSED` — turning a
     * deliberate "later" into a miss, and merging the two counters §5.3 exists
     * to keep apart.
     *
     * So a deferral now does what the word means. The block stays on its day,
     * loses its time, and waits in orange until either the user completes it or
     * the day ends. Midnight is what moves it — see [carryDeferred].
     *
     * A block already deferred is not deferred again: there is nothing left to
     * defer it past, and counting the second tap would inflate the signal.
     *
     * @return null, always. The signature keeps its old shape because callers
     *   used it to report the new time, and there no longer is one.
     */
    suspend fun snoozeBlock(
        id: String,
        @Suppress("UNUSED_PARAMETER") now: java.time.LocalDateTime = java.time.LocalDateTime.now(),
    ): String? = withContext(Dispatchers.IO) {
        val block = db.blocks().byId(id) ?: return@withContext null
        if (BlockState.from(block.state).isDeferred) return@withContext null
        val event = log.append(
            EventType.BLOCK_STATE_CHANGED,
            buildJsonObject {
                put("id", id)
                put("state", BlockState.SNOOZED.wire)
                put("at", OffsetDateTime.now().toString())
                // It keeps its day and gives up its time. Not `newDate`: it has
                // not moved anywhere yet, and saying it had would put it on
                // tomorrow's widget this afternoon.
                put("unscheduled", true)
            },
        )
        projector.applyLive(event)
        null
    }

    /**
     * Midnight — move every deferral that did not happen onto the new day.
     *
     * Runs before the widgets re-render, so the first thing the morning shows is
     * accurate. Three rules, each one a thing that went wrong in an earlier
     * design:
     *
     * - **A `MISSED` block is never carried.** It had a time, the time passed,
     *   nothing was done. Carrying it would make every missed block reappear
     *   forever and destroy the "three misses means the slot is wrong" signal by
     *   never letting the block reach a fourth.
     * - **`carry_count` is written absolutely**, so replaying the log twice does
     *   not produce a block that claims to have been carried a fortnight.
     * - **After [MAX_CARRIES] days it stops being a plan.** A block nobody has
     *   done in a week is not waiting for a better slot, it is an item that was
     *   never going to happen this week. It leaves the plan for the capture
     *   inbox, where triage can decide about it like anything else.
     *
     * @return how many blocks moved.
     */
    suspend fun carryDeferred(
        today: LocalDate = LocalDate.now(),
    ): Int = withContext(Dispatchers.IO) {
        // Everything deferred and left on a day that is now over.
        val stale = db.blocks().deferredThrough(today.minusDays(1).toString())
        var moved = 0
        for (block in stale) {
            val nextCarry = block.carryCount + 1
            if (nextCarry > MAX_CARRIES) {
                abandonBlock(block)
                moved++
                continue
            }
            val event = log.append(
                EventType.BLOCK_CARRIED,
                buildJsonObject {
                    put("id", block.id)
                    put("date", today.toString())
                    put("day", WeekParser.dayName(today.dayOfWeek.value - 1))
                    put("carryCount", nextCarry)
                    put("at", OffsetDateTime.now().toString())
                },
            )
            projector.applyLive(event)
            moved++
        }
        moved
    }

    /**
     * A block that has been carried for a week leaves the plan.
     *
     * It becomes a captured item rather than being deleted: the user did put it
     * in a week once, and silently dropping the only record of that is how a
     * planner loses work. It arrives in the inbox with its own history as the
     * reason, so triage has something to decide about.
     */
    private suspend fun abandonBlock(block: BlockEntity) {
        val itemId = Ulid.generate()
        val captured = log.append(
            EventType.ITEM_CAPTURED,
            buildJsonObject {
                put("id", itemId)
                put("createdAt", OffsetDateTime.now().toString())
                put("kind", "note")
                put("why", block.title.take(50))
                put(
                    "note",
                    "Plandan düştü: ${block.week} · ${block.carryCount} gün devredildi, yapılmadı.",
                )
                put("source", "manual")
            },
        )
        projector.applyLive(captured)

        val event = log.append(
            EventType.BLOCK_ABANDONED,
            buildJsonObject {
                put("id", block.id)
                put("itemId", itemId)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * Drive the two transitions in §5.3 that time causes rather than the user:
     * `PLANNED -> ACTIVE` when a block starts, and `PLANNED|ACTIVE -> MISSED`
     * when it ends untouched.
     *
     * Without this the `MISSED` counter never moves, so "three misses means the
     * slot is wrong" - one of the three signals the weekly review exists to
     * produce - never fires. It also means `activeBlock()` always answers null,
     * which is what the bubble uses to decide it should be opaque and what the
     * off-plan sheet uses to name the block being displaced.
     *
     * Idempotent: a transition is only written when the stored state actually
     * differs, so running this on every screen open costs one read.
     *
     * @return how many blocks changed state.
     */
    suspend fun sweepBlockStates(
        now: java.time.LocalDateTime = java.time.LocalDateTime.now(),
    ): Int = withContext(Dispatchers.IO) {
        val today = now.toLocalDate()
        val nowMinutes = now.hour * 60 + now.minute
        var changed = 0

        for (block in db.blocks().forDateOnce(today.toString())) {
            // A prayer block is a constraint, not a task: it is never missed and
            // never needs ticking.
            if (block.computed) continue
            // A carried block has no time of its own, so there is nothing to
            // be late for. It waits until the user places it or does it.
            if (block.unscheduled) continue
            val state = BlockState.from(block.state)
            if (state.isSettled) continue
            // A deferral the user made on purpose. It has no time left to be
            // late for, and calling it missed would merge the two signals §5.3
            // keeps apart. Midnight decides what happens to it, not the clock
            // during the day.
            if (state.isDeferred) continue
            // A class, a dorm evening or a meal is somewhere the user is, not a
            // task they perform. Marking lunch as missed puts a red row on the
            // widget for having eaten late.
            if (block.type in WeekParser.UNPLANNABLE_TYPES) continue

            val start = hhmmToMinutes(block.start)
            val end = start + block.durMin

            val next = when {
                nowMinutes >= end -> BlockState.MISSED
                nowMinutes >= start && state == BlockState.PLANNED -> BlockState.ACTIVE
                else -> null
            }
            if (next == null) continue
            if (next == state) continue

            setBlockState(block.id, next)
            changed++
        }

        // Anything left ACTIVE from an earlier day never ended properly.
        db.blocks().active()?.let { stale ->
            if (stale.date < today.toString()) {
                setBlockState(stale.id, BlockState.MISSED)
                changed++
            }
        }
        changed
    }

    suspend fun setBlockNotify(id: String, notify: String) {
        val event = log.append(
            EventType.BLOCK_NOTIFY_CHANGED,
            buildJsonObject {
                put("id", id)
                put("notify", notify)
            },
        )
        projector.applyLive(event)
    }

    suspend fun completeMilestone(id: String, done: Boolean) {
        val event = log.append(
            EventType.MILESTONE_DONE,
            buildJsonObject {
                put("id", id)
                if (done) put("doneAt", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    // -------------------------------------------------------------- off-plan

    /**
     * C15 — log time that did not go to the plan.
     *
     * When a block is displaced it is set to `SNOOZED` first, and the caller
     * has already shown the user which block is being given up. Deciding that
     * silently would make the ledger of the week meaningless.
     */
    suspend fun logOffplan(
        durationMin: Int,
        category: OffplanCategory,
        ref: String? = null,
        note: String? = null,
        displacedBlockId: String? = null,
        retro: Boolean = false,
        date: LocalDate = LocalDate.now(),
        /** `HH:mm` the time being logged began. Required for a retro entry. */
        startsAt: String? = null,
    ) {
        if (displacedBlockId != null) {
            // Displacement is a snooze — the user is spending the block's time
            // on something else — so it goes through the same path and gets the
            // same treatment: a later slot if the day still has one, and the
            // snooze counter either way. Never a miss (C15).
            snoozeBlock(displacedBlockId)
        }
        val event = log.append(
            EventType.OFFPLAN_LOGGED,
            buildJsonObject {
                put("id", Ulid.generate())
                put("ts", OffsetDateTime.now().toString())
                put("date", date.toString())
                put("durationMin", durationMin)
                put("category", category.wire)
                ref?.let { put("ref", it) }
                note?.let { put("note", it) }
                displacedBlockId?.let { put("displaced", it) }
                put("entered", if (retro) "retro" else "live")
                startsAt?.let { put("startsAt", it) }
            },
        )
        projector.applyLive(event)
    }

    /** C16 — intervals of the day that carry neither a block nor an off-plan log. */
    suspend fun unloggedGaps(
        date: LocalDate = LocalDate.now(),
        now: java.time.LocalDateTime = java.time.LocalDateTime.now(),
    ): List<IntRange> = withContext(Dispatchers.IO) {
        val cfg = config.current().planning
        val dayStart = hhmmToMinutes(cfg.dayStart)
        // The day cannot be unlogged past the present. Closing the day at
        // 20:00 used to offer the four hours after it as a gap, which is not
        // time anybody failed to account for — it has not happened yet.
        val dayEnd = if (date == now.toLocalDate()) {
            minOf(hhmmToMinutes(cfg.dayEnd), now.hour * 60 + now.minute)
        } else {
            hhmmToMinutes(cfg.dayEnd)
        }
        if (dayEnd <= dayStart) return@withContext emptyList()

        val covered = mutableListOf<IntRange>()
        db.blocks().forDateOnce(date.toString())
            .filter { BlockState.from(it.state) != BlockState.MISSED }
            .forEach {
                val s = hhmmToMinutes(it.start)
                covered += s until (s + it.durMin)
            }
        db.offplan().forDate(date.toString()).forEach { logRow ->
            // A retro entry says when it started; a live one ended when it was
            // written. Reading both the same way puts this morning's gap-fill
            // in the hours before midnight.
            val from = logRow.startsAt
                ?.let { hhmmToMinutes(it) }
                ?: (hhmmToMinutes(logRow.ts.substring(11, 16)) - logRow.durationMin)
            covered += from.coerceAtLeast(0) until (from + logRow.durationMin).coerceAtMost(1440)
        }

        val busy = BooleanArray(1440)
        covered.forEach { range -> for (m in range) if (m in 0..1439) busy[m] = true }

        val gaps = mutableListOf<IntRange>()
        var start = -1
        for (m in dayStart..dayEnd.coerceAtMost(1439)) {
            if (!busy[m] && start < 0) start = m
            if ((busy[m] || m == dayEnd.coerceAtMost(1439)) && start >= 0) {
                val end = if (busy[m]) m else m + 1
                // Anything under fifteen minutes is noise, not a gap worth asking about.
                if (end - start >= 15) gaps += start until end
                start = -1
            }
        }
        gaps
    }

    // ---------------------------------------------------------------- review

    data class WeekSignals(
        val week: String,
        /** Plan adherence and hours worked are reported separately and never merged. */
        val adherencePct: Int,
        val hoursWorked: Double,
        val plannedHours: Double,
        val retroRatioPct: Int,
        /** Blocks missed three times running — the slot is wrong (§5.3). */
        val wrongSlot: List<BlockEntity>,
        /** Blocks snoozed three times running — the task is too large. */
        val tooLarge: List<BlockEntity>,
        val doneMilestones: List<MilestoneEntity>,
        val carryover: List<BlockEntity>,
    )

    /** C17 — the three signals and the two figures. */
    suspend fun weekSignals(week: String): WeekSignals = withContext(Dispatchers.IO) {
        val blocks = db.blocks().forWeekOnce(week)
        // `meal` joined `class` and `dorm` here in M20: eating is not a plan
        // the week should be scored against, and counting it inflated adherence
        // by however many meals were in the file.
        val plannable = blocks.filter { !it.computed && it.type !in WeekParser.UNPLANNABLE_TYPES }
        val done = plannable.count { BlockState.from(it.state) == BlockState.DONE }
        val adherence = if (plannable.isEmpty()) 0 else (done * 100) / plannable.size

        val monday = WeekParser.mondayOf(week)
        val offplan = if (monday != null) {
            db.offplan().between(monday.toString(), monday.plusDays(6).toString())
        } else {
            emptyList()
        }
        val retro = offplan.count { it.entered == "retro" }
        val retroPct = if (offplan.isEmpty()) 0 else (retro * 100) / offplan.size

        // Hours worked counts what actually happened, plan or not. Adherence
        // counts whether the plan was followed. A week can score badly on one
        // and well on the other, and both numbers are worth knowing.
        val doneMinutes = plannable.filter { BlockState.from(it.state) == BlockState.DONE }.sumOf { it.durMin }
        val offplanWork = offplan.filter { it.category == OffplanCategory.UNPLANNED_WORK.wire }
            .sumOf { it.durationMin }

        val quarter = db.quarters().currentOnce()
        val milestones = quarter?.let { db.quarters().milestonesOnce(it.id) }.orEmpty()

        WeekSignals(
            week = week,
            adherencePct = adherence,
            hoursWorked = (doneMinutes + offplanWork) / 60.0,
            plannedHours = plannable.sumOf { it.durMin } / 60.0,
            retroRatioPct = retroPct,
            wrongSlot = blocks.filter { it.missCount >= SIGNAL_THRESHOLD },
            // A deferral the user typed and a deferral midnight performed both
            // say the same thing about the size of the task, so the signal
            // reads whichever is higher rather than only the taps.
            tooLarge = blocks.filter {
                maxOf(it.snoozeCount, it.carryCount) >= SIGNAL_THRESHOLD
            },
            doneMilestones = milestones.filter { it.doneAt != null },
            carryover = plannable.filter {
                BlockState.from(it.state).let { st -> st == BlockState.MISSED || st.isDeferred }
            },
        )
    }

    /** C17 — the `WEEK INPUT` block, copied into chat verbatim. */
    suspend fun buildWeekInput(
        week: String,
        exceptions: List<String> = emptyList(),
    ): String = withContext(Dispatchers.IO) {
        val signals = weekSignals(week)
        // Anything already booked elsewhere is an exception the planner has to
        // work around, and it is cheaper to read it than to retype it.
        val monday = WeekParser.mondayOf(week)
        val allExceptions = exceptions + if (monday != null) {
            busyExceptions(monday, monday.plusDays(6))
        } else {
            emptyList()
        }
        val quarter = db.quarters().currentOnce()
        val inboxTasks = db.items().pendingTriageBatch(20)
            .filter { it.outcome == Outcome.TASK.wire || it.outcome == null }
            .take(10)

        buildString {
            appendLine("WEEK INPUT $week")
            appendLine()
            appendLine("progress:")
            if (signals.doneMilestones.isEmpty()) {
                appendLine("  (none)")
            } else {
                signals.doneMilestones.forEach { appendLine("  ${it.id} done") }
            }
            appendLine()
            appendLine("carryover:")
            if (signals.carryover.isEmpty()) {
                appendLine("  (none)")
            } else {
                signals.carryover.forEach { block ->
                    val ref = block.ref ?: block.id
                    val marker = when {
                        block.missCount > 0 -> "missed ${block.missCount}x"
                        block.carryCount > 0 -> "carried ${block.carryCount}d"
                        block.snoozeCount > 0 -> "snoozed ${block.snoozeCount}x"
                        else -> "carried"
                    }
                    appendLine("  ${ref.padEnd(8)} $marker")
                }
            }
            appendLine()
            appendLine("exceptions:")
            if (allExceptions.isEmpty()) {
                appendLine("  (none)")
            } else {
                allExceptions.forEach { appendLine("  $it") }
            }
            appendLine()
            appendLine("inbox_tasks:")
            if (inboxTasks.isEmpty()) {
                appendLine("  (none)")
            } else {
                inboxTasks.forEach { item ->
                    val due = item.expiry?.let { " due ${it.substring(8, 10)}.${it.substring(5, 7)}" } ?: ""
                    appendLine("  ${item.id}  ${item.why.take(40)}$due")
                }
            }
            appendLine()
            appendLine("cut_level: ${quarter?.cutLevel ?: 0}")
        }
    }

    suspend fun recordReview(week: String, exportText: String) {
        val s = weekSignals(week)
        val event = log.append(
            EventType.WEEK_REVIEWED,
            buildJsonObject {
                put("week", week)
                put("adherencePct", s.adherencePct)
                put("hoursWorked", s.hoursWorked)
                put("retroRatioPct", s.retroRatioPct)
                put("exportText", exportText)
                put("createdAt", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    // ----------------------------------------------------------------- reads

    fun blocksForDate(date: LocalDate): Flow<List<BlockEntity>> = db.blocks().forDate(date.toString())
    fun blocksForWeek(week: String): Flow<List<BlockEntity>> = db.blocks().forWeek(week)
    fun currentQuarter(): Flow<QuarterEntity?> = db.quarters().current()

    suspend fun blocksForDateOnce(date: LocalDate) = db.blocks().forDateOnce(date.toString())
    suspend fun blocksBetween(from: LocalDate, to: LocalDate) =
        db.blocks().between(from.toString(), to.toString())

    suspend fun block(id: String) = db.blocks().byId(id)
    suspend fun activeBlock() = db.blocks().active()

    suspend fun subjectsWithProgress(): List<SubjectProgress> = withContext(Dispatchers.IO) {
        val quarter = db.quarters().currentOnce() ?: return@withContext emptyList()
        val subjects = db.quarters().subjectsOnce(quarter.id)
        val milestones = db.quarters().milestonesOnce(quarter.id).groupBy { it.subjectId }
        subjects.map { s ->
            val ms = milestones[s.id].orEmpty()
            SubjectProgress(
                subject = s,
                total = ms.size,
                done = ms.count { it.doneAt != null },
            )
        }.sortedByDescending { it.completionPct }
    }

    /** Elapsed share of the quarter, for the pace warning on widget 1. */
    suspend fun quarterElapsedPct(today: LocalDate = LocalDate.now()): Int = withContext(Dispatchers.IO) {
        val q = db.quarters().currentOnce() ?: return@withContext 0
        val start = LocalDate.parse(q.start)
        val end = LocalDate.parse(q.end)
        val total = (end.toEpochDay() - start.toEpochDay()).coerceAtLeast(1)
        val elapsed = (today.toEpochDay() - start.toEpochDay()).coerceIn(0, total)
        ((elapsed * 100) / total).toInt()
    }
}

data class SubjectProgress(val subject: SubjectEntity, val total: Int, val done: Int) {
    val completionPct: Int get() = if (total == 0) 0 else (done * 100) / total
}

/**
 * Block types the scheduler never moves.
 *
 * These are commitments somebody else owns the time for, and the weekly review
 * already excludes them from adherence for the same reason: the user cannot
 * decide to do them differently.
 */
/**
 * The blocks somebody else set the time of.
 *
 * A lecture, a course (which arrives as a `class`), and the dorm evening. A
 * meal is **not** one of these: it moves like anything else, inside its window.
 */
private val FIXED_COMMITMENT_TYPES = setOf("class", "dorm")

/**
 * How a meal block says which meal it is.
 *
 * Titles come from the week file in whatever language it was written in, so
 * both are listed. Matched as a substring, because "Lunch (kantin)" is still
 * lunch.
 */
private val MEAL_NAMES = mapOf(
    "breakfast" to listOf("breakfast", "kahvalt"),
    "lunch" to listOf("lunch", "öğle yem", "ogle yem"),
    "dinner" to listOf("dinner", "akşam yem", "aksam yem", "supper"),
)

/**
 * Types whose time a reorder never changes.
 *
 * `class` and `dorm` because somebody else set them (D-028), and a course
 * arrives as a `class`. A meal is **not** one of them any more: it moves like
 * anything else and its window holds it instead, which is the rule as stated —
 * lunch may sit anywhere between 11:30 and 17:00.
 */
internal val IMMOVABLE_TYPES = FIXED_COMMITMENT_TYPES

/**
 * Why this block cannot be dragged, or null if it can.
 *
 * Each of these is a rule stated elsewhere in the app. What they have in common
 * is that the reflow enforces them by quietly skipping the block — the row
 * springs back and nothing is said, which is indistinguishable from a broken
 * gesture. This turns each of them into a sentence.
 *
 * Free of the repository so it can be tested without a database: which rows
 * refuse to move, and what they say about it, is the whole contract of the
 * gesture.
 */
internal fun immovableReason(
    block: BlockEntity?,
    now: java.time.LocalDateTime,
): String? {
    if (block == null) return null
    if (block.unscheduled) {
        return "\u201c${block.title}\u201d saatsiz — önce bir saat ver, sonra taşı"
    }
    if (block.type in FIXED_COMMITMENT_TYPES) {
        return "\u201c${block.title}\u201d saatini başkası belirledi, taşınmaz"
    }
    if (BlockState.from(block.state).isSettled) {
        return "\u201c${block.title}\u201d bitti — geçmiş saat yeniden düzenlenmez"
    }
    val nowMinutes = now.hour * 60 + now.minute
    if (block.date == now.toLocalDate().toString() && nowMinutes >= hhmmToMinutes(block.start)) {
        return "\u201c${block.title}\u201d başladı — süren bir blok taşınmaz"
    }
    return null
}

/**
 * How many midnights a block may survive before it leaves the plan.
 *
 * Seven, because a week is the unit the plan is written in: an item that has
 * outlived the week it was planned for is not a scheduling problem any more.
 */
const val MAX_CARRIES = 7

/** Three of anything is a pattern; two is a bad week. */
private const val SIGNAL_THRESHOLD = 3

/**
 * How far ahead coverage is checked before the answer stops being interesting.
 *
 * Eight weeks. The watchdog only cares about the next two days; anything past
 * this is "there is plenty of plan", and walking further costs a loop for an
 * answer nothing reads.
 */
private const val COVERAGE_HORIZON_DAYS = 56L

internal fun hhmmToMinutes(hhmm: String): Int =
    hhmm.substring(0, 2).toInt() * 60 + hhmm.substring(3, 5).toInt()

internal fun minutesToHhmm(minutes: Int): String {
    val m = ((minutes % 1440) + 1440) % 1440
    return "%02d:%02d".format(m / 60, m % 60)
}
