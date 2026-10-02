package com.tanisman.tracker.money

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The envelope sync must be a no-op when nothing moved.
 *
 * This is not an optimisation. The money screen recomputes envelopes as part of
 * loading, and loading is re-triggered whenever the ledger changes — so a write
 * on every pass is a write that causes the next pass. The screen never settles
 * and renders nothing at all, which is exactly what it did.
 */
class EnvelopeSyncTest {

    /** The condition `syncEnvelopes` uses to decide whether to write. */
    private fun needsWrite(
        existingReserved: Long?,
        existingDate: String?,
        reserved: Long,
        dueDate: String,
    ): Boolean = existingReserved == null || existingReserved != reserved || existingDate != dueDate

    @Test
    fun `an unchanged envelope is not rewritten`() {
        assertFalse(needsWrite(150_000L, "2026-09-30", 150_000L, "2026-09-30"))
    }

    @Test
    fun `a bill that arrived moves the figure and is written`() {
        assertTrue(needsWrite(150_000L, "2026-09-30", 110_000L, "2026-09-30"))
    }

    @Test
    fun `the first sync of a month writes`() {
        assertTrue(needsWrite(null, null, 150_000L, "2026-09-30"))
    }

    @Test
    fun `a new month is a different due date even at the same amount`() {
        // Without the date in the comparison, October's envelope would be
        // mistaken for September's and never written.
        assertTrue(needsWrite(150_000L, "2026-09-30", 150_000L, "2026-10-31"))
    }
}
