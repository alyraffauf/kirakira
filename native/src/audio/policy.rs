//! Timing, gain, focus and motor capabilities are independent of the
//! Android playback handles. Only successful cues advance the cooldown.
use crate::launcher::home::Cue;
use Cue::*;

pub const CUES: [Cue; 10] = [
    Focus,
    Bump,
    Page,
    Confirm,
    Back,
    Folder,
    Favorite(true),
    Favorite(false),
    Toggle,
    Launch,
];
pub fn duration(cue: Cue) -> i32 {
    match cue {
        Focus => 30,
        Bump => 58,
        Page => 72,
        Confirm => 105,
        Back => 90,
        Folder => 135,
        Favorite(true) => 145,
        Favorite(false) => 88,
        Toggle => 48,
        Launch => 380,
    }
}
pub fn priority(cue: Cue) -> i32 {
    match cue {
        Focus => 0,
        Bump | Page => 1,
        Launch => 3,
        _ => 2,
    }
}
pub fn gain(cue: Cue) -> f32 {
    match cue {
        Focus => 0.58,
        Bump | Confirm => 0.72,
        Page => 0.64,
        Toggle => 0.66,
        Back | Favorite(false) => 0.68,
        Folder => 0.74,
        Favorite(true) => 0.76,
        Launch => 0.84,
    }
}
pub fn rate(cue: Cue, dir: i32) -> f32 {
    match cue {
        Focus => 1. + dir.signum() as f32 * 0.015,
        Page => 1. + dir.signum() as f32 * 0.04,
        Toggle if dir < 0 => 0.95,
        Toggle => 1.04,
        _ => 1.,
    }
}
#[derive(Default)]
struct Cooldown {
    last: Option<(i32, i64)>,
}
impl Cooldown {
    fn accept(&mut self, now: i64, priority: i32, cooldown: i64, bump: bool) -> bool {
        if let Some((previous, at)) = self.last
            && now >= at
        {
            let ms = now - at;
            if (bump && ms <= 4) || (ms < cooldown && priority <= previous) {
                return false;
            }
        }
        self.last = Some((priority, now));
        true
    }
}

