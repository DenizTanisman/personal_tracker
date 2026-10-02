//! `core/money` — the equations of §4, in Rust so that the phone and the Mac
//! companion compute the same figure from the same ledger.
//!
//! Two rules hold everywhere in this module:
//!
//! * Amounts are `i64` minor units. No float ever touches a balance.
//! * Nothing derived is stored. `cash`, `headroom` and every reserve figure are
//!   recomputed from the entries on each read, so they cannot drift.

pub mod cascade;
pub mod equations;
pub mod forecast;
pub mod raid;
pub mod sinking;
pub mod types;

pub use cascade::*;
pub use equations::*;
pub use forecast::*;
pub use raid::*;
pub use sinking::*;
pub use types::*;

use crate::error::{CoreError, CoreResult};

/// A journal's entries must sum to zero. Double entry is the only thing that
/// makes a bad edit visible, so this is checked before a journal is written and
/// again whenever the log is folded.
pub fn validate_journal(entries: &[LedgerEntry]) -> CoreResult<()> {
    if entries.is_empty() {
        return Err(CoreError::Inconsistent(
            "journal has no entries".to_string(),
        ));
    }
    let mut sum = 0i64;
    for e in entries {
        if e.amount_signed == 0 {
            return Err(CoreError::InvalidValue {
                field: format!("entry.{}.amount_signed", e.id),
                reason: "must not be zero".to_string(),
            });
        }
        sum += e.amount_signed;
    }
    if sum != 0 {
        return Err(CoreError::Inconsistent(format!(
            "journal `{}` entries sum to {sum}, not zero",
            entries[0].journal_id
        )));
    }
    Ok(())
}

/// Build the reversing counterpart of a journal. Corrections are new rows with
/// the opposite sign; `entries` has no update path anywhere in the app.
pub fn reversal_of(entries: &[LedgerEntry], new_journal_id: &str, date: &str) -> Vec<LedgerEntry> {
    entries
        .iter()
        .map(|e| LedgerEntry {
            id: format!("{}-rev-{}", new_journal_id, e.id),
            journal_id: new_journal_id.to_string(),
            date: date.to_string(),
            amount_signed: -e.amount_signed,
            account_kind: e.account_kind,
            status: e.status,
            category: e.category.clone(),
            reversed_by: None,
        })
        .collect()
}
