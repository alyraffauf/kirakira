use super::*;
use crate::{
    audio::track::Track,
    library::{
        entry::Entry,
        prefs::{BackupError, Prefs, decode_backup},
    },
    sessions::history::{self, Summary},
};
use serde_json::{Map, Value, json};

#[test]
fn malformed_session_labels_cannot_replace_history() {
    let mut prefs = Prefs::default();
    let good = r#"{"key":"a","startedAt":1,"durationMs":5000}"#;
    prefs.set("activity.log.v1", format!("[{good}]"));
    let original = prefs.changes();
    for field in ["title", "system"] {
        let bad = format!(r#"{{"key":"b","startedAt":2,"durationMs":5000,"{field}":false}}"#);
        let mixed = format!("[{bad},{good}]");
        let archive = json!({"prefs":{"activity.log.v1":{"type":"string","value":mixed}}});
        assert!(
            matches!(prefs.restore(archive.to_string().as_bytes()), Err(BackupError::InvalidPreference(key)) if key == "activity.log.v1")
        );
        assert_eq!(prefs.changes(), original);
        let mut local = Prefs::default();
        local.set("activity.log.v1", mixed);
        assert!(
            matches!(local.export(), Err(BackupError::InvalidPreference(key)) if key == "activity.log.v1")
        );
        let rows = history::read(&local);
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].key, "a");
    }
}

