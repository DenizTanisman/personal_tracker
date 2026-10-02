//! The event log fold: ordering, de-duplication, and a parser that has to
//! survive a folder sync truncating a file mid-write.

use ptcore::fold::*;

fn line(id: &str, ts: &str, device: &str, ty: &str) -> String {
    format!(
        r#"{{"id":"{id}","ts":"{ts}","device":"{device}","type":"{ty}","v":1,"payload":{{"k":"v"}}}}"#
    )
}

#[test]
fn events_are_ordered_by_timestamp() {
    let r = fold_lines(vec![
        line("c", "2026-09-09T16:00:00+03:00", "android", "item_captured"),
        line("a", "2026-09-09T14:00:00+03:00", "android", "item_captured"),
        line("b", "2026-09-09T15:00:00+03:00", "android", "item_captured"),
    ]);
    let ids: Vec<_> = r.events.iter().map(|e| e.id.as_str()).collect();
    assert_eq!(ids, ["a", "b", "c"]);
}

#[test]
fn ties_break_on_the_identifier() {
    let r = fold_lines(vec![
        line("z", "2026-09-09T14:00:00+03:00", "android", "x"),
        line("a", "2026-09-09T14:00:00+03:00", "mac", "x"),
    ]);
    assert_eq!(r.events[0].id, "a");
}

#[test]
fn ordering_is_by_the_instant_not_by_the_text() {
    // The phone writes +03:00 and the Mac writes Z. Sorting the strings would
    // order these two by their offset rather than by when they happened.
    let r = fold_lines(vec![
        line("android", "2026-09-09T14:10:00+03:00", "android", "x"), // 11:10 UTC
        line("mac", "2026-09-09T12:00:00Z", "mac", "x"),              // 12:00 UTC
    ]);
    let ids: Vec<_> = r.events.iter().map(|e| e.id.as_str()).collect();
    assert_eq!(ids, ["android", "mac"]);
}

#[test]
fn the_same_file_synced_twice_folds_to_the_same_state() {
    let a = line("a", "2026-09-09T14:00:00+03:00", "android", "x");
    let b = line("b", "2026-09-09T15:00:00+03:00", "android", "x");
    let once = fold_lines(vec![a.clone(), b.clone()]);
    let twice = fold_lines(vec![a.clone(), b.clone(), a, b]);
    assert_eq!(twice.duplicates_dropped, 2);
    assert_eq!(once.state_hash, twice.state_hash);
    assert_eq!(once.events, twice.events);
}

#[test]
fn two_devices_folding_the_same_logs_agree() {
    let android = vec![
        line("a1", "2026-09-09T14:00:00+03:00", "android", "x"),
        line("a2", "2026-09-09T16:00:00+03:00", "android", "x"),
    ];
    let mac = vec![line("m1", "2026-09-09T15:00:00+03:00", "mac", "x")];

    let mut order_one = android.clone();
    order_one.extend(mac.clone());
    let mut order_two = mac;
    order_two.extend(android);

    assert_eq!(
        fold_lines(order_one).state_hash,
        fold_lines(order_two).state_hash
    );
}

#[test]
fn a_different_payload_gives_a_different_hash() {
    let a = fold_lines(vec![line("a", "2026-09-09T14:00:00+03:00", "android", "x")]);
    let b = fold_lines(vec![
        r#"{"id":"a","ts":"2026-09-09T14:00:00+03:00","device":"android","type":"x","v":1,"payload":{"k":"OTHER"}}"#.to_string(),
    ]);
    assert_ne!(a.state_hash, b.state_hash);
}

#[test]
fn a_truncated_tail_is_counted_and_skipped() {
    // A folder sync can copy a file while it is being appended to.
    let r = fold_lines(vec![
        line("a", "2026-09-09T14:00:00+03:00", "android", "x"),
        r#"{"id":"b","ts":"2026-09-09T15:00:00+03:0"#.to_string(),
    ]);
    assert_eq!(r.events.len(), 1);
    assert_eq!(r.malformed_skipped, 1);
}

