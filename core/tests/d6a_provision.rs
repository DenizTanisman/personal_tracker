//! D6a — a one-off payment months away enters `C` a month's share at a time.

mod common;
use chrono::NaiveDate;
use common::*;
use ptcore::money::*;

fn day(s: &str) -> NaiveDate {
    NaiveDate::parse_from_str(s, "%Y-%m-%d").unwrap()
}

#[test]
fn three_months_away_is_set_aside_in_thirds() {
    let (from, due) = (day("2026-09-21"), day("2026-12-20"));
    let at = |today: &str| d6_provision(900_000, from, due, day(today));

    // The first third the day it is entered.
    assert_eq!(at("2026-09-21"), Provision { counted: 300_000, shares: 1, of: 3 });
    assert_eq!(at("2026-10-20").counted, 300_000);
    // One more on the same day of each month after.
    assert_eq!(at("2026-10-21"), Provision { counted: 600_000, shares: 2, of: 3 });
    // All of it a month before it falls due.
    assert_eq!(at("2026-11-21"), Provision { counted: 900_000, shares: 3, of: 3 });
    assert_eq!(at("2026-12-19").counted, 900_000);
}

#[test]
fn the_last_share_takes_the_remainder() {
    let (from, due) = (day("2026-09-21"), day("2026-12-21"));
    let at = |today: &str| d6_provision(1_000_000, from, due, day(today)).counted;
    assert_eq!(at("2026-09-21"), 333_333);
    assert_eq!(at("2026-10-21"), 666_666);
    assert_eq!(at("2026-11-21"), 1_000_000);
}

#[test]
fn less_than_a_month_away_is_left_to_the_horizon() {
    // The next income pays it; taking it all out of this month's money would
    // shrink what has to last until then.
    let p = d6_provision(500_000, day("2026-09-21"), day("2026-10-15"), day("2026-09-21"));
    assert_eq!(p, Provision { counted: 0, shares: 0, of: 1 });
}

#[test]
fn nothing_is_set_aside_before_the_day_it_was_entered() {
    // A clock moved back past the entry: the payment did not exist yet.
    let p = d6_provision(900_000, day("2026-09-21"), day("2026-12-20"), day("2026-09-10"));
    assert_eq!(p.counted, 0);
}

#[test]
fn a_month_that_is_shorter_does_not_add_a_share() {
    // 31 January plus a month is the end of February, not 3 March.
    let (from, due) = (day("2026-01-31"), day("2026-04-30"));
    assert_eq!(d6_provision(300_000, from, due, day("2026-01-31")).of, 3);
    assert_eq!(d6_provision(300_000, from, due, day("2026-02-27")).shares, 1);
    assert_eq!(d6_provision(300_000, from, due, day("2026-02-28")).shares, 2);
}

#[test]
fn d6_counts_the_share_beyond_the_horizon_and_all_of_it_inside() {
    let h = d5_horizon(day("2026-09-21"), &[income("i1", "2026-10-01", 3_200_000)]).unwrap();
    let mut spread = outflow("j1", "2026-12-20", 900_000, JournalStatus::Scheduled);
    spread.provision_from = Some("2026-09-21".to_string());
    let plain = outflow("j2", "2026-12-20", 900_000, JournalStatus::Scheduled);
    let inside = outflow("j3", "2026-09-25", 1_200_000, JournalStatus::Scheduled);

    // A third of the spread payment, none of the plain one, all of the rent.
    assert_eq!(
        d6_commitments(&[spread.clone(), plain, inside], &h).unwrap(),
        300_000 + 1_200_000
    );

    // Once the horizon reaches it, it counts in full like anything else.
    let late = d5_horizon(day("2026-12-02"), &[income("i2", "2027-01-01", 3_200_000)]).unwrap();
    assert_eq!(d6_commitments(&[spread], &late).unwrap(), 900_000);
}
