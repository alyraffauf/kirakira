use super::*;
use crate::launcher::panels::{quick, search};
use crate::{
    input::Key,
    launcher::home::Route,
    library::browser::{ALL, SEARCH, SurfaceFocus},
    testing::{home, render},
};
fn overlay(h: &Home, s: &mut Sheets) -> Tree {
    let grid = h.grid_slot();
    render(h.panel(), h.palette(), h.now, |d| s.draw(h, d, grid))
}

#[test]
fn a_session_clear_or_options_press_cannot_turn_into_close_when_access_changes() {
    use crate::{launcher::pages::Access, sessions::now::Session};
    let mut h = home(true);
    let mut sheets = Sheets::default();
    let list = vec![
        Session {
            key: "game-a".into(),
            title: "Game A".into(),
            ..Default::default()
        },
        Session {
            key: "game-b".into(),
            title: "Game B".into(),
            ..Default::default()
        },
    ];
    sheets.push(&mut h, sessions::list(&list, 0, 0));
    h.info.access = Access::NotInstalled;
    let mut next = 0;
    let mut before = overlay(&h, &mut sheets);
    before.assign(&Tree::default(), &mut next);
    assert!(
        before
            .nodes
            .iter()
            .all(|n| !matches!(n.hit, Hit::CloseSession(_)))
    );
    let clear = before
        .nodes
        .iter()
        .find(|n| n.hit == Hit::ClearSessions)
        .unwrap();
    let options = before.nodes.iter().find(|n| n.hit == Hit::Hint(2)).unwrap();
    h.info.access = Access::Ready;
    assert_eq!(
        sheets.hit(&mut h, clear.hit, Gesture::Tap),
        ResultAction::Command(
            Command::ConfirmCloseAll(CloseAllMode::Dismiss),
            String::new()
        )
    );
    assert_eq!(
        sheets.hit(&mut h, options.hit, Gesture::Tap),
        ResultAction::Command(Command::SessionOption(0), String::new())
    );
    let mut after = overlay(&h, &mut sheets);
    after.assign(&before, &mut next);
    assert!(!after.accepts(clear.id, &h.b, after.screen));
    let close_all = after.hit(clear.rect.x(), clear.rect.y());
    assert_eq!(
        sheets.hit(&mut h, close_all, Gesture::Tap),
        ResultAction::Command(Command::ConfirmCloseAll(CloseAllMode::Close), String::new())
    );
    let close = after
        .nodes
        .iter()
        .find(|n| n.hit == Hit::CloseSession(0))
        .unwrap();
    assert_eq!(
        sheets.hit(&mut h, close.hit, Gesture::Tap),
        ResultAction::Command(Command::CloseSession(0), String::new())
    );
    // Moving selection before redraw must reject a stale Close tap for the prior row.
    sheets.key(&mut h, Key::Down);
    assert_eq!(
        sheets.hit(&mut h, close.hit, Gesture::Tap),
        ResultAction::Changed
    );
    // Shrinking the list to one session must reject stale bulk clear/close taps.
    sheets.replace(&mut h, sessions::list(&list[..1], 0, 0));
    assert_eq!(
        sheets.hit(&mut h, Hit::ClearSessions, Gesture::Tap),
        ResultAction::Changed
    );
    assert_eq!(
        sheets.hit(&mut h, Hit::CloseAllSessions, Gesture::Tap),
        ResultAction::Changed
    );
}

#[test]
fn session_replacement_rejects_the_previous_close_button_even_before_redraw() {
    use crate::sessions::now::Session;
    let mut h = home(true);
    h.info.access = crate::launcher::pages::Access::Ready;
    let mut sheets = Sheets::default();
    let mut next = 0;
    let mut prior = Tree::default();
    for (key, generation) in [("a", 1), ("b", 2), ("b", 3)] {
        let session = Session {
            key: key.into(),
            title: "Same title".into(),
            generation,
            ..Default::default()
        };
        sheets.replace(&mut h, sessions::list(&[session], 0, 0));
        let screen = screen_id(&h, &sheets, &Default::default());
        let old = prior
            .nodes
            .iter()
            .find(|n| n.hit == Hit::CloseSession(0))
            .map(|n| n.id);
        let mut tree = overlay(&h, &mut sheets);
        tree.screen = screen;
        tree.assign(&prior, &mut next);
        if let Some(id) = old {
            assert!(!prior.accepts(id, &h.b, screen));
            assert!(!tree.accepts(id, &h.b, screen));
        }
        let close = tree
            .nodes
            .iter()
            .find(|n| n.hit == Hit::CloseSession(0))
            .unwrap();
        assert_eq!(close.key, key);
        assert!(tree.accepts(close.id, &h.b, screen));
        prior = tree;
    }
}