#[derive(Default)]
pub struct Gate {
    sound: Cooldown,
    last_focus: Option<i64>,
    pulse: Cooldown,
}
impl Gate {
    pub fn sound(&mut self, now: i64, cue: Cue, dir: i32, duck: bool) -> Option<(f32, f32)> {
        let cooldown = if matches!(cue, Focus | Bump) { 30 } else { 18 };
        if !self.sound.accept(now, priority(cue), cooldown, cue == Bump) {
            return None;
        }
        let mut vol = gain(cue);
        if cue == Focus {
            if self
                .last_focus
                .is_some_and(|at| now >= at && now - at < 135)
            {
                vol *= 0.78;
            }
            self.last_focus = Some(now);
        }
        if duck {
            vol *= 0.42;
        }
        Some((vol, rate(cue, dir)))
    }
    pub fn pulse(&mut self, now: i64, cue: Pulse) -> bool {
        let cooldown = if cue == Pulse::Step { 26 } else { 18 };
        self.pulse
            .accept(now, cue.priority(), cooldown, cue == Pulse::Bump)
    }
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Pulse {
    Step,
    Bump,
    Page,
    Toggle,
    Confirm,
    Back,
    Launch,
    Hold,
}
pub const PULSES: [Pulse; 8] = [
    Pulse::Step,
    Pulse::Bump,
    Pulse::Page,
    Pulse::Toggle,
    Pulse::Confirm,
    Pulse::Back,
    Pulse::Launch,
    Pulse::Hold,
];
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Primitive {
    Click,
    Thud,
    QuickRise,
    Tick,
    LowTick,
}
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum PredefinedEffect {
    Click,
    DoubleClick,
    Tick,
    HeavyClick,
}
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Feedback {
    ClockTick,
    ContextClick,
    Confirm,
    Reject,
    LongPress,
}
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Vibration {
    Composition(&'static [(Primitive, f32, i32)]),
    OneShot(i64, i32),
    Predefined(PredefinedEffect),
}
#[derive(Default, Clone, Copy)]
pub struct Motor {
    pub click: bool,
    pub tick: bool,
    pub low: bool,
    pub thud: bool,
    pub rise: bool,
    pub amplitude: bool,
}
impl Pulse {
    pub fn from(cue: Cue) -> Self {
        match cue {
            Focus => Self::Step,
            Page => Self::Page,
            Toggle | Favorite(_) => Self::Toggle,
            Confirm | Folder => Self::Confirm,
            Back => Self::Back,
            Bump => Self::Bump,
            Launch => Self::Launch,
        }
    }
    fn priority(self) -> i32 {
        match self {
            Self::Step => 0,
            Self::Page => 1,
            Self::Launch | Self::Hold => 3,
            _ => 2,
        }
    }
    pub fn fallback(self) -> Feedback {
        match self {
            Self::Step | Self::Page => Feedback::ClockTick,
            Self::Toggle | Self::Back => Feedback::ContextClick,
            Self::Confirm | Self::Launch => Feedback::Confirm,
            Self::Bump => Feedback::Reject,
            Self::Hold => Feedback::LongPress,
        }
    }
    pub fn effect(self, m: Motor) -> Vibration {
        use Vibration::*;
        let (duration, strength, effect) = match self {
            Self::Step if m.low => return Composition(&[(Primitive::LowTick, 0.38, 0)]),
            Self::Step if m.tick => return Composition(&[(Primitive::Tick, 0.30, 0)]),
            Self::Step => (7, 38, PredefinedEffect::Tick),
            Self::Page if m.tick => return Composition(&[(Primitive::Tick, 0.60, 0)]),
            Self::Page if m.click => return Composition(&[(Primitive::Click, 0.38, 0)]),
            Self::Page => (10, 66, PredefinedEffect::Tick),
            Self::Toggle if m.click => return Composition(&[(Primitive::Click, 0.52, 0)]),
            Self::Toggle if m.tick => return Composition(&[(Primitive::Tick, 0.72, 0)]),
            Self::Toggle => (11, 84, PredefinedEffect::Click),
            Self::Confirm if m.click => return Composition(&[(Primitive::Click, 0.66, 0)]),
            Self::Confirm => (12, 98, PredefinedEffect::Click),
            Self::Back if m.tick => return Composition(&[(Primitive::Tick, 0.48, 0)]),
            Self::Back if m.low => return Composition(&[(Primitive::LowTick, 0.58, 0)]),
            Self::Back => (9, 58, PredefinedEffect::Tick),
            Self::Bump if m.thud => return Composition(&[(Primitive::Thud, 0.60, 0)]),
            Self::Bump if m.click => return Composition(&[(Primitive::Click, 0.82, 0)]),
            Self::Bump => (16, 128, PredefinedEffect::HeavyClick),
            Self::Launch if m.tick && m.click => {
                return Composition(&[(Primitive::Tick, 0.44, 0), (Primitive::Click, 0.78, 24)]);
            }
            Self::Launch if m.rise => return Composition(&[(Primitive::QuickRise, 0.64, 0)]),
            Self::Launch => (18, 136, PredefinedEffect::DoubleClick),
            Self::Hold if m.click => return Composition(&[(Primitive::Click, 0.85, 0)]),
            Self::Hold => (20, 148, PredefinedEffect::HeavyClick),
        };
        if m.amplitude {
            OneShot(duration, strength)
        } else {
            Predefined(effect)
        }
    }
}
#[derive(Default, Clone, Copy, Debug, PartialEq, Eq)]
pub enum FocusState {
    #[default]
    Free,
    Granted,
    Lost,
    Transient,
    Ducked,
}
#[derive(Clone, Copy)]
pub struct MusicContext {
    pub enabled: bool,
    pub foreground: bool,
    pub launching: bool,
    pub suppressed: bool,
    pub focus: FocusState,
}
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Target {
    pub volume: f32,
    pub fade: i64,
    pub release: bool,
}
pub const BASE: f32 = 0.32;
impl Target {
    pub fn silent(fade: i64) -> Self {
        Self {
            volume: 0.,
            fade,
            release: true,
        }
    }
    pub fn evaluate(context: MusicContext) -> Self {
        let MusicContext {
            enabled,
            foreground,
            launching,
            suppressed,
            focus,
        } = context;
        if !enabled {
            return Self::silent(0);
        }
        if !foreground {
            return Self::silent(110);
        }
        if launching {
            return Self::silent(200);
        }
        if suppressed || focus == FocusState::Lost {
            return Self::silent(240);
        }
        if focus == FocusState::Transient {
            return Self {
                release: false,
                ..Self::silent(240)
            };
        }
        Self {
            volume: if focus == FocusState::Ducked {
                0.08
            } else {
                BASE
            },
            fade: 650,
            release: false,
        }
    }
    pub fn step(self, current: f32, dt: i64) -> f32 {
        let safe = |v: f32| if v.is_finite() { v.clamp(0., 1.) } else { 0. };
        let v = safe(current);
        let target = safe(self.volume);
        if v == target || self.fade <= 0 || dt >= self.fade {
            return target;
        }
        if dt <= 0 {
            return v;
        }
        let step = (BASE * dt as f32 / self.fade as f32).max(0.002);
        v + (target - v).clamp(-step, step)
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn priority_cooldown_and_ducking() {
        let mut g = Gate::default();
        let a = g.sound(0, Focus, 1, false).unwrap();
        assert_eq!(a, (0.58, 1.015));
        assert_eq!(g.sound(2, Bump, 0, false), None);
        assert!(g.sound(9, Confirm, 0, false).is_some());
        assert!(g.sound(18, Focus, 1, true).is_none());
        assert_eq!(
            g.sound(40, Focus, -1, true),
            Some((0.58 * 0.78 * 0.42, 0.985))
        );
        assert_eq!(g.sound(0, Focus, 0, false), Some((0.58, 1.)));
        assert!(g.pulse(0, Pulse::Step));
        assert!(!g.pulse(3, Pulse::Bump));
        assert!(g.pulse(4, Pulse::Launch));
        assert!(!g.pulse(29, Pulse::Step));
        assert!(g.pulse(30, Pulse::Step));
    }
    #[test]
    fn motor_selection_only_uses_supported_primitives() {
        for bits in 0..64 {
            let m = Motor {
                click: bits & 1 != 0,
                tick: bits & 2 != 0,
                low: bits & 4 != 0,
                thud: bits & 8 != 0,
                rise: bits & 16 != 0,
                amplitude: bits & 32 != 0,
            };
            for p in PULSES {
                match p.effect(m) {
                    Vibration::OneShot(ms, a) => {
                        assert!(m.amplitude && (1..=20).contains(&ms) && (1..255).contains(&a))
                    }
                    Vibration::Predefined(_) => assert!(!m.amplitude),
                    Vibration::Composition(steps) => {
                        for &(id, strength, delay) in steps {
                            assert!(match id {
                                Primitive::Click => m.click,
                                Primitive::Thud => m.thud,
                                Primitive::QuickRise => m.rise,
                                Primitive::Tick => m.tick,
                                Primitive::LowTick => m.low,
                            });
                            assert!(strength > 0. && strength <= 1. && delay >= 0);
                        }
                    }
                }
            }
        }
    }
    #[test]
    fn music_releases_only_for_terminal_focus_loss() {
        let active = MusicContext {
            enabled: true,
            foreground: true,
            launching: false,
            suppressed: false,
            focus: FocusState::Granted,
        };
        let target = |focus| Target::evaluate(MusicContext { focus, ..active });
        assert!(!target(FocusState::Transient).release);
        assert!(target(FocusState::Lost).release);
        assert_eq!(target(FocusState::Ducked).volume, 0.08);
        assert_eq!(
            Target::evaluate(MusicContext {
                enabled: false,
                ..active
            })
            .step(0.32, 0),
            0.
        );
        let mut v = f32::NAN;
        for _ in 0..22 {
            v = target(FocusState::Granted).step(v, 35);
        }
        assert_eq!(v, BASE);
        assert_eq!(Target::silent(110).step(v, 110), 0.);
    }
}
