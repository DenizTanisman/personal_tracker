//! D11, D12, D13 — instalment split, accrual, cancellation.

mod common;
use common::*;
use ptcore::money::*;

fn on(d: &str) -> chrono::NaiveDate {
    chrono::NaiveDate::parse_from_str(d, "%Y-%m-%d").unwrap()
}

#[test]
fn d11_counts_the_current_month_in() {
    // September to December is three months apart, so M = 4.
    let p = d11_plan(400_000, on("2026-09-10"), on("2026-12-05")).unwrap();
    assert_eq!(p.months, 4);
    assert_eq!(p.instalment, 100_000);
    assert_eq!(p.schedule, vec![100_000, 100_000, 100_000, 100_000]);
}

#[test]
fn the_last_month_absorbs_the_rounding_remainder() {
    let p = d11_plan(100_000, on("2026-09-10"), on("2026-11-05")).unwrap();
    assert_eq!(p.months, 3);
    assert_eq!(p.instalment, 33_333);
    assert_eq!(p.last_instalment, 33_334);
    assert_eq!(p.schedule.iter().sum::<i64>(), 100_000);
}

#[test]
fn a_fund_due_this_month_is_a_single_instalment() {
    let p = d11_plan(100_000, on("2026-09-10"), on("2026-09-28")).unwrap();
    assert_eq!(p.months, 1);
    assert_eq!(p.schedule, vec![100_000]);
}

#[test]
fn a_due_date_in_a_past_month_is_rejected() {
    assert!(d11_plan(100_000, on("2026-09-10"), on("2026-08-28")).is_err());
}

#[test]
fn d12_accrues_month_by_month() {
    let p = d11_plan(100_000, on("2026-09-10"), on("2026-11-05")).unwrap();
    assert_eq!(d12_accrued(&p, 0), 0);
    assert_eq!(d12_accrued(&p, 1), 33_333);
    assert_eq!(d12_accrued(&p, 2), 66_666);
}

#[test]
fn a_fund_that_ran_its_full_term_is_fully_funded() {
    // Read literally, `min(k·a, total)` would leave this fund one kuruş short of
    // the bill it exists to pay. D11 handed that kuruş to the last month.
    let p = d11_plan(100_000, on("2026-09-10"), on("2026-11-05")).unwrap();
    assert_eq!(d12_accrued(&p, 3), 100_000);
    assert_eq!(d12_accrued(&p, 9), 100_000);
}

#[test]
fn d13_refunds_the_accrual_and_leaves_cash_alone() {
    // The money never left the account; it was only fenced off. Moving cash
    // here would invent income.
    let f = fund("f1", "snk", 600_000, 6, 2, 200_000, "2027-03-01");
    let r = d13_cancel(&f).unwrap();
    assert_eq!(r.refund, 200_000);
    assert_eq!(r.cash_delta, 0);
    assert_eq!(r.reserves_held_delta, -200_000);
}

#[test]
fn only_an_open_fund_can_be_cancelled() {
    let mut f = fund("f1", "snk", 600_000, 6, 6, 600_000, "2027-03-01");
    f.status = SinkingStatus::Paid;
    assert!(d13_cancel(&f).is_err());
}

#[test]
fn cancelling_a_fund_lowers_reserves_and_raises_headroom_by_the_same_amount() {
    let mut s = empty_snapshot("2026-09-10");
    s.entries = vec![entry(
        "e0",
        "j0",
        "2026-09-01",
        1_000_000,
        JournalStatus::Posted,
    )];
    s.buckets = vec![bucket("snk", BucketKind::Sinking, None, 0)];
    s.sinking_funds = vec![fund("f1", "snk", 600_000, 6, 2, 200_000, "2027-03-01")];

    let before = compute_state(&s).unwrap();
    assert_eq!(before.headroom, 800_000);

    s.sinking_funds[0].status = SinkingStatus::Cancelled;
    let after = compute_state(&s).unwrap();
    assert_eq!(after.cash, before.cash);
    assert_eq!(after.headroom, 1_000_000);
}
