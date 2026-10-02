//! Prayer times. The reference values below were checked against the geometry
//! by hand: at 41.0082°N the half-day arc on 2026-09-09 is 6h23m either side of
//! a solar noon of 13:01, which is exactly what the model must reproduce.

use ptcore::prayer::*;

const ISTANBUL_LAT: f64 = 41.0082;
const ISTANBUL_LON: f64 = 28.9784;
/// Türkiye has been on UTC+3 with no seasonal change since 2016.
const TR_TZ: i32 = 180;

fn istanbul(date: &str) -> PrayerTimes {
    prayer_times(
        date,
        ISTANBUL_LAT,
        ISTANBUL_LON,
        TR_TZ,
        PrayerMethod::Diyanet,
        AsrMethod::Standard,
        PrayerAdjustments::default(),
    )
    .unwrap()
}

fn hhmm(m: u32) -> String {
    format!("{:02}:{:02}", m / 60, m % 60)
}

#[test]
fn istanbul_september_matches_the_hand_computed_geometry() {
    let t = istanbul("2026-09-09");
    assert_eq!(hhmm(t.dhuhr), "13:01");
    assert_eq!(hhmm(t.sunrise), "06:38");
    assert_eq!(hhmm(t.maghrib), "19:24");
    assert!(!t.high_latitude_fallback);
}

#[test]
fn sunrise_and_sunset_stay_symmetric_about_solar_noon() {
    // The single strongest check on the solar model: whatever the date, noon
    // must sit exactly between the two.
    for date in [
        "2026-01-15",
        "2026-03-21",
        "2026-06-21",
        "2026-09-09",
        "2026-12-21",
    ] {
        let t = istanbul(date);
        let midpoint = (t.sunrise + t.maghrib) / 2;
        assert!(
            (midpoint as i32 - t.dhuhr as i32).abs() <= 1,
            "{date}: sunrise {} / maghrib {} are not symmetric about dhuhr {}",
            hhmm(t.sunrise),
            hhmm(t.maghrib),
            hhmm(t.dhuhr)
        );
    }
}

#[test]
fn day_length_follows_the_season() {
    let summer = istanbul("2026-06-21");
    let winter = istanbul("2026-12-21");
    let summer_len = summer.maghrib - summer.sunrise;
    let winter_len = winter.maghrib - winter.sunrise;
    // At 41°N the solstices run about 15h and 9h10m.
    assert!(
        (880..=910).contains(&summer_len),
        "summer day was {summer_len} minutes"
    );
    assert!(
        (535..=565).contains(&winter_len),
        "winter day was {winter_len} minutes"
    );
}

#[test]
fn the_equinox_gives_a_twelve_hour_day() {
    // Refraction and the solar disc make it a few minutes over twelve hours.
    let t = istanbul("2026-03-20");
    let len = t.maghrib - t.sunrise;
    assert!((715..=730).contains(&len), "equinox day was {len} minutes");
}

#[test]
fn the_times_are_in_order_all_year() {
    for month in 1..=12 {
        let date = format!("2026-{month:02}-15");
        let t = istanbul(&date);
        assert!(t.fajr < t.sunrise, "{date}: fajr after sunrise");
        assert!(t.sunrise < t.dhuhr, "{date}: sunrise after dhuhr");
        assert!(t.dhuhr < t.asr, "{date}: dhuhr after asr");
        assert!(t.asr < t.maghrib, "{date}: asr after maghrib");
        assert!(t.maghrib < t.isha, "{date}: maghrib after isha");
    }
}

#[test]
fn the_hanafi_asr_falls_later_than_the_standard_one() {
    let standard = istanbul("2026-09-09");
    let hanafi = prayer_times(
        "2026-09-09",
        ISTANBUL_LAT,
        ISTANBUL_LON,
        TR_TZ,
        PrayerMethod::Diyanet,
        AsrMethod::Hanafi,
        PrayerAdjustments::default(),
    )
    .unwrap();
    assert!(hanafi.asr > standard.asr);
}

#[test]
fn a_wider_fajr_angle_gives_an_earlier_fajr() {
    let diyanet = istanbul("2026-09-09"); // 18°
    let isna = prayer_times(
        "2026-09-09",
        ISTANBUL_LAT,
        ISTANBUL_LON,
        TR_TZ,
        PrayerMethod::Isna, // 15°
        AsrMethod::Standard,
        PrayerAdjustments::default(),
    )
    .unwrap();
    assert!(diyanet.fajr < isna.fajr);
}

#[test]
fn umm_al_qura_puts_isha_ninety_minutes_after_maghrib() {
    let t = prayer_times(
        "2026-09-09",
        21.3891,
        39.8579,
        180,
        PrayerMethod::UmmAlQura,
        AsrMethod::Standard,
        PrayerAdjustments::default(),
    )
    .unwrap();
    assert_eq!(t.isha - t.maghrib, 90);
}

#[test]
fn a_high_latitude_summer_is_flagged_rather_than_invented() {
    // Tromsø in June: the sun never dips 18° below the horizon, so there is no
    // astronomical fajr. The app must say so, not print a number.
    let t = prayer_times(
        "2026-06-21",
        69.6492,
        18.9553,
        120,
        PrayerMethod::Diyanet,
        AsrMethod::Standard,
        PrayerAdjustments::default(),
    )
    .unwrap();
    assert!(t.high_latitude_fallback);
}

#[test]
fn adjustments_shift_a_single_prayer_only() {
    let base = istanbul("2026-09-09");
    let adjusted = prayer_times(
        "2026-09-09",
        ISTANBUL_LAT,
        ISTANBUL_LON,
        TR_TZ,
        PrayerMethod::Diyanet,
        AsrMethod::Standard,
        PrayerAdjustments {
            dhuhr_min: 6,
            ..PrayerAdjustments::default()
        },
    )
    .unwrap();
    assert_eq!(adjusted.dhuhr, base.dhuhr + 6);
    assert_eq!(adjusted.asr, base.asr);
}

#[test]
fn the_same_date_always_gives_the_same_answer() {
    assert_eq!(istanbul("2026-09-09"), istanbul("2026-09-09"));
}

#[test]
fn an_impossible_coordinate_is_rejected() {
    let r = prayer_times(
        "2026-09-09",
        91.0,
        0.0,
        0,
        PrayerMethod::Diyanet,
        AsrMethod::Standard,
        PrayerAdjustments::default(),
    );
    assert!(r.is_err());
}
