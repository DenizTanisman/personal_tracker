package com.tanisman.tracker.data.contracts

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.time.temporal.WeekFields

/**
 * `week.yaml` (§2.3).
 *
 * Prayer blocks are deliberately **not** in this file. They are computed on
 * device from the current location and season and injected as hard constraints
 * at load time. Writing them into the contract would make the file lie the
 * moment either changes.
 */
data class WeekContract(
    val version: Int,
    val week: String,
    val quarterRef: String,
    val cutLevel: Int,
    val blocks: List<ContractBlock>,
    val rawYaml: String,
)

data class ContractBlock(
    val id: String,
    val day: String,
    val start: String,
    val durMin: Int,
    val type: String,
    val ref: String?,
    val title: String,
    val notify: String,
) {
    val startMinutes: Int
        get() = start.substring(0, 2).toInt() * 60 + start.substring(3, 5).toInt()

    val endMinutes: Int get() = startMinutes + durMin
}

object WeekParser {
    /**
     * `meal` and `routine` are here because a real week contains both and the
     * planner was writing them as `task`, which is wrong in two directions:
     * lunch counted towards plan adherence, and a fifteen-minute news slot
     * pretended to produce milestone progress.
     *
     * - `meal` is excluded from adherence entirely (§8) — missing lunch is not
     *   a planning failure the weekly review should score.
     * - `routine` counts towards adherence but carries no `ref`, so it never
     *   moves a milestone.
     */
    val VALID_TYPES = setOf(
        "class", "dorm", "study", "task", "sport", "film", "social", "buffer", "meal", "routine",
    )

    /** Types the weekly review does not count: somebody else set the time, or it is upkeep. */
    val UNPLANNABLE_TYPES = setOf("class", "dorm", "meal")

    /**
     * Blocks that say where you are rather than what you are doing minute by
     * minute: a lecture, the internship day with its commute, the dorm evening,
     * a day at home. A meal inside one of them is not a clash.
     */
    private val CONTAINER_TYPES = setOf("class", "dorm", "social")

    /**
     * True when [inner] is a meal that begins inside the container [outer].
     *
     * Beginning inside is the test, not being wholly inside: the Wednesday dorm
     * evening ends at 20:30 and dinner starts at 20:20, which is a meal you
     * begin where you are and finish a few minutes later. What the overlap rule
     * is actually guarding against is two *activities* claiming the same
     * minutes, and eating is not one of those.
     */
    private fun containsMeal(outer: ContractBlock, inner: ContractBlock): Boolean =
        outer.type in CONTAINER_TYPES &&
            inner.type == "meal" &&
            inner.startMinutes >= outer.startMinutes

    /**
     * The dorm evening is called **Akşam dersi**, always.
     *
     * Applied at parse time rather than being left to whoever writes the next
     * `week.yaml`, because "remember to rename it" is a rule that holds for
     * about two weeks. Every incoming file gets it, including files written
     * before this existed.
     *
     * Only the leading name is replaced, so the parenthetical that says what
     * happens to dinner that evening survives: "Dorm evening (light dinner on
     * arrival)" becomes "Akşam dersi (light dinner on arrival)". Dropping it
     * would lose the one piece of information the title carries.
     */
    const val DORM_TITLE = "Akşam dersi"
    /**
     * Longest alias first, and an explicit lookahead rather than `\b`.
     *
     * Java's word boundary is ASCII-only unless the pattern asks otherwise, so
     * `yurt akşamı\b` failed to match at the `ı` and the shorter `yurt`
     * alternative won instead — leaving "Akşam dersi akşamı".
     */
    private val DORM_ALIASES = Regex(
        "^\\s*(dorm evening|yurt akşamı|yurt aksami|dorm|yurt)(?=\\s|\\z|[(·:,\\-])",
        RegexOption.IGNORE_CASE,
    )

    /** @return the title as it should be stored, and whether it changed. */
    fun normaliseTitle(type: String, title: String): String {
        if (type != "dorm") return title
        val replaced = DORM_ALIASES.replace(title.trim()) { DORM_TITLE }.trim()
        // A dorm block titled something else entirely still gets the name: the
        // rule is about what the block *is*, not about what it was called.
        return if (replaced == title.trim() && !replaced.startsWith(DORM_TITLE)) {
            if (replaced.isEmpty()) DORM_TITLE else "$DORM_TITLE · $replaced"
        } else {
            replaced
        }
    }
    private val DAYS = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
    private val TIME = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
    private val WEEK_ID = Regex("^(\\d{4})-W(\\d{2})$")
    private val NOTIFY = Regex("^(default|off|T-\\d{1,3})$")

