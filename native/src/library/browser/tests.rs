use super::*;
use crate::library::{
    catalog::Platform,
    entry::{Component, Fields},
};
use std::sync::Arc;
#[test]
fn empty_preview_and_zero_page_size_are_safe() {
    let mut b = sample();
    b.open(Tab::Folder("gba".into()));
    assert_eq!(b.home_backdrop(0), b.home_backdrop(1));
    b.open(Tab::Favorites);
    b.resize(Grid {
        columns: 0,
        rows: 1,
    });
    b.preview_home();
    assert!(b.items().is_empty());
    assert!(b.bottom_row());
}
#[test]
fn rebinding_the_companion_drops_the_previous_game() {
    let mut source = sample();
    let mut lower = Browser::new(&mut Prefs::default());
    source.view.shelf.add(TRAY, "gbc/Zoo.bin");
    source.refresh_tray();
    assert!(lower.bind_companion(&source, "gba/Ace.bin"));
    assert!(lower.entry("gba/Ace.bin").is_some());
    assert!(lower.bind_companion(&source, "snes/Ace.bin"));
    assert!(lower.entry("gba/Ace.bin").is_none());
    assert!(lower.entry("snes/Ace.bin").is_some());
    assert!(lower.entry("gbc/Zoo.bin").is_some());
    assert!(lower.find_app("net.example").is_some());
    assert!(Arc::ptr_eq(&source.store.catalog, &lower.store.catalog));
}
#[test]
fn new_covers_and_favorites_update_the_banner_without_canceling_a_move() {
    let mut b = sample();
    b.open(Tab::Home);
    b.begin_move(Pickup::Selected);
    b.go(1);
    let order = b.items().to_vec();
    let covers = ["gba/Ace.bin", "gba/Zoo.bin"];
    for key in covers {
        b.store.index.get_mut(key).unwrap().art.cover.path = Some(key.into());
    }
    b.metadata_changed(&covers);
    let banner = |b: &Browser| b.entry("gba").unwrap().art.hero.path.clone();
    assert_eq!(banner(&b), Some("gba/Ace.bin".into()));
    assert!(b.moving());

    b.favorite(&mut Prefs::default(), "gba/Zoo.bin");
    assert_eq!(banner(&b), Some("gba/Zoo.bin".into()));
    assert!(b.moving());
    assert_eq!(b.items(), order);
}

#[test]
fn refreshing_one_hero_keeps_the_current_order_and_focus() {
    let mut b = sample();
    b.open(Tab::Folder("gba".into()));
    let key = b.items()[1].clone();
    b.go(1);
    let order = b.items().to_vec();
    for visible in [true, false] {
        b.update_metadata(|e| {
            (e.key == key).then(|| {
                let mut art = e.art.clone();
                art.hero.path = visible.then(|| "custom-art/game.jpg".into());
                (art, Fields::new())
            })
        });
        assert_eq!(b.items(), order);
        assert_eq!(b.cursor(), 1);
        assert_eq!(b.has_art(), visible);
        assert_eq!(b.preview("gba").unwrap().has_art, visible);
    }
}

