//! §4.2 raid ordering and its two locks, §4.4 the survival floor, P7 sacrifice.

mod common;
use common::*;
use ptcore::money::*;

fn on(d: &str) -> chrono::NaiveDate {
    chrono::NaiveDate::parse_from_str(d, "%Y-%m-%d").unwrap()
}

fn snapshot() -> MoneySnapshot {
    let mut s = empty_snapshot("2026-09-10");
    s.buckets = vec![
        bucket("gua", BucketKind::Guarantee, Some(10), 300_000),
        bucket("inv", BucketKind::Investment, Some(15), 200_000),
        bucket("snk", BucketKind::Sinking, None, 0),
    ];
    s.sinking_funds = vec![
        fund("near", "snk", 600_000, 6, 3, 300_000, "2027-01-15"),
        fund("far", "snk", 400_000, 8, 4, 200_000, "2027-06-15"),
    ];
    s
}

#[test]
fn investment_is_taken_first() {
    let p = plan_raid(&snapshot(), 150_000, on("2026-09-30")).unwrap();
    assert_eq!(p.steps.len(), 1);
    assert_eq!(p.steps[0].source, RaidSource::Investment);
    assert_eq!(p.steps[0].amount, 150_000);
    assert_eq!(p.uncovered, 0);
}

#[test]
fn sinking_funds_follow_investment_furthest_due_date_first() {
    let p = plan_raid(&snapshot(), 350_000, on("2026-09-30")).unwrap();
    assert_eq!(p.steps[0].source, RaidSource::Investment);
    assert_eq!(p.steps[0].amount, 200_000);
    assert_eq!(p.steps[1].source, RaidSource::Sinking);
    // `far` is due in June, `near` in January: the further one goes first.
    assert_eq!(p.steps[1].fund_id.as_deref(), Some("far"));
    assert_eq!(p.steps[1].amount, 150_000);
}

#[test]
fn guarantee_is_last_and_always_asks_twice() {
    let p = plan_raid(&snapshot(), 800_000, on("2026-09-30")).unwrap();
    let last = p.steps.last().unwrap();
    assert_eq!(last.source, RaidSource::Guarantee);
    assert!(last.requires_second_confirmation);
    assert!(p.requires_guarantee_confirmation);
}

#[test]
fn a_fund_due_inside_the_horizon_can_never_be_raided() {
    // It has already moved from R_held into C. Taking it again would count the
    // same money twice and inflate headroom on the day the bill lands.
    let mut s = snapshot();
    s.sinking_funds[0].due_date = "2026-09-20".to_string();
    let p = plan_raid(&s, 900_000, on("2026-09-30")).unwrap();
    assert!(p
        .steps
        .iter()
        .all(|st| st.fund_id.as_deref() != Some("near")));
    let locked = p.locked.iter().find(|l| l.fund_id == "near").unwrap();
    assert_eq!(locked.reason, LockReason::DueInsideHorizon);
}

#[test]
fn a_fund_with_no_months_left_can_never_be_raided() {
    // There is nowhere to spread the shortfall over.
    let mut s = snapshot();
    s.sinking_funds[1].months_paid = s.sinking_funds[1].months;
    let p = plan_raid(&s, 900_000, on("2026-09-30")).unwrap();
    assert!(p
        .steps
        .iter()
        .all(|st| st.fund_id.as_deref() != Some("far")));
    let locked = p.locked.iter().find(|l| l.fund_id == "far").unwrap();
    assert_eq!(locked.reason, LockReason::NoMonthsRemaining);
}

#[test]
fn a_deficit_beyond_the_reserves_is_flagged_and_left_uncovered() {
    let p = plan_raid(&snapshot(), 2_000_000, on("2026-09-30")).unwrap();
    assert!(p.exceeds_reserves);
    assert_eq!(p.covered, 1_000_000);
    assert_eq!(p.uncovered, 1_000_000);
}

