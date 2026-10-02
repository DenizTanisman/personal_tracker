//! The zero-sum journal rule, and the reversal that replaces an UPDATE.

mod common;
use common::*;
use ptcore::money::*;

#[test]
fn a_balanced_journal_is_accepted() {
    let j = vec![
        entry("e1", "j1", "2026-09-10", -50_000, JournalStatus::Posted),
        entry("e2", "j1", "2026-09-10", 50_000, JournalStatus::Posted),
    ];
    assert!(validate_journal(&j).is_ok());
}

#[test]
fn an_unbalanced_journal_is_rejected() {
    let j = vec![
        entry("e1", "j1", "2026-09-10", -50_000, JournalStatus::Posted),
        entry("e2", "j1", "2026-09-10", 40_000, JournalStatus::Posted),
    ];
    let err = validate_journal(&j).unwrap_err();
    assert!(err.to_string().contains("sum to"));
}

#[test]
fn a_zero_amount_entry_is_rejected() {
    let j = vec![entry("e1", "j1", "2026-09-10", 0, JournalStatus::Posted)];
    assert!(validate_journal(&j).is_err());
}

#[test]
fn an_empty_journal_is_rejected() {
    assert!(validate_journal(&[]).is_err());
}

#[test]
fn a_reversal_balances_and_leaves_the_original_intact() {
    let original = vec![
        entry("e1", "j1", "2026-09-10", -50_000, JournalStatus::Posted),
        entry("e2", "j1", "2026-09-10", 50_000, JournalStatus::Posted),
    ];
    let rev = reversal_of(&original, "j2", "2026-09-12");
    assert!(validate_journal(&rev).is_ok());
    assert_eq!(rev[0].amount_signed, 50_000);
    assert_eq!(rev[1].amount_signed, -50_000);
    assert!(rev
        .iter()
        .all(|e| e.journal_id == "j2" && e.date == "2026-09-12"));
    assert_eq!(original[0].amount_signed, -50_000);
}