fn sample() -> Browser {
    let mut scan = Scan::default();
    for id in ["gba", "gbc", "snes"] {
        let s = Arc::new(Platform::new(id, id, id, ".bin"));
        for title in ["Ace", "Pokémon", "Zoo"] {
            let file = format!("{title}.bin");
            let mut fields = Fields::new();
            if title == "Pokémon" {
                fields.insert("players".into(), "1-2".into());
                fields.insert("genre".into(), "RPG / Action".into());
            }
            scan.games
                .push(Entry::game(s.clone(), file.as_str().into(), &file, fields));
        }
        scan.systems.push(s);
    }
    scan.apps.push(Entry::application(
        Component::parse("net.example/.Main").unwrap(),
        "Pokémon Guide".into(),
    ));
    let mut p = Prefs::default();
    let mut b = Browser::new(&mut p);
    b.install(scan, &mut p, false);
    b
}
#[test]
fn replacing_a_missing_game_keeps_its_home_location_until_the_card_returns() {
    let mut b = sample();
    let mut prefs = Prefs::default();
    let old = "gba/Ace.bin";
    b.transfer(&mut prefs, old, Destination::Row(TRAY));
    b.install(Scan::default(), &mut prefs, false);
    assert!(b.entry(old).is_none());
    b.transfer(&mut prefs, SETTINGS, Destination::ReplaceTray(old));
    assert!(b.view.shelf.contains(HOME, old));
    assert_eq!(b.view.shelf.moved_from("gba").unwrap()[old], HOME);
    assert!(b.view.shelf.contains(TRAY, SETTINGS));
}
#[test]
fn replacing_apps_keeps_the_focused_shortcut_or_returns_to_the_grid() {
    let mut prefs = Prefs::default();
    let mut browser = Browser::new(&mut prefs);
    browser.install(crate::testing::example(1, 2, 3), &mut prefs, false);
    let apps = browser.app_keys().to_vec();
    let folder = browser.view.shelf.create("Utilities");
    browser.view.shelf.add(&folder, &apps[0]);
    for key in &apps {
        browser.view.shelf.add(TRAY, key);
    }
    browser.rebuild();
    browser.focus_tray(Some(1));
    assert_eq!(browser.entry(&folder).unwrap().count, 1);
    let version = browser.version();
    for name in ["background", "app0", "app1"] {
        browser.replace_apps(
            &HashSet::from([format!("net.example.{name}")]),
            vec![],
            &mut prefs,
        );
        match name {
            "background" => assert_eq!(browser.version(), version),
            "app0" => {
                assert_eq!(browser.entry(&folder).unwrap().count, 0);
                assert_eq!(browser.highlighted().unwrap().key, apps[1]);
            }
            _ => assert!(!browser.tray_focused()),
        }
    }
}
#[test]
fn cold_start_restores_home_without_overriding_a_rescan() {
    let mut prefs = Prefs::default();
    let mut browser = Browser::new(&mut prefs);
    browser.install(crate::testing::example(3, 1, 0), &mut prefs, false);
    browser.open(Tab::Folder("sys2".into()));
    browser.remember_home(&mut prefs);
    let mut restored = Browser::new(&mut prefs);
    restored.install(crate::testing::example(3, 1, 0), &mut prefs, false);
    assert!(restored.home());
    assert_eq!(restored.selected().unwrap().key, "sys2");
    restored.focus("sys1");
    restored.install(crate::testing::example(3, 1, 0), &mut prefs, false);
    assert_eq!(restored.selected().unwrap().key, "sys1");
    restored.open(Tab::Apps);
    restored.remember_home(&mut prefs);
    assert_eq!(prefs.string("homeFocus"), "sys2");
}
#[test]
fn achievement_sync_after_leaving_search_keeps_a_home_move() {
    let mut prefs = Prefs::default();
    let mut browser = Browser::new(&mut prefs);
    browser.install(crate::testing::example(1, 1, 0), &mut prefs, false);
    browser.visit(Location::Search(
        Filter {
            achievements: true,
            ..Default::default()
        },
        None,
    ));
    browser.open(Tab::Home);
    browser.begin_move(Pickup::Selected);
    browser.go(1);
    browser.update_matches(|_| true);
    browser.finish_move(true);
    assert_eq!(browser.view.shelf.row(HOME), [SETTINGS, "sys0"]);
}
#[test]
fn selecting_an_unfiltered_app_keeps_it_in_the_result_grid() {
    let mut b = sample();
    let app = b.store.apps[0].clone();
    b.visit(Location::Search(Filter::default(), Some(&app)));
    assert_eq!(b.selected().unwrap().key, app);
    assert_eq!(b.tab().as_key(), SEARCH);
    b.visit(Location::Search(Filter::default(), None));
    assert_eq!(b.tab().as_key(), ALL);
    assert!(!b.items().contains(&app));
}
#[test]
fn speculation_never_sorts_a_large_folder_or_changes_its_order() {
    let mut prefs = Prefs::default();
    let mut b = Browser::new(&mut prefs);
    let data = crate::testing::example(1, 1000, 0);
    let last = data.games.last().unwrap().key.clone();
    prefs.set(format!("play/{last}"), 500);
    b.install(data, &mut prefs, false);
    assert!(matches!(b.preview("sys0").unwrap().keys, Cow::Borrowed(_)));
    b.select_order(&mut prefs, Order::Recent);
    assert!(b.preview("sys0").is_none());
    b.open(Tab::Folder("sys0".into()));
    assert_eq!(b.selected().unwrap().key, last);
}
#[test]
fn preloads_the_page_that_opening_a_folder_will_restore() {
    let mut b = sample();
    b.open(Tab::Folder("gba".into()));
    b.go(2);
    b.open(Tab::Home);
    assert_eq!(b.preview("gba").unwrap().page(2), ["gba/Zoo.bin"]);
    b.view.shelf.add("gba", "gba/Zoo.bin");
    let page = b.preview("gba").unwrap().page(2).to_vec();
    b.open(Tab::Folder("gba".into()));
    assert_eq!(page, b.items()[2..]);
}
#[test]
fn hides_systems_without_losing_carousel_or_home_pins() {
    let mut b = sample();
    assert!(b.view.shelf.remove(HOME, SETTINGS));
    b.view.shelf.show("gbc", false);
    b.view.shelf.add(HOME, "gbc/Ace.bin");
    b.rebuild();
    assert_eq!(b.items(), ["gba", "snes", "gbc/Ace.bin"]);
    b.begin_move(Pickup::Selected);
    b.go(2);
    b.finish_move(false);
    assert_eq!(b.items(), ["gba", "snes", "gbc/Ace.bin"]);
    b.begin_move(Pickup::Selected);
    b.go(2);
    b.finish_move(true);
    assert_eq!(
        b.view.shelf.row(HOME),
        ["snes", "gbc", "gbc/Ace.bin", "gba"]
    );
    b.open(Tab::Folder("gba".into()));
    b.focus("gba/Zoo.bin");
    assert_eq!(b.predict(1, |_| b.grid()).unwrap().key, "snes/Ace.bin");
    let grid = b.grid();
    b.step(1, |_| grid);
    assert_eq!(b.tab().as_key(), "snes");
    assert_eq!(b.cursor(), 0);
    b.step(-1, |_| grid);
    assert_eq!(b.tab().as_key(), "gba");
    assert_eq!(b.cursor(), 2);
    b.view.shelf.show("snes", false);
    b.view.shelf.show("gba", false);
    b.view.shelf.remove(HOME, "gbc/Ace.bin");
    b.open(Tab::Home);
    assert_eq!(b.empty(true, false), Some(Empty::Customize));
}
#[test]
fn search_includes_shortcuts_but_game_filters_exclude_them() {
    let mut b = sample();
    let id = b.view.shelf.create("Pokémon Club");
    b.view.shelf.add(&id, "snes/Ace.bin");
    b.rebuild();
    let mut f = Filter {
        query: "  pokemon ".into(),
        ..Default::default()
    };
    b.visit(Location::Search(f.clone(), None));
    assert_eq!(b.items().len(), 5);
    f.multiplayer = true;
    f.genre = Some("RPG".into());
    f.unplayed = true;
    b.visit(Location::Search(f.clone(), None));
    assert_eq!(b.items().len(), 3);
    f.achievements = true;
    b.store.achievements.insert("gbc/Pokémon.bin".into());
    b.visit(Location::Search(f, None));
    assert_eq!(b.items(), ["gbc/Pokémon.bin"]);
    b.store.index.get_mut("gbc/Pokémon.bin").unwrap().plays = 1;
    b.refresh();
    assert!(b.items().is_empty());
}
#[test]
fn custom_folders_manual_sort_and_tray() {
    let mut b = sample();
    let f = b.view.shelf.create("Custom");
    b.view.shelf.add(&f, "gbc/Zoo.bin");
    b.view.shelf.add(&f, "gba/Ace.bin");
    b.view.shelf.add(TRAY, &f);
    b.view.shelf.add(TRAY, "gba/Ace.bin");
    b.rebuild();
    b.open(Tab::Folder(f.clone()));
    let ace = search::bucket("Ace");
    assert_eq!(b.jumps().unwrap().direct(ace).unwrap().index, 1);
    b.begin_move(Pickup::Selected);
    assert!(b.jumps().is_none());
    let grid = b.grid();
    b.step(-1, |_| grid);
    b.finish_move(true);
    assert_eq!(b.jumps().unwrap().direct(ace).unwrap().index, 0);
    assert_eq!(b.tab().as_key(), f);
    assert_eq!(b.view.shelf.row(&f), ["gba/Ace.bin", "gbc/Zoo.bin"]);
    b.focus_tray(Some(0));
    b.shift_tray(&mut Prefs::default(), -1);
    b.refresh();
    assert_eq!(b.highlighted().unwrap().title, "Custom");
    assert_eq!(b.selected().unwrap().title, "Zoo");
    b.view.shelf.delete(&f);
    b.rebuild();
    assert!(b.home());
    assert_eq!(b.tray_keys(), ["gba/Ace.bin"]);
}

