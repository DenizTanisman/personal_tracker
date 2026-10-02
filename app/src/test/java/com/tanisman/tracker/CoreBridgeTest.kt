package com.tanisman.tracker

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.core.*
import org.junit.Test

/**
 * Proves the Rust ↔ Kotlin bridge is live end to end (M0.4).
 *
 * These run on the JVM against the host build of `libptcore`, which
 * `scripts/build-core.sh` produces alongside the Android ones from the same
 * source. A failure here means the bindings and the library have drifted apart,
 * which on a device would be a crash at the first call rather than a build error.
 */
class CoreBridgeTest {

    @Test
    fun `the library loads and reports its version`() {
        assertThat(coreVersion()).startsWith("ptcore")
    }

    @Test
    fun `money state crosses the boundary intact`() {
        val snapshot = MoneySnapshot(
            today = "2026-09-10",
            entries = listOf(
                LedgerEntry(
                    id = "e1",
                    journalId = "j1",
                    date = "2026-09-01",
                    amountSigned = 1_000_000,
                    accountKind = AccountKind.ASSET,
                    status = JournalStatus.POSTED,
                    category = "gelir",
                    reversedBy = null,
                ),
                // The balancing leg. It must not reach `cash`.
                LedgerEntry(
                    id = "e1b",
                    journalId = "j1",
                    date = "2026-09-01",
                    amountSigned = -1_000_000,
                    accountKind = AccountKind.REVENUE,
                    status = JournalStatus.POSTED,
                    category = "gelir",
                    reversedBy = null,
                ),
            ),
            scheduledOutflows = listOf(
                ScheduledOutflow(
                    journalId = "j2",
                    dueDate = "2026-09-12",
                    amount = 100_000,
                    status = JournalStatus.SCHEDULED,
                    category = "kira",
                    flexible = false,
                    snoozeCount = 0u,
                ),
            ),
            scheduledIncomes = listOf(
                ScheduledIncome("j3", "2026-09-20", 400_000, JournalStatus.SCHEDULED),
            ),
            buckets = listOf(
                ReserveBucket("gua", "Garanti", BucketKind.GUARANTEE, 10u, 200_000),
            ),
            sinkingFunds = emptyList(),
            debts = emptyList(),
            survivalFloorDaily = 15_000,
        )

        val state = moneyComputeState(snapshot)

        // A balanced journal, and cash is still the asset leg rather than zero.
        assertThat(state.cash).isEqualTo(1_000_000)
        assertThat(state.commitments).isEqualTo(100_000)
        assertThat(state.reservesHeld).isEqualTo(200_000)
        assertThat(state.headroom).isEqualTo(700_000)
        assertThat(state.horizonEnd).isEqualTo("2026-09-20")
        assertThat(state.horizonDays).isEqualTo(11u)
        assertThat(state.dailyCap).isEqualTo(700_000 / 11)
    }

    /** The §4.1 assertion, reached through the FFI rather than in Rust. */
    @Test
    fun `the income cascade agrees with the build plan example`() {
        val result = moneyIncomeCascade(
            income = 400_000,
            debt = 40_000,
            rules = listOf(
                CascadeRule("gua", "Garanti", 10u),
                CascadeRule("inv", "Yatırım", 15u),
            ),
            baselineIncome = 400_000,
            sinkingInstalmentsTotal = 0,
        )
        assertThat(result.net).isEqualTo(360_000)
        assertThat(result.allocations.map { it.amount }).containsExactly(36_000L, 54_000L).inOrder()
        assertThat(result.free).isEqualTo(270_000)
        assertThat(result.debtRepaid + result.allocatedTotal + result.free).isEqualTo(400_000)
    }

    @Test
    fun `an unbalanced journal is refused across the boundary`() {
        val entries = listOf(
            LedgerEntry("e1", "j1", "2026-09-10", -50_000, AccountKind.ASSET, JournalStatus.POSTED, "x", null),
            LedgerEntry("e2", "j1", "2026-09-10", 40_000, AccountKind.EXPENSE, JournalStatus.POSTED, "x", null),
        )
        try {
            moneyValidateJournal(entries)
            throw AssertionError("expected the core to reject an unbalanced journal")
        } catch (e: CoreException) {
            assertThat(e.message).contains("sum to")
        }
    }

    @Test
    fun `prayer times come back ordered`() {
        val times = prayerTimesFor(
            date = "2026-09-09",
            lat = 41.0082,
            lon = 28.9784,
            tzOffsetMinutes = 180,
            method = PrayerMethod.DIYANET,
            asr = AsrMethod.STANDARD,
            adjustments = prayerNoAdjustments(),
        )
        assertThat(times.fajr).isLessThan(times.sunrise)
        assertThat(times.sunrise).isLessThan(times.dhuhr)
        assertThat(times.dhuhr).isLessThan(times.asr)
        assertThat(times.asr).isLessThan(times.maghrib)
        assertThat(times.maghrib).isLessThan(times.isha)
        assertThat(times.highLatitudeFallback).isFalse()
    }

    @Test
    fun `folding is stable across the boundary`() {
        val lines = listOf(
            """{"id":"b","ts":"2026-09-09T15:00:00+03:00","device":"android","type":"x","v":1,"payload":{}}""",
            """{"id":"a","ts":"2026-09-09T14:00:00+03:00","device":"android","type":"x","v":1,"payload":{}}""",
        )
        val folded = logFold(lines)
        assertThat(folded.events.map { it.id }).containsExactly("a", "b").inOrder()
        assertThat(logFold(lines.reversed()).stateHash).isEqualTo(folded.stateHash)
    }

    @Test
    fun `the scheduler places nothing over a hard constraint`() {
        val request = ScheduleRequest(
            week = "2026-W41",
            fixed = listOf(
                FixedBlock("c1", "Ders", BlockType.CLASS, 0u, 600u, 120u, null),
            ),
            prayers = (0..6).map {
                DayPrayers(it.toUByte(), 303u, 781u, 997u, 1164u, 1253u)
            },
            prayerDurationMin = 15u,
            sleepStartMin = 60u,
            sleepEndMin = 420u,
            demands = listOf(
                DemandItem(
                    id = "ml",
                    title = "ML",
                    blockType = BlockType.STUDY,
                    totalMinutes = 600u,
                    minChunkMin = 60u,
                    maxChunkMin = 120u,
                    priority = 1u,
                    refId = "ml-01",
                    earliestDay = null,
                    latestDay = null,
                ),
            ),
            dayStartMin = 420u,
            dayEndMin = 1440u,
            granularityMin = 15u,
            minGapMin = 15u,
        )
        val schedule = scheduleWeek(request)
        val study = schedule.blocks.filter { it.blockType == BlockType.STUDY }
        assertThat(study).isNotEmpty()
        study.filter { it.day == 0u.toUByte() }.forEach { block ->
            val start = block.startMin.toInt()
            val end = start + block.durMin.toInt()
            assertThat(start < 720 && end > 600).isFalse()
        }
        // Determinism, which is what makes the phone and the Mac agree.
        assertThat(scheduleWeek(request)).isEqualTo(schedule)
    }
}
