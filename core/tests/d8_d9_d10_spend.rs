//! D8, D9, D10 — the live spendability check and the daily cap.

use ptcore::money::*;

fn state_with(headroom: i64, days: u32) -> MoneyState {
    MoneyState {
        cash: headroom,
        reserves_held: 0,
        reserve_target: 0,
        debt: 0,
        horizon_start: "2026-09-10".to_string(),
        horizon_end: "2026-09-30".to_string(),
        horizon_days: days,
        horizon_open_ended: true,
        commitments: 0,
        headroom,
        daily_cap: d10_daily_cap(headroom, days),
    }
}

#[test]
fn an_affordable_amount_is_accepted_and_carries_no_deficit() {
    let c = check_spend(&state_with(500_000, 20), 120_000);
    assert!(c.accepted);
    assert_eq!(c.viability, 380_000);
    assert_eq!(c.deficit, 0);
}

#[test]
fn spending_exactly_the_headroom_is_still_accepted() {
    // `V(x) ≥ 0` — the boundary belongs to the user, not to the app.
    let c = check_spend(&state_with(500_000, 20), 500_000);
    assert!(c.accepted);
    assert_eq!(c.viability, 0);
    assert_eq!(c.deficit, 0);
}

#[test]
fn one_kurus_over_is_a_deficit() {
    let c = check_spend(&state_with(500_000, 20), 500_001);
    assert!(!c.accepted);
    assert_eq!(c.deficit, 1);
}

#[test]
fn the_check_also_reports_what_the_rest_of_the_horizon_would_be_left_with() {
    let c = check_spend(&state_with(500_000, 20), 300_000);
    assert_eq!(c.daily_cap_after, 200_000 / 20);
}

#[test]
fn d10_floors_rather_than_rounding_up() {
    // 100_009 ÷ 20 is 5000.45; the cap must not promise the extra.
    assert_eq!(d10_daily_cap(100_009, 20), 5_000);
}

#[test]
fn d10_of_a_negative_headroom_stays_negative() {
    assert_eq!(d10_daily_cap(-100, 20), -5);
}

#[test]
fn d10_of_a_zero_length_horizon_is_zero_rather_than_a_panic() {
    assert_eq!(d10_daily_cap(500_000, 0), 0);
}
