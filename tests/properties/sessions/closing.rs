use super::*;
use crate::sessions::now::{Playing, Session, close};
use std::collections::HashSet;

const PACKAGES: [&str; 8] = [
    "player.a",
    "player.b",
    "player.c",
    "player.d",
    "player.e",
    "player.f",
    "app.guide",
    "app.chat",
];

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn close_respects_every_surviving_owner(
        games in prop::collection::vec((any::<u8>(), any::<u8>(), any::<bool>()), 1..=6),
        failures in any::<u8>(),
        stale in any::<u8>(),
        companions in any::<bool>(),
        mode in 0..3,
        target in any::<prop::sample::Index>(),
    ) {
        // A game may open any later package. This gives the model an ownership
        // order independent of the order in which the user launched the games.
        let mut playing = Playing::default();
        let mut launch_order: Vec<_> = (0..games.len()).collect();
        launch_order.sort_by_key(|&i| games[i].0);
        for i in launch_order {
            let (_, apps, rom) = games[i];
            let key = if rom {
                format!("system/game{i}")
            } else {
                format!("app:{0}/{0}.Main", PACKAGES[i])
            };
            prop_assert!(playing.launch(Session {
                key: key.clone(), title: key.clone(), pkg: PACKAGES[i].into(),
                companion: true, rom, ..Default::default()
            }, true), "session launch failed");
            for (j, pkg) in PACKAGES.iter().enumerate().skip(i + 1) {
                if apps & (1 << j) != 0 {
                    prop_assert!(playing.record_app(&key, pkg));
                }
            }
            if mode == 0 && stale & (1 << i) != 0 {
                prop_assert!(playing.record_app(&key, "app.exited"));
            }
        }
        let shown = playing.snapshot();
        let incoming = PACKAGES[target.index(PACKAGES.len())];
        let mut protected = vec![];
        let requested = match mode {
            0 => {
                let alive = PACKAGES.map(String::from).into_iter().collect();
                playing.prune(&shown, &alive);
                shown
            }
            1 => vec![shown[target.index(shown.len())].clone()],
            _ => {
                protected.push(incoming);
                shown.into_iter().filter(|s| s.rom && s.pkg != incoming).collect()
            }
        };
        let all = playing.snapshot();
        let succeeds = |pkg: &str| {
            let index = PACKAGES.iter().position(|&p| p == pkg).unwrap();
            failures & (1 << index) == 0
        };
        let mut needed: HashSet<_> = protected.iter().copied().collect();
        let mut attempts = vec![];
        let mut closed = vec![];
        let mut failed = 0;
        let mut associated = HashSet::new();
        for &pkg in &PACKAGES[..games.len()] {
            let session = all.iter().find(|s| s.pkg == pkg).unwrap();
            if requested.contains(session) {
                if !needed.contains(pkg) {
                    attempts.push(pkg);
                    if succeeds(pkg) {
                        closed.push(session.clone());
                        associated.extend(session.companion_pkgs.iter().map(String::as_str));
                        continue;
                    }
                }
                failed += 1;
            }
            needed.extend(session.companion_pkgs.iter().map(String::as_str));
        }
        let primary_count = attempts.len();
        let mut apps = vec![];
        if companions {
            for &pkg in &PACKAGES[games.len()..] {
                if associated.contains(pkg) && !needed.contains(pkg) {
                    attempts.push(pkg);
                    if succeeds(pkg) {
                        apps.push(pkg);
                    }
                }
            }
        }
        let mut commands = vec![];
        let mut result = close(&requested, &all, companions, &protected, |pkg| {
            commands.push(pkg.to_owned());
            succeeds(pkg)
        });
        prop_assert_eq!(commands.len(), attempts.len(), "{:?} vs {:?}", commands, attempts);
        commands[..primary_count].sort();
        commands[primary_count..].sort();
        attempts[primary_count..].sort();
        result.games.sort_by(|a, b| a.pkg.cmp(&b.pkg));
        apps.sort();
        result.companions.sort();
        prop_assert_eq!(commands, attempts);
        prop_assert_eq!(result.games, closed);
        prop_assert_eq!(result.failed, failed);
        prop_assert_eq!(result.companions, apps);
    }
}
