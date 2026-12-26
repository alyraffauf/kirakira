//! Model the installed set, ES-DE preferences and local overrides separately.
use super::*;
use crate::{
    library::{
        catalog::{Catalog, Command, Platform},
        entry::{Component, Entry},
        prefs::Prefs,
        storage::Storage,
    },
    players::{
        self, Installed,
        intent::{self, Extra, Intent},
        stream,
    },
};
use std::sync::Arc;
const PLAYERS: [&str; 5] = ["GenericA", "GenericB", "Steam", "Desktop", "Epic"];
const FILES: [&str; 6] = [
    "Normal.bin",
    "Portal 2.steam",
    "Half-Life.steamappid",
    "WinApp.desktop",
    "Secret of Mana.bin",
    "Password Game.steam",
];
const ALT: [Option<usize>; 6] = [None, None, Some(1), None, Some(0), Some(5)];
fn dedicated(i: usize) -> Option<usize> {
    match i {
        1 | 2 | 5 => Some(2),
        3 => Some(3),
        _ => None,
    }
}
fn compatible(i: usize, j: usize) -> bool {
    j < 2 || dedicated(i) == Some(j)
}
#[derive(Clone)]
struct Model {
    installed: u8,
    preferred: Option<usize>,
    local: [Option<usize>; 7],
}
impl Model {
    fn has(&self, j: usize) -> bool {
        self.installed & (1 << j) != 0
    }
    fn winner(&self, i: usize) -> Option<usize> {
        let accept = |j: &usize| i == 6 || compatible(i, *j);
        if let Some(p) = self.local[i]
            .filter(accept)
            .or_else(|| self.local[6].filter(accept))
        {
            return Some(p);
        }
        if i < 6
            && let Some(p) = ALT[i]
        {
            return (p < 5).then_some(p);
        }
        if self.preferred == Some(5) {
            return None;
        }
        if let Some(p) = self.preferred.filter(accept) {
            return Some(p);
        }
        if let Some(p) = dedicated(i) {
            return Some(p);
        }
        (0..5).filter(accept).find(|&j| self.has(j)).or(Some(0))
    }
}
fn entries(s: &Platform) -> Vec<Entry> {
    let sys = Arc::new(s.clone());
    let mut games: Vec<_> = FILES
        .iter()
        .enumerate()
        .map(|(i, path)| {
            let mut fields = Default::default();
            if let Some(j) = ALT[i] {
                fields = crate::library::entry::Fields::from([(
                    "altemulator".into(),
                    PLAYERS.get(j).unwrap_or(&"Deleted").to_string(),
                )]);
            }
            Entry::game(sys.clone(), path.into(), path, fields)
        })
        .collect();
    games.push(Entry::system_folder(sys));
    games
}
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Op {
    SetDefault,
    ClearDefault,
    SetGame,
    ClearGame,
    Prefer,
    ClearPreferred,
    ToggleInstalled,
    Removed,
    Invalid,
    RoundTrip,
}

fn operation() -> impl Strategy<Value = Op> {
    prop_oneof![
        Just(Op::SetDefault),
        Just(Op::ClearDefault),
        Just(Op::SetGame),
        Just(Op::ClearGame),
        Just(Op::Prefer),
        Just(Op::ClearPreferred),
        Just(Op::ToggleInstalled),
        Just(Op::Removed),
        Just(Op::Invalid),
        Just(Op::RoundTrip),
    ]
}

