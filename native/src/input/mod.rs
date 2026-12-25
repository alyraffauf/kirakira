//! Normalize Android button, axis and keyboard input. Use the event's own
//! time for trigger deduplication, including historical samples in a batch.
use std::collections::HashMap;

pub mod grid;
pub mod pager;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Key {
    Left,
    Right,
    Up,
    Down,
    Confirm,
    Cancel,
    Previous,
    Next,
    LeftTrigger,
    RightTrigger,
    Details,
    Options,
    Menu,
    Swap,
    Apps,
    Search,
    Controls,
    Backspace,
    Space,
    Character(char),
    Other(i32),
}
impl Key {
    pub fn from_code(code: i32, swap: bool) -> Self {
        match code {
            21 => Self::Left,
            22 => Self::Right,
            19 => Self::Up,
            20 => Self::Down,
            23 | 66 | 160 => Self::Confirm,
            4 | 111 => Self::Cancel,
            96 | 97 => {
                if (code == 96) ^ swap {
                    Self::Confirm
                } else {
                    Self::Cancel
                }
            }
            102 | 92 => Self::Previous,
            103 | 93 => Self::Next,
            104 => Self::LeftTrigger,
            105 => Self::RightTrigger,
            99 => Self::Details,
            100 => Self::Options,
            108 | 82 => Self::Menu,
            109 => Self::Swap,
            106 => Self::Apps,
            107 | 84 => Self::Search,
            176 | 172 => Self::Controls,
            67 => Self::Backspace,
            62 => Self::Space,
            18 => Self::Character('#'),
            29..=54 => Self::Character((b'a' + (code - 29) as u8) as char),
            7..=16 => Self::Character((b'0' + (code - 7) as u8) as char),
            _ => Self::Other(code),
        }
    }
    pub fn arrow(self) -> bool {
        matches!(self, Self::Left | Self::Right | Self::Up | Self::Down)
    }
    pub fn vertical(self) -> bool {
        matches!(self, Self::Up | Self::Down)
    }
    pub fn delta(self) -> i32 {
        match self {
            Self::Left | Self::Up | Self::Previous | Self::LeftTrigger => -1,
            Self::Right | Self::Down | Self::Next | Self::RightTrigger => 1,
            _ => 0,
        }
    }
}

#[derive(Default, Debug)]
struct Trigger {
    pending: Option<(bool, i64)>,
}
impl Trigger {
    fn accept(&mut self, axis: bool, time: i64) -> bool {
        if let Some((prev, then)) = self.pending
            && axis != prev
            && time.abs_diff(then) < 150
        {
            self.pending = None;
            return false;
        }
        self.pending = Some((axis, time));
        true
    }
}

