//! The scheduler. The property that matters most is determinism: the phone and
//! the Mac must produce the same week from the same input.

use ptcore::scheduler::*;

fn class(id: &str, day: u8, start: u32, dur: u32) -> FixedBlock {
    FixedBlock {
        id: id.to_string(),
        title: id.to_string(),
        block_type: BlockType::Class,
        day,
        start_min: start,
        dur_min: dur,
        ref_id: None,
    }
}

fn demand(id: &str, minutes: u32, priority: u32) -> DemandItem {
    DemandItem {
        id: id.to_string(),
        title: id.to_string(),
        block_type: BlockType::Study,
        total_minutes: minutes,
        min_chunk_min: 60,
        max_chunk_min: 120,
        priority,
        ref_id: Some(id.to_string()),
        earliest_day: None,
        latest_day: None,
    }
}

fn prayers() -> Vec<DayPrayers> {
    (0u8..7)
        .map(|day| DayPrayers {
            day,
            fajr: 303,
            dhuhr: 781,
            asr: 997,
            maghrib: 1164,
            isha: 1253,
        })
        .collect()
}

fn request(demands: Vec<DemandItem>, fixed: Vec<FixedBlock>) -> ScheduleRequest {
    ScheduleRequest {
        week: "2026-W41".to_string(),
        fixed,
        prayers: prayers(),
        prayer_duration_min: 15,
        // 01:00 → 07:00, wrapping past midnight.
        sleep_start_min: 60,
        sleep_end_min: 420,
        demands,
        day_start_min: 420,
        day_end_min: 1440,
        granularity_min: 15,
        min_gap_min: 15,
    }
}

#[test]
fn the_same_input_always_produces_the_same_week() {
    let r = request(
        vec![demand("ml", 600, 1), demand("fin", 480, 1)],
        vec![class("c1", 0, 600, 120)],
    );
    let a = solve(&r).unwrap();
    let b = solve(&r).unwrap();
    assert_eq!(a, b);
}

#[test]
fn reordering_the_input_does_not_reorder_the_week() {
    // Two devices may read the log in a different order; the schedule must not
    // notice. This is what makes the Mac companion and the phone agree.
    let mut r1 = request(
        vec![
            demand("ml", 600, 1),
            demand("fin", 480, 1),
            demand("stat", 300, 2),
        ],
        vec![class("c1", 0, 600, 120), class("c2", 2, 540, 90)],
    );
    let mut r2 = r1.clone();
    r2.demands.reverse();
    r2.fixed.reverse();
    r2.prayers.reverse();
    r1.demands.sort_by(|a, b| a.id.cmp(&b.id));
    assert_eq!(solve(&r1).unwrap().blocks, solve(&r2).unwrap().blocks);
}

#[test]
fn nothing_is_ever_placed_over_a_class() {
    let r = request(vec![demand("ml", 1200, 1)], vec![class("c1", 0, 600, 120)]);
    let s = solve(&r).unwrap();
    for b in s
        .blocks
        .iter()
        .filter(|b| b.block_type == BlockType::Study && b.day == 0)
    {
        let overlaps = b.start_min < 720 && b.start_min + b.dur_min > 600;
        assert!(
            !overlaps,
            "study block at {} overlaps the class",
            b.start_min
        );
    }
}

#[test]
fn nothing_is_ever_placed_over_a_prayer() {
    let r = request(vec![demand("ml", 2400, 1)], vec![]);
    let s = solve(&r).unwrap();
    for b in s.blocks.iter().filter(|b| b.block_type == BlockType::Study) {
        for t in [303u32, 781, 997, 1164, 1253] {
            let overlaps = b.start_min < t + 15 && b.start_min + b.dur_min > t;
            assert!(
                !overlaps,
                "study at {} overlaps the prayer at {t}",
                b.start_min
            );
        }
    }
}

#[test]
fn nothing_is_ever_placed_inside_sleep() {
    let r = request(vec![demand("ml", 3000, 1)], vec![]);
    let s = solve(&r).unwrap();
    for b in s.blocks.iter().filter(|b| b.block_type == BlockType::Study) {
        assert!(
            b.start_min >= 420,
            "study placed at {} is inside sleep",
            b.start_min
        );
        assert!(b.start_min + b.dur_min <= 1440);
    }
}

#[test]
fn placed_blocks_never_overlap_each_other() {
    let r = request(
        vec![
            demand("ml", 900, 1),
            demand("fin", 900, 1),
            demand("stat", 900, 2),
        ],
        vec![class("c1", 0, 600, 120), class("c2", 1, 540, 180)],
    );
    let s = solve(&r).unwrap();
    let mut placed: Vec<_> = s
        .blocks
        .iter()
        .filter(|b| b.block_type == BlockType::Study)
        .map(|b| (b.day, b.start_min, b.start_min + b.dur_min))
        .collect();
    placed.sort();
    for w in placed.windows(2) {
        if w[0].0 == w[1].0 {
            assert!(w[0].2 <= w[1].1, "blocks {:?} and {:?} overlap", w[0], w[1]);
        }
    }
}