#[test]
fn sessions_sheet_keeps_header_and_footer_controls_non_overlapping() {
    use crate::{launcher::pages::Access, sessions::now::Session};
    for dual in [false, true] {
        for access in [Access::NotInstalled, Access::Ready] {
            for prompt_style in ["0", "1", "2"] {
                for count in [1usize, 2] {
                    let mut h = home(dual);
                    h.info.access = access;
                    h.prefs.set("buttonStyle", prompt_style);
                    let mut sheets = Sheets::default();
                    let list: Vec<_> = (0..count)
                        .map(|i| Session {
                            key: format!("app-{i}"),
                            title: format!("App {i}"),
                            ..Default::default()
                        })
                        .collect();
                    sheets.push(&mut h, sessions::list(&list, 0, 0));
                    for controller in [true, false] {
                        let grid = h.grid_slot();
                        let mut canvas = crate::testing::Canvas::default();
                        let mut d = Draw::new(&mut canvas, h.panel(), h.palette(), h.now, false);
                        d.controller = controller;
                        sheets.draw(&h, &mut d, grid);
                        let tree = d.tree;
                        let modal = tree.modal.unwrap();
                        let heading = tree
                            .nodes
                            .iter()
                            .find(|n| n.label == "Now playing")
                            .unwrap();
                        let count_label = tree
                            .nodes
                            .iter()
                            .find(|n| n.label == format!("{count} open"))
                            .unwrap();
                        assert!(!heading.rect.intersects(count_label.rect));
                        let bulk = tree
                            .nodes
                            .iter()
                            .find(|n| matches!(n.hit, Hit::ClearSessions | Hit::CloseAllSessions));
                        if count > 1 {
                            let bulk = bulk.unwrap();
                            assert!(!count_label.rect.intersects(bulk.rect));
                            assert!(modal.contains(bulk.rect.l, bulk.rect.t));
                            assert!(modal.contains(bulk.rect.r - 0.1, bulk.rect.b - 0.1));
                        } else {
                            assert!(bulk.is_none());
                        }
                        let mut footer: Vec<_> = tree
                            .nodes
                            .iter()
                            .filter(|n| {
                                matches!(
                                    n.hit,
                                    Hit::Shade | Hit::CloseSession(_) | Hit::Hint(1) | Hit::Hint(2)
                                )
                            })
                            .collect();
                        footer.sort_by(|a, b| a.rect.l.total_cmp(&b.rect.l));
                        assert_eq!(footer.len(), if access == Access::Ready { 4 } else { 3 });
                        assert_eq!(footer[0].hit, Hit::Shade);
                        for pair in footer.windows(2) {
                            assert!(
                                pair[0].rect.r <= pair[1].rect.l + 0.1,
                                "Footer overlap between {:?} and {:?}",
                                pair[0].label,
                                pair[1].label
                            );
                        }
                    }
                }
            }
        }
    }
}

#[test]
fn confirm_before_redraw_does_not_run_a_disconnected_display_action() {
    let mut h = home(true);
    h.info.physical = true;
    h.info.access = crate::launcher::pages::Access::Ready;
    let mut sheets = Sheets::default();
    sheets.route(&mut h, Route::Quick);
    let tree = overlay(&h, &mut sheets);
    let swap = tree.nodes.iter().find(|n| n.key == "Swap screens").unwrap();
    sheets.hit(&mut h, swap.hit, Gesture::Preview);
    h.info.physical = false;
    h.attach([crate::testing::screen(640, 480); 2], false);
    assert_eq!(sheets.key(&mut h, Key::Confirm), ResultAction::Changed);
}

#[test]
fn quick_controls_follow_the_action_when_a_display_disconnects() {
    let mut h = home(true);
    h.info.physical = true;
    h.info.access = crate::launcher::pages::Access::Ready;
    let mut sheets = Sheets::default();
    sheets.route(&mut h, Route::Quick);
    let tree = overlay(&h, &mut sheets);
    let screenshot = tree.nodes.iter().find(|n| n.key == "Screenshot").unwrap();
    sheets.hit(&mut h, screenshot.hit, Gesture::Preview);
    h.info.physical = false;
    h.attach([crate::testing::screen(640, 480); 2], false);
    let tree = overlay(&h, &mut sheets);
    assert_eq!(tree.active().unwrap().key, "Screenshot");
    assert_eq!(
        sheets.key(&mut h, Key::Confirm),
        ResultAction::Command(
            Command::Quick(quick::Action::Tile(quick::TileAction::Screenshot)),
            String::new()
        )
    );
}

#[test]
fn sliders_advertise_only_adjustments_they_can_make() {
    let mut h = home(true);
    h.hw.brightness = 2;
    h.hw.volume = 0;
    let mut sheets = Sheets::default();
    sheets.route(&mut h, Route::Quick);
    let t = overlay(&h, &mut sheets);
    for (i, minimum) in [0, 2].into_iter().enumerate() {
        let n = t.nodes.iter().find(|n| n.hit == Hit::Slider(i)).unwrap();
        assert_eq!(n.scroll_actions(), Some((false, true)));
        let value = n.slider().unwrap();
        assert_eq!(value.minimum(), minimum);
        assert_eq!(value.fraction(), 0.);
        for percent in minimum..=100 {
            let level = Slider::new(minimum, percent);
            assert_eq!(level.at(level.fraction()), percent);
        }
    }
}

