//! The weekly scheduler.
//!
//! Hard constraints — sleep, prayer, classes, the dorm evening block and any
//! busy interval read from the calendar — carve the week down to a set of free
//! intervals. Soft demands (study, sport, film, social, tasks) are then placed
//! into what is left.
//!
//! The solver is a deterministic first-fit. Every ordering it relies on is
//! total, with the identifier as the final tie-break, so the same input
//! produces byte-identical output on the phone and on the Mac. That property
//! matters more here than optimality: two devices that disagree about the week
//! are worse than a week that wastes twenty minutes.

use crate::error::{CoreError, CoreResult};
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum BlockType {
    Class,
    Dorm,
    Study,
    Task,
    Sport,
    Film,
    Social,
    Buffer,
    Prayer,
    Sleep,
    Meal,
    Busy,
}

/// A block whose position is not negotiable.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct FixedBlock {
    pub id: String,
    pub title: String,
    pub block_type: BlockType,
    /// 0 = Monday … 6 = Sunday.
    pub day: u8,
    pub start_min: u32,
    pub dur_min: u32,
    pub ref_id: Option<String>,
}

/// Something that needs time this week but not at any particular moment.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct DemandItem {
    pub id: String,
    pub title: String,
    pub block_type: BlockType,
    pub total_minutes: u32,
    /// A chunk shorter than this is not worth starting.
    pub min_chunk_min: u32,
    /// A chunk longer than this stops being productive.
    pub max_chunk_min: u32,
    /// Lower runs first. Ties break on remaining minutes, then on `id`.
    pub priority: u32,
    pub ref_id: Option<String>,
    /// Optional day window, inclusive. `None` means the whole week.
    pub earliest_day: Option<u8>,
    pub latest_day: Option<u8>,
}

