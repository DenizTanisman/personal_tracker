//! D2, D3, D4 — reserves held, the target, and the internal debt between them.

mod common;
use common::*;
use ptcore::money::*;

#[test]
fn d2_sums_buckets_and_open_funds() {
    let buckets = vec![
        bucket("gua", BucketKind::Guarantee, Some(10), 200_000),
        bucket("inv", BucketKind::Investment, Some(15), 300_000),
        // The container itself holds nothing; its money lives in the funds.
        bucket("snk", BucketKind::Sinking, None, 0),
    ];
    let funds = vec![
        fund("f1", "snk", 600_000, 6, 2, 200_000, "2027-03-01"),
        fund("f2", "snk", 300_000, 3, 1, 100_000, "2026-12-01"),
    ];
    assert_eq!(d2_reserves_held(&buckets, &funds), 800_000);
}

#[test]
fn d2_ignores_a_paid_or_cancelled_fund() {
    let buckets = vec![bucket("inv", BucketKind::Investment, Some(15), 100_000)];
    let mut paid = fund("f1", "snk", 600_000, 6, 6, 600_000, "2026-10-01");
    paid.status = SinkingStatus::Paid;
    let mut cancelled = fund("f2", "snk", 300_000, 3, 1, 100_000, "2026-12-01");
    cancelled.status = SinkingStatus::Cancelled;
    assert_eq!(d2_reserves_held(&buckets, &[paid, cancelled]), 100_000);
}

#[test]
fn a_sinking_bucket_holding_money_directly_is_rejected() {
    // Otherwise D2 would count the same lira twice: once in the bucket and once
    // in the fund's accrual.
    let buckets = vec![bucket("snk", BucketKind::Sinking, None, 50_000)];
    assert!(validate_buckets(&buckets).is_err());
}

#[test]
fn d4_is_the_sum_of_open_internal_debt() {
    let mut repaid = debt("d2", "inv", 90_000);
    repaid.repaid_at = Some("2026-09-20".to_string());
    let debts = vec![debt("d1", "inv", 40_000), repaid];
    assert_eq!(d4_debt(&debts), 40_000);
}

#[test]
fn d3_and_d4_are_the_same_identity_read_both_ways() {
    let held = 800_000;
    let debt_amount = d4_debt(&[debt("d1", "inv", 40_000)]);
    let target = d3_reserve_target(held, debt_amount);
    assert_eq!(target, 840_000);
    assert_eq!(d4_identity(target, held), debt_amount);
}

#[test]
fn d4_identity_never_goes_negative() {
    // A target below what is held means the reserves are ahead, not in debt.
    assert_eq!(d4_identity(500_000, 800_000), 0);
}
