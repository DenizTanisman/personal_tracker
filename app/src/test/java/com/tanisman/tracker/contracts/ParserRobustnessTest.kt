package com.tanisman.tracker.contracts

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.contracts.ParseResult
import com.tanisman.tracker.data.contracts.QuarterParser
import com.tanisman.tracker.data.contracts.WeekParser
import com.tanisman.tracker.data.contracts.WhatsAppImport
import com.tanisman.tracker.data.contracts.YamlLoader
import org.junit.Test

/**
 * M19.2 - the YAML parsers are fuzzed.
 *
 * Contract files arrive from a chat transcript by way of the file picker, which
 * makes them untrusted input. Nothing here may throw out of the parser, hang, or
 * exhaust memory: the requirement is that a bad file is *rejected*, and a crash
 * is not a rejection.
 */
class ParserRobustnessTest {

    private val hostile = listOf(
        "",
        " ",
        "\u0000\u0001\u0002",
        "[",
        "{",
        "- - - -",
        "a: b: c: d",
        "\t\ttabs: everywhere",
        "key: !!python/object/apply:os.system ['echo pwned']",
        "key: !!java.net.URL [\"http://example.org\"]",
        "&anchor a: *anchor",
        "a: &x [*x]",
        "%YAML 1.1\n---\nfoo: bar",
        "\uFEFFversion: 1",
        "version: 1\nversion: 2",
        "subjects: not-a-list",
        "subjects:\n  - 5",
        "budget: [1,2,3]",
        "quarter: [nested, list]",
        "\n".repeat(10_000),
        "a: " + "x".repeat(100_000),
        (1..500).joinToString("\n") { "key$it: value$it" },
        "- ".repeat(5_000),
    )

    @Test
    fun `the quarter parser rejects hostile input without throwing`() {
        hostile.forEach { input ->
            val result = runCatching { QuarterParser.parse(input) }
            assertThat(result.isSuccess).isTrue()
            // Every one of these is invalid; none may be accepted.
            assertThat(result.getOrNull()).isInstanceOf(ParseResult.Invalid::class.java)
        }
    }

    @Test
    fun `the week parser rejects hostile input without throwing`() {
        hostile.forEach { input ->
            val result = runCatching { WeekParser.parse(input) }
            assertThat(result.isSuccess).isTrue()
            assertThat(result.getOrNull()).isInstanceOf(ParseResult.Invalid::class.java)
        }
    }

    @Test
    fun `the whatsapp parser survives hostile input`() {
        hostile.forEach { input ->
            assertThat(runCatching { WhatsAppImport.parse(input) }.isSuccess).isTrue()
        }
    }

    /**
     * Loaded in the safe, non-constructing configuration: a document naming a
     * type must not cause that type to be instantiated.
     */
    @Test
    fun `a tag naming a class does not construct it`() {
        val result = runCatching {
            YamlLoader.loadMap("key: !!java.net.URL [\"http://example.org\"]")
        }
        // Either it refuses the tag or it returns inert data. What it must not
        // do is build the object.
        result.getOrNull()?.let { map ->
            assertThat(map["key"]).isNotInstanceOf(java.net.URL::class.java)
        }
    }

    @Test
    fun `duplicate keys are refused rather than silently last-wins`() {
        // A contract with the same key twice is ambiguous, and picking one is a
        // guess about which the author meant.
        val result = runCatching { YamlLoader.loadMap("a: 1\na: 2") }
        assertThat(result.isFailure || result.getOrNull() == null).isTrue()
    }

    @Test
    fun `a deeply nested document does not blow the stack`() {
        val nested = (1..400).joinToString("") { "a$it:\n" + "  ".repeat(it) }
        assertThat(runCatching { QuarterParser.parse(nested) }.isSuccess).isTrue()
    }

    @Test
    fun `a document past the size cap is refused`() {
        // The cap exists so a hostile file cannot exhaust memory during parsing.
        val huge = "a: " + "x".repeat(3 * 1024 * 1024)
        val result = runCatching { QuarterParser.parse(huge) }
        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).isInstanceOf(ParseResult.Invalid::class.java)
    }
}