#[test]
fn quick_sliders_step_without_activating_the_button_in_the_same_row() {
    let mut h = home(true);
    h.hw.brightness = 50;
    h.hw.max_volume = 10;
    h.hw.volume = 5;
    let mut sheets = Sheets::default();
    sheets.route(&mut h, Route::Quick);
    let tree = overlay(&h, &mut sheets);
    for (index, action) in [quick::Action::Mute, quick::Action::Link]
        .into_iter()
        .enumerate()
    {
        let button = tree
            .nodes
            .iter()
            .find(|n| n.hit == Hit::Action(index))
            .unwrap();
        assert_eq!(
            sheets.hit(&mut h, button.hit, Gesture::Tap),
            ResultAction::Command(Command::Quick(action), String::new())
        );
        let hit = Hit::Slider(index);
        let slider = tree.nodes.iter().find(|n| n.hit == hit).unwrap();
        assert_eq!(slider.scroll_actions(), Some((true, true)));
        assert!(!slider.clickable());
        assert!(matches!(
            sheets.hit(&mut h, hit, Gesture::Tap),
            ResultAction::Changed
        ));
        assert!(matches!(
            sheets.hit(&mut h, hit, Gesture::Adjust(1)),
            ResultAction::Command(..)
        ));
    }
}

#[test]
fn history_cannot_move_a_different_focused_entry() {
    let mut h = home(false);
    let apps = h.b.app_keys()[..3].to_vec();
    for app in &apps[..2] {
        h.b.set_pin(&mut h.prefs, crate::library::shelf::TRAY, app, true);
    }
    let mut sheets = Sheets::default();
    for tray in [None, Some(0)] {
        h.b.focus_surface(tray.map_or(SurfaceFocus::Grid, SurfaceFocus::Tray));
        let menu = items::organize(&h, h.b.entry(&apps[2]).unwrap());
        assert!(
            !menu
                .options
                .iter()
                .any(|o| matches!(o.command, Command::Move | Command::MoveTray(_)))
        );
        sheets.push(&mut h, menu);
        let command = Command::Move;
        assert!(matches!(
            items::edit(&mut sheets, &mut h, command, &apps[2]),
            ResultAction::Notice(_)
        ));
        assert!(!h.b.moving());
        assert_eq!(h.b.tray_keys(), &apps[..2]);
    }
}

#[test]
fn cancel_restores_the_item_row_and_saving_retires_stale_options() {
    let mut h = home(true);
    h.tab(ALL);
    let key = h.b.highlighted().unwrap().key.clone();
    let mut s = Sheets::default();
    s.route(&mut h, Route::Organize);
    let row = s
        .current()
        .unwrap()
        .options
        .iter()
        .position(|o| o.command == Command::Mode)
        .unwrap();
    s.current_mut().unwrap().focus(h.panel(), row);
    let parent = overlay(&h, &mut s).active().unwrap().label.clone();
    items::edit(&mut s, &mut h, Command::Mode, &key);
    assert!(!overlay(&h, &mut s).nodes.iter().any(|n| n.label == parent));
    s.key(&mut h, Key::Cancel);
    assert_eq!(overlay(&h, &mut s).active().unwrap().label, parent);
    items::edit(&mut s, &mut h, Command::Mode, &key);
    items::edit(
        &mut s,
        &mut h,
        Command::SetMode(crate::sessions::DualMode::Companion),
        &key,
    );
    assert!(!s.open());
    let entry = h.b.highlighted().unwrap();
    assert_eq!(entry.key, key);
    assert_eq!(
        crate::sessions::mode(&h.prefs, entry),
        crate::sessions::DualMode::Companion
    );
}