impl Browser {
    pub fn layout_fixture(&mut self, count: usize, art: bool) {
        self.nav.layout_fixture(count, art);
    }
}

#[test]
fn tray_and_drag_cannot_interrupt_each_other() {
    let mut b = sample();
    b.edit_shelf(|s| s.add(TRAY, "gba/Ace.bin"));
    b.focus_tray(Some(0));
    b.begin_move(Pickup::Selected);
    assert!(b.tray_focused());
    b.focus_tray(None);
    let initial = b.items().to_vec();
    b.begin_move(Pickup::Selected);
    b.go(1);
    b.focus_tray(Some(0));
    assert!(b.moving());
    b.finish_move(false);
    assert_eq!(b.items(), initial);
    assert_eq!(b.cursor(), 0);
}

#[test]
fn missing_saved_folder_keeps_the_search_filter() {
    let mut b = sample();
    let filter = Filter {
        query: "Ace".into(),
        ..Default::default()
    };
    b.visit(Location::Saved(
        Tab::Folder("missing".into()),
        "missing/game",
        filter.clone(),
    ));
    assert!(b.home());
    assert_eq!(b.filter(), &filter);
}

#[test]
fn removing_a_home_app_updates_the_backdrop_behind_an_open_folder() {
    let mut b = sample();
    let app = b.app_keys()[0].clone();
    b.edit_shelf(|s| s.add(HOME, &app));
    b.open(Tab::Folder("gba".into()));
    assert!(b.home_backdrop(20).contains(&app));
    b.replace_apps(
        &HashSet::from(["net.example".into()]),
        vec![],
        &mut Prefs::default(),
    );
    assert!(!b.home_backdrop(20).contains(&app));
    assert_eq!(b.tab().as_key(), "gba");
}

