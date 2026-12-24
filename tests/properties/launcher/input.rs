use super::*;
use crate::input::{Axes, Key, Pad, Step};

fn axis() -> impl Strategy<Value = f32> {
    prop_oneof![
        (-100i32..=100).prop_map(|n| n as f32 / 100.),
        prop::sample::select(vec![-0.66, -0.44, 0., 0.25, 0.44, 0.55, 0.66])
    ]
}
proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn hat_and_trigger_priorities_and_release(
        history in prop::collection::vec((-1i8..=1, -1i8..=1, axis(), axis(), axis(), axis()), 1..70)
    ) {
        let mut pad = Pad::default();
        let mut held = None;
        let mut trigger = 0;
        for (time, (hx, hy, x, y, l, r)) in history.into_iter().enumerate() {
            let threshold = if held.is_some() { 0.44 } else { 0.66 };
            let hat = (hx as f32, hy as f32);
            let (a, b) = if hat == (0., 0.) { (x, y) } else { hat };
            // Ties go to the vertical direction.
            let mut dir = None;
            let mut best = 0.;
            for (amount, key) in [
                (-b, Key::Up),
                (b, Key::Down),
                (-a, Key::Left),
                (a, Key::Right),
            ] {
                if amount >= threshold && amount > best {
                    dir = Some(key);
                    best = amount;
                }
            }
            let live = if trigger < 0 { l } else { r };
            let next = if trigger != 0 && live >= 0.25 {
                trigger
            } else if l.max(r) < 0.55 || r == l {
                0
            } else if l > r {
                -1
            } else {
                1
            };
            let mut expected = vec![];
            if dir != held
                && let Some(k) = dir
            {
                expected.push(Step::Key(k, false));
            }
            if next != trigger && next != 0 {
                expected.push(Step::Key(
                    if next < 0 {
                        Key::LeftTrigger
                    } else {
                        Key::RightTrigger
                    },
                    false,
                ));
            }
            let mut out = vec![];
            pad.axes(
                Axes {
                    hat,
                    left: (x, y),
                    triggers: (l, r),
                    time: time as i64,
                    ..Default::default()
                },
                &mut out,
            );
            prop_assert_eq!(out, expected);
            held = dir;
            trigger = next;
        }
        let mut out = vec![];
        pad.axes(
            Axes {
                time: 100,
                ..Default::default()
            },
            &mut out,
        );
        pad.tick(1000, &mut out);
        prop_assert!(out.is_empty());
        prop_assert_eq!(pad.next(), None);
    }

    #[test]
    fn deduplicate_trigger_echo_only_on_the_same_device(
        delta in -310i64..=310,
        second_device in any::<bool>(),
        axis_first in any::<bool>()
    ) {
        let mut pad = Pad::default();
        let mut axis = Vec::new();
        let event = Axes {
            triggers: (1., 0.),
            // Historical samples in one axis batch can predate an already delivered key.
            time: 310 + delta,
            device: 7,
            ..Default::default()
        };
        if axis_first {
            pad.axes(event, &mut axis);
        }
        let key = pad.key(
            Key::LeftTrigger,
            if second_device { 8 } else { 7 },
            310,
            false,
        );
        if !axis_first {
            pad.axes(event, &mut axis);
        }
        prop_assert_eq!(
            axis.len() + usize::from(key),
            if second_device || delta.abs() >= 150 { 2 } else { 1 }
        );
    }
}

#[derive(Clone, Copy, Debug)]
enum Packet {
    Axes(i8, i8, i8),
    Key(Key, bool),
    Reset,
}

fn packet() -> impl Strategy<Value = Packet> {
    let key = prop::sample::select(vec![
        Key::LeftTrigger,
        Key::RightTrigger,
        Key::Down,
        Key::Backspace,
        Key::Confirm,
    ]);
    prop_oneof![
        6 => (-1i8..=1, -1i8..=1, -1i8..=1).prop_map(|(y, x, trigger)| Packet::Axes(y, x, trigger)),
        4 => (key, any::<bool>()).prop_map(|(k, repeated)| Packet::Key(k, repeated)),
        1 => Just(Packet::Reset),
    ]
}