fn replay(initial: u8, history: Vec<(Op, usize, usize)>) {
    let mut cat = Catalog {
        systems: Default::default(),
        packages: Default::default(),
        warnings: vec![],
    };
    let mut s = Platform::new("test", "Gaming", "test", ".bin .desktop .steam .steamappid");
    for (i, player) in PLAYERS.into_iter().enumerate() {
        let args = match i {
            2 => "%EXTRA_game_source%=STEAM %EXTRA_game_id%=%ROM%",
            3 => "%EXTRA_shortcut_path%=%ROM%",
            4 => "%EXTRA_game_source%=EPIC %EXTRA_game_id%=%ROM%",
            _ => "%DATA%=%ROMSAF%",
        };
        s.add_command(Command::parse(
            player,
            &format!("%EMULATOR_{player}% {args}"),
        ));
        cat.packages
            .insert(player.into(), vec![format!("org.test.p{i}/.Main")]);
    }
    let mut model = Model {
        installed: initial,
        preferred: None,
        local: [None; 7],
    };
    let mut prefs = Prefs::default();
    let mut game = entries(&s);
    for (op, i, j) in history {
        match op {
            Op::SetDefault | Op::ClearDefault | Op::SetGame | Op::ClearGame => {
                let n = if matches!(op, Op::SetDefault | Op::ClearDefault) {
                    6
                } else {
                    i
                };
                model.local[n] = (matches!(op, Op::SetDefault | Op::SetGame)).then_some(j);
                players::choose(&mut prefs, &game[n], model.local[n].map(|k| PLAYERS[k]));
            }
            Op::Prefer | Op::ClearPreferred => {
                model.preferred = (op == Op::Prefer).then_some(if j == 4 { 5 } else { j });
                s.preferred = model
                    .preferred
                    .map(|k| PLAYERS.get(k).unwrap_or(&"Deleted").to_string());
                game = entries(&s);
            }
            Op::ToggleInstalled => model.installed ^= 1 << j,
            Op::Removed | Op::Invalid => {
                let n = if j % 2 == 0 { 6 } else { i };
                model.local[n] = None;
                let key = players::preference(&game[n]);
                if op == Op::Removed {
                    prefs.set(key, "Removed");
                } else {
                    prefs.set(key, 137);
                }
            }
            Op::RoundTrip => {
                // A damaged preference must not silently be converted into an emulator.
                if let Ok(bytes) = prefs.export() {
                    let mut fresh = Prefs::default();
                    fresh.restore(&bytes).unwrap();
                    prefs = fresh;
                }
            }
        }
        let installed = Installed(
            (0..5)
                .filter(|&k| model.has(k))
                .map(|k| Component::parse(&format!("org.test.p{k}/.Main")).unwrap())
                .collect(),
        );
        for (n, e) in game.iter().enumerate() {
            let actual = installed.player(&cat, &prefs, e).map(|c| c.label.as_str());
            assert_eq!(actual, model.winner(n).map(|k| PLAYERS[k]), "{}", e.title);
            let options = installed.options(&cat, &prefs, e);
            let mut inherited = model.clone();
            inherited.local[n] = None;
            assert_eq!(options[0].id, None);
            assert_eq!(
                options[0].installed,
                inherited.winner(n).is_some_and(|k| model.has(k))
            );
            assert_eq!(options.iter().filter(|c| c.active).count(), 1);
            let explicit = model.local[n].filter(|&k| n == 6 || compatible(n, k));
            assert_eq!(
                options.iter().find(|c| c.active).unwrap().id.as_deref(),
                explicit.map(|k| PLAYERS[k])
            );
            let mut allowed: Vec<_> = (0..5).filter(|&k| n == 6 || compatible(n, k)).collect();
            allowed.sort_by_key(|&k| !model.has(k));
            assert_eq!(
                options
                    .iter()
                    .skip(1)
                    .map(|c| (c.id.as_deref(), c.installed))
                    .collect::<Vec<_>>(),
                allowed
                    .iter()
                    .map(|&k| (Some(PLAYERS[k]), model.has(k)))
                    .collect::<Vec<_>>()
            );
        }
    }
}
proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn player_selection_and_picker_order(
        mask in 0u8..32,
        steps in prop::collection::vec((operation(), 0usize..6, 0usize..5), 1..30)
    ) {
        replay(mask, steps);
    }
}

