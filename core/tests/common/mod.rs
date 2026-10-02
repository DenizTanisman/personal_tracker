//! Fixtures shared by the equation tests. Amounts are minor units (kuruş), so
//! `4000.00 TL` is `400_000`.

#![allow(dead_code)]

use ptcore::money::*;

pub fn entry(
    id: &str,
    journal: &str,
    date: &str,
    amount: i64,
    status: JournalStatus,
) -> LedgerEntry {
    LedgerEntry {
        id: id.to_string(),
        journal_id: journal.to_string(),
        date: date.to_string(),
        amount_signed: amount,
        account_kind: AccountKind::Asset,
        status,
        category: "test".to_string(),
        reversed_by: None,
    }
}

/// The contra leg that balances a journal without touching cash. D1 must not
/// count it, which is the whole reason `account_kind` exists.
pub fn contra(
    id: &str,
    journal: &str,
    date: &str,
    amount: i64,
    status: JournalStatus,
) -> LedgerEntry {
    LedgerEntry {
        account_kind: if amount > 0 {
            AccountKind::Expense
        } else {
            AccountKind::Revenue
        },
        ..entry(id, journal, date, amount, status)
    }
}

pub fn outflow(id: &str, due: &str, amount: i64, status: JournalStatus) -> ScheduledOutflow {
    ScheduledOutflow {
        journal_id: id.to_string(),
        due_date: due.to_string(),
        amount,
        status,
        category: "fixed".to_string(),
        flexible: false,
        snooze_count: 0,
        provision_from: None,
    }
}

pub fn flexible_outflow(id: &str, due: &str, amount: i64) -> ScheduledOutflow {
    ScheduledOutflow {
        flexible: true,
        ..outflow(id, due, amount, JournalStatus::Scheduled)
    }
}

pub fn income(id: &str, due: &str, amount: i64) -> ScheduledIncome {
    ScheduledIncome {
        journal_id: id.to_string(),
        due_date: due.to_string(),
        amount,
        status: JournalStatus::Scheduled,
        closes_horizon: true,
    }
}

pub fn bucket(id: &str, kind: BucketKind, pct: Option<u32>, held: i64) -> ReserveBucket {
    ReserveBucket {
        id: id.to_string(),
        name: id.to_uppercase(),
        kind,
        pct,
        held,
    }
}

pub fn fund(
    id: &str,
    bucket_id: &str,
    total: i64,
    months: u32,
    paid: u32,
    accrued: i64,
    due: &str,
) -> SinkingFund {
    SinkingFund {
        id: id.to_string(),
        bucket_id: bucket_id.to_string(),
        name: id.to_uppercase(),
        total,
        months,
        months_paid: paid,
        accrued,
        due_date: due.to_string(),
        status: SinkingStatus::Open,
    }
}

pub fn debt(id: &str, bucket_id: &str, amount: i64) -> InternalDebt {
    InternalDebt {
        id: id.to_string(),
        raid_id: format!("raid-{id}"),
        bucket_id: bucket_id.to_string(),
        amount,
        opened_at: "2026-09-01".to_string(),
        repaid_at: None,
    }
}

pub fn empty_snapshot(today: &str) -> MoneySnapshot {
    MoneySnapshot {
        today: today.to_string(),
        entries: vec![],
        scheduled_outflows: vec![],
        scheduled_incomes: vec![],
        buckets: vec![],
        sinking_funds: vec![],
        debts: vec![],
        survival_floor_daily: 15_000,
    }
}