#[test]
fn blank_lines_are_not_errors() {
    let r = fold_lines(vec![
        String::new(),
        "   ".to_string(),
        line("a", "2026-09-09T14:00:00+03:00", "android", "x"),
    ]);
    assert_eq!(r.events.len(), 1);
    assert_eq!(r.malformed_skipped, 0);
}

#[test]
fn a_line_without_an_offset_is_refused() {
    // A naive local time would silently reorder the whole log.
    assert!(parse_log_line(
        r#"{"id":"a","ts":"2026-09-09T14:00:00","device":"android","type":"x","v":1,"payload":{}}"#
    )
    .is_err());
}

#[test]
fn an_empty_id_or_type_is_refused() {
    assert!(parse_log_line(
        r#"{"id":"","ts":"2026-09-09T14:00:00Z","device":"a","type":"x","v":1,"payload":{}}"#
    )
    .is_err());
    assert!(parse_log_line(
        r#"{"id":"a","ts":"2026-09-09T14:00:00Z","device":"a","type":"","v":1,"payload":{}}"#
    )
    .is_err());
}

#[test]
fn a_line_survives_a_round_trip() {
    let e = parse_log_line(&line(
        "a",
        "2026-09-09T14:00:00+03:00",
        "android",
        "item_captured",
    ))
    .unwrap();
    let back = parse_log_line(&to_log_line(&e).unwrap()).unwrap();
    assert_eq!(e, back);
}

#[test]
fn timestamps_normalise_to_utc() {
    assert_eq!(
        normalise_ts("2026-09-09T14:10:00+03:00").unwrap(),
        "2026-09-09T11:10:00.000000Z"
    );
}

/// The parser is reachable from a synced file, so it is fed rubbish on purpose.
/// Nothing here may panic.
#[test]
fn the_parser_never_panics_on_arbitrary_input() {
    let cases = [
        "",
        " ",
        "{",
        "}",
        "[]",
        "null",
        "\u{0}\u{1}\u{2}",
        "{\"id\":1}",
        r#"{"id":"a","ts":null,"device":"a","type":"x","v":1,"payload":{}}"#,
        r#"{"id":"a","ts":"not-a-time","device":"a","type":"x","v":1,"payload":{}}"#,
        r#"{"id":"a","ts":"2026-09-09T14:00:00Z","device":"a","type":"x","v":-1,"payload":{}}"#,
        &"a".repeat(100_000),
        &format!(
            r#"{{"id":"{}","ts":"2026-09-09T14:00:00Z","device":"a","type":"x","v":1,"payload":{{}}}}"#,
            "x".repeat(50_000)
        ),
        r#"{"id":"a","ts":"2026-09-09T14:00:00Z","device":"a","type":"x","v":1,"payload":[1,2,3]}"#,
        r#"{"id":"a","ts":"+999999999-09-09T14:00:00Z","device":"a","type":"x","v":1,"payload":{}}"#,
    ];
    for c in cases {
        let _ = parse_log_line(c);
    }
    let _ = fold_lines(cases.iter().map(|s| s.to_string()).collect());
}

#[test]
fn ten_thousand_events_fold_quickly() {
    // M0's acceptance criterion.
    let lines: Vec<String> = (0..10_000)
        .map(|i| {
            line(
                &format!("{i:08}"),
                &format!(
                    "2026-09-09T{:02}:{:02}:{:02}+03:00",
                    i / 3600 % 24,
                    i / 60 % 60,
                    i % 60
                ),
                "android",
                "item_captured",
            )
        })
        .collect();
    let start = std::time::Instant::now();
    let r = fold_lines(lines);
    let elapsed = start.elapsed();
    assert_eq!(r.events.len(), 10_000);
    assert!(
        elapsed.as_secs_f64() < 2.0,
        "fold of 10k events took {elapsed:?}"
    );
}
