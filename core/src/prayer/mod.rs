//! Prayer times computed on device from latitude, longitude and a method.
//!
//! No network call, ever. A schedule that cannot be built on a plane is not a
//! schedule, and the times are hard constraints for the solver — they must be
//! available before anything else is placed.
//!
//! The solar model follows the standard algorithm used by PrayTimes: mean solar
//! coordinates, one refinement pass per time, then a longitude and timezone
//! correction.

use crate::error::{parse_date, CoreError, CoreResult};
use chrono::{Datelike, NaiveDate};
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum PrayerMethod {
    /// Türkiye Diyanet İşleri Başkanlığı — Fajr 18°, Isha 17°.
    Diyanet,
    /// Muslim World League — 18° / 17°.
    Mwl,
    /// Islamic Society of North America — 15° / 15°.
    Isna,
    /// Egyptian General Authority — 19.5° / 17.5°.
    Egyptian,
    /// University of Islamic Sciences, Karachi — 18° / 18°.
    Karachi,
    /// Umm al-Qura — Fajr 18.5°, Isha a fixed 90 minutes after Maghrib.
    UmmAlQura,
}

/// Shadow length factor for Asr. Diyanet follows the standard (factor 1).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum AsrMethod {
    Standard,
    Hanafi,
}

impl PrayerMethod {
    fn fajr_angle(self) -> f64 {
        match self {
            PrayerMethod::Diyanet | PrayerMethod::Mwl | PrayerMethod::Karachi => 18.0,
            PrayerMethod::Isna => 15.0,
            PrayerMethod::Egyptian => 19.5,
            PrayerMethod::UmmAlQura => 18.5,
        }
    }
    /// `None` means the method uses a fixed interval after Maghrib instead.
    fn isha_angle(self) -> Option<f64> {
        match self {
            PrayerMethod::Diyanet | PrayerMethod::Mwl => Some(17.0),
            PrayerMethod::Egyptian => Some(17.5),
            PrayerMethod::Isna => Some(15.0),
            PrayerMethod::Karachi => Some(18.0),
            PrayerMethod::UmmAlQura => None,
        }
    }
    fn isha_minutes_after_maghrib(self) -> Option<f64> {
        match self {
            PrayerMethod::UmmAlQura => Some(90.0),
            _ => None,
        }
    }
}

/// Six times, as minutes from local midnight. Minutes, not strings, because the
/// scheduler does arithmetic on them.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct PrayerTimes {
    pub date: String,
    pub fajr: u32,
    pub sunrise: u32,
    pub dhuhr: u32,
    pub asr: u32,
    pub maghrib: u32,
    pub isha: u32,
    /// True when the sun neither rose nor set enough for an angle-based time
    /// and a high-latitude fallback was used. Surfaced so the user is never
    /// silently handed an invented time.
    pub high_latitude_fallback: bool,
}

/// Per-prayer offsets in minutes, applied after the astronomical computation.
///
/// Published tables are not purely astronomical: Diyanet adds a `temkin`
/// safety margin to some prayers and subtracts one from others. The core
/// computes the astronomy and the user's `config.json` supplies the offsets,
/// so the app can match the table the user actually prays by without the
/// solar model being bent to fit it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize, uniffi::Record)]
pub struct PrayerAdjustments {
    pub fajr_min: i32,
    pub sunrise_min: i32,
    pub dhuhr_min: i32,
    pub asr_min: i32,
    pub maghrib_min: i32,
    pub isha_min: i32,
}

const D2R: f64 = core::f64::consts::PI / 180.0;
const R2D: f64 = 180.0 / core::f64::consts::PI;

fn sin_d(x: f64) -> f64 {
    (x * D2R).sin()
}
fn cos_d(x: f64) -> f64 {
    (x * D2R).cos()
}
fn tan_d(x: f64) -> f64 {
    (x * D2R).tan()
}
fn arcsin_d(x: f64) -> f64 {
    x.asin() * R2D
}
fn arccos_d(x: f64) -> f64 {
    x.acos() * R2D
}
fn arctan2_d(y: f64, x: f64) -> f64 {
    y.atan2(x) * R2D
}
fn arccot_d(x: f64) -> f64 {
    (1.0 / x).atan() * R2D
}