#[test]
fn unlabelled_xml_commands_remain_selectable_and_clearable() {
    for attr in [
        "",
        r#" label="""#,
        r#" label=" &#9; ""#,
        r#" label="&#160;""#,
    ] {
        let dir = tempfile::tempdir().unwrap();
        let config = dir.path().join("ES-DE/custom_systems");
        std::fs::create_dir_all(&config).unwrap();
        let xml = format!(
            r#"<system><name>test</name><extension>.rom</extension>
                <command{attr}>%EMULATOR_FIRST%</command>
                <command label="Other">%EMULATOR_OTHER%</command>
            </system>"#
        );
        std::fs::write(config.join("es_systems.xml"), xml).unwrap();
        let mut catalog = Catalog::load(&[dir.path().into()], None);
        assert!(catalog.warnings.is_empty());
        let targets = ["org.one/.Main", "org.two/.Main", "org.other/.Main"]
            .map(|s| Component::parse(s).unwrap());
        catalog.packages.insert(
            "FIRST".into(),
            targets[..2].iter().map(Component::legacy).collect(),
        );
        catalog
            .packages
            .insert("OTHER".into(), vec![targets[2].legacy()]);
        let mut system = catalog.systems["test"].clone();
        Arc::make_mut(&mut system).preferred = Some("Other".into());
        let path = dir.path().join("Test.rom");
        std::fs::write(&path, b"").unwrap();
        let game = Entry::game(system, path, "Test.rom", Default::default());
        check_volume_choices(&catalog, game, &targets);
    }
}