#[test]
fn native_search_editor_replaces_the_drawn_input_and_keyboard() {
    let mut h = home(true);
    let mut s = Sheets::default();
    s.route(&mut h, Route::Search);
    let input = |n: &Node| matches!(n.hit, Hit::Field(_) | Hit::Keyboard(_));
    for h in [h, home(false)] {
        let editing = render(h.panel(), h.palette(), h.now, |d| {
            d.editing = Some(0);
            s.draw(&h, d, h.grid_slot());
        });
        assert!(!editing.nodes.iter().any(input));
        assert!(editing.active().is_none());
        let restored = overlay(&h, &mut s);
        let field = restored
            .nodes
            .iter()
            .find(|n| n.hit == Hit::Field(0))
            .unwrap();
        assert_eq!(editing.editor, Some(field.rect));
        assert!(restored.editor.is_none());
        assert_eq!(
            restored.nodes.iter().filter(|n| input(n)).count(),
            1 + KEYS.len()
        );
        assert_eq!(restored.active().unwrap().hit, Hit::Keyboard(10));
    }
}
#[test]
fn rescan_retires_missing_game_details_and_its_options_together() {
    let mut h = home(false);
    h.tab(ALL);
    let mut s = Sheets::default();
    s.route(&mut h, Route::Organize);
    s.route(&mut h, Route::Details);
    let serial = s.serial;
    h.install(crate::testing::example(7, 16, 31), Default::default());
    s.close_missing_items(&h);
    assert_eq!(s.serial, serial);
    assert_eq!(overlay(&h, &mut s).active().unwrap().label, "Play");

    h.install(Default::default(), Default::default());
    s.close_missing_items(&h);
    assert!(!s.open());
    assert_ne!(s.serial, serial);
    assert_eq!(
        crate::testing::tree(&mut h, 0).active().unwrap().hit,
        Hit::Empty
    );
}
#[test]
fn sparse_details_fit_the_game_and_preserve_controller_focus() {
    for dual in [false, true] {
        let mut h = home(dual);
        h.tab(ALL);
        let mut s = Sheets::default();
        let key = h.b.selected().unwrap().key.clone();
        assert!(s.route(&mut h, Route::Details).is_none());
        let tree = overlay(&h, &mut s);
        assert_eq!(tree.active().unwrap().label, "Play");
        let panel = tree.modal.unwrap();
        assert!(panel.h() < h.panel().h * 0.75);
        let content = tree.nodes.iter().find(|n| n.hit == Hit::Scroll).unwrap();
        assert!(content.label.contains("No game metadata found yet."));
        assert!(!content.label.contains(".bin"));
        assert!(content.scroll_actions().is_none());
        assert!(content.rect.b < tree.active().unwrap().rect.t);
        s.key(&mut h, Key::Down);
        assert_eq!(overlay(&h, &mut s).active().unwrap().label, "Play");
        s.key(&mut h, Key::Cancel);
        assert_eq!(h.b.selected().unwrap().key, key);
    }
}

#[test]
fn details_scroll_metadata_above_the_fixed_gallery_action() {
    for dual in [false, true] {
        let mut h = home(dual);
        h.tab(ALL);
        let key = h.b.selected().unwrap().key.clone();
        h.b.update_metadata(|e| {
            if e.key != key {
                return None;
            }
            let mut art = e.art.clone();
            let fields = [
                ("releasedate".into(), "20260501".into()),
                ("genre".into(), "Puzzle".into()),
                ("rating".into(), "0.83".into()),
                ("players".into(), "1".into()),
                ("developer".into(), "Studio".into()),
                ("publisher".into(), "Label".into()),
                ("desc".into(), "A playable test. ".repeat(130)),
            ]
            .into();
            art.screenshots = (0..30)
                .map(|i| format!("some/game-{i}.png").into())
                .collect();
            Some((art, fields))
        });
        h.running.suspended.insert(key);
        let mut s = Sheets::default();
        s.route(&mut h, Route::Details);
        let first = overlay(&h, &mut s);
        let summary = first.nodes.iter().find(|n| n.hit == Hit::Scroll).unwrap();
        for needle in [
            "Suspended",
            "2026",
            "Puzzle",
            "1 player",
            "★ 83%",
            "Developed by Studio",
            "Published by Label",
        ] {
            assert!(summary.label.contains(needle), "{needle}");
        }
        assert_eq!(summary.scroll_actions(), Some((false, true)));
        assert_eq!(first.active().unwrap().label, "Resume");
        let actions = |t: &Tree| {
            t.nodes
                .iter()
                .filter(|n| matches!(n.hit, Hit::Action(_)))
                .map(|n| (n.hit, n.rect))
                .collect::<Vec<_>>()
        };
        let targets = actions(&first);
        for _ in 0..targets.len() {
            s.key(&mut h, Key::Right);
            assert_eq!(actions(&overlay(&h, &mut s)), targets);
        }
        assert!(!first.nodes.iter().any(|n| matches!(n.hit, Hit::Gallery(_))));
        s.current_mut().unwrap().offset = f32::MAX;
        let last = overlay(&h, &mut s);
        assert_eq!(first.active().unwrap().rect, last.active().unwrap().rect);
        assert!(last.nodes.iter().any(|n| n.hit == Hit::Gallery(0)));
        let Body::Details { strip } = &mut s.current_mut().unwrap().body else {
            unreachable!()
        };
        *strip = f32::MAX;
        let strip = overlay(&h, &mut s);
        assert!(
            strip
                .nodes
                .iter()
                .any(|n| n.hit == Hit::Gallery(24) && n.label == "Open remaining 6 screenshots")
        );
        assert!(!strip.nodes.iter().any(|n| n.hit == Hit::Gallery(0)));
        s.key(&mut h, Key::Right);
        assert_eq!(overlay(&h, &mut s).active().unwrap().label, "Back");
        s.key(&mut h, Key::Right);
        assert_eq!(
            overlay(&h, &mut s).active().unwrap().label,
            "Screenshots, 30 available"
        );
    }
}

