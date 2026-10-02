//! D17 — the cash balance, day by day, from today forward (D-087).
//!
//! Headroom (D7) answers "what can I spend until the next income"; it is one
//! number for a whole horizon. It cannot say that the balance touches zero on
//! the 29th and recovers on the 2nd — the rent leaves before the salary
//! arrives — which is the question a person with a thin month actually has.
//! The forecast walks the days instead: each day's balance is yesterday's,
//! plus what is scheduled to arrive, minus what is scheduled to leave, minus
//! the pace of everyday spending.
//!
//! Like everything in this module it is pure and recomputed on each read.

use crate::error::{fmt_date, parse_date, CoreError, CoreResult};
use crate::money::equations::d1_cash;
use crate::money::types::*;
use chrono::{Days, NaiveDate};
use std::collections::BTreeMap;

/// One day of the forecast. Amounts are positive; `balance` is signed.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ForecastDay {
    pub date: String,
    /// Scheduled income that day.
    pub inflow: i64,
    /// Scheduled payments that day.
    pub outflow: i64,
    /// The everyday spending assumed for that day.
    pub spending: i64,
    /// Cash at the end of the day.
    pub balance: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Forecast {
    /// Cash today, before anything below (D1).
    pub start_cash: i64,
    /// Today first, then one row per day.
    pub days: Vec<ForecastDay>,
    pub lowest_balance: i64,
    pub lowest_date: String,
    pub floor: i64,
    /// The first day the balance ends below `floor`, if it does.
    pub first_below_floor: Option<String>,
}

/// D17 — `balance(d) = balance(d−1) + in(d) − out(d) − s`, `balance(today−1) = cash(today)`
///
/// * `in(d)`, `out(d)` — unposted, unskipped scheduled journals due on `d`.
///   Anything overdue is counted **today**: an unpaid bill from last week has
///   not stopped being owed, and a salary that has not been confirmed has
///   most likely arrived. Posted entries dated after today, which the clock
///   of a test device can produce, land on their own day.
/// * `s` — `daily_spend` from tomorrow on. Today's spending is already in
///   `cash`, or will be by tonight; counting it again would make every
///   forecast start one day too low.
///
/// Runs for `days` days after today, so the result has `days + 1` rows.
pub fn forecast(snapshot: &MoneySnapshot, days: u32, daily_spend: i64, floor: i64) -> CoreResult<Forecast> {
    if daily_spend < 0 {
        return Err(CoreError::InvalidValue {
            field: "daily_spend".to_string(),
            reason: "must not be negative".to_string(),
        });
    }
    let today = parse_date(&snapshot.today)?;
    let last = today
        .checked_add_days(Days::new(days as u64))
        .ok_or_else(|| CoreError::Inconsistent("forecast runs past the calendar".to_string()))?;
    let start_cash = d1_cash(&snapshot.entries, today)?;

    // (inflow, outflow) per day. Past days fold into today.
    let mut flows: BTreeMap<NaiveDate, (i64, i64)> = BTreeMap::new();
    let mut add = |date: NaiveDate, inflow: i64, outflow: i64| {
        let day = date.max(today);
        if day > last {
            return;
        }
        let slot = flows.entry(day).or_insert((0, 0));
        slot.0 += inflow;
        slot.1 += outflow;
    };

    for o in &snapshot.scheduled_outflows {
        if o.status.is_posted() || o.status == JournalStatus::Skipped {
            continue;
        }
        add(parse_date(&o.due_date)?, 0, o.amount.abs());
    }
    for i in &snapshot.scheduled_incomes {
        if i.status.is_posted() || i.status == JournalStatus::Skipped {
            continue;
        }
        add(parse_date(&i.due_date)?, i.amount.abs(), 0);
    }
    for e in &snapshot.entries {
        if !e.account_kind.is_cash() || !e.status.is_posted() {
            continue;
        }
        let d = parse_date(&e.date)?;
        if d > today {
            if e.amount_signed > 0 {
                add(d, e.amount_signed, 0);
            } else {
                add(d, 0, -e.amount_signed);
            }
        }
    }

    let mut rows = Vec::with_capacity(days as usize + 1);
    let mut balance = start_cash;
    let mut lowest = (i64::MAX, today);
    let mut first_below = None;
    let mut day = today;
    loop {
        let (inflow, outflow) = flows.get(&day).copied().unwrap_or((0, 0));
        let spending = if day == today { 0 } else { daily_spend };
        balance = balance + inflow - outflow - spending;
        if balance < lowest.0 {
            lowest = (balance, day);
        }
        if first_below.is_none() && balance < floor {
            first_below = Some(fmt_date(day));
        }
        rows.push(ForecastDay {
            date: fmt_date(day),
            inflow,
            outflow,
            spending,
            balance,
        });
        if day >= last {
            break;
        }
        day = day.succ_opt().ok_or_else(|| CoreError::Inconsistent("forecast runs past the calendar".to_string()))?;
    }

    Ok(Forecast {
        start_cash,
        days: rows,
        lowest_balance: lowest.0,
        lowest_date: fmt_date(lowest.1),
        floor,
        first_below_floor: first_below,
    })
}
