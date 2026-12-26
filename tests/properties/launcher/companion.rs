use super::*;
use crate::{
    launcher::{
        companion::{
            Action, Companion, CompanionButton, Overlay,
            light::{Light, ShadeInput},
        },
        interaction::{Gesture, Hit},
    },
    testing::home,
};

#[test]
fn matching_system_level_still_releases_the_window_override() {
    let mut light = Light::new(0.5, Some(0.3), false);
    light.slide(50, 1);
    assert_eq!(light.window(true), Some(0.5));
    // Android only applies the window setting when follow reports a change.
    assert!(light.follow(0.5, Some(0.5), false));
    assert_eq!(light.window(true), None);
}

#[derive(Clone, Debug)]
enum Change {
    Slide(i32),
    System(i32, Option<i32>),
}

#[test]
fn only_the_latest_linked_slide_requests_a_system_write() {
    for linked in [false, true] {
        let mut light = Light::new(0.5, None, linked);
        for value in (0..=100).rev() {
            light.slide(value, 1000);
            if linked {
                assert!(!light.follow(0.25, None, true));
            }
            let percent = value.max(2);
            assert_eq!(light.percent(), percent);
            let raw = 1 + (percent * 254 + 50) / 100;
            assert_eq!(light.pending_raw_level, linked.then_some(raw));
            assert_eq!(light.window(false), None);
        }
    }
}

fn change() -> impl Strategy<Value = Change> {
    let level = prop::sample::select(vec![2, 25, 50, 75, 100]);
    prop_oneof![
        level.clone().prop_map(Change::Slide),
        (level.clone(), prop::option::of(level))
            .prop_map(|(top, bottom)| Change::System(top, bottom)),
    ]
}

proptest! {
    #![proptest_config(cases())]
    #[test]
    fn unlinked_slider_keeps_its_level_until_the_lower_system_value_changes(
        changes in prop::collection::vec(change(), 3..=8)
    ) {
        let mut light = Light::new(0.5, None, false);
        let (mut top, mut lower, mut manual) = (50, None, None);
        let mut applied = None;
        let fraction = |level| level as f32 / 100.;
        for change in changes {
            match change {
                Change::Slide(value) => {
                    manual = Some(value);
                    light.slide(value, 1);
                    applied = light.window(true);
                }
                Change::System(primary, secondary) => {
                    if lower != secondary {
                        manual = None;
                    }
                    top = primary;
                    lower = secondary;
                    if light.follow(fraction(top), lower.map(fraction), false) {
                        applied = light.window(true);
                    }
                }
            }
            prop_assert_eq!(light.percent(), manual.or(lower).unwrap_or(top));
            prop_assert_eq!(applied, manual.map(fraction));
            prop_assert_eq!(light.window(false), None);
            prop_assert_eq!(light.pending_raw_level, None);
        }
    }
}

#[test]
fn only_a_blank_screen_consumes_the_first_tap() {
    let mut home = home(true);
    for blank in [false, true] {
        let mut companion = Companion::default();
        if blank {
            companion.hit(
                &mut home,
                Hit::Companion(CompanionButton::Blank),
                Gesture::Tap,
            );
        }
        home.now = 15_000;
        let tap = companion.hit(
            &mut home,
            Hit::Companion(CompanionButton::Home),
            Gesture::Tap,
        );
        assert_eq!(tap, if blank { Action::None } else { Action::Home });
        assert!(!companion.blank);
        assert_eq!(
            companion.light.shade(
                home.now,
                ShadeInput {
                    dim: true,
                    blank: false,
                    reading: false
                }
            ),
            0
        );
        assert_eq!(
            companion.hit(
                &mut home,
                Hit::Companion(CompanionButton::Home),
                Gesture::Tap
            ),
            Action::Home
        );
    }
}

#[test]
fn the_drawer_stays_readable_beyond_the_idle_deadline() {
    let mut home = home(true);
    let mut companion = Companion::default();
    home.now = 1;
    companion.hit(
        &mut home,
        Hit::Companion(CompanionButton::Apps),
        Gesture::Tap,
    );
    assert_eq!(companion.overlay, Overlay::Drawer);
    home.now += 12_001;
    let shade = |c: &Companion, now| {
        c.light.shade(
            now,
            ShadeInput {
                dim: true,
                blank: c.blank,
                reading: c.reading(false),
            },
        )
    };
    assert_eq!(shade(&companion, home.now), 0);
    companion.hit(
        &mut home,
        Hit::Companion(CompanionButton::Close),
        Gesture::Tap,
    );
    assert_eq!(companion.overlay, Overlay::Playing);
    assert_eq!(shade(&companion, home.now + 11_999), 0);
    assert_eq!(shade(&companion, home.now + 12_000), 173);
}
