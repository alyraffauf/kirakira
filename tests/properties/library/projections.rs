use super::*;
use crate::{
    library::{
        browser::{Browser, Destination, Location, Pickup, Placement, SurfaceFocus, Tab},
        prefs::Prefs,
        scan::Scan,
        search::Filter,
        shelf::{HOME, SETTINGS, TRAY, TRAY_SIZE},
    },
    testing::example,
};
use proptest::sample::Index;

#[derive(Clone, Debug)]
enum Edit {
    Card,
    Package,
    Hide,
    Pin(bool, Index),
    Replace(Index),
    Shift(Index, bool),
    Move(Index, Index, bool),
    Restart,
}

fn edit() -> impl Strategy<Value = Edit> {
    prop_oneof![
        Just(Edit::Card),
        Just(Edit::Package),
        Just(Edit::Hide),
        any::<Index>().prop_map(Edit::Replace),
        (any::<bool>(), any::<Index>()).prop_map(|(tray, key)| Edit::Pin(tray, key)),
        (any::<Index>(), any::<bool>()).prop_map(|(from, right)| Edit::Shift(from, right)),
        (any::<Index>(), any::<Index>(), any::<bool>())
            .prop_map(|(from, to, save)| Edit::Move(from, to, save)),
        Just(Edit::Restart),
    ]
}

fn scan(card: bool, package: bool) -> Scan {
    example(if card { 3 } else { 2 }, 1, if package { 2 } else { 1 })
}