#[test]
fn a_higher_priority_demand_is_placed_first() {
    let r = request(vec![demand("low", 600, 5), demand("high", 600, 1)], vec![]);
    let s = solve(&r).unwrap();
    let first_high = s
        .blocks
        .iter()
        .filter(|b| b.title == "high")
        .map(|b| (b.day, b.start_min))
        .min()
        .unwrap();
    let first_low = s
        .blocks
        .iter()
        .filter(|b| b.title == "low")
        .map(|b| (b.day, b.start_min))
        .min()
        .unwrap();
    assert!(first_high < first_low);
}

#[test]
fn a_demand_that_does_not_fit_is_reported_rather_than_dropped() {
    // 90 hours of study will not fit in a week. The scheduler must say by how
    // much, because that number is the whole point of the weekly review.
    let r = request(vec![demand("huge", 5400, 1)], vec![]);
    let s = solve(&r).unwrap();
    assert_eq!(s.unplaced.len(), 1);
    assert!(s.unplaced[0].minutes_short > 0);
}

#[test]
fn a_day_window_is_respected() {
    let mut d = demand("weekend", 240, 1);
    d.earliest_day = Some(5);
    let s = solve(&request(vec![d], vec![])).unwrap();
    for b in s.blocks.iter().filter(|b| b.title == "weekend") {
        assert!(b.day >= 5, "placed on day {}", b.day);
    }
}

#[test]
fn an_impossible_day_window_says_why() {
    let mut d = demand("nope", 240, 1);
    d.earliest_day = Some(3);
    d.latest_day = Some(2);
    let s = solve(&request(vec![d], vec![])).unwrap();
    assert_eq!(s.unplaced[0].reason, UnplacedReason::OutsideDayWindow);
}

#[test]
fn chunks_stay_within_their_bounds() {
    let mut d = demand("ml", 600, 1);
    d.min_chunk_min = 45;
    d.max_chunk_min = 90;
    let s = solve(&request(vec![d], vec![])).unwrap();
    for b in s.blocks.iter().filter(|b| b.title == "ml") {
        assert!(
            b.dur_min >= 45 && b.dur_min <= 90,
            "chunk of {} minutes",
            b.dur_min
        );
    }
}

#[test]
fn everything_lands_on_the_grid() {
    let s = solve(&request(vec![demand("ml", 600, 1)], vec![])).unwrap();
    for b in s.blocks.iter().filter(|b| b.block_type == BlockType::Study) {
        assert_eq!(b.start_min % 15, 0, "block starts at {}", b.start_min);
        assert_eq!(b.dur_min % 15, 0);
    }
}

#[test]
fn a_zero_granularity_is_rejected_rather_than_dividing_by_zero() {
    let mut r = request(vec![demand("ml", 60, 1)], vec![]);
    r.granularity_min = 0;
    assert!(solve(&r).is_err());
}

#[test]
fn an_inverted_chunk_range_is_rejected() {
    let mut d = demand("ml", 600, 1);
    d.min_chunk_min = 120;
    d.max_chunk_min = 60;
    assert!(solve(&request(vec![d], vec![])).is_err());
}

/// Determinism as a property, over many shapes rather than one fixture.
#[test]
fn determinism_holds_across_many_generated_weeks() {
    for seed in 0u32..200 {
        let n = (seed % 5) + 1;
        let demands: Vec<DemandItem> = (0..n)
            .map(|i| {
                let mut d = demand(&format!("d{i}"), 60 * ((seed + i) % 12 + 1), (seed + i) % 3);
                d.min_chunk_min = 30 + 15 * ((seed + i) % 3);
                d.max_chunk_min = d.min_chunk_min + 60;
                d
            })
            .collect();
        let fixed: Vec<FixedBlock> = (0..(seed % 4))
            .map(|i| {
                class(
                    &format!("c{i}"),
                    (i % 7) as u8,
                    540 + 60 * i,
                    60 + 30 * (i % 3),
                )
            })
            .collect();

        let r = request(demands.clone(), fixed.clone());
        let a = solve(&r).unwrap();
        let b = solve(&r).unwrap();
        assert_eq!(a, b, "seed {seed} was not deterministic");

        // And shuffling the input must not change the answer either.
        let mut shuffled = r.clone();
        shuffled.demands.reverse();
        shuffled.fixed.reverse();
        assert_eq!(
            a.blocks,
            solve(&shuffled).unwrap().blocks,
            "seed {seed} depended on input order"
        );
    }
}
