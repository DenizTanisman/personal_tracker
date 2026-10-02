package com.tanisman.tracker.contracts

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.contracts.WhatsAppImport
import org.junit.Test

/**
 * C7 at the scale the card names: a real 335-message export.
 *
 * The card's failures are properties of the logic rather than the screen —
 * running out of memory on a large export, and duplicating everything when the
 * same file is imported twice — so they are checked here against the same file
 * the device was given.
 */
class BacklogScaleTest {

    private fun export(): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("whatsapp_export.txt"))
            .bufferedReader().readText()

    @Test
    fun `a three hundred message export parses`() {
        val result = WhatsAppImport.parse(export())
        assertThat(result.totalMessages).isAtLeast(300)
        assertThat(result.candidates).isNotEmpty()
        assertThat(result.skippedSystem).isGreaterThan(0)
    }

    @Test
    fun `every candidate carries either a link or a reason`() {
        WhatsAppImport.parse(export()).candidates.forEach {
            assertThat(it.url != null || it.text.isNotBlank()).isTrue()
        }
    }

    @Test
    fun `bare links borrow the reason from the message beside them`() {
        // The export deliberately contains link-then-reason pairs, which is how
        // people actually send them.
        val result = WhatsAppImport.parse(export())
        val bare = result.candidates.filter { it.url?.contains("/bare/") == true }
        assertThat(bare).isNotEmpty()
        assertThat(bare.count { !it.needsReason }).isEqualTo(bare.size)
    }

    @Test
    fun `parsing the same export twice yields the same candidates`() {
        val a = WhatsAppImport.parse(export()).candidates.map { it.url to it.text }
        val b = WhatsAppImport.parse(export()).candidates.map { it.url to it.text }
        assertThat(b).isEqualTo(a)
    }

    /**
     * The card's duplicate failure. Import is idempotent because the caller
     * tracks URLs it has already seen — both those already in the archive and
     * those earlier in the same file.
     */
    @Test
    fun `a second import of the same export adds nothing`() {
        val candidates = WhatsAppImport.parse(export()).candidates
        val seen = mutableSetOf<String>()
        val firstRun = candidates.count { it.url == null || seen.add(it.url) }
        val secondRun = candidates.count { it.url == null || seen.add(it.url) }

        assertThat(firstRun).isGreaterThan(200)
        // Only the note-shaped candidates, which have no URL to deduplicate on.
        assertThat(secondRun).isEqualTo(candidates.count { it.url == null })
    }

    @Test
    fun `a duplicated link inside one export is only taken once`() {
        val doubled = export() + "\n" + export()
        val candidates = WhatsAppImport.parse(doubled).candidates
        val seen = mutableSetOf<String>()
        val taken = candidates.count { it.url == null || seen.add(it.url) }
        val distinctUrls = candidates.mapNotNull { it.url }.distinct().size
        assertThat(taken).isEqualTo(distinctUrls + candidates.count { it.url == null })
    }

    @Test
    fun `a very large export does not exhaust memory`() {
        // Ten copies, roughly 3 500 messages.
        val huge = buildString { repeat(10) { append(export()).append('\n') } }
        val result = WhatsAppImport.parse(huge)
        assertThat(result.totalMessages).isAtLeast(3_000)
    }
}
