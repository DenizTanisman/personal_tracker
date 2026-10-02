package com.tanisman.tracker.data.contracts

/**
 * `quarter.yaml` — produced in chat, loaded once per quarter (§2.2).
 *
 * Four validation rules, all blocking, all reported together:
 *
 * 1. every subject has exactly ten milestones
 * 2. `share` values sum to 100
 * 3. the sum of `est_hours` does not exceed `study_hours_total`
 * 4. every `done_when` is non-empty
 */
data class QuarterContract(
    val version: Int,
    val quarter: String,
    val start: String,
    val end: String,
    val weeks: Int,
    val budget: QuarterBudget,
    val subjects: List<ContractSubject>,
    val rawYaml: String,
) {
    val totalEstimatedHours: Double get() = subjects.sumOf { s -> s.milestones.sumOf { it.estHours } }
}

data class QuarterBudget(
    val fixed: Map<String, Double>,
    val flexible: Map<String, FlexibleBudget>,
    val overheadPct: Int,
    val cutLevel: Int,
    val studyHoursPerWeek: Double,
    val studyHoursTotal: Double,
)

data class FlexibleBudget(val current: Double, val floor: Double)

data class ContractSubject(
    val id: String,
    val name: String,
    val share: Int,
    val milestones: List<ContractMilestone>,
    /** Optional exam or hand-in date, ISO. Drives the subject row's countdown. */
    val deadline: String? = null,
)

data class ContractMilestone(
    val id: String,
    val title: String,
    val doneWhen: String,
    val estHours: Double,
    val month: Int,
    /**
     * Week of the quarter this is due in, 1..weeks.
     *
     * A file may declare `due_week` directly or leave only `month`, in which
     * case it is derived as four weeks to a month. Both load; only `due_week`
     * can express a milestone that ends in week five, which is why the pace
     * tick reads this and not `month`.
     */
    val dueWeek: Int,
)

sealed interface ParseResult<out T> {
    data class Ok<T>(val value: T) : ParseResult<T>
    data class Invalid(val errors: List<ContractError>) : ParseResult<Nothing>
}

object QuarterParser {
    const val REQUIRED_MILESTONES = 10

