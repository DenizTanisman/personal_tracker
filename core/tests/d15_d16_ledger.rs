//! D15 — snooze, three attempts. D16 — monthly close.

use ptcore::money::*;

fn on(d: &str) -> chrono::NaiveDate {
    chrono::NaiveDate::parse_from_str(d, "%Y-%m-%d").unwrap()
}

#[test]
fn each_snooze_pushes_the_due_date_out_from_the_original() {
    // `new_due = original_due + snooze_count`, so the reference never moves.
    assert_eq!(d15_snooze(on("2026-09-10"), 0), Some(on("2026-09-11")));
    assert_eq!(d15_snooze(on("2026-09-10"), 1), Some(on("2026-09-12")));
    assert_eq!(d15_snooze(on("2026-09-10"), 2), Some(on("2026-09-13")));
}

#[test]
fn the_fourth_attempt_is_refused() {
    // M15's acceptance criterion: three snoozes exhaust the option, and the
    // button disappears rather than the tap being silently ignored.
    assert_eq!(d15_snooze(on("2026-09-10"), 3), None);
    assert_eq!(d15_snooze(on("2026-09-10"), 9), None);
}

#[test]
fn a_snooze_across_a_month_boundary_lands_correctly() {
    assert_eq!(d15_snooze(on("2026-09-29"), 2), Some(on("2026-10-02")));
}

#[test]
fn d16_carries_an_overrun_into_the_next_month() {
    let c = d16_close("food", 120_000, 100_000);
    assert_eq!(c.overrun, 20_000);
    assert_eq!(c.next_limit, 80_000);
}

#[test]
fn staying_under_the_limit_carries_nothing_forward() {
    // Underspending is not a credit. The limit resets, it does not grow.
    let c = d16_close("food", 80_000, 100_000);
    assert_eq!(c.overrun, 0);
    assert_eq!(c.next_limit, 100_000);
}

#[test]
fn an_overrun_larger_than_the_limit_floors_the_next_limit_at_zero() {
    // A negative allowance would poison every close after it.
    let c = d16_close("food", 300_000, 100_000);
    assert_eq!(c.overrun, 200_000);
    assert_eq!(c.next_limit, 0);
}