#[derive(Clone, Copy, Debug, Default)]
pub struct Axes {
    pub hat: (f32, f32),
    pub left: (f32, f32),
    pub right: (f32, f32),
    pub triggers: (f32, f32),
    pub device: i32,
    pub time: i64,
}
fn direction((hx, hy): (f32, f32), stick: (f32, f32), held: bool) -> Option<Key> {
    let hat = hx.is_finite() && hy.is_finite() && hx.abs().max(hy.abs()) >= 0.5;
    let (x, y) = if hat { (hx, hy) } else { stick };
    let threshold = if held { 0.44 } else { 0.66 };
    if !x.is_finite() || !y.is_finite() || (!hat && x.abs().max(y.abs()) < threshold) {
        return None;
    }
    Some(if x.abs() > y.abs() {
        if x > 0. { Key::Right } else { Key::Left }
    } else if y > 0. {
        Key::Down
    } else {
        Key::Up
    })
}
fn right((x, y): (f32, f32), held: bool) -> i32 {
    let threshold = if held { 0.44 } else { 0.66 };
    if !x.is_finite() || !y.is_finite() || x.abs().max(y.abs()) < threshold {
        return 0;
    }
    if x.abs() >= y.abs() {
        x.signum() as i32
    } else {
        y.signum() as i32
    }
}
fn trigger((l, r): (f32, f32), held: i32) -> i32 {
    let l = if l.is_finite() { l.max(0.) } else { 0. };
    let r = if r.is_finite() { r.max(0.) } else { 0. };
    if held < 0 && l >= 0.25 || held > 0 && r >= 0.25 {
        return held;
    }
    if l >= 0.55 && l > r {
        -1
    } else if r >= 0.55 && r > l {
        1
    } else {
        0
    }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Step {
    Key(Key, bool),
    Jump(i32, bool),
}
#[derive(Debug, Default)]
struct Controller {
    held: Option<Key>,
    right: i32,
    trigger: i32,
    triggers: [Trigger; 2],
    last_key: Option<i64>,
}
#[derive(Debug, Default)]
pub struct Pad {
    controllers: HashMap<i32, Controller>,
    // Only the most recent press drives each repeat timer. Other devices
    // keep their own release thresholds and pending trigger echoes.
    direction_device: i32,
    jump_device: i32,
    repeat_at: i64,
    jump_at: i64,
}
impl Pad {
    pub fn reset(&mut self) {
        *self = Self::default();
    }
    pub fn retain_devices(&mut self, connected: &[i32]) {
        // Injected events can use virtual IDs absent from the device list.
        self.controllers
            .retain(|id, _| *id <= 0 || connected.contains(id));
    }
    pub fn key(&mut self, key: Key, device: i32, time: i64, repeat: bool) -> bool {
        let controller = self.controllers.entry(device).or_default();
        if repeat
            && (!matches!(key, Key::Backspace) && !key.arrow()
                || controller.last_key.is_some_and(|t| time - t < 90))
        {
            return false;
        }
        controller.last_key = Some(time);
        if matches!(key, Key::LeftTrigger | Key::RightTrigger) {
            controller.triggers[usize::from(key == Key::RightTrigger)].accept(false, time)
        } else {
            true
        }
    }
    pub fn axes(&mut self, s: Axes, steps: &mut Vec<Step>) {
        let controller = self.controllers.entry(s.device).or_default();
        let next = direction(s.hat, s.left, controller.held.is_some());
        if next != controller.held {
            controller.held = next;
            if let Some(k) = next {
                steps.push(Step::Key(k, false));
                self.direction_device = s.device;
                self.repeat_at = s.time + 360;
            }
        }
        let next = right(s.right, controller.right != 0);
        if next != controller.right {
            controller.right = next;
            if next != 0 {
                steps.push(Step::Jump(next, false));
                self.jump_device = s.device;
                self.jump_at = s.time + 320;
            }
        }
        let next = trigger(s.triggers, controller.trigger);
        if next != controller.trigger {
            controller.trigger = next;
            if next != 0 && controller.triggers[usize::from(next > 0)].accept(true, s.time) {
                steps.push(Step::Key(
                    if next < 0 {
                        Key::LeftTrigger
                    } else {
                        Key::RightTrigger
                    },
                    false,
                ));
            }
        }
    }
    fn held(&self) -> Option<Key> {
        self.controllers.get(&self.direction_device)?.held
    }
    fn jump(&self) -> Option<i32> {
        let direction = self.controllers.get(&self.jump_device)?.right;
        (direction != 0).then_some(direction)
    }
    // Historical samples can already be older than a repeat interval when
    // delivered. Count the initial delay from the applied move, never from
    // the time the stick sample waited in the input queue.
    pub fn dispatched(&mut self, step: Step, now: i64) {
        match step {
            Step::Key(k, repeat) if self.held() == Some(k) => {
                self.repeat_at = now + if repeat { 115 } else { 360 };
            }
            Step::Jump(dir, repeat) if self.jump() == Some(dir) => {
                self.jump_at = now + if repeat { 125 } else { 320 };
            }
            _ => {}
        }
    }
    pub fn tick(&mut self, now: i64, steps: &mut Vec<Step>) {
        if let Some(k) = self.held()
            && now >= self.repeat_at
        {
            steps.push(Step::Key(k, true));
            self.repeat_at = now + 115;
        }
        if let Some(dir) = self.jump()
            && now >= self.jump_at
        {
            steps.push(Step::Jump(dir, true));
            self.jump_at = now + 125;
        }
    }
    pub fn next(&self) -> Option<i64> {
        [
            self.held().map(|_| self.repeat_at),
            self.jump().map(|_| self.jump_at),
        ]
        .into_iter()
        .flatten()
        .min()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn delayed_delivery_never_consumes_the_first_repeat() {
        let mut pad = Pad::default();
        let mut steps = vec![];
        pad.axes(
            Axes {
                left: (0., 1.),
                time: 10,
                ..Default::default()
            },
            &mut steps,
        );
        pad.dispatched(steps.pop().unwrap(), 201);
        pad.tick(520, &mut steps);
        assert!(steps.is_empty());
        pad.tick(561, &mut steps);
        assert_eq!(steps, vec![Step::Key(Key::Down, true)]);
    }
    #[test]
    fn delayed_right_stick_waits_before_repeating_then_uses_the_short_interval() {
        let mut pad = Pad::default();
        let mut steps = vec![];
        pad.axes(
            Axes {
                right: (-1., 0.),
                time: 10,
                ..Default::default()
            },
            &mut steps,
        );
        pad.dispatched(steps.pop().unwrap(), 500);
        pad.tick(819, &mut steps);
        assert!(steps.is_empty());
        pad.tick(820, &mut steps);
        assert_eq!(steps, [Step::Jump(-1, true)]);
        pad.dispatched(steps.pop().unwrap(), 830);
        assert_eq!(pad.next(), Some(955));
    }
    #[test]
    fn hat_precedes_drift_and_held_axis_repeats_until_released() {
        let mut p = Pad::default();
        let mut steps = vec![];
        let mut a = Axes {
            hat: (0., -0.5),
            left: (0.8, 0.),
            ..Default::default()
        };
        p.axes(a, &mut steps);
        p.tick(355, &mut steps);
        p.tick(365, &mut steps);
        assert_eq!(steps, [Step::Key(Key::Up, false), Step::Key(Key::Up, true)]);
        a.hat = (0., 0.);
        a.left = (0., -0.47);
        p.axes(a, &mut steps);
        assert_eq!(p.next(), Some(480));
        p.axes(Axes::default(), &mut steps);
        assert_eq!(p.next(), None);
        assert_eq!(direction((0., 0.), (f32::NAN, 1.), false), None);
    }
    #[test]
    fn trigger_deduplicates_only_one_partner_on_the_same_controller() {
        let mut p = Pad::default();
        let mut steps = vec![];
        assert!(p.key(Key::RightTrigger, 1, 240, false));
        p.axes(
            Axes {
                device: 1,
                time: 180,
                triggers: (0., 0.58),
                ..Default::default()
            },
            &mut steps,
        );
        assert!(steps.is_empty());
        assert!(p.key(Key::RightTrigger, 1, 250, false));
        assert_eq!(trigger((0.7, 0.7), 0), 0);
        assert_eq!(trigger((0.9, 0.26), 1), 1);
        assert_eq!(trigger((0.7, 0.24), 1), -1);
        assert!(p.key(Key::LeftTrigger, 2, 250, false));
        p.axes(
            Axes {
                device: 2,
                time: 400,
                triggers: (1., 0.),
                ..Default::default()
            },
            &mut steps,
        );
        assert_eq!(steps, [Step::Key(Key::LeftTrigger, false)]);
    }
    #[test]
    fn interleaved_controllers_each_turn_one_page_per_trigger_press() {
        let mut pad = Pad::default();
        let mut steps = Vec::new();
        assert!(pad.key(Key::LeftTrigger, 1, 100, false));
        assert!(pad.key(Key::LeftTrigger, 2, 110, false));
        for device in [1, 2] {
            pad.axes(
                Axes {
                    device,
                    time: 120,
                    triggers: (1., 0.),
                    ..Default::default()
                },
                &mut steps,
            );
        }
        assert_eq!(steps, []);
    }

    #[test]
    fn a_held_stick_or_trigger_cannot_mask_a_second_controller() {
        let mut pad = Pad::default();
        let mut steps = Vec::new();
        for device in [1, 2] {
            pad.axes(
                Axes {
                    device,
                    time: 40,
                    right: (1., 0.),
                    triggers: (0., 1.),
                    ..Default::default()
                },
                &mut steps,
            );
        }
        assert_eq!(
            steps,
            [
                Step::Jump(1, false),
                Step::Key(Key::RightTrigger, false),
                Step::Jump(1, false),
                Step::Key(Key::RightTrigger, false),
            ]
        );
    }

    #[test]
    fn a_neutral_sample_from_a_second_controller_cannot_rearm_a_held_direction() {
        let mut pad = Pad::default();
        let mut steps = Vec::new();
        let held = Axes {
            device: 1,
            left: (0., -1.),
            ..Default::default()
        };
        pad.axes(held, &mut steps);
        pad.axes(
            Axes {
                device: 2,
                time: 10,
                ..Default::default()
            },
            &mut steps,
        );
        pad.axes(Axes { time: 20, ..held }, &mut steps);
        assert_eq!(steps, [Step::Key(Key::Up, false)]);
    }

    #[test]
    fn pressing_another_controller_does_not_delay_a_held_key() {
        let mut pad = Pad::default();
        assert!(pad.key(Key::Down, 1, 100, false));
        assert!(pad.key(Key::Left, 2, 180, false));
        assert!(pad.key(Key::Down, 1, 190, true));
    }

    #[test]
    fn ab_swap_does_not_change_other_buttons() {
        for swap in [false, true] {
            assert_eq!(Key::from_code(96 + i32::from(swap), swap), Key::Confirm);
            assert_eq!(Key::from_code(97 - i32::from(swap), swap), Key::Cancel);
            assert_eq!(Key::from_code(4, swap), Key::Cancel);
            assert_eq!(Key::from_code(23, swap), Key::Confirm);
        }
        assert_eq!(right((0.6, -0.6), false), 0);
        assert_eq!(right((0.5, -0.5), true), 1);
    }
}
