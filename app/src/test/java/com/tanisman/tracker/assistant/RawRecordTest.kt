package com.tanisman.tracker.assistant

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.assistant.RawRecord
import org.junit.Test

/**
 * ÜR-03 — the projection from raw record to indexed document.
 *
 * The index is a cache, so everything here has to be reproducible from the raw
 * file alone: same record in, same row out, on every rebuild, for ever. An id
 * that changed between rebuilds would break every citation and every link that
 * pointed at it.
 */
class RawRecordTest {

    private fun record(
        source: String = "gmail",
        sourceId: String = "42",
        title: String? = "Kira sözleşmesi",
        body: String? = "Ev sahibi ZAM yapacak",
    ) = RawRecord(
        source = source,
        sourceId = sourceId,
        kind = "message",
        ts = 1_758_500_000_000,
        title = title,
        body = body,
        person = "Ömer",
    )

    @Test
    fun `the same source row is always the same document`() {
        val first = record().toDocument(indexedAt = 1)
        val second = record().toDocument(indexedAt = 2)

        assertThat(first.id).isEqualTo(second.id)
        assertThat(first.id).isEqualTo(RawRecord.idOf("gmail", "42"))
    }

    @Test
    fun `two sources with the same local id stay apart`() {
        assertThat(RawRecord.idOf("gmail", "42")).isNotEqualTo(RawRecord.idOf("sms", "42"))
    }

    @Test
    fun `changed text changes the hash, changed metadata does not`() {
        val original = record().toDocument(1)
        val reSent = record().copy(person = "Ömer Y.").toDocument(2)
        val edited = record(body = "Ev sahibi vazgeçti").toDocument(3)

        // A source re-sending the same message must not look like new text:
        // that is what stops a night of re-embedding for nothing.
        assertThat(reSent.bodyHash).isEqualTo(original.bodyHash)
        assertThat(edited.bodyHash).isNotEqualTo(original.bodyHash)
    }

    @Test
    fun `an empty title and an empty body are not the same thing`() {
        val titleOnly = record(title = "a", body = null).toDocument(1)
        val bodyOnly = record(title = null, body = "a").toDocument(1)

        assertThat(titleOnly.bodyHash).isNotEqualTo(bodyOnly.bodyHash)
    }

    @Test
    fun `the document is searchable in turkish`() {
        val document = record().toDocument(1)

        assertThat(document.searchTitle).isEqualTo("kira sozlesmesi")
        assertThat(document.searchText).contains("zam yapacak")
        assertThat(document.searchText).contains("omer")
    }

    @Test
    fun `external is the default trust, because most of this is not yours`() {
        assertThat(record().trust).isEqualTo(RawRecord.TRUST_EXTERNAL)
    }

    @Test
    fun `a record survives the round trip through a line`() {
        val original = record().copy(meta = """{"labels":["INBOX"]}""", sensitivity = 1)

        val restored = RawRecord.fromLine(original.toLine())

        assertThat(restored).isEqualTo(original)
    }

    @Test
    fun `a line written by a newer build still reads`() {
        // The raw store is append-only and older files have to keep parsing,
        // the same rule the event log follows.
        val line = """{"source":"sms","sourceId":"7","kind":"message","ts":1,"somethingNew":true}"""

        val restored = RawRecord.fromLine(line)

        assertThat(restored.source).isEqualTo("sms")
        assertThat(restored.sourceId).isEqualTo("7")
    }
}
