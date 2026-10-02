//! Equations D1–D10, D15, D16 from §4 of the build plan.
//!
//! Every function here is pure and total. They take a snapshot and return
//! figures; nothing is written, nothing is cached. A screen that shows five
//! numbers computes them from one snapshot so the five always agree.

use crate::error::{fmt_date, parse_date, CoreError, CoreResult};
use crate::money::types::*;
use chrono::{Datelike, Days, Months, NaiveDate};

/// D1 — `cash(T) = Σ entry.amount_signed WHERE date ≤ T AND status = posted`
///
/// Restricted to entries on **asset** accounts. Read without that restriction
/// the equation sums both legs of every journal, and a balanced journal sums to
/// zero by construction — so `cash` would be 0,00 for any ledger, however much
/// money it recorded. See DECISIONS D-017.
///
/// Reversing entries are ordinary entries with the opposite sign, so a
/// corrected transaction nets to zero without any row being touched.
pub fn d1_cash(entries: &[LedgerEntry], as_of: NaiveDate) -> CoreResult<i64> {
    let mut sum: i64 = 0;
    for e in entries {
        if !e.account_kind.is_cash() {
            continue;
        }
        let d = parse_date(&e.date)?;
        if d <= as_of && e.status.is_posted() {
            sum = sum
                .checked_add(e.amount_signed)
                .ok_or_else(|| CoreError::Inconsistent("cash total overflows i64".to_string()))?;
        }
    }
    Ok(sum)
}

/// D2 — `R_held = Σ bucket.held + Σ sinking.accrued`
///
/// Only `Open` funds contribute: a paid fund has already left as cash and a
/// cancelled one refunded its accrual.
pub fn d2_reserves_held(buckets: &[ReserveBucket], funds: &[SinkingFund]) -> i64 {
    let bucket_sum: i64 = buckets.iter().map(|b| b.held).sum();
    let fund_sum: i64 = funds
        .iter()
        .filter(|f| f.status == SinkingStatus::Open)
        .map(|f| f.accrued)
        .sum();
    bucket_sum + fund_sum
}

/// D4 — `debt = Σ open internal debt`.
///
/// The plan states D3 and D4 as `R_target = R_held + debt` and
/// `debt = max(0, R_target − R_held)`, which are the same identity read in
/// two directions. The operative quantity is the open internal debt: money a
/// raid took out of a bucket and owes back. `d3_reserve_target` then derives
/// the target, and `d4_identity` proves the pair agrees.
pub fn d4_debt(debts: &[InternalDebt]) -> i64 {
    debts
        .iter()
        .filter(|d| d.repaid_at.is_none())
        .map(|d| d.amount)
        .sum()
}

/// D3 — `R_target = R_held + debt`
pub fn d3_reserve_target(reserves_held: i64, debt: i64) -> i64 {
    reserves_held + debt
}

/// D4 read as written, for the invariant test.
pub fn d4_identity(reserve_target: i64, reserves_held: i64) -> i64 {
    (reserve_target - reserves_held).max(0)
}

/// The inclusive horizon `H` and its length `N` (D5).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Horizon {
    pub start: NaiveDate,
    pub end: NaiveDate,
    pub days: u32,
    /// True when no scheduled income closed the horizon and it ran to month end.
    pub open_ended: bool,
}

/// D5 — `H = [today, D_next_income]` inclusive; with no scheduled income the
/// horizon ends at month end. `N = |H|`.
///
/// An income already posted does not close a future horizon, so only
/// unposted incomes on or after `today` are considered.
pub fn d5_horizon(today: NaiveDate, incomes: &[ScheduledIncome]) -> CoreResult<Horizon> {
    let mut next: Option<NaiveDate> = None;
    for inc in incomes {
        if inc.status.is_posted() || inc.status == JournalStatus::Skipped || !inc.closes_horizon {
            continue;
        }
        let d = parse_date(&inc.due_date)?;
        if d >= today && next.map_or(true, |n| d < n) {
            next = Some(d);
        }
    }
    let (end, open_ended) = match next {
        Some(d) => (d, false),
        None => (last_day_of_month(today), true),
    };
    // A month-end horizon can only ever be >= today, and a scheduled income was
    // filtered to >= today, so `end` is never before `start`.
    let days = (end - today).num_days() as u32 + 1;
    Ok(Horizon {
        start: today,
        end,
        days,
        open_ended,
    })
}