fn slot(row: &[&str], key: &str) -> usize {
    row.iter().position(|&item| item == key).unwrap()
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn home_and_tray_preserve_slots_and_focus(
        edits in prop::collection::vec(edit(), 3..=8),
        grid_focus in any::<Index>(),
        tray_focus in any::<Index>(),
    ) {
        let data = scan(true, true);
        let [first, second, removable] = std::array::from_fn(|i| data.games[i].key.as_str());
        let app = data.apps[0].key.as_str();
        let optional = data.apps[1].key.as_str();
        let shortcuts = [first, second, app, SETTINGS];
        // Keep a permanent tile alongside Settings so hiding every system
        // does not introduce the temporary setup action into this layout.
        let appearance = crate::library::entry::Setting::Appearance.key();
        let mut home = vec!["sys0", "sys1", "sys2", SETTINGS, removable, optional, appearance];
        let mut tray = vec![removable, optional, first, app, second, "sys1", "sys2", SETTINGS];
        let mut card = true;
        let mut package = true;
        let mut hidden = false;
        let mut prefs = Prefs::default();
        let mut browser = Browser::new(&mut prefs);
        browser.install(scan(card, package), &mut prefs, false);
        for key in [removable, optional, appearance] {
            browser.edit_shelf(|s| s.add(HOME, key));
        }
        for key in &tray {
            browser.edit_shelf(|s| s.add(TRAY, key));
        }
        browser.save_shelf(&mut prefs);
        browser.visit(Location::Search(Filter { achievements: true, ..Default::default() }, None));
        browser.visit(Location::Tab(Tab::Home));
        let mut cursor = grid_focus.index(home.len());
        let mut quick = Some(tray[tray_focus.index(tray.len())]);
        browser.go(cursor);
        browser.focus_surface(quick.map(|key| slot(&tray, key)).map_or(SurfaceFocus::Grid, SurfaceFocus::Tray));
        let mut grid = home.clone();
        let mut dock = tray.clone();

        for edit in edits {
            let mut selected = grid[cursor];
            match edit {
                Edit::Card => {
                    card = !card;
                    browser.install(scan(card, package), &mut prefs, false);
                }
                Edit::Package => {
                    package = !package;
                    let replacements = package.then(|| data.apps[1].clone()).into_iter().collect();
                    prop_assert!(browser.replace_apps(
                        &["net.example.app1".to_owned()].into(), replacements, &mut prefs,
                    ));
                }
                Edit::Hide => {
                    hidden = !hidden;
                    if !hidden { tray.retain(|&key| key != "sys1"); }
                    browser.show_system(&mut prefs, "sys1", !hidden);
                }
                Edit::Pin(to_tray, index) => {
                    let key = shortcuts[index.index(shortcuts.len())];
                    let (row, saved) = if to_tray { (TRAY, &mut tray) } else { (HOME, &mut home) };
                    let pin = !saved.contains(&key);
                    if !pin {
                        saved.retain(|&item| item != key);
                    } else if !to_tray || saved.len() < TRAY_SIZE {
                        saved.push(key);
                    }
                    browser.set_pin(&mut prefs, row, key, pin);
                }
                Edit::Replace(index) if tray.len() == TRAY_SIZE && !tray.contains(&"sys0") => {
                    let old = index.index(tray.len());
                    let outgoing = tray[old];
                    prop_assert!(!browser.transfer(&mut prefs, "sys0", Destination::Row(TRAY)));
                    prop_assert!(browser.transfer(&mut prefs, "sys0", Destination::ReplaceTray(outgoing)));
                    if !home.contains(&outgoing) {
                        home.push(outgoing);
                    }
                    if outgoing == "sys1" {
                        hidden = false;
                    }
                    tray[old] = "sys0";
                    quick = Some("sys0");
                }
                Edit::Replace(_) => {}
                Edit::Shift(index, right) => {
                    let from = index.index(dock.len());
                    let distance = if right { 1 } else { dock.len() - 1 };
                    let to = (from + distance) % dock.len();
                    quick = Some(dock[from]);
                    let [source, target] = [from, to].map(|i| slot(&tray, dock[i]));
                    tray.swap(source, target);
                    browser.focus_surface(SurfaceFocus::Tray(from));
                    browser.shift_tray(&mut prefs, if right { 1 } else { -1 });
                }
                Edit::Move(from, to, save) => {
                    quick = None;
                    let from = from.index(grid.len());
                    let to = to.index(grid.len());
                    selected = grid[from];
                    prop_assert!(browser.begin_move(Pickup::Tile(from)));
                    browser.go(to);
                    browser.update_matches(|key| key == first);
                    prop_assert!(browser.moving());
                    browser.place(&mut prefs, if save { Placement::Here } else { Placement::Cancel });
                    if save {
                        // Move across the visible neighbors without touching absent slots.
                        let mut i = from;
                        while i != to {
                            let j = if i < to { i + 1 } else { i - 1 };
                            let source = slot(&home, selected);
                            let target = slot(&home, grid[j]);
                            home.swap(source, target);
                            i = j;
                        }
                    }
                }
                Edit::Restart => {
                    quick = None;
                    browser.remember_home(&mut prefs);
                    browser = Browser::new(&mut prefs);
                    browser.install(scan(card, package), &mut prefs, false);
                }
            }
            let live = |key: &&str| {
                (card || !["sys2", removable].contains(key)) && (package || *key != optional)
            };
            grid = home.iter().copied().filter(live).filter(|&key| (!hidden || key != "sys1") && (key != "sys0" || !tray.contains(&"sys0"))).collect();
            dock = tray.iter().copied().filter(live).collect();
            cursor = grid.iter().position(|&key| key == selected).unwrap_or(cursor.min(grid.len() - 1));
            quick = quick.filter(|key| dock.contains(key));

            prop_assert_eq!(browser.shelf().row(HOME), home.as_slice());
            prop_assert_eq!(browser.shelf().row(TRAY), tray.as_slice());
            prop_assert_eq!(browser.needs_tray_replacement("sys0"), tray.len() == TRAY_SIZE && !tray.contains(&"sys0"));
            prop_assert_eq!(browser.items(), grid.as_slice());
            prop_assert_eq!(browser.tray_keys(), dock.as_slice());
            prop_assert_eq!(browser.cursor(), cursor);
            prop_assert_eq!(browser.tray_index(), quick.map(|key| slot(&dock, key)));
            prop_assert_eq!(browser.highlighted().unwrap().key.as_str(), quick.unwrap_or(grid[cursor]));
        }
    }
}
