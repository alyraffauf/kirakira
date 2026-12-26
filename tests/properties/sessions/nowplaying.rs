use super::*;
use crate::{library::prefs::Prefs, sessions::now::*};
use std::collections::HashSet;
fn app(i: usize) -> String {
    match i {
        10 => SELF.into(),
        11 => "malformed".into(),
        _ => format!("org.test.pkg{i}"),
    }
}
fn verify(playing: &Playing) {
    assert!(playing.list().len() <= MAX);
    let mut keys = HashSet::new();
    let mut pkgs = HashSet::new();
    let incoming = app(2);
    for s in playing.list() {
        assert!(keys.insert(&s.key) && pkgs.insert(&s.pkg) && s.generation >= 1);
        assert!(package(&s.pkg) && s.pkg != SELF);
        assert!(s.companion_pkgs.len() <= MAX_APPS);
        let mut seen = HashSet::new();
        for p in &s.companion_pkgs {
            assert!(seen.insert(p) && package(p) && p != SELF && p != &s.pkg);
        }
        for p in s.targets(true, playing.list(), &[&incoming]) {
            assert!(p != SELF && p != incoming);
            assert!(
                playing
                    .list()
                    .iter()
                    .filter(|r| r.key != s.key)
                    .all(|r| r.packages().all(|v| v != &p))
            );
        }
    }
}
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Op {
    Launch,
    Resume,
    App,
    RecordApp,
    Suspend,
    Snapshot,
    Prune,
    Remove,
    Reload,
    Reboot,
}

fn operation() -> impl Strategy<Value = Op> {
    prop_oneof![
        2 => Just(Op::Launch),
        1 => Just(Op::Resume),
        1 => Just(Op::App),
        1 => Just(Op::RecordApp),
        1 => Just(Op::Suspend),
        1 => Just(Op::Snapshot),
        1 => Just(Op::Prune),
        1 => Just(Op::Remove),
        1 => Just(Op::Reload),
        1 => Just(Op::Reboot),
    ]
}