pub(crate) fn last_day_of_month(d: NaiveDate) -> NaiveDate {
    let (y, m) = (d.year(), d.month());
    let first_next = if m == 12 {
        NaiveDate::from_ymd_opt(y + 1, 1, 1)
    } else {
        NaiveDate::from_ymd_opt(y, m + 1, 1)
    }
    .expect("month arithmetic on a valid date always yields a valid date");
    first_next - Days::new(1)
}

/// D6 — `C = Σ scheduled outflow WHERE due_date ∈ H AND status ≠ posted`,
/// plus, for a one-off payment beyond `H`, the share of it set aside so far
/// (D6a).
///
/// Skipped commitments are excluded: skipping is a decision, not a debt.
pub fn d6_commitments(outflows: &[ScheduledOutflow], h: &Horizon) -> CoreResult<i64> {
    let mut sum = 0i64;
    for o in outflows {
        if o.status.is_posted() || o.status == JournalStatus::Skipped {
            continue;
        }
        let d = parse_date(&o.due_date)?;
        // An overdue commitment (due before the horizon, still unpaid) is a real
        // claim on cash and stays in C. Dropping it would inflate headroom on
        // exactly the day the user can least afford it.
        if d <= h.end {
            sum += o.amount.abs();
        } else if let Some(from) = &o.provision_from {
            sum += d6_provision(o.amount.abs(), parse_date(from)?, d, h.start).counted;
        }
    }
    Ok(sum)
}

/// D6a — a payment months away is set aside a month at a time.
///
/// Entered on `from` and due on `due`, it is divided into as many shares as
/// there are months between the two, rounded up. The first share is set aside
/// the day it is entered, and one more on the same day of each month after,
/// so the whole amount is waiting a month before it falls due rather than
/// arriving in `C` all at once the day the horizon first reaches it — at
/// which point D6 counts it in full anyway.
///
/// A payment less than a month away is left to the horizon: the next income
/// covers it, and setting all of it aside today would take it out of the
/// money that has to last until then.
pub fn d6_provision(amount: i64, from: NaiveDate, due: NaiveDate, today: NaiveDate) -> Provision {
    let month = |k: u32| from.checked_add_months(Months::new(k)).unwrap_or(NaiveDate::MAX);

    // Shares: the months from `from` until `due`, rounded up.
    let mut of = 1u32;
    while month(of) < due && of < 1_200 {
        of += 1;
    }
    if of < 2 || today < from {
        return Provision { counted: 0, shares: 0, of };
    }

    // Whole months since `from`; the share for the month in progress is in.
    let mut elapsed = 0u32;
    while elapsed < of && month(elapsed + 1) <= today {
        elapsed += 1;
    }
    let shares = (elapsed + 1).min(of);
    // The last share takes the remainder, so the parts add up to the whole.
    let counted = if shares == of { amount } else { amount / of as i64 * shares as i64 };
    Provision { counted, shares, of }
}

/// D7 — `headroom = cash − C − R_held`. The main figure on every money screen.
pub fn d7_headroom(cash: i64, commitments: i64, reserves_held: i64) -> i64 {
    cash - commitments - reserves_held
}

/// D8 — `V(x) = headroom − x`; accept iff `V(x) ≥ 0`.
pub fn d8_viability(headroom: i64, x: i64) -> i64 {
    headroom - x
}

/// D9 — `deficit = −V(x)` when `V(x) < 0`, else zero.
pub fn d9_deficit(viability: i64) -> i64 {
    if viability < 0 {
        -viability
    } else {
        0
    }
}