fn apply(pad: &mut Pad, event: Packet, mut axes: Axes) -> Vec<Step> {
    let mut steps = vec![];
    match event {
        Packet::Axes(y, x, trigger) => {
            axes.left.1 = f32::from(y);
            axes.right.0 = f32::from(x);
            axes.triggers = (f32::from(trigger < 0), f32::from(trigger > 0));
            pad.axes(axes, &mut steps);
        }
        Packet::Key(key, repeated) => {
            if pad.key(key, axes.device, axes.time, repeated) {
                steps.push(Step::Key(key, repeated));
            }
        }
        Packet::Reset => pad.reset(),
    }
    steps
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn interleaved_presses_match_individual_controller_histories(
        history in prop::collection::vec(
            (0usize..3, packet(), prop::sample::select(vec![0, 1, 89, 90, 91, 149, 150, 151])),
            3..=24
        )
    ) {
        let mut shared = Pad::default();
        let mut separate: [Pad; 3] = Default::default();
        let mut time = 0;
        for (index, event, delay) in history {
            time += delay;
            let axes = Axes { device: [2, 17, 99][index], time, ..Axes::default() };
            if matches!(event, Packet::Reset) {
                separate = Default::default();
            }
            prop_assert_eq!(
                apply(&mut shared, event, axes),
                apply(&mut separate[index], event, axes),
            );
        }
    }

    #[test]
    fn delayed_sticks_repeat_from_delivery_and_stop_on_release(
        lag in 0i64..=650,
        device in 1i32..=100,
        history in prop::collection::vec((
            prop::sample::select(vec![0, 114, 115, 116, 124, 125, 126, 319, 320, 321, 359, 360, 361, 780]),
            any::<bool>(),
        ), 3..=8)
    ) {
        let mut pad = Pad::default();
        let mut steps = vec![];
        let held = Axes { device, left: (0., -1.), right: (1., 0.), ..Axes::default() };
        pad.axes(held, &mut steps);
        prop_assert_eq!(&steps, &[Step::Key(Key::Up, false), Step::Jump(1, false)]);
        for step in steps.drain(..) {
            pad.dispatched(step, lag);
        }
        let mut now = lag;
        let mut left = lag + 360;
        let mut right = lag + 320;
        for (delay, release_left) in history {
            now += delay;
            pad.axes(Axes { device: device + 1, time: now, ..Axes::default() }, &mut steps);
            prop_assert_eq!(pad.next(), Some(left.min(right)));
            pad.tick(now, &mut steps);
            let mut expected = Vec::new();
            if now >= left {
                expected.push(Step::Key(Key::Up, true));
                left = now + 115;
            }
            if now >= right {
                expected.push(Step::Jump(1, true));
                right = now + 125;
            }
            prop_assert_eq!(&steps, &expected);
            for step in steps.drain(..) {
                pad.dispatched(step, now);
            }
            let remaining = if release_left {
                Axes { right: (1., 0.), ..Axes::default() }
            } else {
                Axes { left: (0., -1.), ..Axes::default() }
            };
            pad.axes(Axes { device, time: now, ..remaining }, &mut steps);
            prop_assert_eq!(pad.next(), Some(if release_left { right } else { left }));
            pad.axes(Axes { time: now, ..held }, &mut steps);
            if release_left {
                prop_assert_eq!(&steps, &[Step::Key(Key::Up, false)]);
                left = now + 360;
            } else {
                prop_assert_eq!(&steps, &[Step::Jump(1, false)]);
                right = now + 320;
            }
            steps.clear();
        }
        pad.reset();
        pad.tick(now + 1000, &mut steps);
        prop_assert_eq!(steps, []);
        prop_assert_eq!(pad.next(), None);
    }
}

#[test]
fn unplugging_a_held_stick_only_cancels_its_own_repeats() {
    for other in [-1, 0, 9] {
        let mut pad = Pad::default();
        let mut steps = vec![];
        let held = Axes {
            device: 4,
            left: (1., 0.),
            ..Axes::default()
        };
        pad.axes(held, &mut steps);
        pad.axes(
            Axes {
                device: other,
                right: (1., 0.),
                ..Axes::default()
            },
            &mut steps,
        );
        steps.clear();
        pad.retain_devices(&[9]);
        pad.tick(360, &mut steps);
        assert_eq!(steps, [Step::Jump(1, true)]);
        assert_eq!(pad.next(), Some(485));
        pad.axes(Axes { time: 370, ..held }, &mut steps);
        assert_eq!(steps.last(), Some(&Step::Key(Key::Right, false)));
    }
}

#[test]
fn held_buttons_only_repeat_movement_and_deletion_after_the_cooldown() {
    use Key::*;
    for swap in [false, true] {
        let buttons = [
            (19, Up),
            (20, Down),
            (21, Left),
            (22, Right),
            (23, Confirm),
            (4, Cancel),
            (67, Backspace),
            (96 + i32::from(swap), Confirm),
            (97 - i32::from(swap), Cancel),
            (99, Details),
            (100, Options),
            (102, Previous),
            (103, Next),
            (104, LeftTrigger),
            (105, RightTrigger),
            (106, Apps),
            (107, Search),
            (108, Menu),
            (109, Swap),
        ];
        for (code, key) in buttons {
            assert_eq!(Key::from_code(code, swap), key);
            let repeatable = matches!(key, Up | Down | Left | Right | Backspace);
            for delay in [1, 89, 90, 91] {
                let mut pad = Pad::default();
                assert!(pad.key(key, 3, 100, false));
                assert_eq!(
                    pad.key(key, 3, 100 + delay, true),
                    repeatable && delay >= 90
                );
                if delay < 90 {
                    assert_eq!(pad.key(key, 3, 190, true), repeatable);
                }
                assert!(pad.key(key, 3, 200, false));
            }
        }
    }
}
