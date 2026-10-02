//! Sinking funds — D11, D12, D13 and the post-raid catch-up of §4.2.

use crate::error::{parse_date, CoreError, CoreResult};
use crate::money::types::*;
use chrono::{Datelike, NaiveDate};

/// The instalment plan produced by D11.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SinkingPlan {
    pub total: i64,
    /// `M = (payment_month − current_month) + 1`
    pub months: u32,
    /// `a = total ÷ M`, the instalment for every month but the last.
    pub instalment: i64,
    /// The last month absorbs the rounding remainder.
    pub last_instalment: i64,
    /// One figure per month, in order. Always sums to `total`.
    pub schedule: Vec<i64>,
}

/// Whole months between two dates, counting only year/month.
fn month_index(d: NaiveDate) -> i32 {
    d.year() * 12 + (d.month() as i32 - 1)
}

/// D11 — split `total` across `M = (payment_month − current_month) + 1` months.
pub fn d11_plan(total: i64, today: NaiveDate, due: NaiveDate) -> CoreResult<SinkingPlan> {
    if total <= 0 {
        return Err(CoreError::InvalidValue {
            field: "total".to_string(),
            reason: "must be positive".to_string(),
        });
    }
    let diff = month_index(due) - month_index(today);
    if diff < 0 {
        return Err(CoreError::InvalidValue {
            field: "due_date".to_string(),
            reason: "falls before the current month".to_string(),
        });
    }
    let months = (diff + 1) as u32;
    let a = total / months as i64;
    let last = total - a * (months as i64 - 1);
    let mut schedule = vec![a; months as usize - 1];
    schedule.push(last);
    Ok(SinkingPlan {
        total,
        months,
        instalment: a,
        last_instalment: last,
        schedule,
    })
}

/// D12 — `accrued(k) = min(k · a, total)`.
///
/// At `k = M` the answer is `total`, not `M · a`: D11 hands the rounding
/// remainder to the last month, so a fund that ran its full term is fully
/// funded on its due date. Reading D12 literally at the final month would
/// leave the fund a few kuruş short of the bill it exists to pay.
pub fn d12_accrued(plan: &SinkingPlan, k: u32) -> i64 {
    if k >= plan.months {
        return plan.total;
    }
    (k as i64 * plan.instalment).min(plan.total)
}

/// D13 — cancelling a fund refunds what it accrued and **leaves cash alone**.
///
/// The money never left the account; it was only fenced off. Moving cash here
/// would invent income.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CancelResult {
    pub fund_id: String,
    pub refund: i64,
    pub cash_delta: i64,
    pub reserves_held_delta: i64,
}

pub fn d13_cancel(fund: &SinkingFund) -> CoreResult<CancelResult> {
    if fund.status != SinkingStatus::Open {
        return Err(CoreError::InvalidValue {
            field: "fund.status".to_string(),
            reason: "only an open fund can be cancelled".to_string(),
        });
    }
    Ok(CancelResult {
        fund_id: fund.id.clone(),
        refund: fund.accrued,
        cash_delta: 0,
        reserves_held_delta: -fund.accrued,
    })
}

/// What a raid costs the fund it was taken from, expressed as the rise in the
/// monthly instalment across the months that remain.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CatchUp {
    pub fund_id: String,
    pub months_remaining: u32,
    pub old_instalment: i64,
    pub new_instalment: i64,
    /// The `+X catch-up` label. Zero when the raid changed nothing.
    pub delta: i64,
    /// True when no months remain to spread the shortfall over — such a fund is
    /// never raidable in the first place (§4.2), so this is a guard, not a path.
    pub unspreadable: bool,
}

/// Recompute D11 over the months that remain after `taken` was raided.
pub fn catch_up_after_raid(fund: &SinkingFund, taken: i64) -> CoreResult<CatchUp> {
    if fund.months_paid > fund.months {
        return Err(CoreError::Inconsistent(format!(
            "fund `{}` records more months paid than it has",
            fund.id
        )));
    }
    let remaining = fund.months - fund.months_paid;
    let old_instalment = fund.total / fund.months.max(1) as i64;
    if remaining == 0 {
        return Ok(CatchUp {
            fund_id: fund.id.clone(),
            months_remaining: 0,
            old_instalment,
            new_instalment: 0,
            delta: 0,
            unspreadable: true,
        });
    }
    let still_needed = fund.total - (fund.accrued - taken);
    let new_instalment = still_needed / remaining as i64;
    Ok(CatchUp {
        fund_id: fund.id.clone(),
        months_remaining: remaining,
        old_instalment,
        new_instalment,
        delta: new_instalment - old_instalment,
        unspreadable: false,
    })
}

/// Months left on a fund, used by both the raid lock rules and the catch-up.
pub fn months_remaining(fund: &SinkingFund) -> u32 {
    fund.months.saturating_sub(fund.months_paid)
}

/// True when the fund's due date falls inside the horizon — such a fund has
/// already moved from `R_held` into `C`, so raiding it would count it twice.
pub fn due_within(fund: &SinkingFund, horizon_end: NaiveDate) -> CoreResult<bool> {
    Ok(parse_date(&fund.due_date)? <= horizon_end)
}