fn replay(steps: Vec<(Op, usize, usize)>) {
    let mut p = Prefs::default();
    let mut live = Playing::load(&mut p, 12);
    let mut snapshot = Vec::new();
    for (t, (op, i, j)) in steps.into_iter().enumerate() {
        let key = format!("system/{i}");
        let pkg = app(j);
        let time = t as i64 + 1;
        match op {
            Op::Launch | Op::Resume | Op::App => {
                let old = live.find(&key).filter(|s| s.pkg == pkg).cloned();
                let fresh = op != Op::Resume;
                let item = Session {
                    key: key.clone(),
                    pkg,
                    title: format!("Game {i}"),
                    started_ms: time,
                    rom: op != Op::App,
                    ..Default::default()
                };
                assert_eq!(live.launch(item, fresh), j < 10);
                if j < 10 {
                    let new = &live.list()[0];
                    assert_eq!(new.key, key);
                    if !fresh && let Some(old) = old {
                        assert_eq!(new.started_ms, old.started_ms);
                        assert_eq!(new.companion_pkgs, old.companion_pkgs);
                        assert!(!live.generation_matches(&old));
                    } else {
                        assert!(new.companion_pkgs.is_empty());
                    }
                }
            }
            Op::RecordApp => {
                live.record_app(&key, &pkg);
            }
            Op::Suspend => live.suspend(&key, time),
            Op::Snapshot => snapshot = live.list().to_vec(),
            Op::Prune => {
                let alive = (0..10).filter(|n| (n + i + j) % 3 > 0).map(app).collect();
                let before = live.list().to_vec();
                let removed = live.prune(&snapshot, &alive);
                for s in &before {
                    let valid = snapshot
                        .iter()
                        .any(|old| s.key == old.key && s.generation == old.generation);
                    if !valid {
                        assert_eq!(live.find(&s.key), Some(s));
                    } else if !alive.contains(&s.pkg) {
                        assert!(live.find(&s.key).is_none());
                        assert!(removed.iter().any(|old| old.key == s.key));
                    } else {
                        let current = live.find(&s.key).unwrap();
                        let mut expected = s.companion_pkgs.clone();
                        expected.retain(|app| alive.contains(app));
                        assert_eq!(
                            current.generation != s.generation,
                            expected != s.companion_pkgs
                        );
                        assert_eq!(current.companion_pkgs, expected);
                    }
                }
            }
            Op::Remove => {
                if let Some(old) = snapshot.iter().find(|s| s.key == key) {
                    let valid = live
                        .list()
                        .iter()
                        .any(|s| s.key == old.key && s.generation == old.generation);
                    assert_eq!(live.remove(old), valid);
                }
            }
            Op::Reload => {
                let before = live.list().to_vec();
                live.save(&mut p);
                live = Playing::load(&mut p, 12);
                assert_eq!(live.list(), before);
                // A process restart invalidates all outstanding asynchronous probes.
                snapshot.clear();
            }
            Op::Reboot => {
                live.save(&mut p);
                let reset = Playing::load(&mut p, 13);
                assert!(reset.list().is_empty());
                live = Playing::load(&mut p, 12);
                snapshot.clear();
            }
        }
        verify(&live);
    }
}
proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn stale_snapshot_can_never_close_a_relaunched_session(
        steps in prop::collection::vec((operation(), 0usize..9, 0usize..12), 1..100)
    ) {
        replay(steps);
    }

    #[test]
    fn reopening_an_app_does_not_evict_another_or_invalidate_a_snapshot(
        opens in prop::collection::vec(0usize..18, 3..=8),
    ) {
        let mut playing = Playing::default();
        playing.launch(Session {
            key: "game".into(), title: "Game".into(), pkg: "app.player".into(),
            companion: true, ..Default::default()
        }, true);
        let mut expected = vec![];
        for id in (0..12).chain(opens) {
            let pkg = format!("app.guide{id}");
            let generation = playing.list()[0].generation;
            let added = !expected.contains(&pkg);
            prop_assert_eq!(playing.record_app("game", &pkg), added);
            if added {
                expected.push(pkg);
                expected.drain(..expected.len().saturating_sub(12));
            }
            let current = &playing.list()[0];
            prop_assert_eq!(&current.companion_pkgs, &expected);
            prop_assert_eq!(current.generation != generation, added);
        }
    }

    #[test]
    fn external_task_updates_preserve_the_game_until_newer_activity_replaces_it(
        reports in prop::collection::vec((1i32..=3, 0i32..=2), 3..=8)
    ) {
        let mut playing = Playing::default();
        use crate::sessions::now::SessionOrigin;
        let mut report = Session {
            key: "sys/first".into(), title: "First".into(), pkg: "app.player".into(),
            started_ms: 1000, suspended_ms: 1000, origin: SessionOrigin::external(1, 0, 100), ..Default::default()
        };
        prop_assert!(playing.adopt(report.clone()));
        prop_assert!(playing.record_app(&report.key, "app.guide"));
        let mut shown = playing.snapshot();
        prop_assert!(playing.launch(Session {
            key: "sys/other".into(), title: "Other".into(), pkg: "app.other".into(),
            ..Default::default()
        }, true), "session launch failed");
        prop_assert_eq!(playing.refresh_selection(&mut shown, 0), Some(1));
        prop_assert_eq!(shown[1].companion_pkgs.as_slice(), ["app.guide"]);
        let mut expected = shown.clone();
        for (task, display) in reports {
            let moved = (task, display) != (report.task_id().unwrap(), report.display_id().unwrap());
            report.origin = SessionOrigin::external(task, display, report.last_active_ms() + 1);
            report.started_ms += 1;
            report.suspended_ms += 1;
            prop_assert_eq!(playing.adopt(report.clone()), moved);
            let current = &mut expected[1];
            current.origin = SessionOrigin::External {
                task_id: Some(task), display_id: Some(display), last_active_ms: current.last_active_ms() + 1,
            };
            let generation = playing.list()[1].generation;
            prop_assert_eq!(generation != current.generation, moved);
            current.generation = generation;
            prop_assert_eq!(playing.list(), expected.as_slice());
        }
        report.key = "sys/second".into();
        report.title = "Second".into();
        prop_assert!(!playing.adopt(report.clone()));
        let task = report.task_id().unwrap();
        let display = report.display_id().unwrap();
        report.origin = SessionOrigin::external(task, display, report.last_active_ms() + 1);
        prop_assert!(playing.adopt(report.clone()));
        prop_assert_eq!(playing.refresh_selection(&mut shown, 0), Some(1));
        prop_assert_eq!(shown[0].key.as_str(), "sys/second");
        prop_assert!(shown[0].companion_pkgs.is_empty());
        prop_assert_eq!(&shown[1], &expected[0]);
        prop_assert!(playing.dismiss(&shown[0], 200));
        report.origin = SessionOrigin::external(task, display, 200);
        prop_assert!(!playing.adopt(report.clone()));
        report.origin = SessionOrigin::external(task, display, 201);
        prop_assert!(playing.adopt(report));

        // Changing the emulator does not change which title the user selected.
        prop_assert!(playing.launch(Session { pkg: "app.alternate".into(), ..shown[1].clone() }, true), "session launch failed");
        prop_assert_eq!(playing.refresh_selection(&mut shown, 1), Some(0));
    }
}