fn check_volume_choices(catalog: &Catalog, mut game: Entry, targets: &[Component; 3]) {
    for mask in 0..8 {
        let present = |index: usize| (mask & (1 << index) != 0).then_some(&targets[index]);
        let first = present(0).or(present(1));
        let other = present(2);
        let mut installed = Installed((0..3).filter_map(present).cloned().collect());
        // The package alone does not make its launch activity available.
        installed
            .0
            .insert(Component::parse("org.one/.Settings").unwrap());
        // A blank default on an extra volume must not inherit the first volume's player.
        let auto = if first.is_none() && other.is_some() {
            "Other"
        } else {
            "Default"
        };
        for (root, inherited) in [
            ("", Some(auto)),
            ("Default", Some("Default")),
            ("Other", Some("Other")),
            ("Gone", None),
        ] {
            game.game_mut().unwrap().player = Some(root.into());
            let mut prefs = Prefs::default();
            for choice in [Some("Other"), Some("Default"), None] {
                players::choose(&mut prefs, &game, choice);
                let options = installed.options(catalog, &prefs, &game);
                assert_eq!(
                    options.iter().find(|row| row.active).unwrap().id.as_deref(),
                    choice
                );
                let expected = choice.or(inherited);
                assert_eq!(
                    installed
                        .player(catalog, &prefs, &game)
                        .map(|c| c.label.as_str()),
                    expected
                );
                let launch =
                    installed.intent(catalog, &prefs, &game, &Storage::default(), "org.test");
                match expected.and_then(|label| if label == "Default" { first } else { other }) {
                    Some(target) => assert_eq!(launch.unwrap().component.as_ref(), Some(target)),
                    None => assert!(launch.is_err()),
                }
            }
        }
    }
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn moonlight_titles_stay_literal_across_shortcut_formats(
        title in "[0-9A-Za-z :|=#+,.星]{0,25}",
        separator in prop::sample::select(vec!["\n", "\r\n", "\r"]),
    ) {
        let app = if title.trim().is_empty() { "Fallback" } else { title.trim() };
        let expected = std::collections::BTreeMap::from([
            ("Name".into(), Extra::String("Studio".into())),
            ("AppName".into(), Extra::String(app.into())),
        ]);
        for input in [
            format!("Studio|{title}"),
            format!("Name: Studio{separator}AppName: {title}"),
            format!("\u{feff}Name=Studio{separator}AppName={title}"),
            format!(r#"{{"name":"Studio","AppName":"{title}"}}"#),
        ] {
            let mut launch = Intent::default();
            stream::moonlight(&mut launch, &input, "Fallback").unwrap();
            prop_assert_eq!(&launch.extras, &expected, "input {:?}", input);
        }
    }

    #[test]
    fn gamehub_preserves_numeric_id_range_and_variant_types(
        id in prop_oneof![1i64..=i64::from(i32::MAX), -2i64..=1, 2_147_483_646i64..=2_147_483_649],
        separator in prop::sample::select(vec!["\n", "\r\n", "\r"]),
        auto_start in any::<bool>(),
    ) {
        let valid = i32::try_from(id).ok().filter(|id| *id > 0);
        for (target, action, expected) in [
            ("com.xiaoji.egggame/.Play", intent::VIEW, valid.map(Extra::Int)),
            ("gamehub.lite/.Play", "gamehub.lite.LAUNCH_GAME", valid.map(|id| Extra::String(id.to_string()))),
        ] {
            for (input, auto) in [
                (id.to_string(), true),
                (format!("steamAppId={id}{separator}autoStart={auto_start}"), auto_start),
                (format!(r#"{{"steam_app_id":{id},"autoStart":{auto_start}}}"#), auto_start),
            ] {
                let mut launch = Intent::view(Component::parse(target).unwrap());
                let result = stream::gamehub(&mut launch, &input, "My Game");
                let Some(typed) = &expected else {
                    prop_assert!(result.is_err(), "input {:?}", input);
                    continue;
                };
                result.unwrap();
                prop_assert_eq!(launch.action, action);
                prop_assert_eq!(&launch.extras["steamAppId"], typed);
                prop_assert_eq!(&launch.extras["autoStartGame"], &Extra::Boolean(auto));
                prop_assert_eq!(&launch.extras["localAppName"], &Extra::String("My Game".into()));
            }
        }
    }
}

#[test]
fn bundled_shortcuts_route_the_selected_file_to_the_chosen_player() {
    let dir = tempfile::tempdir().unwrap();
    let catalog = Catalog::default();
    let installed = Installed(
        catalog
            .packages
            .values()
            .flatten()
            .filter_map(|s| Component::parse(s))
            .collect(),
    );
    let launch = |file: &str, input: &str, choice: Option<&str>| {
        let path = dir.path().join(file);
        std::fs::write(&path, input).unwrap();
        let system = if file.ends_with(".steam") {
            "steam"
        } else {
            "windows"
        };
        let game = Entry::game(
            catalog.systems[system].clone(),
            path,
            file,
            Default::default(),
        );
        let mut prefs = Prefs::default();
        players::choose(&mut prefs, &game, choice);
        installed
            .intent(&catalog, &prefs, &game, &Storage::default(), "org.test")
            .unwrap()
    };
    let steam = launch("Test.steam", "42", None);
    assert_eq!(steam.package(), "app.gamenative");
    assert_eq!(steam.extras["app_id"], Extra::Int(42));
    let hub = launch("Test.steam", "42", Some("GameHub"));
    assert_eq!(hub.package(), "com.xiaoji.egggame");
    assert_eq!(hub.extras["steamAppId"], Extra::Int(42));
    let local = launch("Test.gamehub", "id=9", None);
    assert_eq!(
        local.extras["localPkg"],
        Extra::String("xj.gamehub.game9".into())
    );

    for (file, choice, package) in [
        ("Test.artemis", None, "com.limelight.noir"),
        ("Test.artemis", Some("Moonlight"), "com.limelight"),
        ("Test.moonlight", None, "com.limelight"),
        ("Test.moonlight", Some("Artemis"), "com.limelight.noir"),
    ] {
        let stream = launch(file, "PC|2048", choice);
        assert_eq!(stream.package(), package);
        assert_eq!(stream.extras["AppName"], Extra::String("2048".into()));
    }
    let moonlight = launch("Test.moonlight", "Name=PC\nHDR=true", None);
    assert_eq!(moonlight.package(), "com.limelight");
    assert_eq!(moonlight.extras["HDR"], Extra::Boolean(true));

    let desktop = "One, 100% %ROM% #2.desktop";
    let winlator = launch(desktop, "", None);
    assert_eq!(winlator.package(), "com.winlator");
    assert_eq!(
        winlator.extras["shortcut_path"],
        Extra::String(dir.path().join(desktop).to_str().unwrap().into())
    );
}