fn fix(a: f64, b: f64) -> f64 {
    let a = a - b * (a / b).floor();
    if a < 0.0 {
        a + b
    } else {
        a
    }
}
fn fix_angle(a: f64) -> f64 {
    fix(a, 360.0)
}
fn fix_hour(a: f64) -> f64 {
    fix(a, 24.0)
}

fn julian_day(y: i32, m: u32, d: u32) -> f64 {
    let (y, m) = if m <= 2 { (y - 1, m + 12) } else { (y, m) };
    let a = (y as f64 / 100.0).floor();
    let b = 2.0 - a + (a / 4.0).floor();
    (365.25 * (y as f64 + 4716.0)).floor() + (30.6001 * (m as f64 + 1.0)).floor() + d as f64 + b
        - 1524.5
}

/// Declination in degrees and the equation of time in hours.
fn sun_position(jd: f64) -> (f64, f64) {
    let d = jd - 2451545.0;
    let g = fix_angle(357.529 + 0.98560028 * d);
    let q = fix_angle(280.459 + 0.98564736 * d);
    let l = fix_angle(q + 1.915 * sin_d(g) + 0.020 * sin_d(2.0 * g));
    let e = 23.439 - 0.00000036 * d;
    let ra = fix_hour(arctan2_d(cos_d(e) * sin_d(l), cos_d(l)) / 15.0);
    let decl = arcsin_d(sin_d(e) * sin_d(l));
    let eq_t = q / 15.0 - ra;
    (decl, eq_t)
}

struct Solar {
    jd: f64,
    lat: f64,
}

impl Solar {
    /// Solar noon for the fractional day offset `t`.
    fn mid_day(&self, t: f64) -> f64 {
        let (_, eq_t) = sun_position(self.jd + t);
        fix_hour(12.0 - eq_t)
    }

    /// Time at which the sun sits `angle` degrees below the horizon.
    /// `before_noon` picks the morning branch.
    fn sun_angle_time(&self, angle: f64, t: f64, before_noon: bool) -> Option<f64> {
        let (decl, _) = sun_position(self.jd + t);
        let noon = self.mid_day(t);
        let numerator = -sin_d(angle) - sin_d(decl) * sin_d(self.lat);
        let denominator = cos_d(decl) * cos_d(self.lat);
        if denominator == 0.0 {
            return None;
        }
        let ratio = numerator / denominator;
        if !(-1.0..=1.0).contains(&ratio) {
            // The sun never reaches that angle on this date at this latitude.
            return None;
        }
        let hours = arccos_d(ratio) / 15.0;
        Some(if before_noon {
            noon - hours
        } else {
            noon + hours
        })
    }

    fn asr_time(&self, factor: f64, t: f64) -> Option<f64> {
        let (decl, _) = sun_position(self.jd + t);
        let angle = -arccot_d(factor + tan_d((self.lat - decl).abs()));
        self.sun_angle_time(angle, t, false)
    }
}

fn to_minutes(hours: f64) -> u32 {
    // Round to the nearest minute, then wrap into the day. A time that lands a
    // few seconds either side of midnight must not become 1440.
    let m = (fix_hour(hours) * 60.0).round();
    (m as i64).rem_euclid(1440) as u32
}

