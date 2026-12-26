use super::*;
use crate::sessions::{
    now::{Playing, SELF, Session},
    tracking::{Probe, Snapshot, running},
};
use std::collections::HashSet;

#[test]
fn only_confirmed_absence_removes_an_external_task_with_a_live_process() {
    let browser = crate::testing::home(false).b;
    let reports = [
        (
            true,
            r#"{"complete":true,"tasks":[{"pkg":"town.aly.kirakira","id":1}]}"#,
        ),
        (
            false,
            r#"{"complete":false,"tasks":[{"pkg":"town.aly.kirakira","id":1}]}"#,
        ),
        (false, r#"{"complete":true,"tasks":[]}"#),
        (
            false,
            r#"{"complete":true,"tasks":[{"pkg":"town.aly.kirakira","id":1},{"pkg":"player.game","id":7}]}"#,
        ),
        (
            false,
            r#"{"complete":true,"tasks":[{"pkg":"town.aly.kirakira","id":1},{"pkg":"other.app","id":8}]}"#,
        ),
        (false, ""),
    ];
    for (absent, first) in reports {
        for (confirmed, second) in reports {
            let mut playing = Playing::default();
            assert!(playing.adopt(Session {
                key: "system/game".into(),
                title: "Game".into(),
                pkg: "player.game".into(),
                origin: crate::sessions::now::SessionOrigin::external(8, 0, 1000),
                ..Default::default()
            }));
            let before = playing.snapshot();
            let mut replies = [first, second].into_iter();
            let probe = Probe::capture(before.clone(), SELF, || Snapshot::parse(replies.next()?));
            probe.reconcile(
                &mut playing,
                &browser,
                HashSet::from(["player.game".into()]),
            );
            let expected = if absent && confirmed { vec![] } else { before };
            assert_eq!(playing.list(), expected, "{first} then {second}");
        }
    }
}

#[test]
fn resume_prefers_the_focused_task_then_a_visible_one_then_the_most_recent() {
    use crate::library::{browser::Browser, prefs::Prefs, scan::Scan};

    let mut prefs = Prefs::default();
    let mut browser = Browser::new(&mut prefs);
    let mut scan = Scan::default();
    scan.catalog
        .packages
        .insert("PLAYER".into(), vec!["player.game/.Main".into()]);
    browser.install(scan, &mut prefs, false);

    for (focused, visible, expected) in [(true, true, 1), (false, true, 2), (false, false, 3)] {
        let report = format!(
            r#"{{"elapsed":500,"tasks":[
            {{"pkg":"player.game","id":2,"lastActive":200,"visible":{visible}}},
            {{"pkg":"player.game","id":3,"lastActive":300}},
            {{"pkg":"player.game","id":1,"lastActive":100,"focused":{focused}}}
        ]}}"#
        );
        let probe = Probe::capture(vec![], SELF, || Snapshot::parse(&report));
        let alive = HashSet::from(["player.game".into()]);
        let tasks = probe
            .reconcile(&mut Playing::default(), &browser, alive)
            .unwrap()
            .resolve(500);
        assert_eq!(tasks.len(), 1);
        assert_eq!(tasks[0].task_id(), Some(expected));
    }
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn process_checks_cover_recent_tasks_in_the_current_profile(
        tasks in prop::collection::vec((0usize..5, 0..4u8, 0..4u8), 1..=8),
        processes in prop::collection::vec((0usize..5, 0..3u32, any::<bool>()), 1..=8),
        profile in 0..3u32,
    ) {
        let mut recent = HashSet::new();
        let mut rows = vec![];
        for (index, (app, age, state)) in tasks.into_iter().enumerate() {
            let pkg = format!("player.app{app}");
            let (last, fresh) = [(0, false), (399_999, false), (400_000, true), (400_001, true)][age as usize];
            let visible = state & 1 != 0;
            let focused = state & 2 != 0;
            rows.push(format!(
                r#"{{"pkg":"{pkg}","id":{},"lastActive":{last},"visible":{visible},"focused":{focused}}}"#,
                index + 1
            ));
            if fresh || visible || focused {
                recent.insert(pkg);
            }
        }
        let raw = format!(r#"{{"elapsed":1000000,"tasks":[{}]}}"#, rows.join(","));
        let probe = Probe::capture(vec![], SELF, || Snapshot::parse(&raw));
        let wanted = probe.packages();
        prop_assert_eq!(&wanted, &recent);
        let mut ps = String::from("UID ARGS\n");
        let mut expected = HashSet::new();
        for (app, user, service) in processes {
            let pkg = format!("player.app{app}");
            let uid = user * 100_000 + 10_000 + app as u32;
            let suffix = if service { ":service" } else { "" };
            ps.push_str(&format!("{uid} {pkg}{suffix}\n"));
            if user == profile && recent.contains(&pkg) {
                expected.insert(pkg);
            }
        }
        prop_assert_eq!(running(&ps, profile, &wanted), Some(expected));
    }
}
