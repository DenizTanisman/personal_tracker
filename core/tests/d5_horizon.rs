//! D5 — `H = [today, D_next_income]`, or month end when no income is scheduled.

mod common;
use common::*;
use ptcore::money::*;

fn on(d: &str) -> chrono::NaiveDate {
    chrono::NaiveDate::parse_from_str(d, "%Y-%m-%d").unwrap()
}

#[test]
fn the_nearest_future_income_closes_the_horizon() {
    let incomes = vec![
        income("i2", "2026-09-25", 400_000),
        income("i1", "2026-09-15", 400_000),
    ];
    let h = d5_horizon(on("2026-09-10"), &incomes).unwrap();
    assert_eq!(h.end, on("2026-09-15"));
    // Inclusive on both ends: the 10th through the 15th is six days.
    assert_eq!(h.days, 6);
    assert!(!h.open_ended);
}

#[test]
fn with_no_scheduled_income_the_horizon_runs_to_month_end() {
    let h = d5_horizon(on("2026-09-10"), &[]).unwrap();
    assert_eq!(h.end, on("2026-09-30"));
    assert_eq!(h.days, 21);
    assert!(h.open_ended);
}

#[test]
fn month_end_is_correct_in_february_of_a_leap_year() {
    let h = d5_horizon(on("2028-02-10"), &[]).unwrap();
    assert_eq!(h.end, on("2028-02-29"));
}

#[test]
fn month_end_is_correct_in_december() {
    let h = d5_horizon(on("2026-12-10"), &[]).unwrap();
    assert_eq!(h.end, on("2026-12-31"));
}

#[test]
fn an_income_already_in_the_past_does_not_close_the_horizon() {
    let incomes = vec![income("i1", "2026-09-05", 400_000)];
    let h = d5_horizon(on("2026-09-10"), &incomes).unwrap();
    assert_eq!(h.end, on("2026-09-30"));
    assert!(h.open_ended);
}

#[test]
fn a_posted_income_does_not_close_the_horizon() {
    let mut posted = income("i1", "2026-09-15", 400_000);
    posted.status = JournalStatus::Posted;
    let h = d5_horizon(on("2026-09-10"), &[posted]).unwrap();
    assert!(h.open_ended);
}

#[test]
fn an_income_due_today_gives_a_single_day_horizon() {
    let h = d5_horizon(on("2026-09-10"), &[income("i1", "2026-09-10", 400_000)]).unwrap();
    assert_eq!(h.days, 1);
}

/// The two answers side by side, on the same money.
///
/// This is the pair the app is asked about: what changes when a payment is
/// known to be coming, and what happens when none is in sight. Same balance,
/// same commitments — only the income moves — so the difference in the daily
/// allowance is the horizon and nothing else.
#[test]
fn a_known_income_shortens_the_horizon_and_raises_the_daily_allowance() {
    let mut s = empty_snapshot("2026-09-11");
    s.entries = vec![entry(
        "e0",
        "j0",
        "2026-09-01",
        1_000_000,
        JournalStatus::Posted,
    )];

    // Nothing coming in: the money has to last to the end of the month.
    let open = compute_state(&s).unwrap();
    assert!(open.horizon_open_ended);
    assert_eq!(open.horizon_end, "2026-09-30");
    assert_eq!(open.horizon_days, 20);
    assert_eq!(open.daily_cap, 1_000_000 / 20);

    // Paid on the 16th: the same money only has to last six days, so the same
    // balance affords more per day. The income itself is not spendable yet —
    // headroom is unchanged — it only says when the waiting stops.
    s.scheduled_incomes = vec![income("i1", "2026-09-16", 3_200_000)];
    let closed = compute_state(&s).unwrap();
    assert!(!closed.horizon_open_ended);
    assert_eq!(closed.horizon_end, "2026-09-16");
    assert_eq!(closed.horizon_days, 6);
    assert_eq!(closed.headroom, open.headroom);
    assert_eq!(closed.daily_cap, 1_000_000 / 6);
    assert!(closed.daily_cap > open.daily_cap);
}

/// D-088 — a friend's promise to pay back is in the forecast but does not end
/// the horizon: the month is planned around the salary.
#[test]
fn a_repayment_does_not_close_the_horizon() {
    let mut repayment = income("ali", "2026-09-25", 20_000);
    repayment.closes_horizon = false;
    let h = d5_horizon(
        chrono::NaiveDate::from_ymd_opt(2026, 9, 22).unwrap(),
        &[repayment, income("maas", "2026-10-02", 3_200_000)],
    )
    .unwrap();
    assert_eq!(h.end, chrono::NaiveDate::from_ymd_opt(2026, 10, 2).unwrap());
}
