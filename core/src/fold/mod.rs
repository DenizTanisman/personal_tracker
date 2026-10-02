//! Folding the append-only event log into a deterministic sequence.
//!
//! The log is canonical; the SQLCipher database is a projection that can be
//! dropped and rebuilt at any time. Two devices append to their own file and
//! sync the files, so the only thing that has to be identical across devices is
//! the **order** in which events are applied — and the hash that proves it.
//!
//! Applying an event to a table is the platform's job (Room on Android, the
//! Tauri side on macOS). Ordering, de-duplication and verification are here,
//! where both platforms share one implementation.

use crate::error::{CoreError, CoreResult};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

/// One line of `events-<device>.jsonl`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct LogEvent {
    pub id: String,
    /// ISO-8601 with offset, e.g. `2026-09-09T14:10:00+03:00`.
    pub ts: String,
    pub device: String,
    #[serde(rename = "type")]
    pub event_type: String,
    pub v: u32,
    /// The payload, kept as its JSON text. The core never interprets it: each
    /// event type is understood by the projection layer that owns those tables.
    #[serde(rename = "payload")]
    pub payload_json: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FoldResult {
    /// Canonical order: `ts` ascending, ties broken by `id`.
    pub events: Vec<LogEvent>,
    pub duplicates_dropped: u32,
    pub malformed_skipped: u32,
    /// SHA-256 over the ordered sequence. Two devices that fold the same log
    /// files must print the same hash; if they do not, the sync is broken and
    /// the app says so rather than quietly diverging.
    pub state_hash: String,
}

/// Raw JSON shape, so a payload of any type survives the round trip.
#[derive(Deserialize)]
struct RawEvent {
    id: String,
    ts: String,
    device: String,
    #[serde(rename = "type")]
    event_type: String,
    v: u32,
    #[serde(default)]
    payload: serde_json::Value,
}

/// Parse one JSONL line. A malformed line is an error, never a panic: this
/// parser is fuzzed, and it runs over files that a folder sync may have
/// truncated mid-write.
pub fn parse_log_line(line: &str) -> CoreResult<LogEvent> {
    let trimmed = line.trim();
    if trimmed.is_empty() {
        return Err(CoreError::InvalidValue {
            field: "line".to_string(),
            reason: "empty".to_string(),
        });
    }
    let raw: RawEvent = serde_json::from_str(trimmed).map_err(|_| CoreError::InvalidValue {
        field: "line".to_string(),
        reason: "not valid JSON for an event".to_string(),
    })?;

    if raw.id.is_empty() {
        return Err(CoreError::InvalidValue {
            field: "id".to_string(),
            reason: "empty".to_string(),
        });
    }
    if raw.event_type.is_empty() {
        return Err(CoreError::InvalidValue {
            field: "type".to_string(),
            reason: "empty".to_string(),
        });
    }
    // The timestamp must be sortable. Anything unparseable would silently
    // reorder the whole log.
    if chrono::DateTime::parse_from_rfc3339(&raw.ts).is_err() {
        return Err(CoreError::InvalidValue {
            field: "ts".to_string(),
            reason: "not an RFC-3339 timestamp with offset".to_string(),
        });
    }

    Ok(LogEvent {
        id: raw.id,
        ts: raw.ts,
        device: raw.device,
        event_type: raw.event_type,
        v: raw.v,
        payload_json: raw.payload.to_string(),
    })
}

/// Serialise an event back to a single JSONL line.
pub fn to_log_line(e: &LogEvent) -> CoreResult<String> {
    let payload: serde_json::Value =
        serde_json::from_str(&e.payload_json).map_err(|_| CoreError::InvalidValue {
            field: "payload".to_string(),
            reason: "not valid JSON".to_string(),
        })?;
    let v = serde_json::json!({
        "id": e.id,
        "ts": e.ts,
        "device": e.device,
        "type": e.event_type,
        "v": e.v,
        "payload": payload,
    });
    Ok(v.to_string())
}

/// Order, de-duplicate and hash. `lines` is the concatenation of every device's
/// log file; the caller does not have to merge them itself.
pub fn fold_lines(lines: Vec<String>) -> FoldResult {
    let mut events = Vec::with_capacity(lines.len());
    let mut malformed = 0u32;
    for l in &lines {
        if l.trim().is_empty() {
            continue;
        }
        match parse_log_line(l) {
            Ok(e) => events.push(e),
            // A truncated tail is expected on a folder sync, so a bad line is
            // counted and skipped rather than failing the whole fold.
            Err(_) => malformed += 1,
        }
    }
    let mut r = fold_events(events);
    r.malformed_skipped = malformed;
    r
}

/// The ordering rule on its own, for callers that already have parsed events.
pub fn fold_events(mut events: Vec<LogEvent>) -> FoldResult {
    // Sort on the UTC instant, not on the timestamp text. Two devices in
    // different offsets write `14:10:00+03:00` and `11:10:00Z` for the same
    // moment; comparing the strings would order them by their offset instead
    // of by time. A timestamp that will not parse sorts last, deterministically.
    let key = |e: &LogEvent| {
        chrono::DateTime::parse_from_rfc3339(&e.ts)
            .map(|d| d.timestamp_nanos_opt().unwrap_or(i64::MAX))
            .unwrap_or(i64::MAX)
    };
    events.sort_by(|a, b| {
        key(a)
            .cmp(&key(b))
            .then_with(|| a.ts.cmp(&b.ts))
            .then_with(|| a.id.cmp(&b.id))
    });

    let mut seen = std::collections::HashSet::with_capacity(events.len());
    let mut duplicates = 0u32;
    events.retain(|e| {
        if seen.insert(e.id.clone()) {
            true
        } else {
            // A ULID is unique per event, so a repeat means the same file was
            // synced twice. Keeping the first is idempotent.
            duplicates += 1;
            false
        }
    });

    let mut hasher = Sha256::new();
    for e in &events {
        hasher.update(e.id.as_bytes());
        hasher.update(b"|");
        hasher.update(e.ts.as_bytes());
        hasher.update(b"|");
        hasher.update(e.event_type.as_bytes());
        hasher.update(b"|");
        hasher.update(e.v.to_string().as_bytes());
        hasher.update(b"|");
        hasher.update(e.payload_json.as_bytes());
        hasher.update(b"\n");
    }
    let state_hash = hex::encode(hasher.finalize());

    FoldResult {
        events,
        duplicates_dropped: duplicates,
        malformed_skipped: 0,
        state_hash,
    }
}

/// Sorting timestamps as text is only correct when every timestamp is written
/// the same way. The writer always emits RFC-3339 with a numeric offset, and
/// this converts to UTC so that two devices in different zones still order
/// correctly.
pub fn normalise_ts(ts: &str) -> CoreResult<String> {
    let dt = chrono::DateTime::parse_from_rfc3339(ts).map_err(|_| CoreError::InvalidValue {
        field: "ts".to_string(),
        reason: "not an RFC-3339 timestamp with offset".to_string(),
    })?;
    Ok(dt
        .with_timezone(&chrono::Utc)
        .format("%Y-%m-%dT%H:%M:%S%.6fZ")
        .to_string())
}