/// D10 — `daily_cap = headroom ÷ N`.
///
/// Floor division, so the cap never rounds up into money that is not there.
pub fn d10_daily_cap(headroom: i64, horizon_days: u32) -> i64 {
    if horizon_days == 0 {
        return 0;
    }
    headroom.div_euclid(horizon_days as i64)
}

/// D15 — a journal may be snoozed three times; `new_due = original_due + n`.
///
/// Returns `None` on the fourth attempt, which is what removes the button
/// from the ledger row rather than a check at the call site.
pub fn d15_snooze(original_due: NaiveDate, snooze_count: u32) -> Option<NaiveDate> {
    let next = snooze_count + 1;
    if next > 3 {
        return None;
    }
    original_due.checked_add_days(Days::new(next as u64))
}

/// D16 — `overrun = max(0, spent − limit)`; next month's limit drops by it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CategoryClose {
    pub category: String,
    pub spent: i64,
    pub limit: i64,
    pub overrun: i64,
    pub next_limit: i64,
}

pub fn d16_close(category: &str, spent: i64, limit: i64) -> CategoryClose {
    let overrun = (spent - limit).max(0);
    CategoryClose {
        category: category.to_string(),
        spent,
        limit,
        overrun,
        // A limit is never pushed below zero: a category that overran by more
        // than its own limit would otherwise carry a negative allowance forward
        // for months and make the next close meaningless.
        next_limit: (limit - overrun).max(0),
    }
}

/// Assemble every derived figure from one snapshot.
pub fn compute_state(s: &MoneySnapshot) -> CoreResult<MoneyState> {
    let today = parse_date(&s.today)?;
    let cash = d1_cash(&s.entries, today)?;
    let reserves_held = d2_reserves_held(&s.buckets, &s.sinking_funds);
    let debt = d4_debt(&s.debts);
    let reserve_target = d3_reserve_target(reserves_held, debt);
    let h = d5_horizon(today, &s.scheduled_incomes)?;
    let commitments = d6_commitments(&s.scheduled_outflows, &h)?;
    let headroom = d7_headroom(cash, commitments, reserves_held);
    let daily_cap = d10_daily_cap(headroom, h.days);

    Ok(MoneyState {
        cash,
        reserves_held,
        reserve_target,
        debt,
        horizon_start: fmt_date(h.start),
        horizon_end: fmt_date(h.end),
        horizon_days: h.days,
        horizon_open_ended: h.open_ended,
        commitments,
        headroom,
        daily_cap,
    })
}

/// D8 + D9 as one answer for the live check while the user types (P6).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SpendCheck {
    pub amount: i64,
    /// D8
    pub viability: i64,
    pub accepted: bool,
    /// D9 — zero when accepted.
    pub deficit: i64,
    /// D10 recomputed as if the amount were posted, so the user sees the cost
    /// to the rest of the horizon, not just a yes/no.
    pub daily_cap_after: i64,
}

pub fn check_spend(state: &MoneyState, amount: i64) -> SpendCheck {
    let viability = d8_viability(state.headroom, amount);
    SpendCheck {
        amount,
        viability,
        accepted: viability >= 0,
        deficit: d9_deficit(viability),
        daily_cap_after: d10_daily_cap(viability, state.horizon_days),
    }
}

/// Proves the invariant that lets D2 sum buckets and funds without
/// double-counting: a `Sinking` bucket is a container and holds nothing itself.
pub fn validate_buckets(buckets: &[ReserveBucket]) -> CoreResult<()> {
    for b in buckets {
        if b.kind == BucketKind::Sinking && b.held != 0 {
            return Err(CoreError::Inconsistent(format!(
                "sinking bucket `{}` holds {} directly; sinking money belongs to its funds",
                b.id, b.held
            )));
        }
        if let Some(p) = b.pct {
            if p > 100 {
                return Err(CoreError::InvalidValue {
                    field: format!("bucket.{}.pct", b.id),
                    reason: "above 100".to_string(),
                });
            }
        }
    }
    Ok(())
}
