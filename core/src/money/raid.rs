//! §4.2 raid ordering, §4.4 survival floor, and the P7 sacrifice proposal.

use crate::error::{parse_date, CoreResult};
use crate::money::sinking::{catch_up_after_raid, due_within, months_remaining, CatchUp};
use crate::money::types::*;
use chrono::NaiveDate;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RaidSource {
    Investment,
    Sinking,
    Guarantee,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LockReason {
    /// The fund's due date is inside `H`, so it already moved from `R_held`
    /// into `C`. Raiding it would count the same money twice and inflate
    /// headroom on the very day the bill lands.
    DueInsideHorizon,
    /// No months remain to spread the shortfall over.
    NoMonthsRemaining,
    /// Nothing left in it.
    Empty,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct RaidStep {
    pub source: RaidSource,
    pub bucket_id: String,
    pub fund_id: Option<String>,
    pub name: String,
    pub amount: i64,
    pub available_before: i64,
    /// Only a guarantee raid carries this. The UI must collect a second
    /// confirmation and a one-line reason before the step is written.
    pub requires_second_confirmation: bool,
    /// Present for a sinking-fund step: the `+X catch-up` label.
    pub catch_up: Option<CatchUp>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LockedFund {
    pub fund_id: String,
    pub name: String,
    pub amount: i64,
    pub reason: LockReason,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct RaidPlan {
    pub deficit: i64,
    pub steps: Vec<RaidStep>,
    pub covered: i64,
    /// What no reserve can cover. A transaction posted with this above zero is
    /// `Uncovered`: borrowing from outside the system, not a reserve movement.
    pub uncovered: i64,
    pub reserves_held: i64,
    /// `deficit > R_held` — its own warning class, distinct from the ordinary
    /// "you had to raid" case.
    pub exceeds_reserves: bool,
    pub locked: Vec<LockedFund>,
    pub requires_guarantee_confirmation: bool,
}

/// Plan a raid for `deficit`, in the order investment → sinking → guarantee.
///
/// Nothing is written. The plan is shown first, and the caller writes the
/// events only after the user confirms — a raid that happened without being
/// seen is how a deficit grows silently.
pub fn plan_raid(s: &MoneySnapshot, deficit: i64, horizon_end: NaiveDate) -> CoreResult<RaidPlan> {
    let reserves_held = crate::money::equations::d2_reserves_held(&s.buckets, &s.sinking_funds);
    let mut remaining = deficit.max(0);
    let mut steps: Vec<RaidStep> = Vec::new();
    let mut locked: Vec<LockedFund> = Vec::new();

    // 1 — investment buckets, in a stable order so the same input always
    //     produces the same plan.
    let mut investment: Vec<&ReserveBucket> = s
        .buckets
        .iter()
        .filter(|b| b.kind == BucketKind::Investment && b.held > 0)
        .collect();
    investment.sort_by(|a, b| a.id.cmp(&b.id));
    for b in investment {
        if remaining == 0 {
            break;
        }
        let take = remaining.min(b.held);
        steps.push(RaidStep {
            source: RaidSource::Investment,
            bucket_id: b.id.clone(),
            fund_id: None,
            name: b.name.clone(),
            amount: take,
            available_before: b.held,
            requires_second_confirmation: false,
            catch_up: None,
        });
        remaining -= take;
    }

    // 2 — sinking funds, furthest due date first. A fund due soon is the one
    //     most likely to be needed soon, so it is taken last.
    let mut funds: Vec<&SinkingFund> = s
        .sinking_funds
        .iter()
        .filter(|f| f.status == SinkingStatus::Open)
        .collect();
    // Sort by due date descending, id ascending as the tie-break, so the plan
    // is deterministic for any input ordering.
    let mut keyed: Vec<(NaiveDate, &SinkingFund)> = Vec::with_capacity(funds.len());
    for f in funds.drain(..) {
        keyed.push((parse_date(&f.due_date)?, f));
    }
    keyed.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.id.cmp(&b.1.id)));

    for (_, f) in keyed {
        if f.accrued <= 0 {
            locked.push(LockedFund {
                fund_id: f.id.clone(),
                name: f.name.clone(),
                amount: 0,
                reason: LockReason::Empty,
            });
            continue;
        }
        if due_within(f, horizon_end)? {
            locked.push(LockedFund {
                fund_id: f.id.clone(),
                name: f.name.clone(),
                amount: f.accrued,
                reason: LockReason::DueInsideHorizon,
            });
            continue;
        }
        if months_remaining(f) == 0 {
            locked.push(LockedFund {
                fund_id: f.id.clone(),
                name: f.name.clone(),
                amount: f.accrued,
                reason: LockReason::NoMonthsRemaining,
            });
            continue;
        }
        if remaining == 0 {
            continue;
        }
        let take = remaining.min(f.accrued);
        steps.push(RaidStep {
            source: RaidSource::Sinking,
            bucket_id: f.bucket_id.clone(),
            fund_id: Some(f.id.clone()),
            name: f.name.clone(),
            amount: take,
            available_before: f.accrued,
            requires_second_confirmation: false,
            catch_up: Some(catch_up_after_raid(f, take)?),
        });
        remaining -= take;
    }

    // 3 — guarantee, last and never without a second confirmation.
    let mut guarantee: Vec<&ReserveBucket> = s
        .buckets
        .iter()
        .filter(|b| b.kind == BucketKind::Guarantee && b.held > 0)
        .collect();
    guarantee.sort_by(|a, b| a.id.cmp(&b.id));
    for b in guarantee {
        if remaining == 0 {
            break;
        }
        let take = remaining.min(b.held);
        steps.push(RaidStep {
            source: RaidSource::Guarantee,
            bucket_id: b.id.clone(),
            fund_id: None,
            name: b.name.clone(),
            amount: take,
            available_before: b.held,
            requires_second_confirmation: true,
            catch_up: None,
        });
        remaining -= take;
    }

    let covered = deficit.max(0) - remaining;
    Ok(RaidPlan {
        deficit: deficit.max(0),
        requires_guarantee_confirmation: steps.iter().any(|s| s.source == RaidSource::Guarantee),
        steps,
        covered,
        uncovered: remaining,
        reserves_held,
        exceeds_reserves: deficit > reserves_held,
        locked,
    })
}

/// §4.4 — after any raid, check whether what is left still clears the daily
/// survival floor for the rest of the horizon.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SurvivalCheck {
    pub daily_cap: i64,
    pub floor: i64,
    pub below_floor: bool,
    pub days_remaining: u32,
    /// What the remaining days are short by, in total.
    pub shortfall: i64,
    /// Always false. A second raid is offered, never performed — hiding the
    /// cost of a raid is exactly how deficits grow unseen.
    pub auto_raid: bool,
}

pub fn survival_check(daily_cap: i64, floor: i64, days_remaining: u32) -> SurvivalCheck {
    let below = daily_cap < floor;
    SurvivalCheck {
        daily_cap,
        floor,
        below_floor: below,
        days_remaining,
        shortfall: if below {
            (floor - daily_cap) * days_remaining as i64
        } else {
            0
        },
        auto_raid: false,
    }
}

/// P7 — which upcoming commitments could be cut to cover a deficit.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SacrificeCandidate {
    pub journal_id: String,
    pub category: String,
    pub due_date: String,
    pub amount: i64,
    pub flexible: bool,
    pub days_away: i32,
    /// Running total once this candidate and everything above it is cut.
    pub cumulative: i64,
    /// True for the candidate at which the deficit is finally covered.
    pub covers_deficit: bool,
}