#[test]
fn positional_arrays_cannot_replace_the_saved_tray() {
    let mut prefs = Prefs::default();
    prefs.set("shelf.v1", r#"{"names":{},"rows":{"tray":["game"]}}"#);
    assert!(matches!(
        prefs.restore(br#"{"shelf":[{},{}]}"#),
        Err(BackupError::InvalidShelf)
    ));
    assert_eq!(prefs.load_or_recover_shelf().row(":tray"), ["game"]);
    prefs.set("shelf.v1", "[{},{}]");
    assert!(matches!(prefs.export(), Err(BackupError::InvalidShelf)));
    prefs.load_or_recover_shelf();
    assert_eq!(prefs.string("shelf.v1.backup"), "[{},{}]");
}

#[test]
fn activity_skips_positional_arrays_in_local_history() {
    let mut prefs = Prefs::default();
    prefs.set("activity.log.v1", r#"[["a","Title","Game Boy",1,5000]]"#);
    assert!(history::read(&prefs).is_empty());
}

#[test]
fn clock_rollback_keeps_latest_timestamp_and_newest_title() {
    let mut prefs = Prefs::default();
    prefs.set("plays/game", 2);
    prefs.set(
        "activity.log.v1",
        r#"[
        {"key":"game","title":"New","startedAt":1,"durationMs":5000},
        {"key":"game","title":"Old","startedAt":2,"durationMs":5000}
    ]"#,
    );
    let summary = Summary::new(&prefs, |_| None);
    assert_eq!(summary.games[0].last, 2);
    assert_eq!(summary.games[0].title, "New");
}

#[test]
fn imported_track_labels_remain_exportable() {
    let dir = tempfile::tempdir().unwrap();
    let mut prefs = Prefs::default();
    let label = format!("{}🌸", "a".repeat(70));
    let name = format!("\u{99}{label}x.ogg");
    Track::save(dir.path(), &name, None, b"fixture", |_| true)
        .unwrap()
        .install(&mut prefs);
    let backup = prefs.export().unwrap();
    let mut restored = Prefs::default();
    restored.restore(&backup).unwrap();
    assert_eq!(restored.string("appearance.ambientMusicLabel"), label);
}

#[test]
fn integer_entries_keep_their_android_width() {
    for (key, kind, bits) in [
        ("manualPage/game", "int", 32),
        ("playtime/game", "long", 64),
    ] {
        let limit = 1_i128 << (bits - 1);
        for number in [-limit - 1, -limit, -1, 0, limit - 1, limit] {
            let bytes = format!(r#"{{"prefs":{{"{key}":{{"type":"{kind}","value":{number}}}}}}}"#);
            let mut prefs = Prefs::default();
            if !(-limit..limit).contains(&number) {
                assert!(
                    matches!(prefs.restore(bytes.as_bytes()), Err(BackupError::InvalidPreference(k)) if k == key)
                );
                assert!(prefs.changes().is_empty());
                continue;
            }
            prefs.restore(bytes.as_bytes()).unwrap();
            assert_eq!(prefs.number(key), number as i64);
            let saved: Value = serde_json::from_slice(&prefs.export().unwrap()).unwrap();
            assert_eq!(
                saved["prefs"][key],
                json!({"type":kind,"value":number as i64})
            );
        }
    }
}

#[test]
fn v1_limits_are_inclusive() {
    for (key, limit, item) in [
        ("romExtraRoots", 8, r#""/roms""#),
        (
            "activity.log.v1",
            500,
            r#"{"key":"a","startedAt":0,"durationMs":1}"#,
        ),
    ] {
        for size in [limit - 1, limit, limit + 1] {
            let raw = format!("[{}]", vec![item; size].join(","));
            let backup = json!({"prefs":{(key):{"type":"string","value":raw}}});
            let mut prefs = Prefs::default();
            prefs.set(key, raw.clone());
            assert_eq!(prefs.export().is_ok(), size <= limit);
            let decoded = decode_backup(backup.to_string().as_bytes());
            if size <= limit {
                assert_eq!(decoded.unwrap()[key], raw);
            } else {
                assert!(matches!(decoded, Err(BackupError::InvalidPreference(k)) if k == key));
            }
        }
    }
    let mut bytes = br#"{"prefs":{}}"#.to_vec();
    let limit = 8 * 1024 * 1024;
    for size in [limit - 1, limit, limit + 1] {
        bytes.resize(size, b' ');
        assert_eq!(decode_backup(&bytes).is_ok(), size <= limit);
    }
}

// Android's v1 JSONObject reader resolves duplicate names before type checks.
fn raw_entry() -> impl Strategy<Value = (&'static str, (&'static str, Option<bool>))> {
    (
        prop::sample::select(vec![
            "swap",
            r#"sw\u0061p"#,
            "0",
            "1",
            "-1",
            "",
            "customArt.1",
        ]),
        prop::sample::select(vec![
            (r#"{"type":"boolean","value":false}"#, Some(false)),
            (
                r#"{"type":"boolean","value":null,"val\u0075e":true}"#,
                Some(true),
            ),
            (r#"{"type":"boolean","value":true,"value":0}"#, None),
            (r#"{"type":"string","value":true}"#, None),
            (r#"{"type":"boolean","value":"true"}"#, None),
            (r#"["}",",",-0]"#, None),
        ]),
    )
}

fn timestamp() -> impl Strategy<Value = i64> {
    prop_oneof![0i64..=2_000_000_000_000, Just(0), Just(i64::MAX)]
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Op {
    Set,
    Restore,
    AcceptSaved,
    FailFlush,
    Flush,
}

fn operation() -> impl Strategy<Value = Op> {
    prop_oneof![
        2 => Just(Op::Set),
        1 => Just(Op::Restore),
        1 => Just(Op::AcceptSaved),
        1 => Just(Op::FailFlush),
        1 => Just(Op::Flush),
    ]
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn raw_entries_resolve_duplicates_before_applying_the_whole_document(
        entries in prop::collection::vec(raw_entry(), 1..=8),
        explicit in any::<bool>(),
    ) {
        let mut raw = String::from(r#"{"version":2,"version":1,"prefs":{"dense":{"type":"boolean","value":true}"#);
        if explicit {
            raw.push_str(r#","gridDensity":{"type":"string","value":"COMPACT"}"#);
        }
        let mut swap = Some(false);
        for (key, (fragment, expected)) in entries {
            raw.push_str(&format!(r#","{key}":{fragment}"#));
            if matches!(key, "swap" | r#"sw\u0061p"#) {
                swap = expected;
            }
        }
        raw.push_str("}}");
        let mut prefs = Prefs::new(serde_json::from_str(
            r#"{"customArt.1":"local","swap":false,"gridDensity":"LARGE"}"#
        ).unwrap());
        prefs.set("romRoot", "pending");
        let mut expected = json!({"romRoot":"pending"});
        let result = prefs.restore(raw.as_bytes());
        if let Some(value) = swap {
            result.unwrap();
            expected["dense"] = json!(true);
            expected["gridDensity"] = json!(explicit.then_some("COMPACT"));
            if value {
                expected["swap"] = json!(true);
            }
        } else {
            prop_assert!(matches!(result, Err(BackupError::InvalidPreference(k) | BackupError::InvalidType(k)) if k == "swap"));
            prop_assert_eq!(prefs.string("gridDensity"), "LARGE");
        }
        prop_assert_eq!(prefs.flag("swap", true), swap.unwrap_or(false));
        prop_assert_eq!(prefs.string("customArt.1"), "local");
        prop_assert_eq!(Value::Object(prefs.changes()), expected);
    }

    #[test]
    fn failed_flush_and_document_edits_preserve_pending_settings(
        steps in prop::collection::vec((
            operation(),
            prop::sample::select(vec!["romRoot", "homeFocus", "gridDensity"]),
            prop::sample::select(vec![None, Some(""), Some("a"), Some("新")]),
        ), 3..=8)
    ) {
        let mut saved: Map<String, Value> = serde_json::from_str(r#"{"homeFocus":"old"}"#).unwrap();
        let mut pending = Map::new();
        let mut prefs = Prefs::new(saved.clone());
        for (op, key, value) in steps {
            let next = json!(value);
            match op {
                Op::Set | Op::Restore => {
                    if op == Op::Restore && value.is_some() {
                        let backup = json!({"prefs":{(key):{"type":"string","value":next}}});
                        prefs.restore(backup.to_string().as_bytes()).unwrap();
                    } else {
                        prefs.set(key, next.clone());
                    }
                    let current = pending.get(key).or_else(|| saved.get(key)).unwrap_or(&Value::Null);
                    if current != &next {
                        pending.insert(key.into(), next);
                    }
                }
                Op::AcceptSaved => {
                    prefs.accept_saved(Map::from_iter([(key.into(), next.clone())]));
                    saved.insert(key.into(), next);
                }
                Op::FailFlush | Op::Flush => {
                    let mut written = None;
                    let result = prefs.flush(|changes| {
                        let edits = changes.iter().map(|(k, v)| (k.to_string(), (*v).clone()));
                        written = Some(Map::from_iter(edits));
                        if op == Op::FailFlush { Err(()) } else { Ok(()) }
                    });
                    prop_assert_eq!(written.as_ref(), (!pending.is_empty()).then_some(&pending));
                    if op == Op::FailFlush && !pending.is_empty() {
                        prop_assert_eq!(result, Err(()));
                    } else {
                        result.unwrap();
                        saved.extend(std::mem::take(&mut pending));
                    }
                }
            }
            prop_assert_eq!(&prefs.changes(), &pending);
        }
        saved.extend(pending);
        let portable: Map<_, _> = saved.into_iter().filter(|(_, value)| !value.is_null())
            .map(|(key, value)| (key, json!({"type":"string","value":value}))).collect();
        let exported: Value = serde_json::from_slice(&prefs.export().unwrap()).unwrap();
        prop_assert_eq!(exported, json!({"version":1,"prefs":portable}));
    }

    #[test]
    fn imported_history_keeps_log_order_and_latest_play_time(
        starts in prop::collection::vec(timestamp(), 0..=8),
        played in timestamp(),
        plays in 1i64..=8,
        live in prop::option::of(timestamp()),
    ) {
        let rows: Vec<_> = starts.iter().enumerate().map(|(i, start)| {
            format!(r#"{{"key":" game.bin ","title":"Game {i}","startedAt":0,"startedAt":{start},"durationMs":1}}"#)
        }).collect();
        let raw = format!("[{}]", rows.join(","));
        let archive = json!({"prefs":{
            "activity.log.v1":{"type":"string","value":raw},
            "play/game.bin":{"type":"long","value":played},
            "plays/game.bin":{"type":"long","value":plays}
        }});
        let mut prefs = Prefs::default();
        prefs.set("activity.log.v1", r#"[{"key":"old","startedAt":1,"durationMs":1}]"#);
        prefs.restore(archive.to_string().as_bytes()).unwrap();
        let mut entry = Entry::collection("game.bin", "Live");
        entry.last_played = live.unwrap_or_default();
        let summary = Summary::new(&prefs, |_| live.map(|_| &entry));
        prop_assert_eq!(summary.recent.len(), starts.len());
        prop_assert_eq!(summary.sessions, plays.max(starts.len() as i64));
        for (i, row) in summary.recent.iter().enumerate() {
            prop_assert_eq!(row.key.as_str(), "game.bin");
            prop_assert_eq!(&row.title, &format!("Game {i}"));
            prop_assert_eq!(row.started_at, starts[i]);
            prop_assert_eq!(row.duration_ms, 1);
        }
        let expected = starts.iter().copied().chain([played]).chain(live).max().unwrap();
        prop_assert_eq!(summary.games[0].last, expected);
        let title = if live.is_some() { "Live" } else if starts.is_empty() { "game" } else { "Game 0" };
        prop_assert_eq!(&summary.games[0].title, &title);
    }
}
