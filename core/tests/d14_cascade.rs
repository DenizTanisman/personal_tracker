//! D14 and §4.1 — the income cascade, and the trap it is built to avoid.

use ptcore::money::*;

fn rules() -> Vec<CascadeRule> {
    vec![
        CascadeRule {
            bucket_id: "gua".into(),
            name: "Garanti".into(),
            pct: 10,
        },
        CascadeRule {
            bucket_id: "inv".into(),
            name: "Yatırım".into(),
            pct: 15,
        },
    ]
}

/// The assertion written out in §4.1 of the build plan.
#[test]
fn income_4000_debt_400_rules_10_and_15() {
    let r = d14_cascade(400_000, 40_000, &rules(), 400_000, 0).unwrap();
    assert_eq!(r.net, 360_000);
    assert_eq!(r.debt_repaid, 40_000);
    assert_eq!(r.allocations[0].amount, 36_000);
    assert_eq!(r.allocations[1].amount, 54_000);
    assert_eq!(r.free, 270_000);
    assert_eq!(
        r.debt_repaid + r.allocations[0].amount + r.allocations[1].amount + r.free,
        400_000
    );
}

/// The trap: a percentage taken from what the previous rule left behind.
#[test]
fn percentages_multiply_net_not_the_running_remainder() {
    let r = d14_cascade(400_000, 40_000, &rules(), 400_000, 0).unwrap();
    // Cascading off the remainder would give 15% of (360_000 − 36_000) = 48_600.
    assert_ne!(r.allocations[1].amount, 48_600);
    assert_eq!(r.allocations[1].amount, 54_000);
}

#[test]
fn debt_repayment_is_never_taxed_by_a_rule() {
    // Rules multiply net, and net excludes what went to debt, so the 40_000
    // repaid is allocated exactly once.
    let r = d14_cascade(400_000, 40_000, &rules(), 400_000, 0).unwrap();
    assert_eq!(r.allocated_total, 90_000);
    assert_eq!(r.allocated_total, (400_000 - 40_000) / 100 * 25);
}

/// M16's reserve panel line: `Investment 540 (−60 due to debt)`.
#[test]
fn the_panel_can_show_what_the_debt_cost_each_bucket() {
    let r = d14_cascade(400_000, 40_000, &rules(), 400_000, 0).unwrap();
    let inv = &r.allocations[1];
    assert_eq!(inv.amount, 54_000);
    assert_eq!(inv.amount_without_debt, 60_000);
    assert_eq!(inv.foregone, 6_000);
}

#[test]
fn an_income_smaller_than_the_debt_leaves_nothing_to_allocate() {
    let r = d14_cascade(30_000, 40_000, &rules(), 400_000, 0).unwrap();
    assert_eq!(r.debt_repaid, 30_000);
    assert_eq!(r.debt_after, 10_000);
    assert_eq!(r.net, 0);
    assert_eq!(r.free, 0);
    assert!(r.allocations.iter().all(|a| a.amount == 0));
}

#[test]
fn free_absorbs_every_rounding_remainder() {
    // 33% of 100_001 floors to 33_000, and the identity must still hold exactly.
    let odd = vec![CascadeRule {
        bucket_id: "a".into(),
        name: "A".into(),
        pct: 33,
    }];
    let r = d14_cascade(100_001, 0, &odd, 100_000, 0).unwrap();
    assert_eq!(r.debt_repaid + r.allocated_total + r.free, 100_001);
}

#[test]
fn rules_above_one_hundred_percent_are_rejected() {
    let bad = vec![
        CascadeRule {
            bucket_id: "a".into(),
            name: "A".into(),
            pct: 60,
        },
        CascadeRule {
            bucket_id: "b".into(),
            name: "B".into(),
            pct: 50,
        },
    ];
    assert!(d14_cascade(400_000, 0, &bad, 400_000, 0).is_err());
}

/// §4.3 — past the ceiling, contributions stop and everything goes to the debt.
#[test]
fn a_debt_above_a_months_contributions_suspends_the_reserves() {
    // Monthly contribution at a 400_000 baseline is 25% = 100_000.
    let r = d14_cascade(400_000, 150_000, &rules(), 400_000, 0).unwrap();
    assert!(r.reserves_suspended);
    assert!(r
        .allocations
        .iter()
        .all(|a| a.amount == 0 && a.suppressed_by_debt));
    assert_eq!(r.free, r.net);
    assert_eq!(r.debt_repaid, 150_000);
}

#[test]
fn a_debt_below_the_ceiling_leaves_contributions_running() {
    let r = d14_cascade(400_000, 40_000, &rules(), 400_000, 0).unwrap();
    assert!(!r.reserves_suspended);
}

#[test]
fn sinking_instalments_raise_the_ceiling() {
    // With 100_000 of instalments the ceiling is 200_000, so a 150_000 debt no
    // longer suspends anything.
    let r = d14_cascade(400_000, 150_000, &rules(), 400_000, 100_000).unwrap();
    assert!(!r.reserves_suspended);
    assert_eq!(r.monthly_reserve_contribution, 200_000);
}

#[test]
fn the_ceiling_can_be_asked_about_on_its_own() {
    let c = debt_ceiling(150_000, &rules(), 400_000, 0);
    assert!(c.suspended);
    assert_eq!(c.monthly_reserve_contribution, 100_000);
}
