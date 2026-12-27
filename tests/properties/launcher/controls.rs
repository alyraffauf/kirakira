use super::*;
use crate::launcher::interaction::HeaderTool;
use crate::library::browser::Navigate;
use crate::{
    input::Key,
    launcher::{
        home::{Home, Route},
        interaction::{DockButton, Gesture, Hit, StatusButton},
        panels::{ResultAction, Sheets},
    },
    library::{browser::APPS, shelf::TRAY},
    testing::{empty_home, example, screen, set_playing, tree},
    ui::{Density, Tree},
};

// Use the rendered centers, including the actual clock width.
fn nearest(row: &[(Hit, f32)], x: f32) -> Hit {
    row.iter()
        .min_by(|a, b| (a.1 - x).abs().total_cmp(&(b.1 - x).abs()))
        .unwrap()
        .0
}

fn focused(frame: &Tree) -> Hit {
    let mut selected = frame.nodes.iter().filter(|n| n.selected);
    let node = selected.next().expect("missing selected control");
    assert!(selected.next().is_none());
    assert_eq!(frame.hit(node.rect.x(), node.rect.y()), node.hit);
    node.hit
}

fn launcher(displays: usize, swapped: bool) -> Home {
    let mut h = empty_home();
    h.prefs.set("swap", swapped);
    h.attach([screen(1920, 1080), screen(1280, 960)], displays == 2);
    h.install(example(3, 1, 10), Default::default());
    assert_eq!(h.grid_slot(), usize::from(h.dual && !swapped));
    h.hw.time = "11:58 PM".into();
    h.now = 1000;
    h
}

fn edge(h: &mut Home, toward: Key) {
    let grid = h.grid_slot();
    let other = 1 - grid;
    let top = toward == Key::Up;
    let away = if top { Key::Down } else { Key::Up };
    let index = if top { 0 } else { h.b.items_count() - 1 };
    h.b.navigate(Navigate::Tile(index));
    let tiles = tree(h, grid);
    let x = tiles.active().unwrap().rect.x();
    let mut row: Vec<_> = tiles
        .nodes
        .iter()
        .filter_map(|n| match n.hit {
            Hit::Tool(_) if top => Some((n.hit, n.rect.x())),
            Hit::Dock(_) | Hit::Tray(_) if !top => Some((n.hit, n.rect.x())),
            _ => None,
        })
        .collect();
    row.sort_by(|a, b| a.1.total_cmp(&b.1));
    let mut expected = if top {
        vec![Hit::Tool(HeaderTool::Primary), Hit::Tool(HeaderTool::Grid)]
    } else {
        vec![Hit::Dock(DockButton::Apps)]
    };
    if top && !h.dual {
        expected.push(Hit::Tool(HeaderTool::Quick));
    } else if !top && h.b.tray_keys().is_empty() {
        expected.push(Hit::Dock(DockButton::Add));
    } else if !top {
        expected.extend((0..h.b.tray_keys().len()).map(Hit::Tray));
    }
    assert_eq!(row.iter().map(|p| p.0).collect::<Vec<_>>(), expected);
    let first = nearest(&row, x);
    let start = row.iter().position(|p| p.0 == first).unwrap();
    row.rotate_left(start);
    let mut status_row = vec![];
    if h.dual {
        let upper = tree(h, other);
        for n in upper.nodes {
            if matches!(n.hit, Hit::Status(_)) {
                status_row.push((n.hit, n.rect.x() / h.panels[other].w));
            }
        }
        status_row.sort_by(|a, b| a.1.total_cmp(&b.1));
        let mut expected = vec![Hit::Status(StatusButton::Home)];
        if !h.running.suspended.is_empty() {
            expected.push(Hit::Status(StatusButton::Playing));
        }
        expected.extend([
            Hit::Status(StatusButton::Quick),
            Hit::Status(StatusButton::Settings),
        ]);
        assert_eq!(status_row.iter().map(|p| p.0).collect::<Vec<_>>(), expected);
    }
    h.key(toward, false);
    for &(button, _) in &row {
        assert_eq!(focused(&tree(h, grid)), button);
        h.key(Key::Right, false);
    }
    h.key(Key::Left, true);
    assert_eq!(focused(&tree(h, grid)), row.last().unwrap().0);
    h.key(Key::Right, false);
    h.key(toward, true);
    assert_eq!(focused(&tree(h, grid)), first);
    h.key(toward, false);
    if h.dual && top != h.swapped() {
        let arrival = if h.running.suspended.is_empty() {
            nearest(&status_row, row[0].1 / h.panel().w)
        } else {
            Hit::Status(StatusButton::Playing)
        };
        let start = status_row.iter().position(|p| p.0 == arrival).unwrap();
        status_row.rotate_left(start);
        assert!(tree(h, grid).active().is_none());
        for (action, _) in status_row {
            assert_eq!(focused(&tree(h, other)), action);
            if action == Hit::Status(StatusButton::Playing) {
                assert_eq!(h.key(Key::Confirm, false), Some(Route::Playing));
            }
            if action == Hit::Status(StatusButton::Quick) {
                assert_eq!(h.key(Key::Confirm, false), Some(Route::Quick));
                let mut sheets = Sheets::default();
                sheets.route(h, Route::Quick);
                assert_eq!(sheets.key(h, Key::Cancel), ResultAction::Changed);
                assert_eq!(focused(&tree(h, other)), action);
            }
            h.key(Key::Right, false);
        }
        h.key(away, false);
        assert_eq!(focused(&tree(h, grid)), first);
        h.key(toward, false);
        assert_eq!(focused(&tree(h, other)), arrival);
    } else {
        assert_eq!(focused(&tree(h, grid)), first);
    }
    h.key(Key::Cancel, false);
    assert_eq!(focused(&tree(h, grid)), Hit::Tile(index));
}

