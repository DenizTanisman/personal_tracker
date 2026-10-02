package com.tanisman.tracker.contracts

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.contracts.WhatsAppImport
import org.junit.Test

/**
 * C7 - importing years of links sent to a personal chat.
 *
 * The parser's real job is keeping the context attached to the link, because
 * the context is the `why`, and an item without one is exactly what the capture
 * rule exists to prevent.
 */
class WhatsAppImportTest {

    @Test
    fun `the bracketed iOS format is understood`() {
        val export = "[12.10.2025 14:23:45] Deniz: bunu oku https://example.org/a"
        val result = WhatsAppImport.parse(export)
        assertThat(result.candidates).hasSize(1)
        val candidate = result.candidates.first()
        assertThat(candidate.url).isEqualTo("https://example.org/a")
        assertThat(candidate.text).isEqualTo("bunu oku")
        assertThat(candidate.sender).isEqualTo("Deniz")
        assertThat(candidate.at.toString()).startsWith("2025-10-12T14:23")
    }

    @Test
    fun `the dashed Android format is understood`() {
        val export = "12.10.2025, 14:23 - Deniz: bunu oku https://example.org/a"
        val result = WhatsAppImport.parse(export)
        assertThat(result.candidates.first().url).isEqualTo("https://example.org/a")
        assertThat(result.candidates.first().text).isEqualTo("bunu oku")
    }

    @Test
    fun `a twelve hour clock is converted`() {
        val export = "12/10/2025, 2:23 PM - Name: see this https://example.org/a"
        val result = WhatsAppImport.parse(export)
        assertThat(result.candidates.first().at.toString()).startsWith("2025-10-12T14:23")
    }

    @Test
    fun `midnight in twelve hour form is not shifted to noon`() {
        val export = "12/10/2025, 12:05 AM - Name: gece https://example.org/a"
        assertThat(WhatsAppImport.parse(export).candidates.first().at.toString())
            .startsWith("2025-10-12T00:05")
    }

    /**
     * The commonest shape by far: the link in one message, the reason in the
     * next. Losing the pairing would produce an item with no `why`.
     */
    @Test
    fun `a bare link borrows the reason from the adjacent message`() {
        val export = """
            [12.10.2025 14:23:45] Deniz: https://example.org/a
            [12.10.2025 14:23:50] Deniz: burs basvurusu, ekim sonuna kadar
        """.trimIndent()
        val result = WhatsAppImport.parse(export)
        val linked = result.candidates.first { it.url != null }
        assertThat(linked.text).contains("burs basvurusu")
        assertThat(linked.needsReason).isFalse()
    }

    @Test
    fun `a neighbour from a different sender is not borrowed`() {
        val export = """
            [12.10.2025 14:23:45] Deniz: https://example.org/a
            [12.10.2025 14:23:50] Baskasi: alakasiz mesaj
        """.trimIndent()
        val linked = WhatsAppImport.parse(export).candidates.first { it.url != null }
        assertThat(linked.needsReason).isTrue()
    }

    @Test
    fun `a neighbour hours later is not borrowed`() {
        val export = """
            [12.10.2025 14:23:45] Deniz: https://example.org/a
            [12.10.2025 19:00:00] Deniz: bambaska bir konu
        """.trimIndent()
        val linked = WhatsAppImport.parse(export).candidates.first { it.url != null }
        assertThat(linked.needsReason).isTrue()
    }

    @Test
    fun `a bare link with nothing around it is flagged rather than invented`() {
        val export = "[12.10.2025 14:23:45] Deniz: https://example.org/a"
        val candidate = WhatsAppImport.parse(export).candidates.first()
        assertThat(candidate.needsReason).isTrue()
        assertThat(candidate.text).isEmpty()
    }

    @Test
    fun `multi-line messages stay together`() {
        val export = """
            [12.10.2025 14:23:45] Deniz: ilk satir
            ikinci satir
            [12.10.2025 14:30:00] Deniz: baska mesaj
        """.trimIndent()
        val result = WhatsAppImport.parse(export)
        assertThat(result.candidates.first().text).contains("ilk satir")
        assertThat(result.candidates.first().text).contains("ikinci satir")
    }

    @Test
    fun `system lines are skipped and counted`() {
        val export = """
            [12.10.2025 14:00:00] Deniz: <Media omitted>
            [12.10.2025 14:01:00] Deniz: Bu mesaj silindi
            [12.10.2025 14:23:45] Deniz: gercek mesaj https://example.org/a
        """.trimIndent()
        val result = WhatsAppImport.parse(export)
        assertThat(result.skippedSystem).isEqualTo(2)
        assertThat(result.candidates).hasSize(1)
    }

    @Test
    fun `trailing punctuation is not part of the url`() {
        val export = "[12.10.2025 14:23:45] Deniz: su adrese bak (https://example.org/a)."
        assertThat(WhatsAppImport.parse(export).candidates.first().url)
            .isEqualTo("https://example.org/a")
    }

    @Test
    fun `an invisible direction mark does not break parsing`() {
        // iOS exports put U+200E before the bracket.
        val export = "\u200E[12.10.2025 14:23:45] Deniz: mesaj https://example.org/a"
        assertThat(WhatsAppImport.parse(export).candidates).hasSize(1)
    }

    @Test
    fun `an empty or unparseable export yields nothing rather than throwing`() {
        assertThat(WhatsAppImport.parse("").candidates).isEmpty()
        assertThat(WhatsAppImport.parse("rastgele metin\nbaska satir").candidates).isEmpty()
    }

    @Test
    fun `a three hundred message backlog parses`() {
        val export = (1..300).joinToString("\n") { index ->
            "[12.10.2025 %02d:%02d:00] Deniz: mesaj $index https://example.org/$index"
                .format(index % 24, index % 60)
        }
        val result = WhatsAppImport.parse(export)
        assertThat(result.candidates).hasSize(300)
        assertThat(result.candidates.count { it.needsReason }).isEqualTo(0)
    }
}