#[test]
fn selection_stays_on_visible_rows() {
    for dual in [false, true] {
        let mut h = home(dual);
        h.tab(ALL);
        let mut s = Sheets::default();
        let mut menu = items::organize(&h, h.b.highlighted().unwrap());
        for i in 0..10 {
            menu.options
                .push(Choice::new("", format!("Item {i}"), Command::Back));
        }
        let count = menu.rows(h.panel()).count;
        s.push(&mut h, menu);
        let rows = overlay(&h, &mut s);
        let first = rows.active().unwrap();
        let height = first.rect.h();
        let parent = first.parent.unwrap();
        let children: Vec<_> = rows
            .nodes
            .iter()
            .filter(|n| n.parent == Some(parent))
            .collect();
        assert_eq!(children.len(), count);
        assert!(children.iter().all(|n| (n.rect.h() - height).abs() < 0.001));
        for i in 1..=count {
            s.key(&mut h, Key::Down);
            let tree = overlay(&h, &mut s);
            let active = tree.active().unwrap();
            assert_eq!(active.hit, Hit::Option(i));
            assert!((active.rect.h() - height).abs() < 0.001);
            assert_eq!(s.current().unwrap().list.first, usize::from(i == count));
        }
        let tree = overlay(&h, &mut s);
        assert_eq!(tree.hit(0., 0.), Hit::Shade);
        assert_eq!(tree.hit(first.rect.x(), first.rect.y()), Hit::Option(1));
    }
}
#[test]
fn a_shorter_display_keeps_the_selected_option_visible() {
    use crate::testing::screen;
    let mut h = home(true);
    h.attach([screen(1920, 1080), screen(1280, 800)], true);
    h.tab(ALL);
    let mut sheets = Sheets::default();
    sheets.route(&mut h, Route::Move);
    for _ in 0..6 {
        sheets.key(&mut h, Key::Down);
    }
    assert_eq!(
        overlay(&h, &mut sheets).active().unwrap().hit,
        Hit::Option(6)
    );
    h.attach([screen(1920, 1080), Metrics::default()], false);
    assert_eq!(
        overlay(&h, &mut sheets).active().map(|n| n.hit),
        Some(Hit::Option(6))
    );
}

#[test]
fn sheets_do_not_steal_or_leak_home_focus() {
    for dual in [false, true] {
        let mut h = home(dual);
        let key = h.b.highlighted().unwrap().key.clone();
        let mut s = Sheets::default();
        for route in [Route::Quick, Route::Search, Route::Organize] {
            assert_eq!(s.route(&mut h, route), None);
            let tree = overlay(&h, &mut s);
            assert_eq!(tree.nodes.iter().filter(|n| n.selected).count(), 1);
            if dual {
                let upper = render(h.panels[0], h.palette(), h.now, |d| {
                    crate::ui::home::library_screen(d, &mut h, 0);
                    s.draw(&h, d, 0);
                });
                assert!(upper.nodes.is_empty());
            }
            assert!(s.open());
            s.key(&mut h, Key::Cancel);
            assert!(!s.open());
            assert_eq!(h.b.highlighted().unwrap().key, key);
        }
    }
}
#[test]
fn a_single_row_drag_moves_the_viewport_and_keeps_visible_focus() {
    for n in [3, 12] {
        let mut sheet = Sheet::list(
            "Choose",
            (0..n)
                .map(|i| Choice::new("", i.to_string(), Command::Back))
                .collect(),
        );
        sheet.list.index = 2;
        sheet.pan_rows(Hit::Option(2), 5, 1);
        assert_eq!(sheet.list.first, usize::from(n > 5));
        assert_eq!(sheet.list.index, 2);
        sheet.pan_rows(Hit::List, 5, 40);
        assert_eq!(
            (sheet.list.first, sheet.list.index),
            if n > 5 { (7, 7) } else { (0, 2) }
        );
    }
}

#[test]
fn the_search_list_does_not_consume_keyboard_and_filter_drags() {
    let h = home(true);
    let mut sheet = search::sheet(&h);
    for hit in [Hit::Keyboard(3), Hit::Action(1), Hit::Option(0)] {
        sheet.pan_rows(hit, 3, 1);
        let Body::Search(s) = &sheet.body else {
            unreachable!()
        };
        assert_eq!(s.section, SearchSection::Keyboard);
        let first = usize::from(hit == Hit::Option(0));
        assert_eq!((s.list.first, s.list.index), (first, first));
    }
}

#[test]
fn down_on_cancel_keeps_the_secondary_action_selected() {
    let mut h = home(false);
    for count in [1, 2] {
        let mut sheets = Sheets::default();
        sheets.push(
            &mut h,
            Sheet::form(
                "Location",
                Form::FolderPath,
                vec![Field::new("Path", ""); count],
                "Save",
            ),
        );
        sheets.current_mut().unwrap().list.index = count + 1;
        sheets.key(&mut h, Key::Down);
        assert_eq!(sheets.current().unwrap().list.index, count + 1);
        assert!(matches!(h.cue, Some((Cue::Bump, _))));
    }
}

