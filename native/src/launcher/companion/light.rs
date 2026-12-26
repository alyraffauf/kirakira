//! Dimming and blanking are overlays on KiraKira's own window. Never change
//! the system setting to dim, or leave an override on a paused window.
pub const IDLE_DIM_MS: i64 = 12_000;
pub const SECONDARY: [(&str, i32); 3] = [
    ("dual_screen_brightness_level", 100),
    ("sub_screen_brightness", 255),
    ("secondary_screen_brightness", 255),
];
pub fn primary(value: i32) -> f32 {
    ((value.clamp(1, 255) - 1) as f32 / 254.).max(0.01)
}
pub fn secondary(mut read: impl FnMut(&str) -> Option<i32>) -> Option<f32> {
    SECONDARY.into_iter().find_map(|(key, max)| {
        let value = read(key).filter(|n| (0..=max).contains(n))?;
        Some(if max == 255 {
            primary(value)
        } else {
            (value as f32 / 100.).max(0.01)
        })
    })
}
#[derive(Clone, Copy)]
pub struct ShadeInput {
    pub dim: bool,
    pub blank: bool,
    pub reading: bool,
}

#[derive(Clone, Copy, Default)]
pub struct Light {
    pub linked: bool,
    pub level: f32,
    pub overriding: bool,
    pub primary: f32,
    pub secondary: Option<f32>,
    pub awake_until_ms: i64,
    pub pending_raw_level: Option<i32>,
    pub dragging: bool,
}
impl Light {
    pub fn new(top: f32, bottom: Option<f32>, linked: bool) -> Self {
        Self {
            level: if linked { top } else { bottom.unwrap_or(top) },
            overriding: linked,
            linked,
            primary: top,
            secondary: bottom,
            ..Default::default()
        }
    }
    pub fn percent(&self) -> i32 {
        ((self.level * 100.).round() as i32).clamp(crate::device::Hardware::MIN_BRIGHTNESS, 100)
    }
    pub fn follow(&mut self, top: f32, bottom: Option<f32>, linked: bool) -> bool {
        if self.pending_raw_level.is_some() || self.dragging {
            return false;
        }
        let changed = self.linked != linked;
        self.linked = linked;
        let previous = (self.level, self.overriding);
        if bottom != self.secondary {
            self.level = bottom.unwrap_or(top);
            self.overriding = false;
        } else if linked && (changed || top != self.primary) {
            self.level = top;
            self.overriding = true;
        } else if !self.overriding && bottom.is_none() {
            self.level = top;
        }
        self.primary = top;
        self.secondary = bottom;
        changed || (self.level, self.overriding) != previous
    }
    pub fn wake(&mut self, now: i64) {
        self.awake_until_ms = now.saturating_add(IDLE_DIM_MS);
    }
    pub fn shade(&self, now: i64, input: ShadeInput) -> u8 {
        let ShadeInput {
            dim,
            blank,
            reading,
        } = input;
        if blank {
            255
        } else if dim && !reading && now >= self.awake_until_ms {
            173
        } else {
            0
        }
    }
    pub fn window(&self, resumed: bool) -> Option<f32> {
        (resumed && self.overriding).then_some(self.level)
    }
    pub fn slide(&mut self, percent: i32, now: i64) {
        self.wake(now);
        self.overriding = true;
        self.level = percent.clamp(crate::device::Hardware::MIN_BRIGHTNESS, 100) as f32 / 100.;
        if self.linked {
            let raw = 1 + (self.level * 254.).round() as i32;
            self.level = primary(raw);
            self.pending_raw_level = Some(raw);
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn manual_lower_override_outlives_primary_fallback_but_yields_to_oem_change() {
        let mut l = Light::new(0.5, None, false);
        assert!(l.follow(0.6, None, false));
        assert_eq!(l.window(true), None);
        l.slide(28, 6000);
        assert_eq!(l.pending_raw_level, None);
        assert_eq!(l.window(true), Some(0.28));
        assert!(!l.follow(0.7, None, false));
        assert_eq!(l.percent(), 28);
        assert_eq!(l.window(false), None);
        assert!(l.follow(0.7, Some(0.42), false));
        assert_eq!(l.window(true), None);
        assert_eq!(l.percent(), 42);
    }
    #[test]
    fn shade_never_changes_os_brightness() {
        let mut l = Light::new(0.5, Some(0.3), true);
        let idle = ShadeInput {
            dim: true,
            blank: false,
            reading: false,
        };
        assert_eq!(l.shade(0, idle), 173);
        l.wake(100);
        assert_eq!(l.shade(12099, idle), 0);
        assert_eq!(
            l.shade(
                12100,
                ShadeInput {
                    reading: true,
                    ..idle
                }
            ),
            0
        );
        assert_eq!(l.shade(12100, idle), 173);
        assert_eq!(
            l.shade(
                12100,
                ShadeInput {
                    dim: false,
                    blank: true,
                    reading: true
                }
            ),
            255
        );
        assert_eq!(l.pending_raw_level, None);
        assert_eq!(l.window(true), Some(0.5));
        l.slide(0, 12100);
        assert_eq!(l.percent(), 2);
        assert_eq!(l.pending_raw_level, Some(6));
        l.slide(100, 12200);
        assert_eq!(l.pending_raw_level, Some(255));
        assert_eq!(l.window(false), None);
    }
    #[test]
    fn oem_levels_are_normalized_in_declared_order() {
        assert_eq!(secondary(|_| Some(80)), Some(0.8));
        assert_eq!(secondary(|_| Some(128)), Some(0.5));
        assert_eq!(secondary(|_| Some(-1)), None);
        assert_eq!(secondary(|_| Some(0)), Some(0.01));
    }
}
