//! `ptcore` — the deterministic core shared by the Android app and the macOS
//! companion.
//!
//! Four areas live here, and they have one property in common: given the same
//! input they must produce the same output on both devices, byte for byte.
//!
//! * `money` — the equations of §4. Integer minor units, nothing derived is stored.
//! * `prayer` — solar computation, no network.
//! * `scheduler` — a deterministic first-fit over the week.
//! * `fold` — canonical ordering of the append-only event log.
//!
//! Everything exported across the FFI is a pure function over records. There is
//! no state on the Rust side: the platform owns the database, and hands the
//! core a snapshot.

uniffi::setup_scaffolding!();

pub mod error;
pub mod fold;
pub mod money;
pub mod prayer;
pub mod scheduler;

pub use error::CoreError;

use crate::error::{parse_date, CoreResult};

// ---------------------------------------------------------------- diagnostics

/// Proves the Rust ↔ Kotlin bridge is live, and reports which build answered.
#[uniffi::export]
pub fn core_version() -> String {
    format!("ptcore {}", env!("CARGO_PKG_VERSION"))
}

// ---------------------------------------------------------------------- money

/// Every derived money figure, from one snapshot (D1–D7, D10).
#[uniffi::export]
pub fn money_compute_state(snapshot: money::MoneySnapshot) -> CoreResult<money::MoneyState> {
    money::validate_buckets(&snapshot.buckets)?;
    money::compute_state(&snapshot)
}

/// D8/D9 — the live check while an amount is being typed (P6).
#[uniffi::export]
pub fn money_check_spend(state: money::MoneyState, amount: i64) -> money::SpendCheck {
    money::check_spend(&state, amount)
}

/// D11 — split a total across the months up to its due date.
#[uniffi::export]
pub fn money_plan_sinking(
    total: i64,
    today: String,
    due_date: String,
) -> CoreResult<money::SinkingPlan> {
    money::d11_plan(total, parse_date(&today)?, parse_date(&due_date)?)
}

/// D12 — what a plan has accrued after `k` months.
#[uniffi::export]
pub fn money_sinking_accrued(plan: money::SinkingPlan, months_paid: u32) -> i64 {
    money::d12_accrued(&plan, months_paid)
}

/// D13 — cancel a fund: refund the accrual, leave cash alone.
#[uniffi::export]
pub fn money_cancel_sinking(fund: money::SinkingFund) -> CoreResult<money::CancelResult> {
    money::d13_cancel(&fund)
}

/// D14 — the income cascade. Percentages multiply `net`, never the remainder.
#[uniffi::export]
pub fn money_income_cascade(
    income: i64,
    debt: i64,
    rules: Vec<money::CascadeRule>,
    baseline_income: i64,
    sinking_instalments_total: i64,
) -> CoreResult<money::CascadeResult> {
    money::d14_cascade(
        income,
        debt,
        &rules,
        baseline_income,
        sinking_instalments_total,
    )
}

/// §4.3 — whether the debt has grown past a month of reserve contributions.
#[uniffi::export]
pub fn money_debt_ceiling(
    debt: i64,
    rules: Vec<money::CascadeRule>,
    baseline_income: i64,
    sinking_instalments_total: i64,
) -> money::DebtCeiling {
    money::debt_ceiling(debt, &rules, baseline_income, sinking_instalments_total)
}

/// §4.2 — plan a raid. Nothing is written; the plan is shown first.
#[uniffi::export]
pub fn money_plan_raid(
    snapshot: money::MoneySnapshot,
    deficit: i64,
    horizon_end: String,
) -> CoreResult<money::RaidPlan> {
    money::plan_raid(&snapshot, deficit, parse_date(&horizon_end)?)
}

/// §4.4 — the survival floor. Offered after a raid, never acted on.
#[uniffi::export]
pub fn money_survival_check(
    daily_cap: i64,
    floor: i64,
    days_remaining: u32,
) -> money::SurvivalCheck {
    money::survival_check(daily_cap, floor, days_remaining)
}