/// The five prayer times for one day, in minutes from local midnight.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct DayPrayers {
    pub day: u8,
    pub fajr: u32,
    pub dhuhr: u32,
    pub asr: u32,
    pub maghrib: u32,
    pub isha: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ScheduleRequest {
    pub week: String,
    pub fixed: Vec<FixedBlock>,
    pub prayers: Vec<DayPrayers>,
    pub prayer_duration_min: u32,
    /// Sleep as a wrapping interval, e.g. 01:00 → 07:00 is `60` → `420`.
    pub sleep_start_min: u32,
    pub sleep_end_min: u32,
    pub demands: Vec<DemandItem>,
    /// The planning window inside a day, outside sleep.
    pub day_start_min: u32,
    pub day_end_min: u32,
    /// Everything snaps to this grid. 15 minutes in practice.
    pub granularity_min: u32,
    /// Breathing room left between two placed blocks.
    pub min_gap_min: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ScheduledBlock {
    pub id: String,
    pub day: u8,
    pub start_min: u32,
    pub dur_min: u32,
    pub block_type: BlockType,
    pub title: String,
    pub ref_id: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum UnplacedReason {
    /// The week simply ran out of free intervals.
    NoRoom,
    /// Free time exists but no interval is as long as `min_chunk_min`.
    NoIntervalLongEnough,
    /// The demand's day window excluded every remaining interval.
    OutsideDayWindow,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct Unplaced {
    pub demand_id: String,
    pub title: String,
    pub minutes_short: u32,
    pub reason: UnplacedReason,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct Schedule {
    pub week: String,
    /// Hard blocks first, then placed demands. Sorted by day, then start.
    pub blocks: Vec<ScheduledBlock>,
    pub unplaced: Vec<Unplaced>,
    pub free_minutes: u32,
    pub planned_minutes: u32,
}

/// A half-open free interval `[start, end)` on one day.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Interval {
    day: u8,
    start: u32,
    end: u32,
}

impl Interval {
    fn len(&self) -> u32 {
        self.end.saturating_sub(self.start)
    }
}

fn snap_up(v: u32, g: u32) -> u32 {
    if g == 0 {
        return v;
    }
    v.div_ceil(g) * g
}
fn snap_down(v: u32, g: u32) -> u32 {
    if g == 0 {
        return v;
    }
    v / g * g
}

/// Subtract `[bs, be)` from a set of intervals on the same day.
fn subtract(intervals: Vec<Interval>, day: u8, bs: u32, be: u32) -> Vec<Interval> {
    let mut out = Vec::with_capacity(intervals.len() + 1);
    for iv in intervals {
        if iv.day != day || be <= iv.start || bs >= iv.end {
            out.push(iv);
            continue;
        }
        if bs > iv.start {
            out.push(Interval {
                day: iv.day,
                start: iv.start,
                end: bs.min(iv.end),
            });
        }
        if be < iv.end {
            out.push(Interval {
                day: iv.day,
                start: be.max(iv.start),
                end: iv.end,
            });
        }
    }
    out.retain(|iv| iv.len() > 0);
    out
}

/// Build the week's free intervals by removing every hard constraint.
fn free_intervals(req: &ScheduleRequest) -> Vec<Interval> {
    let g = req.granularity_min.max(1);
    let mut intervals: Vec<Interval> = (0u8..7)
        .map(|day| Interval {
            day,
            start: snap_up(req.day_start_min, g),
            end: snap_down(req.day_end_min.min(1440), g),
        })
        .filter(|iv| iv.len() > 0)
        .collect();

    // Sleep, which may wrap past midnight.
    for day in 0u8..7 {
        if req.sleep_start_min <= req.sleep_end_min {
            intervals = subtract(intervals, day, req.sleep_start_min, req.sleep_end_min);
        } else {
            intervals = subtract(intervals, day, req.sleep_start_min, 1440);
            intervals = subtract(intervals, day, 0, req.sleep_end_min);
        }
    }

    // Prayer, injected here and never read from `week.yaml`: writing prayer
    // blocks into the contract makes the file lie the moment the season or the
    // location moves.
    let pd = req.prayer_duration_min;
    for p in &req.prayers {
        for t in [p.fajr, p.dhuhr, p.asr, p.maghrib, p.isha] {
            intervals = subtract(intervals, p.day, snap_down(t, g), snap_up(t + pd, g));
        }
    }

    // Classes, the dorm evening, and calendar busy intervals.
    for f in &req.fixed {
        intervals = subtract(intervals, f.day, f.start_min, f.start_min + f.dur_min);
    }

    // A gap after each hard block, so a study block never starts the instant a
    // class ends.
    if req.min_gap_min > 0 {
        for f in &req.fixed {
            let end = f.start_min + f.dur_min;
            intervals = subtract(intervals, f.day, end, end + req.min_gap_min);
        }
    }

    // Snap what survives back onto the grid and drop the slivers.
    let mut out: Vec<Interval> = intervals
        .into_iter()
        .map(|iv| Interval {
            day: iv.day,
            start: snap_up(iv.start, g),
            end: snap_down(iv.end, g),
        })
        .filter(|iv| iv.len() >= g)
        .collect();
    out.sort_by(|a, b| a.day.cmp(&b.day).then(a.start.cmp(&b.start)));
    out
}

/// Place the soft demands into whatever the hard constraints left.
pub fn solve(req: &ScheduleRequest) -> CoreResult<Schedule> {
    if req.granularity_min == 0 {
        return Err(CoreError::InvalidValue {
            field: "granularity_min".to_string(),
            reason: "must be positive".to_string(),
        });
    }
    if req.day_end_min <= req.day_start_min {
        return Err(CoreError::InvalidValue {
            field: "day_end_min".to_string(),
            reason: "must be after day_start_min".to_string(),
        });
    }
    let g = req.granularity_min;

    let mut intervals = free_intervals(req);
    let total_free: u32 = intervals.iter().map(|i| i.len()).sum();

    let mut blocks: Vec<ScheduledBlock> = req
        .fixed
        .iter()
        .map(|f| ScheduledBlock {
            id: f.id.clone(),
            day: f.day,
            start_min: f.start_min,
            dur_min: f.dur_min,
            block_type: f.block_type,
            title: f.title.clone(),
            ref_id: f.ref_id.clone(),
        })
        .collect();

    for p in &req.prayers {
        for (name, t) in [
            ("fajr", p.fajr),
            ("dhuhr", p.dhuhr),
            ("asr", p.asr),
            ("maghrib", p.maghrib),
            ("isha", p.isha),
        ] {
            blocks.push(ScheduledBlock {
                id: format!("prayer-{}-{}", p.day, name),
                day: p.day,
                start_min: t,
                dur_min: req.prayer_duration_min,
                block_type: BlockType::Prayer,
                title: name.to_string(),
                ref_id: None,
            });
        }
    }

    // Deterministic demand order: priority, then the larger job, then the id.
    let mut demands = req.demands.clone();
    demands.sort_by(|a, b| {
        a.priority
            .cmp(&b.priority)
            .then_with(|| b.total_minutes.cmp(&a.total_minutes))
            .then_with(|| a.id.cmp(&b.id))
    });

    let mut unplaced = Vec::new();
    let mut planned_minutes = 0u32;

    for d in &demands {
        if d.min_chunk_min == 0 || d.max_chunk_min < d.min_chunk_min {
            return Err(CoreError::InvalidValue {
                field: format!("demand.{}.chunk", d.id),
                reason: "min_chunk_min must be positive and not exceed max_chunk_min".to_string(),
            });
        }
        let mut left = snap_up(d.total_minutes, g);
        let mut chunk_index = 0u32;
        let mut saw_candidate_day = false;

        // First fit, scanning the week in order. Intervals are kept sorted, so
        // the scan visits Monday morning first every time.
        let mut idx = 0usize;
        while left > 0 && idx < intervals.len() {
            let iv = intervals[idx];
            let in_window = d.earliest_day.map_or(true, |e| iv.day >= e)
                && d.latest_day.map_or(true, |l| iv.day <= l);
            if !in_window {
                idx += 1;
                continue;
            }
            saw_candidate_day = true;

            let usable = snap_down(iv.len(), g);
            if usable < d.min_chunk_min {
                idx += 1;
                continue;
            }
            let take = snap_down(left.min(d.max_chunk_min).min(usable), g).max(d.min_chunk_min);
            let take = take.min(usable);

            blocks.push(ScheduledBlock {
                id: format!("{}-{}", d.id, chunk_index),
                day: iv.day,
                start_min: iv.start,
                dur_min: take,
                block_type: d.block_type,
                title: d.title.clone(),
                ref_id: d.ref_id.clone(),
            });
            planned_minutes += take;
            chunk_index += 1;
            left = left.saturating_sub(take);

            // Consume the interval, leaving the gap behind.
            let consumed_end = snap_up(iv.start + take + req.min_gap_min, g);
            let new_start = consumed_end.min(iv.end);
            if iv.end.saturating_sub(new_start) >= g {
                intervals[idx] = Interval {
                    day: iv.day,
                    start: new_start,
                    end: iv.end,
                };
            } else {
                intervals.remove(idx);
                continue;
            }
        }

        if left > 0 {
            let reason = if !saw_candidate_day {
                UnplacedReason::OutsideDayWindow
            } else if intervals.iter().any(|iv| snap_down(iv.len(), g) > 0) {
                UnplacedReason::NoIntervalLongEnough
            } else {
                UnplacedReason::NoRoom
            };
            unplaced.push(Unplaced {
                demand_id: d.id.clone(),
                title: d.title.clone(),
                minutes_short: left,
                reason,
            });
        }
    }

    blocks.sort_by(|a, b| {
        a.day
            .cmp(&b.day)
            .then(a.start_min.cmp(&b.start_min))
            .then_with(|| a.id.cmp(&b.id))
    });

    Ok(Schedule {
        week: req.week.clone(),
        blocks,
        unplaced,
        free_minutes: total_free.saturating_sub(planned_minutes),
        planned_minutes,
    })
}
