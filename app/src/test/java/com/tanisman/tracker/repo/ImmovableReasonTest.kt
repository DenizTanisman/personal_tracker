package com.tanisman.tracker.repo

import com.tanisman.tracker.data.db.entity.BlockEntity
import com.tanisman.tracker.data.repo.BlockState
import com.tanisman.tracker.data.repo.immovableReason
import java.time.LocalDateTime
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which rows refuse to be dragged, and what they say about it.
 *
 * The saying is the point. The reflow already skipped these blocks correctly —
 * it just did it in silence, so the row sprang back and there was no way to
 * tell a rule from a bug. Every branch below existed as behaviour before it
 * existed as a sentence.
 */
class ImmovableReasonTest {

    private val now: LocalDateTime = LocalDateTime.of(2026, 9, 10, 15, 49)

    private fun block(
        title: String = "Blok",
        type: String = "study",
        start: String = "17:00",
        state: BlockState = BlockState.PLANNED,
        date: String = "2026-09-10",
        computed: Boolean = false,
        unscheduled: Boolean = false,
    ) = BlockEntity(
        id = "b",
        week = "2026-W37",
        date = date,
        day = "thu",
        start = start,
        durMin = 60,
        type = type,
        ref = null,
        title = title,
        notify = "default",
        state = state.wire,
        stateChangedAt = null,
        computed = computed,
        unscheduled = unscheduled,
    )

    @Test
    fun `an ordinary future block can be dragged`() {
        assertNull(immovableReason(block(), now))
    }

    @Test
    fun `nothing to say about a row that is not there`() {
        assertNull(immovableReason(null, now))
    }

    @Test
    fun `a finished block says the hour is over`() {
        val reason = immovableReason(block(title = "Sınav", state = BlockState.DONE), now)
        assertNotNull(reason)
        assertTrue(reason!!.contains("Sınav"))
        assertTrue(reason.contains("geçmiş saat"))
    }

    @Test
    fun `a missed block says the same`() {
        assertNotNull(immovableReason(block(state = BlockState.MISSED), now))
    }

    @Test
    fun `a running block says it has started`() {
        // Started at 13:30, it is now 15:49.
        val reason = immovableReason(block(title = "Çalışma", start = "13:30"), now)
        assertNotNull(reason)
        assertTrue(reason!!.contains("başladı"))
    }

    @Test
    fun `a block on another day is not judged by today's clock`() {
        // 09:00 tomorrow has not started, whatever the time is now.
        assertNull(immovableReason(block(start = "09:00", date = "2026-09-11"), now))
    }

    @Test
    fun `a class and a dorm evening say somebody else set the time`() {
        listOf("class", "dorm").forEach { type ->
            val reason = immovableReason(block(title = "UYG321", type = type), now)
            assertNotNull("$type must refuse", reason)
            assertTrue(reason!!.contains("başkası belirledi"))
        }
    }

    @Test
    fun `a prayer can be dragged — its window is what holds it`() {
        // Not a refusal any more. A prayer may be prayed anywhere between its
        // own time and the next one, so it moves like anything else and the
        // reflow refuses only the moves that leave that window.
        assertNull(immovableReason(block(title = "İkindi", computed = true), now))
    }

    @Test
    fun `a meal can be dragged too`() {
        assertNull(immovableReason(block(title = "Lunch", type = "meal"), now))
    }

    @Test
    fun `a carried block asks for a time first`() {
        val reason = immovableReason(block(title = "Devreden", unscheduled = true), now)
        assertNotNull(reason)
        assertTrue(reason!!.contains("saatsiz"))
    }

    @Test
    fun `having no time outranks every other reason`() {
        // A carried block that is also a past-hour class: the useful thing to
        // say is the one the user can act on.
        val reason = immovableReason(
            block(type = "class", start = "09:00", unscheduled = true),
            now,
        )
        assertTrue(reason!!.contains("saatsiz"))
    }
}