    fun parse(text: String): ParseResult<QuarterContract> {
        val bag = ErrorBag()
        val root = try {
            YamlLoader.loadMap(text)
        } catch (t: Throwable) {
            // The message names the position, never a stack trace.
            return ParseResult.Invalid(listOf(ContractError("document", "not valid YAML")))
        } ?: return ParseResult.Invalid(listOf(ContractError("document", "root must be a mapping")))

        val version = root.int("version") ?: 1
        val quarter = root.str("quarter")
        val start = root.str("start")
        val end = root.str("end")
        val weeks = root.int("weeks")

        if (quarter == null) bag.add("quarter", "missing")
        if (start == null) bag.add("start", "missing")
        if (end == null) bag.add("end", "missing")
        if (weeks == null || weeks <= 0) bag.add("weeks", "missing or not positive")
        if (start != null && !ISO_DATE.matches(start)) bag.add("start", "must be YYYY-MM-DD")
        if (end != null && !ISO_DATE.matches(end)) bag.add("end", "must be YYYY-MM-DD")
        if (start != null && end != null && ISO_DATE.matches(start) && ISO_DATE.matches(end) && end <= start) {
            bag.add("end", "must be after start")
        }

        val budgetMap = root.map("budget")
        if (budgetMap == null) bag.add("budget", "missing")

        val fixed = (budgetMap?.map("fixed") ?: emptyMap<Any, Any>())
            .entries
            .mapNotNull { (k, v) ->
                val key = k as? String ?: return@mapNotNull null
                val value = (v as? Number)?.toDouble() ?: (v as? String)?.toDoubleOrNull()
                if (value == null) { bag.add("budget.fixed.$key", "not a number"); null } else key to value
            }
            .toMap()

        val flexible = (budgetMap?.map("flexible") ?: emptyMap<Any, Any>())
            .entries
            .mapNotNull { (k, v) ->
                val key = k as? String ?: return@mapNotNull null
                val m = v as? Map<*, *>
                if (m == null) { bag.add("budget.flexible.$key", "must be a mapping"); return@mapNotNull null }
                val current = m.dbl("current")
                val floor = m.dbl("floor")
                if (current == null) bag.add("budget.flexible.$key.current", "missing")
                if (floor == null) bag.add("budget.flexible.$key.floor", "missing")
                if (current != null && floor != null && floor > current) {
                    bag.add("budget.flexible.$key.floor", "is above current")
                }
                if (current == null || floor == null) null else key to FlexibleBudget(current, floor)
            }
            .toMap()

        val overheadPct = budgetMap?.int("overhead_pct") ?: 0
        val cutLevel = budgetMap?.int("cut_level") ?: 0
        val studyPerWeek = budgetMap?.dbl("study_hours_per_week")
        val studyTotal = budgetMap?.dbl("study_hours_total")
        if (studyPerWeek == null) bag.add("budget.study_hours_per_week", "missing")
        if (studyTotal == null) bag.add("budget.study_hours_total", "missing")
        if (overheadPct !in 0..100) bag.add("budget.overhead_pct", "outside 0..100")

        val subjectsRaw = root.list("subjects")
        if (subjectsRaw.isNullOrEmpty()) bag.add("subjects", "missing or empty")

        // Rule 3 sums every `est_hours` the document actually contains, not
        // only the milestones that survived the other checks. A milestone with
        // a blank `done_when` still costs hours, and dropping it here would hide
        // an over-budget quarter behind an unrelated error.
        var declaredHours = 0.0

        val subjects = subjectsRaw.orEmpty().mapIndexedNotNull { index, raw ->
            val m = raw as? Map<*, *>
            if (m == null) { bag.add("subjects[$index]", "must be a mapping"); return@mapIndexedNotNull null }
            val id = m.str("id")
            val name = m.str("name")
            val share = m.int("share")
            val deadline = m.str("deadline")
            val label = id ?: "subjects[$index]"
            if (id == null) bag.add("subjects[$index].id", "missing")
            if (name == null) bag.add("$label.name", "missing")
            if (share == null) bag.add("$label.share", "missing or not a number")
            // Optional, but a malformed one is an error rather than a silent
            // drop: a countdown that quietly failed to appear is worse than a
            // file that says why.
            if (deadline != null && !ISO_DATE.matches(deadline)) {
                bag.add("$label.deadline", "must be YYYY-MM-DD")
            }

            val msRaw = m.list("milestones").orEmpty()
            // Rule 1 — exactly ten.
            if (msRaw.size != REQUIRED_MILESTONES) {
                bag.add("$label.milestones", "has ${msRaw.size}, must have exactly $REQUIRED_MILESTONES")
            }
            val milestones = msRaw.mapIndexedNotNull { mIndex, rawM ->
                val mm = rawM as? Map<*, *>
                if (mm == null) {
                    bag.add("$label.milestones[$mIndex]", "must be a mapping")
                    return@mapIndexedNotNull null
                }
                val mid = mm.str("id")
                val title = mm.str("title")
                val doneWhen = mm.str("done_when")
                val est = mm.dbl("est_hours")
                if (est != null && est > 0) declaredHours += est
                val month = mm.int("month")
                val dueWeek = mm.int("due_week")
                val mLabel = mid ?: "$label.milestones[$mIndex]"
                if (mid == null) bag.add("$label.milestones[$mIndex].id", "missing")
                if (title == null) bag.add("$mLabel.title", "missing")
                // Rule 4 — a milestone with no completion test cannot be closed.
                if (doneWhen == null) bag.add("$mLabel.done_when", "missing or empty")
                if (est == null || est <= 0) bag.add("$mLabel.est_hours", "missing or not positive")
                // One of the two must be present. `due_week` is what the pace
                // tick reads; `month` is still accepted so that quarter files
                // written before this change keep loading, converted at four
                // weeks to a month.
                if (dueWeek == null && (month == null || month < 1)) {
                    bag.add("$mLabel.due_week", "missing (or a positive `month`)")
                }
                if (dueWeek != null && weeks != null && dueWeek !in 1..weeks) {
                    bag.add("$mLabel.due_week", "must be within 1..$weeks")
                }
                val resolvedWeek = dueWeek ?: month?.let { (it - 1) * 4 + 1 }
                if (mid == null || title == null || doneWhen == null || est == null || resolvedWeek == null) {
                    null
                } else {
                    ContractMilestone(
                        id = mid,
                        title = title,
                        doneWhen = doneWhen,
                        estHours = est,
                        // Kept for the log's sake; nothing reads it for pace.
                        month = month ?: ((resolvedWeek - 1) / 4 + 1),
                        dueWeek = resolvedWeek,
                    )
                }
            }

            if (id == null || name == null || share == null) null
            else ContractSubject(id, name, share, milestones, deadline)
        }

        // Rule 2 — shares sum to 100.
        if (subjects.isNotEmpty()) {
            val shareSum = subjects.sumOf { it.share }
            if (shareSum != 100) bag.add("subjects.share", "sums to $shareSum, must be 100")
        }
        subjects.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach {
            bag.add("subjects.id", "duplicate id `$it`")
        }
        subjects.flatMap { it.milestones }.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach {
            bag.add("milestones.id", "duplicate id `$it`")
        }

        // Rule 3 — the plan must fit in the hours the quarter has.
        if (studyTotal != null && declaredHours > studyTotal) {
            bag.add(
                "milestones.est_hours",
                "sum to $declaredHours hours, above study_hours_total of $studyTotal",
            )
        }

        if (!bag.isEmpty) return ParseResult.Invalid(bag.all())

        return ParseResult.Ok(
            QuarterContract(
                version = version,
                quarter = quarter!!,
                start = start!!,
                end = end!!,
                weeks = weeks!!,
                budget = QuarterBudget(
                    fixed = fixed,
                    flexible = flexible,
                    overheadPct = overheadPct,
                    cutLevel = cutLevel,
                    studyHoursPerWeek = studyPerWeek!!,
                    studyHoursTotal = studyTotal!!,
                ),
                subjects = subjects,
                rawYaml = text,
            ),
        )
    }
}

internal val ISO_DATE = Regex("^\\d{4}-\\d{2}-\\d{2}$")