#[test]
fn search_cycles_one_cursor_between_keys_results_and_filters() {
    for dual in [false, true] {
        let mut h = home(dual);
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Search);
        for target in [Hit::Keyboard(10), Hit::Option(0), Hit::Action(0)] {
            let tree = overlay(&h, &mut sheets);
            assert_eq!(tree.active().unwrap().hit, target);
            sheets.key(&mut h, Key::Next);
        }
    }
}
#[test]
fn search_keeps_focus_on_surviving_apps_and_replaces_missing_ones() {
    let mut h = home(true);
    let mut sheets = Sheets::default();
    sheets.route(&mut h, Route::Search);
    for ch in "app ".chars() {
        sheets.key(&mut h, Key::Character(ch));
    }
    sheets.key(&mut h, Key::Next);
    sheets.key(&mut h, Key::Down);
    let selected = |h: &Home, sheets: &mut Sheets| {
        let tree = overlay(h, sheets);
        tree.active().expect("lost selection").key.clone()
    };
    let first = h.b.app_keys()[0].clone();
    let second = h.b.app_keys()[1].clone();
    assert_eq!(selected(&h, &mut sheets), second);
    for key in [&first, &second] {
        let package = h.b.entry(key).unwrap().app().unwrap().package.clone();
        h.b.replace_apps(&[package].into(), vec![], &mut h.prefs);
        h.refresh_layout();
        let next = selected(&h, &mut sheets);
        if key == &first {
            assert_eq!(next, second);
        } else {
            assert_eq!(next, h.b.app_keys()[0]);
        }
    }
}

#[test]
fn removing_the_last_search_result_keeps_one_visible_focus_target() {
    for keyboard in [false, true] {
        let mut h = home(true);
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Search);
        sheets.key(&mut h, Key::Next);
        assert_eq!(
            overlay(&h, &mut sheets).active().unwrap().hit,
            Hit::Option(0)
        );
        let Body::Search(draft) = &mut sheets.current_mut().unwrap().body else {
            unreachable!()
        };
        draft.keyboard = keyboard;
        draft.field.value = "no matching title in this library".into();
        draft.refresh(&h);
        assert!(draft.results.is_empty());
        // A wheel event over an empty results list must not move focus into it.
        sheets.hit(&mut h, Hit::List, Gesture::Page(1));
        let tree = overlay(&h, &mut sheets);
        assert_eq!(tree.nodes.iter().filter(|n| n.selected).count(), 1);
        assert_eq!(
            tree.active().unwrap().hit,
            if keyboard {
                Hit::Keyboard(10)
            } else {
                Hit::Action(0)
            }
        );
    }
}
#[test]
fn the_active_option_stays_checked_as_focus_moves() {
    let mut h = home(true);
    let mut sheets = Sheets::default();
    sheets.push(
        &mut h,
        Sheet::list(
            "Choices",
            vec![
                Choice::new("", "First", Command::Back).checked(true),
                Choice::new("", "Second", Command::Back),
            ],
        ),
    );
    sheets.key(&mut h, Key::Down);
    let tree = overlay(&h, &mut sheets);
    assert_eq!(tree.active().unwrap().hit, Hit::Option(1));
    assert_eq!(
        tree.nodes
            .iter()
            .find(|n| n.checked() == Some(true))
            .unwrap()
            .hit,
        Hit::Option(0)
    );
}
#[test]
fn search_draft_and_transfer_to_grid() {
    for dual in [false, true] {
        let mut h = home(dual);
        let mut s = Sheets::default();
        let start = h.b.tab().as_key().to_owned();
        s.route(&mut h, Route::Search);
        for c in "app 20".chars() {
            s.key(&mut h, Key::Character(c));
        }
        assert_eq!(h.b.tab().as_key(), start);
        assert!(h.b.filter().query.is_empty());
        let tree = overlay(&h, &mut s);
        let row = tree.nodes.iter().find(|n| n.hit == Hit::Option(0)).unwrap();
        assert!(row.label.starts_with("App 20"));
        let ResultAction::Command(Command::Search(a), _) = s.hit(&mut h, row.hit, Gesture::Tap)
        else {
            panic!()
        };
        crate::launcher::panels::search::apply(&mut s, &mut h, a);
        assert_eq!(h.b.tab().as_key(), SEARCH);
        assert_eq!(h.b.highlighted().unwrap().key, row.key);
        assert_eq!(h.b.filter().query, "app 20");
    }
}
#[test]
fn secret_fields_mask_text_for_drawing_and_accessibility() {
    let mut h = home(true);
    let mut s = Sheets::default();
    let mut password = Field::password("Password");
    password.value = "test-value".into();
    s.push(
        &mut h,
        Sheet::form(
            "Connect",
            Form::Login(Account::ScreenScraper),
            vec![Field::new("Name", "Alice"), password],
            "Connect",
        ),
    );
    assert!(s.secure());
    assert!(!format!("{:?}", overlay(&h, &mut s)).contains("test-value"));
}
#[test]
fn search_key_labels_match_the_edits_they_make() {
    let mut h = home(true);
    let mut sheets = Sheets::default();
    sheets.route(&mut h, Route::Search);
    for (label, query) in [
        ("Q", "Q"),
        ("Space", "Q "),
        ("Hyphen", "Q -"),
        ("Backspace", "Q "),
        ("Period", "Q ."),
    ] {
        let tree = overlay(&h, &mut sheets);
        let key = tree
            .nodes
            .iter()
            .find(|n| matches!(n.hit, Hit::Keyboard(_)) && n.label == label)
            .unwrap();
        sheets.hit(&mut h, key.hit, Gesture::Tap);
        let Body::Search(draft) = &sheets.current().unwrap().body else {
            panic!("search closed after tapping {label}");
        };
        assert_eq!(draft.filter.query, query);
    }
}

