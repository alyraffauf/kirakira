use super::*;
use crate::{
    input::Key,
    launcher::{
        home::{Home, Route},
        pages::{Action, Output, Page, Pages},
        panels::{Command, ResultAction, Sheets, sessions},
    },
    sessions::now::Session,
    testing::{home, render, screen},
    ui::{Gesture, Hit},
};

fn playing(h: &mut Home, active: bool) {
    h.running = Default::default();
    if active {
        h.running.suspended.insert(h.b.app_keys()[0].clone());
        h.running.title = "App 0".into();
    }
}

#[test]
fn start_and_back_follow_actions_when_now_playing_appears_or_disappears() {
    let mut h = home(true);
    for start in [false, true] {
        for end in [false, true] {
            for restore in [false, true] {
                playing(&mut h, start);
                let mut pages = Pages::default();
                pages.enter(&mut h, Page::Menu);
                let expected = if start { Route::Playing } else { Route::Quick };
                assert_eq!(
                    pages.key(&mut h, Key::Confirm),
                    Some(Output::Route(expected))
                );
                for _ in 0..=usize::from(start) {
                    pages.key(&mut h, Key::Down);
                }
                pages.key(&mut h, Key::Confirm);
                assert_eq!(pages.page(), Some(Page::Browse));
                playing(&mut h, end);
                if restore {
                    let saved = pages.save();
                    pages = Pages::default();
                    pages.load(&h, &saved);
                }
                pages.refresh(&h);
                pages.key(&mut h, Key::Cancel);
                assert_eq!(pages.page(), Some(Page::Menu));
                assert_eq!(pages.item().unwrap().action, Action::Section(Page::Browse));
                pages.key(&mut h, Key::Up);
                assert_eq!(
                    pages.key(&mut h, Key::Confirm),
                    Some(Output::Route(Route::Quick))
                );
            }
        }
    }
}

#[derive(Clone, Copy, Debug)]
enum Event {
    Up,
    Down,
    Previous,
    Next,
    Preview(usize),
    Resize(bool),
    Options(bool),
}

fn event() -> impl Strategy<Value = Event> {
    prop_oneof![
        Just(Event::Up),
        Just(Event::Down),
        Just(Event::Previous),
        Just(Event::Next),
        (0usize..7).prop_map(Event::Preview),
        any::<bool>().prop_map(Event::Resize),
        any::<bool>().prop_map(Event::Options),
    ]
}

proptest! {
    #![proptest_config(super::cases())]

    // Exercise the shared list layout past a page boundary. Live sessions cap at six,
    // but other sheets (including Organize) scroll past both display heights.
    #[test]
    fn visible_session_and_confirm_follow_the_same_row_after_navigation(
        count in 1usize..=12,
        start in 0usize..12,
        history in prop::collection::vec(event(), 3..=8),
    ) {
        let mut h = Home::new("town.aly.kirakira".into(), Default::default(), Default::default(), Default::default());
        let displays = [screen(1920, 1080), screen(1280, 800)];
        h.attach(displays, true);
        let list: Vec<_> = (0..count).map(|i| Session {
            title: format!("App {i}"),
            key: format!("app/{i}"),
            ..Session::default()
        }).collect();
        let mut sheets = Sheets::default();
        let mut selected = start % count;
        sheets.push(&mut h, sessions::list(&list, selected, 0));
        // These displays fit seven and six rows, respectively.
        let mut capacity = 7;
        let mut first = (selected + 1).saturating_sub(capacity);
        for event in history {
            use Event::*;
            match event {
                Resize(dual) | Options(dual) => {
                    if matches!(event, Options(_)) {
                        prop_assert_eq!(sheets.key(&mut h, Key::Options),
                            ResultAction::Command(Command::SessionOption(selected), String::new()));
                        sheets.push(&mut h, sessions::options(&list[selected], selected, false, true, count));
                    }
                    h.attach(displays, dual);
                    capacity = if dual { 7 } else { 6 };
                    if matches!(event, Options(_)) {
                        sheets.key(&mut h, Key::Cancel);
                    }
                }
                Preview(row) => {
                    selected = first + row % capacity.min(count);
                    prop_assert_eq!(sheets.hit(&mut h, Hit::Option(selected), Gesture::Preview), ResultAction::Changed);
                }
                Up | Down | Previous | Next => {
                    let (key, step) = match event {
                        Up => (Key::Up, -1),
                        Down => (Key::Down, 1),
                        Previous => (Key::Previous, -(capacity as isize)),
                        Next => (Key::Next, capacity as isize),
                        _ => unreachable!(),
                    };
                    selected = selected.saturating_add_signed(step).min(count - 1);
                    prop_assert_eq!(sheets.key(&mut h, key), ResultAction::Changed);
                }
            }
            first = first.clamp((selected + 1).saturating_sub(capacity), selected.min(count.saturating_sub(capacity)));
            let frame = render(h.panel(), h.palette(), h.now, |draw| sheets.draw(&h, draw, h.grid_slot()));
            let visible: Vec<_> = frame.nodes.iter().filter_map(|node| match node.hit {
                Hit::Option(index) => Some(index),
                _ => None,
            }).collect();
            prop_assert_eq!(visible, (first..(first + capacity).min(count)).collect::<Vec<_>>());
            prop_assert_eq!(frame.active().map(|n| n.hit), Some(Hit::Option(selected)));
            prop_assert_eq!(sheets.key(&mut h, Key::Confirm),
                ResultAction::Command(Command::Session(selected), String::new()));
        }
    }
}
