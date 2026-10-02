//! Money value types crossing the FFI boundary.
//!
//! Every amount is an **i64 in minor units** (kuruş). Floating point is banned
//! in this module: a balance that drifts by a rounding error cannot be repaired,
//! and the ledger is append-only so it cannot be patched either.

/// Lifecycle of a journal. `Overdue` is never stored — it is computed at query
/// time from `due_date < today AND status <> posted` (§5.4).
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum JournalStatus {
    Scheduled,
    Due,
    Posted,
    Skipped,
    /// Posted but not covered by cash or reserves — borrowing outside the system.
    Uncovered,
}

impl JournalStatus {
    pub(crate) fn is_posted(self) -> bool {
        matches!(self, JournalStatus::Posted | JournalStatus::Uncovered)
    }
}

/// The account kinds of §3.2.
///
/// This is what tells D1 which entries are cash. Without it the equation reads
/// "sum every entry", which in a double-entry ledger is identically zero for
/// any balanced journal — so `cash` would be 0,00 no matter what the ledger
/// contained (DECISIONS D-017).
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum AccountKind {
    Asset,
    Liability,
    Receivable,
    Payable,
    Expense,
    Revenue,
}

impl AccountKind {
    /// True for the accounts whose balance *is* the money you have.
    pub(crate) fn is_cash(self) -> bool {
        matches!(self, AccountKind::Asset)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum BucketKind {
    Guarantee,
    Investment,
    Sinking,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum SinkingStatus {
    Open,
    Paid,
    Cancelled,
}

/// One posted or scheduled ledger entry, flattened for the equation layer.
#[derive(Debug, Clone, uniffi::Record)]
pub struct LedgerEntry {
    pub id: String,
    pub journal_id: String,
    /// ISO `YYYY-MM-DD`.
    pub date: String,
    /// Signed minor units. Never zero (DB `CHECK (amount_signed <> 0)`).
    pub amount_signed: i64,
    /// Which side of the ledger this entry sits on. Only `Asset` entries move
    /// cash; the contra entry on an expense or revenue account balances the
    /// journal without changing what is in the account.
    pub account_kind: AccountKind,
    pub status: JournalStatus,
    pub category: String,
    /// Set when this entry reverses another. Reversed entries still count —
    /// the reversing entry cancels them arithmetically, never by deletion.
    pub reversed_by: Option<String>,
}

/// A commitment that has not been posted yet: rent, a subscription, an
/// instalment. Feeds D6.
#[derive(Debug, Clone, uniffi::Record)]
pub struct ScheduledOutflow {
    pub journal_id: String,
    pub due_date: String,
    /// Positive magnitude in minor units.
    pub amount: i64,
    pub status: JournalStatus,
    pub category: String,
    /// Flexible commitments rank first in a sacrifice proposal (P7).
    pub flexible: bool,
    pub snooze_count: u32,
    /// The day a one-off payment started being set aside, month by month
    /// (D6a). `None` for everything the horizon alone decides: a recurring
    /// item is paid out of the income of its own month, not saved towards.
    #[uniffi(default = None)]
    pub provision_from: Option<String>,
}

/// D6a — how much of a payment beyond the horizon is already set aside.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Provision {
    /// Minor units counted in `C` today.
    pub counted: i64,
    /// Monthly shares set aside so far, of [of].
    pub shares: u32,
    /// Months between the day it was entered and the day it falls due.
    pub of: u32,
}

/// A scheduled inflow. The nearest one closes the horizon `H` (D5).
#[derive(Debug, Clone, uniffi::Record)]
pub struct ScheduledIncome {
    pub journal_id: String,
    pub due_date: String,
    pub amount: i64,
    pub status: JournalStatus,
    /// Whether it ends the horizon (D5). A salary does; a friend's promise to
    /// pay back a loan does not (D-088) — the month is not planned around it,
    /// and a 200 ₺ repayment on Thursday must not turn a 30-day horizon into
    /// a 3-day one and multiply the daily limit by ten.
    #[uniffi(default = true)]
    pub closes_horizon: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ReserveBucket {
    pub id: String,
    pub name: String,
    pub kind: BucketKind,
    /// Income-cascade percentage, whole numbers only. `None` for sinking buckets.
    pub pct: Option<u32>,
    /// Amount currently reserved, minor units.
    ///
    /// Invariant: a bucket of kind `Sinking` always holds 0 — it is a container,
    /// and the money lives in each fund's `accrued`. `validate_buckets` proves it.
    pub held: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SinkingFund {
    pub id: String,
    pub bucket_id: String,
    pub name: String,
    pub total: i64,
    pub months: u32,
    pub months_paid: u32,
    pub accrued: i64,
    pub due_date: String,
    pub status: SinkingStatus,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct InternalDebt {
    pub id: String,
    pub raid_id: String,
    pub bucket_id: String,
    pub amount: i64,
    pub opened_at: String,
    pub repaid_at: Option<String>,
}

/// Everything the equation layer needs. Assembled by the repository and passed
/// whole so that every figure on a screen comes from one consistent read.
#[derive(Debug, Clone, uniffi::Record)]
pub struct MoneySnapshot {
    pub today: String,
    pub entries: Vec<LedgerEntry>,
    pub scheduled_outflows: Vec<ScheduledOutflow>,
    pub scheduled_incomes: Vec<ScheduledIncome>,
    pub buckets: Vec<ReserveBucket>,
    pub sinking_funds: Vec<SinkingFund>,
    pub debts: Vec<InternalDebt>,
    /// From `config.json`. Minor units per day.
    pub survival_floor_daily: i64,
}

/// The derived figures. Nothing here is ever stored (§1: a stored balance
/// drifts and cannot be repaired).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct MoneyState {
    /// D1
    pub cash: i64,
    /// D2
    pub reserves_held: i64,
    /// D3
    pub reserve_target: i64,
    /// D4
    pub debt: i64,
    /// D5 — inclusive horizon
    pub horizon_start: String,
    pub horizon_end: String,
    pub horizon_days: u32,
    /// True when no scheduled income closed the horizon and it ran to month end.
    pub horizon_open_ended: bool,
    /// D6
    pub commitments: i64,
    /// D7
    pub headroom: i64,
    /// D10
    pub daily_cap: i64,
}