/// Compute the six times for one date.
///
/// `tz_offset_minutes` is the offset from UTC in effect on that date at that
/// place, supplied by the caller — the core does not carry a timezone
/// database, and the platform already knows the answer.
pub fn prayer_times(
    date: &str,
    lat: f64,
    lon: f64,
    tz_offset_minutes: i32,
    method: PrayerMethod,
    asr: AsrMethod,
    adjustments: PrayerAdjustments,
) -> CoreResult<PrayerTimes> {
    if !(-90.0..=90.0).contains(&lat) {
        return Err(CoreError::InvalidValue {
            field: "lat".to_string(),
            reason: "outside −90..90".to_string(),
        });
    }
    if !(-180.0..=180.0).contains(&lon) {
        return Err(CoreError::InvalidValue {
            field: "lon".to_string(),
            reason: "outside −180..180".to_string(),
        });
    }
    let d: NaiveDate = parse_date(date)?;
    let tz_hours = tz_offset_minutes as f64 / 60.0;
    let solar = Solar {
        jd: julian_day(d.year(), d.month(), d.day()) - lon / (15.0 * 24.0),
        lat,
    };

    // Standard atmospheric refraction plus solar radius at the horizon.
    const HORIZON: f64 = 0.833;
    let mut fallback = false;

    // Two passes: the first guess seeds a refined second computation. One pass
    // is off by up to a minute near the solstices.
    let mut fajr_t = 5.0 / 24.0;
    let mut sunrise_t = 6.0 / 24.0;
    let mut dhuhr_t = 12.0 / 24.0;
    let mut asr_t = 13.0 / 24.0;
    let mut sunset_t = 18.0 / 24.0;
    let mut isha_t = 18.0 / 24.0;

    let asr_factor = match asr {
        AsrMethod::Standard => 1.0,
        AsrMethod::Hanafi => 2.0,
    };

    for _ in 0..2 {
        let dhuhr_h = solar.mid_day(dhuhr_t);
        let sunrise_h = solar.sun_angle_time(HORIZON, sunrise_t, true);
        let sunset_h = solar.sun_angle_time(HORIZON, sunset_t, false);
        let fajr_h = solar.sun_angle_time(method.fajr_angle(), fajr_t, true);
        let asr_h = solar.asr_time(asr_factor, asr_t);

        dhuhr_t = dhuhr_h / 24.0;
        if let Some(v) = sunrise_h {
            sunrise_t = v / 24.0;
        }
        if let Some(v) = sunset_h {
            sunset_t = v / 24.0;
        }
        if let Some(v) = fajr_h {
            fajr_t = v / 24.0;
        }
        if let Some(v) = asr_h {
            asr_t = v / 24.0;
        }
        if let Some(angle) = method.isha_angle() {
            if let Some(v) = solar.sun_angle_time(angle, isha_t, false) {
                isha_t = v / 24.0;
            }
        }
    }

    let dhuhr_h = solar.mid_day(dhuhr_t);
    let sunrise_h = solar.sun_angle_time(HORIZON, sunrise_t, true);
    let sunset_h = solar.sun_angle_time(HORIZON, sunset_t, false);
    let fajr_h = solar.sun_angle_time(method.fajr_angle(), fajr_t, true);
    let asr_h = solar.asr_time(asr_factor, asr_t);

    // High-latitude fallback: the "one seventh of the night" rule. Used only
    // when the angle is genuinely unreachable, and always flagged.
    let sunrise_h = match sunrise_h {
        Some(v) => v,
        None => {
            fallback = true;
            dhuhr_h - 6.0
        }
    };
    let sunset_h = match sunset_h {
        Some(v) => v,
        None => {
            fallback = true;
            dhuhr_h + 6.0
        }
    };
    let night = 24.0 - (sunset_h - sunrise_h);
    let fajr_h = match fajr_h {
        Some(v) => v,
        None => {
            fallback = true;
            sunrise_h - night / 7.0
        }
    };
    let asr_h = match asr_h {
        Some(v) => v,
        None => {
            fallback = true;
            dhuhr_h + 3.0
        }
    };
    let maghrib_h = sunset_h;
    let isha_h = match method.isha_minutes_after_maghrib() {
        Some(mins) => maghrib_h + mins / 60.0,
        None => match method
            .isha_angle()
            .and_then(|a| solar.sun_angle_time(a, isha_t, false))
        {
            Some(v) => v,
            None => {
                fallback = true;
                sunset_h + night / 7.0
            }
        },
    };

    let adjust = |h: f64, offset_min: i32| {
        let base = to_minutes(h + tz_hours - lon / 15.0) as i64;
        (base + offset_min as i64).rem_euclid(1440) as u32
    };

    Ok(PrayerTimes {
        date: date.to_string(),
        fajr: adjust(fajr_h, adjustments.fajr_min),
        sunrise: adjust(sunrise_h, adjustments.sunrise_min),
        dhuhr: adjust(dhuhr_h, adjustments.dhuhr_min),
        asr: adjust(asr_h, adjustments.asr_min),
        maghrib: adjust(maghrib_h, adjustments.maghrib_min),
        isha: adjust(isha_h, adjustments.isha_min),
        high_latitude_fallback: fallback,
    })
}