#[test]
fn only_fresh_presses_cross_the_physical_edge_and_cancel_restores_the_tile() {
    for (displays, swapped) in [(1, false), (2, false), (2, true)] {
        let mut h = launcher(displays, swapped);
        for pins in 0..=8 {
            if pins > 0 {
                let key = h.b.app_keys()[pins - 1].clone();
                h.b.set_pin(&mut h.prefs, TRAY, &key, true);
            }
            for playing in [false, true] {
                set_playing(&mut h, playing.then_some("App 0"));
                for density in Density::ALL {
                    h.set_density(density);
                    edge(&mut h, Key::Up);
                    edge(&mut h, Key::Down);
                }
            }
        }
    }
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn delayed_presses_still_refer_to_the_painted_selection(
        swapped in any::<bool>(),
        selection in 0usize..10,
        history in prop::collection::vec(0usize..10, 3..=8),
    ) {
        let mut h = launcher(2, swapped);
        h.tab(APPS);
        h.b.navigate(Navigate::Tile(selection));
        let grid = h.grid_slot();
        let mut original = tree(&mut h, grid);
        let mut art = tree(&mut h, 1 - grid);
        let mut next = 0;
        original.assign(&Tree::default(), &mut next);
        art.assign(&Tree::default(), &mut next);
        let target = |frame: &Tree, hit| frame.nodes.iter().find(|n| n.hit == hit).unwrap().id;
        let add = target(&original, Hit::Dock(DockButton::Add));
        let heart = target(&original, Hit::Favorite);
        let hero = target(&art, Hit::Artwork);
        for index in history {
            prop_assert_eq!(h.activate(Hit::Tile(index), Gesture::Preview, true), None);
            prop_assert_eq!(h.b.cursor(), index);
            prop_assert_eq!(original.accepts(add, &h.b, original.screen), index == selection);
            prop_assert_eq!(original.accepts(heart, &h.b, original.screen), index == selection);
            prop_assert_eq!(art.accepts(hero, &h.b, art.screen), index == selection);
        }
        let mut redrawn = tree(&mut h, grid);
        redrawn.assign(&original, &mut next);
        let pin = target(&redrawn, Hit::Dock(DockButton::Add));
        prop_assert_eq!(pin == add, h.b.cursor() == selection);
        prop_assert!(redrawn.accepts(pin, &h.b, redrawn.screen));
        let pinned = h.b.cursor();
        let selected = h.b.selected().unwrap().key.clone();
        prop_assert_eq!(h.activate(Hit::Dock(DockButton::Add), Gesture::Tap, false), Some(Route::Move));
        h.transfer(&selected, TRAY);
        prop_assert_eq!(h.b.tray_keys(), &[selected]);
        prop_assert!(!redrawn.accepts(pin, &h.b, redrawn.screen));

        // Tray focus changes the highlighted app without moving the grid cursor.
        h.activate(Hit::Tile(selection), Gesture::Preview, true);
        h.activate(Hit::Tray(0), Gesture::Preview, true);
        prop_assert_eq!(original.accepts(heart, &h.b, original.screen), pinned == selection);
        prop_assert_eq!(art.accepts(hero, &h.b, art.screen), pinned == selection);
    }
}