/// D6a — how much of a one-off payment beyond the horizon is set aside today.
#[uniffi::export]
pub fn money_provision(amount: i64, from: String, due: String, today: String) -> CoreResult<money::Provision> {
    Ok(money::d6_provision(amount, parse_date(&from)?, parse_date(&due)?, parse_date(&today)?))
}

/// D17 — the cash balance day by day, `days` days past today (D-087).
#[uniffi::export]
pub fn money_forecast(
    snapshot: money::MoneySnapshot,
    days: u32,
    daily_spend: i64,
    floor: i64,
) -> CoreResult<money::Forecast> {
    money::forecast(&snapshot, days, daily_spend, floor)
}

/// P7 — which commitments could be cut to cover a deficit.
#[uniffi::export]
pub fn money_sacrifice_proposal(
    outflows: Vec<money::ScheduledOutflow>,
    today: String,
    horizon_end: String,
    deficit: i64,
) -> CoreResult<Vec<money::SacrificeCandidate>> {
    money::sacrifice_proposal(
        &outflows,
        parse_date(&today)?,
        parse_date(&horizon_end)?,
        deficit,
    )
}

/// D15 — the new due date after a snooze, or `None` on the fourth attempt.
#[uniffi::export]
pub fn money_snooze(original_due: String, snooze_count: u32) -> CoreResult<Option<String>> {
    Ok(money::d15_snooze(parse_date(&original_due)?, snooze_count).map(error::fmt_date))
}

/// D16 — monthly close for one category.
#[uniffi::export]
pub fn money_close_category(category: String, spent: i64, limit: i64) -> money::CategoryClose {
    money::d16_close(&category, spent, limit)
}

/// A journal's entries must sum to zero.
#[uniffi::export]
pub fn money_validate_journal(entries: Vec<money::LedgerEntry>) -> CoreResult<()> {
    money::validate_journal(&entries)
}

/// The reversing counterpart of a journal — corrections never update a row.
#[uniffi::export]
pub fn money_reversal_of(
    entries: Vec<money::LedgerEntry>,
    new_journal_id: String,
    date: String,
) -> Vec<money::LedgerEntry> {
    money::reversal_of(&entries, &new_journal_id, &date)
}

/// §4.2 — what a raid costs the fund, as the rise in its monthly instalment.
#[uniffi::export]
pub fn money_catch_up(fund: money::SinkingFund, taken: i64) -> CoreResult<money::CatchUp> {
    money::catch_up_after_raid(&fund, taken)
}

// --------------------------------------------------------------------- prayer

#[uniffi::export]
pub fn prayer_times_for(
    date: String,
    lat: f64,
    lon: f64,
    tz_offset_minutes: i32,
    method: prayer::PrayerMethod,
    asr: prayer::AsrMethod,
    adjustments: prayer::PrayerAdjustments,
) -> CoreResult<prayer::PrayerTimes> {
    prayer::prayer_times(&date, lat, lon, tz_offset_minutes, method, asr, adjustments)
}

/// Zero offsets — the astronomical times as computed.
#[uniffi::export]
pub fn prayer_no_adjustments() -> prayer::PrayerAdjustments {
    prayer::PrayerAdjustments::default()
}

// ------------------------------------------------------------------ scheduler

#[uniffi::export]
pub fn schedule_week(request: scheduler::ScheduleRequest) -> CoreResult<scheduler::Schedule> {
    scheduler::solve(&request)
}

// ----------------------------------------------------------------------- fold

#[uniffi::export]
pub fn log_parse_line(line: String) -> CoreResult<fold::LogEvent> {
    fold::parse_log_line(&line)
}

#[uniffi::export]
pub fn log_to_line(event: fold::LogEvent) -> CoreResult<String> {
    fold::to_log_line(&event)
}

#[uniffi::export]
pub fn log_fold(lines: Vec<String>) -> fold::FoldResult {
    fold::fold_lines(lines)
}

#[uniffi::export]
pub fn log_normalise_ts(ts: String) -> CoreResult<String> {
    fold::normalise_ts(&ts)
}
