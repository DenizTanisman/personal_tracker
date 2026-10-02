package com.tanisman.tracker.contracts

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.contracts.ParseResult
import com.tanisman.tracker.data.contracts.WeekParser
import java.time.DayOfWeek
import org.junit.Test

class WeekParserTest {

    private val valid = """
        version: 1
        week: 2026-W41
        quarter_ref: 2026-Q4
        cut_level: 0

        blocks:
          - id: w41-mon-03
            day: mon
            start: "10:15"
            dur_min: 120
            type: study
            ref: ml-04
            title: "ML-04 logistic regression"
            notify: default
          - id: w41-mon-04
            day: mon
            start: "14:00"
            dur_min: 90
            type: class
            title: "Ders"
            notify: off
    """.trimIndent()

    @Test
    fun `a well-formed week parses`() {
        val result = WeekParser.parse(valid)
        assertThat(result).isInstanceOf(ParseResult.Ok::class.java)
        val week = (result as ParseResult.Ok).value
        assertThat(week.blocks).hasSize(2)
        assertThat(week.blocks.first().startMinutes).isEqualTo(615)
        assertThat(week.blocks.first().endMinutes).isEqualTo(735)
    }

    @Test
    fun `an unknown block type is rejected`() {
        val result = WeekParser.parse(valid.replace("type: study", "type: meditation"))
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors.any { it.field.endsWith(".type") }).isTrue()
    }

    /** Prayer is computed on device; a file that declares it goes stale. */
    @Test
    fun `a declared prayer block is rejected`() {
        val result = WeekParser.parse(valid.replace("type: study", "type: prayer"))
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors.any { it.message.contains("computed") }).isTrue()
    }

    @Test
    fun `overlapping blocks on the same day are rejected`() {
        val overlapping = valid.replace("start: \"14:00\"", "start: \"11:00\"")
        val result = WeekParser.parse(overlapping)
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors.any { it.message.contains("overlaps") }).isTrue()
    }

    @Test
    fun `a malformed time is rejected`() {
        val result = WeekParser.parse(valid.replace("\"10:15\"", "\"25:99\""))
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors.any { it.field.endsWith(".start") }).isTrue()
    }

    @Test
    fun `an unknown notify value is rejected`() {
        val result = WeekParser.parse(valid.replace("notify: default", "notify: sometimes"))
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors.any { it.field.endsWith(".notify") }).isTrue()
    }

    @Test
    fun `a custom notify lead time is accepted`() {
        val result = WeekParser.parse(valid.replace("notify: default", "notify: T-45"))
        assertThat(result).isInstanceOf(ParseResult.Ok::class.java)
    }

    @Test
    fun `duplicate block ids are caught`() {
        val result = WeekParser.parse(valid.replace("w41-mon-04", "w41-mon-03"))
        val errors = (result as ParseResult.Invalid).errors
        assertThat(errors.map { it.field }).contains("blocks.id")
    }

    @Test
    fun `week ids resolve to the right Monday`() {
        val monday = WeekParser.mondayOf("2026-W41")
        assertThat(monday).isNotNull()
        assertThat(monday!!.dayOfWeek).isEqualTo(DayOfWeek.MONDAY)
        assertThat(WeekParser.weekIdOf(monday)).isEqualTo("2026-W41")
    }

    @Test
    fun `a week id round trips through any day of that week`() {
        val monday = WeekParser.mondayOf("2026-W41")!!
        (0..6).forEach { offset ->
            assertThat(WeekParser.weekIdOf(monday.plusDays(offset.toLong()))).isEqualTo("2026-W41")
        }
    }

    @Test
    fun `a malformed week id is refused rather than guessed`() {
        assertThat(WeekParser.mondayOf("2026-41")).isNull()
        assertThat(WeekParser.parse(valid.replace("2026-W41", "2026-41")))
            .isInstanceOf(ParseResult.Invalid::class.java)
    }
}
