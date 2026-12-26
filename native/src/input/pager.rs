//! Wrapping pager shared by the library, artwork and companion. A swipe can
//! cross many pages before the user releases it. Both its drawing anchor and
//! its committed page are kept so cancellation never leaves a blank frame.
const FLICK_VELOCITY_PX_PER_S: f32 = 900.;
const FLICK_MIN_DISTANCE_PX: f32 = 32.;

pub(crate) enum SwipeKind {
    Page,
    Drawer,
    Manual { slop: f32 },
}

pub(crate) fn should_commit_swipe(
    kind: SwipeKind,
    offset: f32,
    extent: f32,
    velocity: f32,
) -> bool {
    let distance = offset.abs();
    let fast = velocity.abs() >= FLICK_VELOCITY_PX_PER_S;
    let (flick, far) = match kind {
        SwipeKind::Page => (distance >= FLICK_MIN_DISTANCE_PX, distance >= extent * 0.5),
        SwipeKind::Drawer => (distance > FLICK_MIN_DISTANCE_PX, distance > extent * 0.5),
        // Manuals use touch slop and accept a long drag regardless of release direction.
        SwipeKind::Manual { slop } => {
            return distance >= (slop * 2.).max(extent * 0.16) || fast && distance > slop * 1.5;
        }
    };
    if fast && flick {
        velocity * offset > 0.
    } else {
        far
    }
}

#[derive(Default)]
pub struct Pager {
    pub selected: i32,
    pub last_step: i32,
    pub crossed: i32,
    pub offset: f32,
    pub release_offset: f32,
    pub duration_ms: i64,
}

impl Pager {
    fn anchor(&mut self, width: f32, step: i32) {
        self.offset += (step as f32) * width;
        self.crossed = self.crossed.wrapping_add(step);
    }

    pub fn grab(&mut self, width: f32) -> bool {
        self.duration_ms = 0;
        if self.offset.abs() > width * 0.5 {
            self.anchor(width, if self.offset < 0. { 1 } else { -1 });
        }
        self.offset != 0. || self.crossed != 0
    }

    pub fn drag(&mut self, width: f32, distance: f32) {
        self.offset += distance;
        if self.offset.abs() >= width {
            self.anchor(width, (-(self.offset / width)) as i32);
        }
    }

    fn draw_from_selection(&mut self, width: f32, distance: f32) {
        self.crossed = 0;
        self.offset = distance;
        if self.offset.abs() > width {
            self.anchor(width, (-(self.offset / width)) as i32);
        }
    }

    pub fn release(&mut self, pages: i32, width: f32, velocity: f32) {
        let advance = should_commit_swipe(SwipeKind::Page, self.offset, width, velocity);
        let step = if !advance {
            0
        } else if self.offset < 0. {
            1
        } else {
            -1
        };
        self.settle(pages, width, self.crossed.saturating_add(step));
    }

    fn advance(&mut self, pages: i32, step: i32) {
        let pages = pages.max(1);
        self.selected =
            (i64::from(self.selected) + i64::from(step)).rem_euclid(i64::from(pages)) as i32;
        self.last_step = step;
    }

    pub fn jump(&mut self, pages: i32, step: i32) {
        self.advance(pages, step);
        *self = Self {
            selected: self.selected,
            last_step: step,
            ..Self::default()
        };
    }

    pub fn settle(&mut self, pages: i32, width: f32, step: i32) {
        let pages = pages.max(1);
        self.advance(pages, step);
        // Remove complete laps before converting to pixels so even a large
        // repeated command retains the visible part of an in-flight swipe.
        let steps = (i64::from(step) - i64::from(self.crossed)) % i64::from(pages);
        let distance = (self.offset + steps as f32 * width) % (pages as f32 * width);
        self.release_offset = distance;
        self.duration_ms = if distance == 0. {
            0
        } else {
            110_i64.saturating_add((distance.abs() * 150. / width).round() as i64)
        };
        self.draw_from_selection(width, distance);
    }

    pub fn animate(&mut self, width: f32, elapsed_ms: i64) -> bool {
        if self.duration_ms <= 0 {
            return false;
        }
        let t = (elapsed_ms as f32 / self.duration_ms as f32).clamp(0., 1.);
        let u = 1. - t;
        self.draw_from_selection(width, self.release_offset * u * u * u);
        if t == 1. {
            self.duration_ms = 0;
        }
        self.duration_ms != 0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nonpositive_page_counts_stay_on_page_zero() {
        let mut p = Pager::default();
        for pages in [0, -2] {
            p.jump(pages, -1);
            assert_eq!(p.selected, 0);
            p.settle(pages, 1280., 1);
            assert_eq!((p.selected, p.offset), (0, 0.));
        }
    }

    #[test]
    fn reversal_and_cancellation_keep_the_original_page() {
        let mut p = Pager::default();
        p.drag(1280., -830.);
        p.release(5, 1280., 940.);
        assert_eq!(p.selected, 0);
        assert!(p.animate(1280., 30));
        assert!(p.grab(1280.));
        p.drag(1280., -2600.);
        p.settle(5, 1280., 0);
        assert_eq!(p.selected, 0);
        assert!(p.animate(1280., p.duration_ms - 1));
        assert!(p.offset.abs() <= 1280.);
        assert!(!p.animate(1280., i64::MAX));
        assert_eq!(p.offset, 0.);
    }

    #[test]
    fn repeated_commands_remove_complete_laps() {
        let mut p = Pager::default();
        for _ in 0..100 {
            p.settle(2, 1920., 1);
            p.animate(1920., 16);
            assert!(p.offset.abs() <= 1920. && p.duration_ms <= 410);
        }
        assert_eq!(p.selected, 0);
    }
}
