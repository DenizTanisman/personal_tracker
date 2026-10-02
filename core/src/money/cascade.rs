//! D14 — the income cascade, and the debt ceiling of §4.3.

use crate::error::{CoreError, CoreResult};

/// One reserve rule from `config.json`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CascadeRule {
    pub bucket_id: String,
    pub name: String,
    /// Whole percent of **net**, never of the running remainder (§4.1).
    pub pct: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CascadeAllocation {
    pub bucket_id: String,
    pub name: String,
    pub pct: u32,
    pub amount: i64,
    /// What this rule would have taken had there been no debt. The difference
    /// is what the reserve panel shows as `Investment 540 (−60 due to debt)`,
    /// which is how the cost of a past raid stays visible after the raid.
    pub amount_without_debt: i64,
    pub foregone: i64,
    /// True when the debt ceiling (§4.3) suspended new contributions entirely.
    pub suppressed_by_debt: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CascadeResult {
    pub income: i64,
    pub debt_before: i64,
    pub debt_repaid: i64,
    pub debt_after: i64,
    /// D14 — `net = income − min(income, debt)`
    pub net: i64,
    pub allocations: Vec<CascadeAllocation>,
    pub allocated_total: i64,
    /// The residual. Absorbs every rounding remainder so that
    /// `debt_repaid + allocated_total + free == income` exactly.
    pub free: i64,
    /// §4.3
    pub reserves_suspended: bool,
    pub monthly_reserve_contribution: i64,
}

/// D14 — debt first, then a fixed percentage of **net** to each rule, then the
/// remainder is free.
///
/// The trap this avoids: multiplying each rule by what the previous rule left
/// behind. With 10% then 15% that would yield 360 and 486 instead of 360 and
/// 540, and the shortfall would never appear anywhere on screen. The
/// multiplier is fixed; only the subtrahend moves.
///
/// Debt repayment gets no percentage of its own. That money already left a
/// bucket once, and taxing it again would double-count it.
pub fn d14_cascade(
    income: i64,
    debt: i64,
    rules: &[CascadeRule],
    baseline_income: i64,
    sinking_instalments_total: i64,
) -> CoreResult<CascadeResult> {
    if income < 0 {
        return Err(CoreError::InvalidValue {
            field: "income".to_string(),
            reason: "must not be negative".to_string(),
        });
    }
    if debt < 0 {
        return Err(CoreError::InvalidValue {
            field: "debt".to_string(),
            reason: "must not be negative".to_string(),
        });
    }
    let total_pct: u32 = rules.iter().map(|r| r.pct).sum();
    if total_pct > 100 {
        return Err(CoreError::InvalidValue {
            field: "reserve_rules".to_string(),
            reason: format!("percentages sum to {total_pct}, above 100"),
        });
    }

    let debt_repaid = income.min(debt);
    let net = income - debt_repaid;
    let debt_after = debt - debt_repaid;

    // §4.3 — the ceiling is measured against the debt as it stood before this
    // income arrived. Measuring it after would let a single large payment
    // silently switch contributions back on mid-cascade.
    let monthly_reserve_contribution = rules
        .iter()
        .map(|r| baseline_income / 100 * r.pct as i64)
        .sum::<i64>()
        + sinking_instalments_total;
    let reserves_suspended = debt > monthly_reserve_contribution;

    let mut allocations = Vec::with_capacity(rules.len());
    let mut allocated_total = 0i64;
    for r in rules {
        // Divide before multiplying so a large income cannot overflow, and
        // floor so an allocation never claims money that is not there.
        let amount = if reserves_suspended {
            0
        } else {
            net / 100 * r.pct as i64
        };
        let amount_without_debt = income / 100 * r.pct as i64;
        allocated_total += amount;
        allocations.push(CascadeAllocation {
            bucket_id: r.bucket_id.clone(),
            name: r.name.clone(),
            pct: r.pct,
            amount,
            amount_without_debt,
            foregone: amount_without_debt - amount,
            suppressed_by_debt: reserves_suspended,
        });
    }

    let free = net - allocated_total;
    debug_assert_eq!(debt_repaid + allocated_total + free, income);

    Ok(CascadeResult {
        income,
        debt_before: debt,
        debt_repaid,
        debt_after,
        net,
        allocations,
        allocated_total,
        free,
        reserves_suspended,
        monthly_reserve_contribution,
    })
}

/// §4.3 on its own, for the banner that explains why contributions stopped.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DebtCeiling {
    pub debt: i64,
    pub monthly_reserve_contribution: i64,
    pub suspended: bool,
}

pub fn debt_ceiling(
    debt: i64,
    rules: &[CascadeRule],
    baseline_income: i64,
    sinking_instalments_total: i64,
) -> DebtCeiling {
    let monthly_reserve_contribution = rules
        .iter()
        .map(|r| baseline_income / 100 * r.pct as i64)
        .sum::<i64>()
        + sinking_instalments_total;
    DebtCeiling {
        debt,
        monthly_reserve_contribution,
        suspended: debt > monthly_reserve_contribution,
    }
}