    fun parse(text: String): ParseResult<WeekContract> {
        val bag = ErrorBag()
        val root = try {
            YamlLoader.loadMap(text)
        } catch (t: Throwable) {
            return ParseResult.Invalid(listOf(ContractError("document", "not valid YAML")))
        } ?: return ParseResult.Invalid(listOf(ContractError("document", "root must be a mapping")))

        val version = root.int("version") ?: 1
        val week = root.str("week")
        val quarterRef = root.str("quarter_ref")
        val cutLevel = root.int("cut_level") ?: 0

        if (week == null) bag.add("week", "missing")
        else if (!WEEK_ID.matches(week)) bag.add("week", "must look like 2026-W41")
        if (quarterRef == null) bag.add("quarter_ref", "missing")

        val blocksRaw = root.list("blocks")
        if (blocksRaw.isNullOrEmpty()) bag.add("blocks", "missing or empty")

        val blocks = blocksRaw.orEmpty().mapIndexedNotNull { index, raw ->
            val m = raw as? Map<*, *>
            if (m == null) { bag.add("blocks[$index]", "must be a mapping"); return@mapIndexedNotNull null }
            val id = m.str("id")
            val day = m.str("day")?.lowercase()
            val start = m.str("start")
            val dur = m.int("dur_min")
            val type = m.str("type")?.lowercase()
            val title = m.str("title")
            val ref = m.str("ref")
            val notify = m.str("notify") ?: "default"
            val label = id ?: "blocks[$index]"

            if (id == null) bag.add("blocks[$index].id", "missing")
            if (day == null) bag.add("$label.day", "missing")
            else if (day !in DAYS) bag.add("$label.day", "must be one of ${DAYS.joinToString(", ")}")
            if (start == null) bag.add("$label.start", "missing")
            else if (!TIME.matches(start)) bag.add("$label.start", "must be HH:mm")
            if (dur == null || dur <= 0) bag.add("$label.dur_min", "missing or not positive")
            else if (dur > 24 * 60) bag.add("$label.dur_min", "is longer than a day")
            if (type == null) bag.add("$label.type", "missing")
            else if (type !in VALID_TYPES) {
                bag.add("$label.type", "must be one of ${VALID_TYPES.sorted().joinToString(", ")}")
            }
            if (title == null) bag.add("$label.title", "missing")
            if (!NOTIFY.matches(notify)) bag.add("$label.notify", "must be default, off, or T-<minutes>")
            // Prayer is computed on device, never declared. A file that
            // declares it would go stale the moment the season moved.
            if (type == "prayer") bag.add("$label.type", "prayer blocks are computed, not declared")

            if (id == null || day == null || start == null || dur == null || type == null || title == null) {
                null
            } else {
                ContractBlock(id, day, start, dur, type, ref, normaliseTitle(type, title), notify)
            }
        }

        blocks.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach {
            bag.add("blocks.id", "duplicate id `$it`")
        }

        /*
         * Two declared blocks overlapping is a contradiction in the contract
         * itself, not something the scheduler can resolve — with one exception
         * the real week depends on.
         *
         * A **meal inside a block that contains it** is not a clash: the dorm
         * evening runs 18:00–20:30 with dinner at 18:20 inside it, the
         * internship block spans the commute with lunch in the middle, and a
         * day at home is one long social block with three meals in it. In every
         * case the outer block is where the person *is* and the meal is
         * something they do there — the same rule that already lets a prayer be
         * observed inside a lecture (D-028).
         *
         * Every pair is compared, not just adjacent ones: with a meal sitting
         * inside a long block, "the next block along" is the meal, and a
         * genuine clash between the container and whatever follows the meal
         * would slip straight through.
         */
        for (day in DAYS) {
            val sameDay = blocks.filter { it.day == day }.sortedBy { it.startMinutes }
            for (i in sameDay.indices) {
                for (j in i + 1 until sameDay.size) {
                    val a = sameDay[i]
                    val b = sameDay[j]
                    if (b.startMinutes >= a.endMinutes) break
                    if (containsMeal(a, b)) continue
                    bag.add("blocks.${a.id}", "overlaps ${b.id} on $day")
                }
            }
        }

        if (!bag.isEmpty) return ParseResult.Invalid(bag.all())

        return ParseResult.Ok(
            WeekContract(
                version = version,
                week = week!!,
                quarterRef = quarterRef!!,
                cutLevel = cutLevel,
                blocks = blocks,
                rawYaml = text,
            ),
        )
    }

    /** Monday of an ISO week id such as `2026-W41`. */
    fun mondayOf(weekId: String): LocalDate? {
        val m = WEEK_ID.find(weekId) ?: return null
        val year = m.groupValues[1].toInt()
        val week = m.groupValues[2].toInt()
        return try {
            LocalDate.of(year, 1, 4)
                .with(WeekFields.ISO.weekOfWeekBasedYear(), week.toLong())
                .with(DayOfWeek.MONDAY)
        } catch (e: DateTimeParseException) {
            null
        } catch (e: java.time.DateTimeException) {
            null
        }
    }

    fun dayIndex(day: String): Int = DAYS.indexOf(day.lowercase()).coerceAtLeast(0)

    fun dayName(index: Int): String = DAYS[index.coerceIn(0, 6)]

    /** The ISO week id that a date falls in. */
    fun weekIdOf(date: LocalDate): String {
        val week = date.get(WeekFields.ISO.weekOfWeekBasedYear())
        val year = date.get(WeekFields.ISO.weekBasedYear())
        return "%04d-W%02d".format(year, week)
    }
}
