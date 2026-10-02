package com.tanisman.tracker.money

import com.tanisman.tracker.data.repo.normaliseTag
import com.tanisman.tracker.data.repo.parseTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** D-089 — one tag however it is typed. */
class TagsTest {

    @Test
    fun `a tag is lower case the Turkish way, without its hash, hyphenated`() {
        assertEquals("tatil-2026", normaliseTag("  #Tatil 2026 "))
        assertEquals("ısparta", normaliseTag("ISPARTA"))
        assertEquals("izmir", normaliseTag("İzmir"))
        assertNull(normaliseTag(" # "))
    }

    @Test
    fun `a line of tags splits on commas and on hashes`() {
        assertEquals(listOf("tatil", "doğum-günü"), parseTags("tatil, Doğum günü"))
        assertEquals(listOf("tatil", "yemek"), parseTags("#tatil #yemek"))
        assertEquals(listOf("tatil"), parseTags("tatil, #Tatil,,"))
    }
}