#[test]
fn quick_controls_keep_header_separate_and_place_back_on_bottom_shelf() {
    for (width, height, dual) in [(1920, 1080, false), (1280, 960, true)] {
        for rows_full in [false, true] {
            let mut h = home(dual);
            h.attach([crate::testing::screen(width, height); 2], dual);
            h.info.physical = rows_full;
            h.info.access = if rows_full {
                crate::launcher::pages::Access::Ready
            } else {
                crate::launcher::pages::Access::NotInstalled
            };
            let mut sheets = Sheets::default();
            sheets.route(&mut h, Route::Quick);
            let tree = overlay(&h, &mut sheets);
            let modal = tree.modal.unwrap();
            let panel = h.panel();
            assert!(
                modal.l >= 0. && modal.t >= 0. && modal.r <= panel.w && modal.b <= panel.h,
                "Quick controls sheet {modal:?} overflowed {panel:?}"
            );
            let heading = tree
                .nodes
                .iter()
                .find(|n| n.label == "Quick controls")
                .unwrap();
            let summary = tree
                .nodes
                .iter()
                .find(|n| n.kind == NodeKind::Text && n.label.contains(&h.hw.time))
                .unwrap();
            assert!(!heading.rect.intersects(summary.rect));
            let back = tree.nodes.iter().find(|n| n.hit == Hit::Shade).unwrap();
            assert!(modal.contains(back.rect.l, back.rect.t));
            assert!(modal.contains(back.rect.r - 0.1, back.rect.b - 0.1));
            assert!(back.rect.x() < modal.x());
            for tile in tree
                .nodes
                .iter()
                .filter(|n| matches!(n.hit, Hit::Action(_)))
            {
                assert!(tile.rect.b < back.rect.t);
            }
        }
    }
}

#[test]
fn search_places_close_first_on_the_footer_shelf() {
    for dual in [false, true] {
        let mut h = home(dual);
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Search);
        let tree = overlay(&h, &mut sheets);
        let close = tree.nodes.iter().find(|n| n.hit == Hit::Shade).unwrap();
        for hint in tree.nodes.iter().filter(|n| matches!(n.hit, Hit::Hint(_))) {
            assert!(
                close.rect.r <= hint.rect.l + 0.1,
                "Back {:?} should sit left of {:?}",
                close.rect,
                hint.rect
            );
        }
    }
}

#[test]
fn short_details_fit_screenshot_without_scrolling_and_x_opens_gallery() {
    for dual in [false, true] {
        let mut h = home(dual);
        h.tab(ALL);
        let key = h.b.selected().unwrap().key.clone();
        h.b.update_metadata(|e| {
            if e.key != key {
                return None;
            }
            let mut art = e.art.clone();
            let fields = [
                ("releasedate".into(), "19950501".into()),
                ("genre".into(), "Platformer".into()),
                ("rating".into(), "0.90".into()),
                ("players".into(), "1".into()),
                ("developer".into(), "HAL Laboratory".into()),
                ("publisher".into(), "Nintendo".into()),
                (
                    "desc".into(),
                    "Team up with Rick, Kine, and Coo to restore the Rainbow Bridges.".into(),
                ),
            ]
            .into();
            art.screenshots = vec!["titlescreens/kirby.png".into()];
            Some((art, fields))
        });
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Details);
        let tree = overlay(&h, &mut sheets);
        let content = tree.nodes.iter().find(|n| n.hit == Hit::Scroll).unwrap();
        assert_eq!(content.scroll_actions(), None);
        assert!(tree.nodes.iter().any(|n| n.hit == Hit::Gallery(0)));
        assert_eq!(
            sheets.key(&mut h, Key::Details),
            ResultAction::Command(Command::Gallery(0), key)
        );
        // Visual order matches Left/Right D-pad order starting on Play (rightmost).
        let actions: Vec<_> = tree
            .nodes
            .iter()
            .filter(|n| matches!(n.hit, Hit::Action(_)))
            .collect();
        assert!(actions.windows(2).all(|w| w[0].rect.x() < w[1].rect.x()));
        assert_eq!(actions.last().unwrap().label, "Play");
        assert!(actions.last().unwrap().selected);
        sheets.key(&mut h, Key::Left);
        let after_left = overlay(&h, &mut sheets);
        let selected_left = after_left
            .nodes
            .iter()
            .find(|n| matches!(n.hit, Hit::Action(_)) && n.selected)
            .unwrap();
        assert_eq!(selected_left.label, actions[actions.len() - 2].label);
        sheets.key(&mut h, Key::Right);
        sheets.key(&mut h, Key::Right);
        let after_wrap = overlay(&h, &mut sheets);
        let selected_wrap = after_wrap
            .nodes
            .iter()
            .find(|n| matches!(n.hit, Hit::Action(_)) && n.selected)
            .unwrap();
        assert_eq!(selected_wrap.label, "Back");
    }
}

