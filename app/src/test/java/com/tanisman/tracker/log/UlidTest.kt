package com.tanisman.tracker.log

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.log.Ulid
import org.junit.Test

class UlidTest {

    @Test
    fun `ids are 26 characters of Crockford base 32`() {
        val id = Ulid.generate()
        assertThat(id).hasLength(26)
        assertThat(Ulid.isValid(id)).isTrue()
    }

    @Test
    fun `ids generated in the same millisecond still sort in order`() {
        // The log sorts by timestamp with the id as the tie-break, so two events
        // captured in one millisecond have to keep the order they were written.
        val ids = (1..500).map { Ulid.generate(nowMillis = 1_760_000_000_000L) }
        assertThat(ids).isInStrictOrder()
        assertThat(ids.toSet()).hasSize(500)
    }

    @Test
    fun `a later millisecond always sorts after an earlier one`() {
        val earlier = Ulid.generate(nowMillis = 1_760_000_000_000L)
        val later = Ulid.generate(nowMillis = 1_760_000_001_000L)
        assertThat(later).isGreaterThan(earlier)
    }

    @Test
    fun `the timestamp prefix is stable for a fixed millisecond`() {
        val a = Ulid.generate(nowMillis = 1_760_000_000_000L)
        val b = Ulid.generate(nowMillis = 1_760_000_000_000L)
        assertThat(a.take(10)).isEqualTo(b.take(10))
    }

    @Test
    fun `lowercase and ambiguous characters are refused`() {
        assertThat(Ulid.isValid("01arz3ndektsv4rrffq69g5fav")).isFalse()
        assertThat(Ulid.isValid("01ARZ3NDEKTSV4RRFFQ69G5FAU")).isFalse()
        assertThat(Ulid.isValid("short")).isFalse()
    }
}
