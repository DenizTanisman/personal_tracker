//! D6, D7 — commitments inside the horizon, and the headroom they leave.

mod common;
use common::*;
use ptcore::money::*;

#[test]
fn d6_counts_unposted_commitments_inside_the_horizon() {
    let h = d5_horizon(
        chrono::NaiveDate::parse_from_str("2026-09-10", "%Y-%m-%d").unwrap(),
        &[income("i1", "2026-09-20", 400_000)],
    )
    .unwrap();
    let outflows = vec![
        outflow("j1", "2026-09-12", 100_000, JournalStatus::Scheduled),
        outflow("j2", "2026-09-19", 50_000, JournalStatus::Due),
        // Beyond the horizon.
        outflow("j3", "2026-09-25", 70_000, JournalStatus::Scheduled),
        // Already paid.
        outflow("j4", "2026-09-11", 30_000, JournalStatus::Posted),
        // Deliberately skipped is a decision, not a debt.
        outflow("j5", "2026-09-13", 20_000, JournalStatus::Skipped),
    ];
    assert_eq!(d6_commitments(&outflows, &h).unwrap(), 150_000);
}

#[test]
fn an_overdue_commitment_stays_in_c() {
    // It is due before the horizon and still unpaid, so it is a live claim on
    // cash. Dropping it would inflate headroom precisely when money is tightest.
    let h = d5_horizon(
        chrono::NaiveDate::parse_from_str("2026-09-10", "%Y-%m-%d").unwrap(),
        &[income("i1", "2026-09-20", 400_000)],
    )
    .unwrap();
    let outflows = vec![outflow("j1", "2026-09-02", 100_000, JournalStatus::Due)];
    assert_eq!(d6_commitments(&outflows, &h).unwrap(), 100_000);
}

#[test]
fn d7_is_cash_minus_commitments_minus_reserves() {
    assert_eq!(d7_headroom(1_000_000, 150_000, 300_000), 550_000);
}

#[test]
fn d7_goes_negative_when_the_commitments_already_exceed_the_cash() {
    assert_eq!(d7_headroom(100_000, 150_000, 0), -50_000);
}

/// The D6/D7 wiring test named in M13: confirming a pending outflow moves it
/// from `C` into `cash`, so `headroom` must not move at all.
#[test]
fn confirming_a_pending_outflow_leaves_headroom_unchanged() {
    let mut s = empty_snapshot("2026-09-10");
    s.entries = vec![entry(
        "e0",
        "j0",
        "2026-09-01",
        1_000_000,
        JournalStatus::Posted,
    )];
    s.scheduled_incomes = vec![income("i1", "2026-09-20", 400_000)];
    s.scheduled_outflows = vec![outflow(
        "j1",
        "2026-09-12",
        100_000,
        JournalStatus::Scheduled,
    )];

    let before = compute_state(&s).unwrap();
    assert_eq!(before.cash, 1_000_000);
    assert_eq!(before.commitments, 100_000);
    assert_eq!(before.headroom, 900_000);

    // Confirm it today: the money leaves now, so the entry carries today's date
    // and the scheduled row becomes posted.
    s.entries.push(entry(
        "e1",
        "j1",
        "2026-09-10",
        -100_000,
        JournalStatus::Posted,
    ));
    s.scheduled_outflows[0].status = JournalStatus::Posted;

    let after = compute_state(&s).unwrap();
    assert_eq!(after.cash, 900_000);
    assert_eq!(after.commitments, 0);
    assert_eq!(after.headroom, before.headroom);
}

/// Also from M13: with no scheduled income the horizon runs to month end and
/// every figure is still defined.
#[test]
fn headroom_is_defined_with_no_scheduled_income() {
    let mut s = empty_snapshot("2026-09-10");
    s.entries = vec![entry(
        "e0",
        "j0",
        "2026-09-01",
        1_000_000,
        JournalStatus::Posted,
    )];
    let st = compute_state(&s).unwrap();
    assert!(st.horizon_open_ended);
    assert_eq!(st.horizon_end, "2026-09-30");
    assert_eq!(st.headroom, 1_000_000);
    assert_eq!(st.daily_cap, 1_000_000 / 21);
}

#[test]
fn reserves_are_fenced_off_from_headroom() {
    let mut s = empty_snapshot("2026-09-10");
    s.entries = vec![entry(
        "e0",
        "j0",
        "2026-09-01",
        1_000_000,
        JournalStatus::Posted,
    )];
    s.buckets = vec![bucket("gua", BucketKind::Guarantee, Some(10), 400_000)];
    let st = compute_state(&s).unwrap();
    assert_eq!(st.reserves_held, 400_000);
    assert_eq!(st.headroom, 600_000);
}