#[test]
fn a_raided_fund_reports_its_catch_up() {
    let p = plan_raid(&snapshot(), 350_000, on("2026-09-30")).unwrap();
    let step = p
        .steps
        .iter()
        .find(|s| s.fund_id.as_deref() == Some("far"))
        .unwrap();
    let cu = step.catch_up.as_ref().unwrap();
    // 400_000 over 8 months is 50_000 a month. After 150_000 is taken from the
    // 200_000 accrued, 350_000 must be found across the 4 remaining months.
    assert_eq!(cu.old_instalment, 50_000);
    assert_eq!(cu.months_remaining, 4);
    assert_eq!(cu.new_instalment, 87_500);
    assert_eq!(cu.delta, 37_500);
}

#[test]
fn the_plan_is_the_same_whatever_order_the_funds_arrive_in() {
    let mut reversed = snapshot();
    reversed.sinking_funds.reverse();
    reversed.buckets.reverse();
    let a = plan_raid(&snapshot(), 700_000, on("2026-09-30")).unwrap();
    let b = plan_raid(&reversed, 700_000, on("2026-09-30")).unwrap();
    assert_eq!(a.steps, b.steps);
}

#[test]
fn nothing_is_planned_for_a_zero_deficit() {
    let p = plan_raid(&snapshot(), 0, on("2026-09-30")).unwrap();
    assert!(p.steps.is_empty());
    assert_eq!(p.uncovered, 0);
}

#[test]
fn the_survival_floor_is_reported_but_never_acted_on() {
    let c = survival_check(10_000, 15_000, 20);
    assert!(c.below_floor);
    assert_eq!(c.shortfall, 100_000);
    // A second raid is offered, never performed: hiding the cost of a raid is
    // how a deficit grows unseen.
    assert!(!c.auto_raid);
}

#[test]
fn a_cap_above_the_floor_reports_no_shortfall() {
    let c = survival_check(20_000, 15_000, 20);
    assert!(!c.below_floor);
    assert_eq!(c.shortfall, 0);
}

#[test]
fn the_sacrifice_list_offers_only_flexible_commitments_furthest_first() {
    let outflows = vec![
        outflow("rent", "2026-09-15", 500_000, JournalStatus::Scheduled),
        flexible_outflow("gym", "2026-09-14", 30_000),
        flexible_outflow("stream", "2026-09-28", 8_000),
        outflow("bill", "2026-09-25", 40_000, JournalStatus::Scheduled),
    ];
    let list = sacrifice_proposal(&outflows, on("2026-09-10"), on("2026-09-30"), 35_000).unwrap();
    // Rent and the bill are not on the table, so they are not on the list.
    assert_eq!(list.len(), 2);
    assert_eq!(list[0].journal_id, "stream"); // furthest out
    assert_eq!(list[1].journal_id, "gym");
    assert!(list[1].covers_deficit);
    assert_eq!(list[1].cumulative, 38_000);
    assert!(list.iter().filter(|c| c.covers_deficit).count() == 1);
}

#[test]
fn a_deficit_no_flexible_commitment_can_cover_produces_a_short_list() {
    let outflows = vec![
        outflow("rent", "2026-09-15", 500_000, JournalStatus::Scheduled),
        flexible_outflow("gym", "2026-09-14", 30_000),
    ];
    let list = sacrifice_proposal(&outflows, on("2026-09-10"), on("2026-09-30"), 200_000).unwrap();
    assert_eq!(list.len(), 1);
    // Nothing covers it: the honest answer is a raid or not spending, not a
    // suggestion that the rent could be skipped.
    assert!(list.iter().all(|c| !c.covers_deficit));
}

#[test]
fn the_sacrifice_list_skips_what_is_already_settled() {
    let outflows = vec![
        outflow("paid", "2026-09-15", 500_000, JournalStatus::Posted),
        outflow("skipped", "2026-09-16", 500_000, JournalStatus::Skipped),
        flexible_outflow("gym", "2026-09-14", 30_000),
    ];
    let list = sacrifice_proposal(&outflows, on("2026-09-10"), on("2026-09-30"), 10_000).unwrap();
    assert_eq!(list.len(), 1);
    assert_eq!(list[0].journal_id, "gym");
}
