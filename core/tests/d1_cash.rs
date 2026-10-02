//! D1 — `cash(T) = Σ entry.amount_signed WHERE date ≤ T AND status = posted`

mod common;
use common::*;
use ptcore::error::*;
use ptcore::money::*;

fn on(d: &str) -> chrono::NaiveDate {
    chrono::NaiveDate::parse_from_str(d, "%Y-%m-%d").unwrap()
}

/// The defect this restriction exists to prevent.
///
/// A balanced journal sums to zero by construction, so "sum every entry" makes
/// `cash` identically 0,00 for any ledger, however much money it holds. An
/// empty database hides it — 0 == 0 — and only real data shows it, which is
/// exactly how it survived to a device.
#[test]
fn a_balanced_journal_moves_cash_by_its_asset_leg() {
    let income = vec![
        entry("e1", "j1", "2026-09-01", 200_000, JournalStatus::Posted),
        contra("e2", "j1", "2026-09-01", -200_000, JournalStatus::Posted),
    ];
    assert_eq!(income.iter().map(|e| e.amount_signed).sum::<i64>(), 0);
    assert_eq!(d1_cash(&income, on("2026-09-10")).unwrap(), 200_000);
}

#[test]
fn a_ledger_of_several_balanced_journals_nets_correctly() {
    // Three incomes and two outflows of 2 000,00 each: cash must be 2 000,00.
    let mut entries = Vec::new();
    for (index, sign) in [1i64, -1, -1, 1, 1].iter().enumerate() {
        let amount = sign * 200_000;
        entries.push(entry(
            &format!("c{index}"),
            &format!("j{index}"),
            "2026-09-07",
            amount,
            JournalStatus::Posted,
        ));
        entries.push(contra(
            &format!("x{index}"),
            &format!("j{index}"),
            "2026-09-07",
            -amount,
            JournalStatus::Posted,
        ));
    }
    assert_eq!(entries.iter().map(|e| e.amount_signed).sum::<i64>(), 0);
    assert_eq!(d1_cash(&entries, on("2026-09-10")).unwrap(), 200_000);
}

#[test]
fn expense_and_revenue_legs_never_count_as_cash() {
    let only_contra = vec![
        contra("e1", "j1", "2026-09-01", 500_000, JournalStatus::Posted),
        contra("e2", "j2", "2026-09-01", -500_000, JournalStatus::Posted),
    ];
    assert_eq!(d1_cash(&only_contra, on("2026-09-10")).unwrap(), 0);
}

#[test]
fn sums_only_posted_entries_on_or_before_the_date() {
    let entries = vec![
        entry("e1", "j1", "2026-09-01", 500_000, JournalStatus::Posted),
        entry("e2", "j2", "2026-09-05", -120_000, JournalStatus::Posted),
        // Not posted yet — a scheduled journal is a template, not money.
        entry("e3", "j3", "2026-09-06", -80_000, JournalStatus::Scheduled),
        // After the cut-off.
        entry("e4", "j4", "2026-09-20", -50_000, JournalStatus::Posted),
    ];
    assert_eq!(d1_cash(&entries, on("2026-09-10")).unwrap(), 380_000);
}

#[test]
fn an_uncovered_posting_still_moves_cash() {
    // Uncovered means "no reserve could pay for it", not "it did not happen".
    let entries = vec![entry(
        "e1",
        "j1",
        "2026-09-01",
        -100_000,
        JournalStatus::Uncovered,
    )];
    assert_eq!(d1_cash(&entries, on("2026-09-02")).unwrap(), -100_000);
}

#[test]
fn a_reversal_cancels_the_original_without_touching_it() {
    let original = vec![entry(
        "e1",
        "j1",
        "2026-09-01",
        -100_000,
        JournalStatus::Posted,
    )];
    let reversal = reversal_of(&original, "j2", "2026-09-03");
    let mut all = original.clone();
    all.extend(reversal);
    assert_eq!(d1_cash(&all, on("2026-09-10")).unwrap(), 0);
    // The original row is untouched.
    assert_eq!(all[0].amount_signed, -100_000);
}

#[test]
fn a_skipped_journal_never_reaches_cash() {
    let entries = vec![entry(
        "e1",
        "j1",
        "2026-09-01",
        -100_000,
        JournalStatus::Skipped,
    )];
    assert_eq!(d1_cash(&entries, on("2026-09-10")).unwrap(), 0);
}

#[test]
fn a_malformed_date_is_reported_not_ignored() {
    let entries = vec![entry("e1", "j1", "01-09-2026", 100, JournalStatus::Posted)];
    assert!(matches!(
        d1_cash(&entries, on("2026-09-10")),
        Err(CoreError::InvalidDate(_))
    ));
}