#[test]
fn gallery_ties_follow_the_system_sort_order() {
    let mut b = sample();
    let mut prefs = Prefs::default();
    for key in ["gba/Ace.bin", "gba/Zoo.bin"] {
        b.edit_art(key, |art| art.cover.path = Some(key.into()));
    }
    prefs.set("playtime/gba/Zoo.bin", 10_i64);
    b.refresh_stats("gba/Zoo.bin", &prefs);
    let banner = |b: &Browser| b.entry("gba").unwrap().art.hero.path.clone().unwrap();
    assert_eq!(banner(&b), PathBuf::from("gba/Ace.bin"));
    b.select_order(&mut prefs, Order::Playtime);
    assert_eq!(banner(&b), PathBuf::from("gba/Zoo.bin"));
}

#[test]
fn refreshing_the_shelf_preserves_edge_controls_without_starting_a_drag() {
    let mut b = sample();
    for focus in [
        SurfaceFocus::Tool(HeaderTool::Grid),
        SurfaceFocus::Dock(DockButton::Apps),
    ] {
        b.focus_surface(focus);
        b.refresh_tray();
        b.refresh();
        b.begin_move(Pickup::Selected);
        assert_eq!(b.surface(), focus);
        assert!(!b.moving());
    }
}

#[test]
fn sorting_restores_the_selected_game_and_rebuilds_jump_targets() {
    let mut b = sample();
    let mut prefs = Prefs::default();
    prefs.set("playtime/gba/Zoo.bin", 10_i64);
    b.refresh_stats("gba/Zoo.bin", &prefs);
    b.open(Tab::Folder("gba".into()));
    let zoo = search::bucket("Zoo");
    assert_eq!(b.jumps().unwrap().direct(zoo).unwrap().index, 2);
    b.go(2);
    let version = b.version();
    b.select_order(&mut prefs, Order::Playtime);
    assert_ne!(b.version(), version);
    assert_eq!(b.selected().unwrap().key, "gba/Zoo.bin");
    assert_eq!(b.cursor(), 0);
    assert_eq!(b.jumps().unwrap().direct(zoo).unwrap().index, 0);
}