/// What the user could give up to cover a deficit, best candidate first.
///
/// Only **flexible** commitments are offered. Rent, a loan instalment or a bill
/// is not something a warning dialog can talk somebody out of, and listing it
/// turns a real question into a menu of things that are not actually on the
/// table. If the flexible list cannot cover the gap, that is the answer: the
/// choice is a raid or not spending (MON-08).
///
/// Within the flexible set the furthest out comes first. Every commitment
/// inside the horizon frees the same headroom whether it falls tomorrow or in
/// three weeks, so the tie is broken on what it costs to be wrong: cancelling
/// something distant is the decision that can still be reversed.
pub fn sacrifice_proposal(
    outflows: &[ScheduledOutflow],
    today: NaiveDate,
    horizon_end: NaiveDate,
    deficit: i64,
) -> CoreResult<Vec<SacrificeCandidate>> {
    let mut rows: Vec<(bool, NaiveDate, &ScheduledOutflow)> = Vec::new();
    for o in outflows {
        if o.status.is_posted() || o.status == JournalStatus::Skipped {
            continue;
        }
        if !o.flexible {
            continue;
        }
        let d = parse_date(&o.due_date)?;
        if d < today || d > horizon_end {
            continue;
        }
        rows.push((o.flexible, d, o));
    }
    rows.sort_by(|a, b| {
        b.1.cmp(&a.1) // furthest out first
            .then_with(|| a.2.journal_id.cmp(&b.2.journal_id))
    });

    let mut cumulative = 0i64;
    let mut covered_marked = false;
    let mut out = Vec::with_capacity(rows.len());
    for (flexible, d, o) in rows {
        cumulative += o.amount.abs();
        let covers = !covered_marked && cumulative >= deficit && deficit > 0;
        if covers {
            covered_marked = true;
        }
        out.push(SacrificeCandidate {
            journal_id: o.journal_id.clone(),
            category: o.category.clone(),
            due_date: o.due_date.clone(),
            amount: o.amount.abs(),
            flexible,
            days_away: (d - today).num_days() as i32,
            cumulative,
            covers_deficit: covers,
        });
    }
    Ok(out)
}
