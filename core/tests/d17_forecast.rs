//! D17 — the balance, day by day (D-087).

mod common;

use common::*;
use ptcore::money::*;

fn with_cash(today: &str, cash: i64) -> MoneySnapshot {
    let mut s = empty_snapshot(today);
    s.entries = vec![
        entry("c1", "open", "2026-09-01", cash, JournalStatus::Posted),
        contra("c2", "open", "2026-09-01", -cash, JournalStatus::Posted),
    ];
    s
}

#[test]
fn rent_before_salary_is_the_low_point() {
    let mut s = with_cash("2026-09-22", 1_000_000);
    s.scheduled_outflows = vec![outflow("kira", "2026-09-29", 1_200_000, JournalStatus::Scheduled)];
    s.scheduled_incomes = vec![income("maas", "2026-10-02", 3_200_000)];
    let f = forecast(&s, 14, 0, 0).unwrap();

    assert_eq!(f.start_cash, 1_000_000);
    assert_eq!(f.days.len(), 15);
    assert_eq!(f.days[0].date, "2026-09-22");
    assert_eq!(f.lowest_balance, -200_000);
    assert_eq!(f.lowest_date, "2026-09-29");
    assert_eq!(f.first_below_floor.as_deref(), Some("2026-09-29"));
    let oct2 = f.days.iter().find(|d| d.date == "2026-10-02").unwrap();
    assert_eq!(oct2.inflow, 3_200_000);
    assert_eq!(oct2.balance, 3_000_000);
}

#[test]
fn everyday_spending_starts_tomorrow() {
    let s = with_cash("2026-09-22", 100_000);
    let f = forecast(&s, 3, 10_000, 0).unwrap();
    let balances: Vec<i64> = f.days.iter().map(|d| d.balance).collect();
    assert_eq!(balances, vec![100_000, 90_000, 80_000, 70_000]);
    assert_eq!(f.days[0].spending, 0);
    assert_eq!(f.first_below_floor, None);
}

#[test]
fn overdue_lands_today_and_paid_or_skipped_do_not_count() {
    let mut s = with_cash("2026-09-22", 500_000);
    s.scheduled_outflows = vec![
        outflow("gecikmis", "2026-09-10", 100_000, JournalStatus::Scheduled),
        outflow("atlandi", "2026-09-25", 900_000, JournalStatus::Skipped),
        outflow("odendi", "2026-09-25", 900_000, JournalStatus::Posted),
    ];
    let f = forecast(&s, 5, 0, 0).unwrap();
    assert_eq!(f.days[0].outflow, 100_000);
    assert_eq!(f.days[0].balance, 400_000);
    assert!(f.days.iter().skip(1).all(|d| d.outflow == 0));
}

#[test]
fn the_floor_is_a_threshold_not_zero() {
    let mut s = with_cash("2026-09-22", 300_000);
    s.scheduled_outflows = vec![outflow("fatura", "2026-09-24", 250_000, JournalStatus::Scheduled)];
    let f = forecast(&s, 5, 0, 100_000).unwrap();
    assert_eq!(f.floor, 100_000);
    assert_eq!(f.first_below_floor.as_deref(), Some("2026-09-24"));
    assert_eq!(f.lowest_balance, 50_000);
}

#[test]
fn beyond_the_window_is_ignored() {
    let mut s = with_cash("2026-09-22", 300_000);
    s.scheduled_outflows = vec![outflow("uzak", "2026-12-01", 999_999, JournalStatus::Scheduled)];
    let f = forecast(&s, 30, 0, 0).unwrap();
    assert!(f.days.iter().all(|d| d.balance == 300_000));
}

#[test]
fn negative_pace_is_refused() {
    assert!(forecast(&with_cash("2026-09-22", 1), 3, -1, 0).is_err());
}
