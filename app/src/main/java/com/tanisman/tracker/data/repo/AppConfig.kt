package com.tanisman.tracker.data.repo

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `config.json` — everything personal, in one place, so it can become a
 * settings screen later without a single line of logic moving.
 *
 * Amounts in this file are in **lira**, because a human edits it. Everything
 * downstream works in kuruş; `…Minor` accessors are the only conversion point.
 */
@Serializable
data class AppConfig(
    val prayer: PrayerConfig = PrayerConfig(),
    val routines: RoutineConfig = RoutineConfig(),
    @SerialName("survival_floor_daily") val survivalFloorDaily: Long = 150,
    @SerialName("notify_defaults") val notifyDefaults: NotifyDefaults = NotifyDefaults(),
    @SerialName("reserve_rules") val reserveRules: List<ReserveRuleConfig> = listOf(
        ReserveRuleConfig("gua", "Garanti", 10, "guarantee"),
        ReserveRuleConfig("inv", "Yatırım", 15, "investment"),
    ),
    @SerialName("high_priority_quota") val highPriorityQuota: Int = 7,
    @SerialName("decay_days") val decayDays: Int = 30,
    @SerialName("baseline_income") val baselineIncome: Long = 0,
    /**
     * A folder the user picked for a copy of the event log, as a SAF tree URI.
     *
     * The log itself lives in app-private storage, which an uninstall or a
     * "clear data" removes. This is where a copy goes so that reinstalling is
     * a restore rather than a fresh start.
     */
    @SerialName("vault_uri") val vaultUri: String? = null,
    /**
     * Ids of the reminders the app ships with that have already been created.
     *
     * The marker lives here rather than being inferred from the reminders table
     * because a missing reminder means "the user deleted it", and a seed that
     * could not tell the two apart would put it back every launch.
     */
    @SerialName("seeded_reminders") val seededReminders: List<String> = emptyList(),
    val planning: PlanningConfig = PlanningConfig(),
    val calendar: CalendarConfig = CalendarConfig(),
    val watchdog: WatchdogConfig = WatchdogConfig(),
    val meals: List<MealWindowConfig> = MealWindowConfig.DEFAULTS,
    /** How the inbox orders its folders: `alpha` or `recent`. */
    @SerialName("inbox_sort") val inboxSort: String = "alpha",
    /**
     * Whether the starting set of money categories has been created.
     *
     * A marker rather than "is the table empty", because a user who archived
     * every default should not be handed them all back on the next launch.
     */
    @SerialName("seeded_categories") val seededCategories: Boolean = false,
    /**
     * What one unit of a foreign currency is worth in kuruş.
     *
     * `{"USD": 4150}` means one dollar is 41,50 ₺. Kept here rather than
     * fetched, because this app does not go to the network and a rate that
     * silently went stale would be worse than one the user typed and knows the
     * age of. One entry per currency: changing it repricess every item billed
     * in it, which is the whole point of storing the dollar figure.
     */
    @SerialName("currency_rates") val currencyRates: Map<String, Long> = emptyMap(),
    /**
     * The day of the month the credit card is paid, or 0 for the last day.
     *
     * The card's outstanding balance is committed money, and money that is
     * committed has to be committed *by a date* — that is what makes it show up
     * in the horizon at all rather than as a number floating next to it.
     */
    @SerialName("card_payment_day") val cardPaymentDay: Int = 0,
    /** Whether spending can be put on a card at all. Off until one is set up. */
    @SerialName("card_enabled") val cardEnabled: Boolean = false,
    /**
     * Categories budgeted by the day rather than by the month, in kuruş.
     *
     * Food, water and snacks are thought about daily — "350 a day" is the
     * number in the user's head, and 10.500 a month is a number they would have
     * to work out. Storing the daily figure means changing it is one edit, and
     * the month's expectation follows from the length of the month rather than
     * being retyped for February.
     */
    @SerialName("daily_budgets") val dailyBudgets: Map<String, Long> = emptyMap(),
    /**
     * The balance the cash-flow forecast warns below, in kuruş (D-087).
     *
     * Not zero by default: a balance that reaches exactly nothing on the day
     * before the salary is a month that went wrong, and the warning is only
     * useful while there is still time to move a payment.
     */
    @SerialName("low_balance_warn_minor") val lowBalanceWarnMinor: Long = 100_000,
    /**
     * Apps the user took out of the widget's row.
     *
     * A removal is not permanent: it lapses when the package drops out of the
     * top five on its own, which is why this is rewritten on every ranking pass
     * rather than only when the user removes something.
     */
    @SerialName("widget_hidden_apps") val widgetHiddenApps: List<String> = emptyList(),
    /** The package a widget slot opens when there is no standard action for it. */
    @SerialName("widget_deep_links") val widgetDeepLinks: Map<String, String> = emptyMap(),
) {
    val survivalFloorDailyMinor: Long get() = survivalFloorDaily * 100
    val baselineIncomeMinor: Long get() = baselineIncome * 100

    fun validate(): List<String> = buildList {
        if (prayer.lat !in -90.0..90.0) add("prayer.lat is outside −90..90")
        if (prayer.lon !in -180.0..180.0) add("prayer.lon is outside −180..180")
        if (highPriorityQuota < 1) add("high_priority_quota must be at least 1")
        if (decayDays < 1) add("decay_days must be at least 1")
        if (survivalFloorDaily < 0) add("survival_floor_daily must not be negative")
        val pct = reserveRules.sumOf { it.pct }
        if (pct > 100) add("reserve_rules percentages sum to $pct, above 100")
        reserveRules.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach {
            add("reserve_rules contains duplicate id `$it`")
        }
        if (!TIME_PATTERN.matches(routines.sleepStart)) add("routines.sleep_start must be HH:mm")
        if (!TIME_PATTERN.matches(routines.sleepEnd)) add("routines.sleep_end must be HH:mm")
        meals.forEach { meal ->
            if (!TIME_PATTERN.matches(meal.from)) add("meals.${meal.id}.from must be HH:mm")
            if (!TIME_PATTERN.matches(meal.to)) add("meals.${meal.id}.to must be HH:mm")
            if (TIME_PATTERN.matches(meal.from) && TIME_PATTERN.matches(meal.to) && meal.to <= meal.from) {
                add("meals.${meal.id}.to must be after from")
            }
            if (meal.minMinutes <= 0) add("meals.${meal.id}.min_min must be positive")
        }
        meals.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach {
            add("meals contains duplicate id `$it`")
        }
        // Overlapping windows would make "which meal is this" ambiguous, and the
        // reflow has to be able to answer that for every meal block.
        meals.sortedBy { it.from }.zipWithNext { a, b ->
            if (a.to > b.from) add("meals.${a.id} overlaps meals.${b.id}")
        }
    }
}

