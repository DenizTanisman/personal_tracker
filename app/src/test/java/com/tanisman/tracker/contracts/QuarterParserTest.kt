package com.tanisman.tracker.contracts

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.contracts.ParseResult
import com.tanisman.tracker.data.contracts.QuarterParser
import org.junit.Test

/**
 * Section 2.2 - four blocking rules, and every failure reported at once.
 *
 * The all-at-once part is the requirement that actually matters: the file comes
 * back from a chat transcript, and finding one fault per round trip turns a
 * five-minute fix into four.
 */
class QuarterParserTest {

    private fun milestones(prefix: String, count: Int, hoursEach: Double, doneWhen: String): String =
        (1..count).joinToString("\n") { index ->
            "      - id: $prefix-ms-$index\n" +
                "        title: \"Kilometre tasi $index\"\n" +
                "        done_when: \"$doneWhen\"\n" +
                "        est_hours: $hoursEach\n" +
                "        month: 1"
        }

    private fun contract(
        milestoneCount: Int = 10,
        shares: List<Int> = listOf(60, 40),
        studyTotal: Double = 516.0,
        hoursEach: Double = 5.0,
        doneWhen: String = "olculebilir",
    ): String {
        val subjects = shares.indices.joinToString("\n") { index ->
            "  - id: s$index\n" +
                "    name: Ders $index\n" +
                "    share: ${shares[index]}\n" +
                "    milestones:\n" +
                milestones("s$index", milestoneCount, hoursEach, doneWhen)
        }
        return "version: 1\n" +
            "quarter: 2026-Q4\n" +
            "start: 2026-09-21\n" +
            "end: 2026-12-13\n" +
            "weeks: 12\n" +
            "\n" +
            "budget:\n" +
            "  fixed:\n" +
            "    sleep: 42.0\n" +
            "    prayer: 8.8\n" +
            "  flexible:\n" +
            "    sport: { current: 6.0, floor: 3.0 }\n" +
            "  overhead_pct: 25\n" +
            "  cut_level: 0\n" +
            "  study_hours_per_week: 43.0\n" +
            "  study_hours_total: $studyTotal\n" +
            "\n" +
            "subjects:\n" +
            subjects
    }

    @Test
    fun `a well-formed contract parses`() {
        val result = QuarterParser.parse(contract())
        assertThat(result).isInstanceOf(ParseResult.Ok::class.java)
        val value = (result as ParseResult.Ok).value
        assertThat(value.quarter).isEqualTo("2026-Q4")
        assertThat(value.subjects).hasSize(2)
        assertThat(value.subjects.first().milestones).hasSize(10)
        assertThat(value.budget.overheadPct).isEqualTo(25)
    }

    @Test
    fun `rule 1 - a subject with nine milestones is rejected`() {
        val result = QuarterParser.parse(contract(milestoneCount = 9))
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors.map { it.field }).contains("s0.milestones")
        assertThat(errors.first { it.field == "s0.milestones" }.message).contains("exactly 10")
    }

    @Test
    fun `rule 2 - shares that do not sum to 100 are rejected`() {
        val result = QuarterParser.parse(contract(shares = listOf(60, 30)))
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors.map { it.field }).contains("subjects.share")
    }

    @Test
    fun `rule 3 - estimated hours above the budget are rejected`() {
        val result = QuarterParser.parse(contract(studyTotal = 100.0, hoursEach = 30.0))
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors.map { it.field }).contains("milestones.est_hours")
    }

    @Test
    fun `rule 4 - an empty done_when is rejected`() {
        val result = QuarterParser.parse(contract(doneWhen = ""))
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors.any { it.field.endsWith("done_when") }).isTrue()
    }

    /** The requirement stated in 2.2 and in M8's acceptance criteria. */
    @Test
    fun `a file breaking every rule lists all of them in one pass`() {
        val result = QuarterParser.parse(
            contract(
                milestoneCount = 8,
                shares = listOf(60, 30),
                studyTotal = 50.0,
                hoursEach = 20.0,
                doneWhen = "",
            ),
        )
        val errors = (result as ParseResult.Invalid).errors
        val fields = errors.map { it.field }
        assertThat(fields).contains("s0.milestones")
        assertThat(fields).contains("subjects.share")
        assertThat(fields).contains("milestones.est_hours")
        assertThat(fields.any { it.endsWith("done_when") }).isTrue()
    }

    @Test
    fun `a document that is not YAML is refused without leaking internals`() {
        val result = QuarterParser.parse("  not: [yaml")
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors).isNotEmpty()
        assertThat(errors.first().message).doesNotContain("Exception")
    }

    @Test
    fun `duplicate milestone ids are caught`() {
        val duplicated = contract().replace("s1-ms-1:", "s0-ms-1:").replace("id: s1-ms-1", "id: s0-ms-1")
        val result = QuarterParser.parse(duplicated)
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors.map { it.field }).contains("milestones.id")
    }

    @Test
    fun `a missing budget is reported rather than defaulted silently`() {
        val withoutBudget = contract().substringBefore("budget:") + contract().substringAfter("study_hours_total: 516.0")
        val result = QuarterParser.parse(withoutBudget)
        assertThat(result).isInstanceOf(ParseResult.Invalid::class.java)
    }
}