#[test]
fn quick_controls_use_two_columns_for_four_actions_and_three_for_six() {
    let mut h = home(true);
    h.info.physical = true;
    h.info.access = crate::launcher::pages::Access::NotInstalled;
    let mut sheets = Sheets::default();
    sheets.route(&mut h, Route::Quick);
    let Body::Quick(q) = &sheets.current().unwrap().body else {
        unreachable!()
    };
    assert_eq!(q.actions.len(), 4);
    assert_eq!((q.cols(), q.rows()), (2, 2));
    let tree = overlay(&h, &mut sheets);
    assert!(
        tree.nodes
            .iter()
            .any(|n| n.label.starts_with("Swap screens,") && n.checked() == Some(false))
    );
    assert!(
        tree.nodes
            .iter()
            .any(|n| n.label.starts_with("Wi-Fi,") && n.checked().is_none())
    );

    h.info.access = crate::launcher::pages::Access::Ready;
    overlay(&h, &mut sheets);
    let Body::Quick(q) = &sheets.current().unwrap().body else {
        unreachable!()
    };
    assert_eq!(q.actions.len(), 6);
    assert_eq!((q.cols(), q.rows()), (3, 2));
}

#[test]
fn long_details_facts_fall_back_to_body_when_header_is_full() {
    let mut h = home(true);
    h.tab(ALL);
    let key = h.b.selected().unwrap().key.clone();
    h.b.update_metadata(|e| {
        if e.key != key {
            return None;
        }
        let fields = [
            ("releasedate".into(), "19950321T000000".into()),
            (
                "genre".into(),
                "Action Adventure Role-Playing Platformer".into(),
            ),
            ("players".into(), "1-4 players".into()),
            ("rating".into(), "0.95".into()),
        ]
        .into();
        Some((e.art.clone(), fields))
    });
    let mut sheets = Sheets::default();
    sheets.route(&mut h, Route::Details);
    let tree = overlay(&h, &mut sheets);
    let content = tree.nodes.iter().find(|n| n.hit == Hit::Scroll).unwrap();
    assert!(content.label.contains("1995"));
    assert!(content.label.contains("95%"));
    assert!(content.label.contains("1-4 players"));
}

#[test]
fn item_options_separate_setting_values_and_disclosures() {
    let mut h = home(true);
    h.tab(ALL);
    let item = h.b.selected().unwrap();
    let sheet = items::organize(&h, item);
    let expected = {
        let second = sheet
            .options
            .iter()
            .find(|o| o.name == "Second screen")
            .unwrap();
        assert!(!second.value.is_empty());
        assert!(second.disclosure);
        format!("Second screen, {}", second.value)
    };
    let mut sheets = Sheets::default();
    sheets.push(&mut h, sheet);
    let tree = overlay(&h, &mut sheets);
    assert!(tree.nodes.iter().any(|n| n.label == expected));
}

#[test]
fn active_search_filter_keeps_checkmark_while_keyboard_is_focused() {
    let mut h = home(true);
    let mut sheets = Sheets::default();
    sheets.route(&mut h, Route::Search);
    let Body::Search(draft) = &mut sheets.current_mut().unwrap().body else {
        unreachable!()
    };
    draft.filter.favorites = true;
    draft.section = SearchSection::Keyboard;
    let mut canvas = crate::testing::Canvas::default();
    let grid = h.grid_slot();
    let mut d = Draw::new(&mut canvas, h.panel(), h.palette(), h.now, false);
    sheets.draw(&h, &mut d, grid);
    assert!(
        canvas
            .images
            .iter()
            .any(|(img, _)| *img == Image::Glyph("check-fat-duotone".into()))
    );
    assert_eq!(
        canvas
            .fills
            .iter()
            .filter(|(_, color)| *color == h.palette().focus)
            .count(),
        1
    );
}