/** `HH:mm`, 24-hour. Declared here rather than in a companion because
 *  kotlinx.serialization owns `AppConfig.Companion`. */
private val TIME_PATTERN = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

@Serializable
data class PrayerConfig(
    val method: String = "diyanet",
    val lat: Double = 41.0082,
    val lon: Double = 28.9784,
    val asr: String = "standard",
    @SerialName("duration_min") val durationMin: Int = 15,
    /**
     * Per-prayer minute offsets. Published tables carry institutional safety
     * margins that the astronomy does not (DECISIONS D-010).
     */
    val adjustments: PrayerOffsets = PrayerOffsets(),
    /**
     * How many days before the pasted timetable runs out to say so.
     *
     * A week. Long enough to find the next month's table without hurrying,
     * short enough that the reminder is about something imminent. Zero turns
     * the reminder off; the timetable itself is optional, so this has to be
     * refusable without giving up the feature.
     */
    @SerialName("table_lead_days") val tableLeadDays: Int = 7,
)

@Serializable
data class PrayerOffsets(
    val fajr: Int = 0,
    val sunrise: Int = 0,
    val dhuhr: Int = 0,
    val asr: Int = 0,
    val maghrib: Int = 0,
    val isha: Int = 0,
)

/**
 * When a meal may be eaten, and how long it needs.
 *
 * Prayer windows are not configured — they are computed, because a prayer's
 * window is an astronomical fact (dhuhr may be prayed from dhuhr until asr, and
 * both of those are already worked out on the device). A meal's window is not a
 * fact about the world, it is a fact about this person's day, so it lives here
 * where it can be edited.
 *
 * A meal block is matched to the window its current start falls in. That is why
 * the ranges do not overlap: a block at 12:15 has to belong to exactly one of
 * them, or "which window did it just leave" has no answer.
 */
@Serializable
data class MealWindowConfig(
    val id: String,
    val label: String,
    /** `HH:mm`, inclusive. */
    val from: String,
    /** `HH:mm`, exclusive end of the window. */
    val to: String,
    /** The shortest this meal can honestly be. */
    @SerialName("min_min") val minMinutes: Int,
) {
    companion object {
        /**
         * Three windows that between them cover the waking day, with no gap
         * where a meal could be moved to and belong to nothing.
         *
         * They are wider than the hours anyone actually eats in, on purpose:
         * the window is not a recommendation, it is the line past which lunch
         * stops being lunch — and a rule that refuses a perfectly ordinary
         * 16:30 lunch is a rule the user works around rather than with.
         */
        val DEFAULTS = listOf(
            MealWindowConfig("breakfast", "Kahvaltı", "06:00", "11:30", 20),
            MealWindowConfig("lunch", "Öğle yemeği", "11:30", "17:00", 25),
            MealWindowConfig("dinner", "Akşam yemeği", "17:00", "23:59", 25),
        )

        /**
         * What they were before, so a config that never had them edited can be
         * moved on.
         *
         * Nobody chose these — they are what the app shipped with, and there is
         * no screen that can change them — so finding them unchanged means
         * finding a default, not a decision.
         */
        internal val SUPERSEDED = listOf(
            MealWindowConfig("breakfast", "Kahvaltı", "06:00", "10:30", 20),
            MealWindowConfig("lunch", "Öğle yemeği", "11:00", "15:30", 25),
            MealWindowConfig("dinner", "Akşam yemeği", "17:30", "22:00", 25),
        )
    }
}

@Serializable
data class RoutineConfig(
    @SerialName("sleep_start") val sleepStart: String = "01:00",
    @SerialName("sleep_end") val sleepEnd: String = "07:00",
)

/** `T-N` strings, or `off`. Per-block overrides use the same vocabulary (M9). */
@Serializable
data class NotifyDefaults(
    val study: String = "T-10",
    val task: String = "T-30",
    val fixed: String = "off",
    val sport: String = "T-15",
    val film: String = "off",
    val social: String = "T-15",
    /**
     * Off, because a prayer time now has its own silent notification that fires
     * *at* the time rather than five minutes before it (M20).
     *
     * The block reminder was the wrong shape for this: it posts on the high
     * importance channel and offers "Bitti" and "Ertele", which a computed
     * constraint block can be neither. Two notifications for one event, one of
     * them offering to snooze a prayer, is worse than none.
     */
    val prayer: String = "off",
    /** Lunch does not need a reminder; it needs to not be scheduled over. */
    val meal: String = "off",
    /** Short upkeep slots. Late by ten minutes is late by the whole block. */
    val routine: String = "T-5",
)

@Serializable
data class ReserveRuleConfig(
    val id: String,
    val name: String,
    val pct: Int,
    /** guarantee | investment | sinking */
    val kind: String,
)

@Serializable
data class PlanningConfig(
    @SerialName("day_start") val dayStart: String = "07:00",
    @SerialName("day_end") val dayEnd: String = "23:59",
    @SerialName("granularity_min") val granularityMin: Int = 15,
    @SerialName("min_gap_min") val minGapMin: Int = 15,
    /** Horizon for pre-scheduled notifications, rebuilt on each app open (M9). */
    @SerialName("notification_horizon_days") val notificationHorizonDays: Int = 14,
)

/**
 * CMD-001 — the plan coverage watchdog.
 *
 * `enabled` is here for completeness, not as a switch the settings screen
 * offers: the command is marked critical, and a watchdog you can turn off is
 * one you turn off on exactly the week you needed it. The settings screen shows
 * its state and does not let it be disabled.
 */
@Serializable
data class WatchdogConfig(
    val enabled: Boolean = true,
    /** Notify once the first uncovered day is this close, in calendar days. */
    @SerialName("lead_days") val leadDays: Int = 2,
    /**
     * Used only when prayer times cannot be computed for the device's location
     * (the flagged high-latitude case of D-011). Four fixed slots are a worse
     * answer than four real ones and a better answer than silence.
     */
    @SerialName("fallback_slots") val fallbackSlots: List<String> =
        listOf("07:00", "13:00", "16:30", "19:30"),
)

@Serializable
data class CalendarConfig(
    /** The dedicated calendar the app writes to. Never any other. */
    @SerialName("target_name") val targetName: String = "Personal Tracker",
    @SerialName("write_enabled") val writeEnabled: Boolean = false,
    @SerialName("read_busy_enabled") val readBusyEnabled: Boolean = false,
)
