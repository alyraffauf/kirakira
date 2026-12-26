use crate::launcher::{
    interaction::Hit,
    layout::{Layout, Rect},
};

#[derive(Clone, Copy)]
enum SlideMotion {
    Settled,
    Moving {
        source: Hit,
        from: Rect,
        since_ms: i64,
    },
}

impl SlideMotion {
    fn position(self, target: Rect, now: i64) -> Option<Rect> {
        let Self::Moving { from, since_ms, .. } = self else {
            return None;
        };
        let ease = FocusSlide::progress(now, since_ms);
        if ease >= 1. {
            return None;
        }
        let mix = |a: f32, b: f32| a + (b - a) * ease;
        Some(Rect::new(
            mix(from.l, target.l),
            mix(from.t, target.t),
            mix(from.r, target.r),
            mix(from.b, target.b),
        ))
    }
}

/// Paint positions stay local to one display. Hit testing always uses the destination.
#[derive(Clone, Copy)]
pub(crate) struct FocusSlide {
    hit: Hit,
    motion: SlideMotion,
    shown: Rect,
    destination: (f32, f32),
}
impl FocusSlide {
    const MS: i64 = 120;

    pub(crate) fn on_page(self, index: usize, capacity: usize) -> bool {
        matches!(self.hit, Hit::Tile(previous) if previous / capacity == index / capacity)
    }
    pub(crate) fn source(self) -> Option<Hit> {
        match self.motion {
            SlideMotion::Settled => None,
            SlideMotion::Moving { source, .. } => Some(source),
        }
    }
    pub(crate) fn origin(self) -> Rect {
        match self.motion {
            SlideMotion::Settled => self.shown,
            SlideMotion::Moving { from, .. } => from,
        }
    }
    pub(crate) fn shown(self) -> Rect {
        self.shown
    }
    pub(crate) fn progress(now: i64, since: i64) -> f32 {
        let t = (now.saturating_sub(since) as f32 / Self::MS as f32).clamp(0., 1.);
        1. - (1. - t).powi(3)
    }
    pub(crate) fn settled_on(self, hit: Hit, now: i64) -> bool {
        self.hit == hit
            && match self.motion {
                SlideMotion::Settled => true,
                SlideMotion::Moving { since_ms, .. } => Self::progress(now, since_ms) >= 1.,
            }
    }

    fn nearby(self, hit: Hit, target: Rect) -> bool {
        // A second key press can arrive before the outline reaches the first tile.
        // Compare tile destinations, but resume the animation from the visible outline.
        match (self.hit, hit) {
            (Hit::Tile(_), Hit::Tile(_)) => {
                (target.x() - self.destination.0).abs() <= Layout::SLIDE_X
                    && (target.y() - self.destination.1).abs() <= Layout::SLIDE_Y
            }
            (Hit::Option(_), Hit::Option(_)) => {
                (target.x() - self.shown.x()).abs() < 1.
                    && (target.y() - self.shown.y()).abs() <= target.h() * 2.5
            }
            _ => false,
        }
    }

    fn motion_to(self, hit: Hit, now: i64) -> SlideMotion {
        if hit == self.hit {
            self.motion
        } else {
            SlideMotion::Moving {
                source: self.hit,
                from: self.shown,
                since_ms: now,
            }
        }
    }

    pub(super) fn next(previous: Option<Self>, hit: Hit, target: Rect, now: i64) -> Self {
        let mut slide = Self {
            hit,
            motion: SlideMotion::Settled,
            shown: target,
            destination: (target.x(), target.y()),
        };
        let Some(last) = previous else { return slide };
        if !last.nearby(hit, target) {
            return slide;
        }
        let motion = last.motion_to(hit, now);
        if let Some(shown) = motion.position(target, now) {
            slide.motion = motion;
            slide.shown = shown;
        }
        slide
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::launcher::view::{Draw, Panel, THEMES};
    use crate::testing::Canvas;
    #[test]
    fn focus_can_reverse_mid_slide_and_settles_without_requesting_another_frame() {
        let a = Rect::square(160., 160., 130.);
        let b = Rect::centered(370., 160., 105., 155.);
        let draw = |now, previous, hit, target, motion| {
            let mut canvas = Canvas::default();
            let mut d = Draw::new(&mut canvas, Panel::default(), &THEMES[0], now, motion);
            d.previous_focus = previous;
            let shown = d.slide_focus(hit, target);
            (shown, d.slide, d.next_frame)
        };
        let (_, start, _) = draw(0, None, Hit::Tile(0), a, true);
        let (shown, next, frame) = draw(20, start, Hit::Tile(1), b, true);
        assert_eq!((shown, frame), (a, Some(0)));
        assert_eq!(next.unwrap().source(), Some(Hit::Tile(0)));
        assert_eq!(next.unwrap().origin(), a);
        let (mid, moved, _) = draw(80, next, Hit::Tile(1), b, true);
        assert!(a.x() < mid.x() && mid.x() < b.x());
        assert!(a.h() < mid.h() && mid.h() < b.h());
        assert_eq!(moved.unwrap().source(), Some(Hit::Tile(0)));
        assert_eq!(moved.unwrap().origin(), a);
        let (shown, back, _) = draw(80, moved, Hit::Tile(0), a, true);
        assert_eq!(shown, mid);
        assert_eq!(back.unwrap().source(), Some(Hit::Tile(1)));
        let (shown, settled, frame) = draw(200, back, Hit::Tile(0), a, true);
        assert_eq!((shown, frame), (a, None));
        assert_eq!(settled.unwrap().source(), None);
        assert_eq!(settled.unwrap().origin(), a);
        let (shown, state, frame) = draw(90, back, Hit::Tile(0), a, false);
        assert_eq!((shown, frame), (a, None));
        assert!(state.is_none());
    }

    #[test]
    fn consecutive_tile_moves_continue_from_the_visible_outline() {
        let first = Rect::square(200., 200., 320.);
        let second = first.offset(Layout::SLIDE_X, 0.);
        let third = second.offset(Layout::SLIDE_X, 0.);
        let start = FocusSlide::next(None, Hit::Tile(0), first, 0);
        let moving = FocusSlide::next(Some(start), Hit::Tile(1), second, 100);
        let mid = FocusSlide::next(Some(moving), Hit::Tile(1), second, 190);
        let next = FocusSlide::next(Some(mid), Hit::Tile(2), third, 190);
        assert_eq!(next.shown, mid.shown);
        assert!(next.on_page(3, 4));
        assert!(!next.on_page(4, 4));
        assert_eq!(
            FocusSlide::next(Some(next), Hit::Tile(2), third, 310).shown,
            third
        );
    }

    #[test]
    fn focus_only_slides_within_a_nearby_group() {
        let a = Rect::centered(600., 150., 700., 80.);
        let b = a.offset(0., 95.);
        let first = FocusSlide::next(None, Hit::Option(0), a, 0);
        let next = FocusSlide::next(Some(first), Hit::Option(1), b, 10);
        assert_eq!(next.shown, a);
        let tile = Rect::square(615., 180., 102.);
        let grid = FocusSlide::next(Some(next), Hit::Tile(0), tile, 20);
        assert_eq!(grid.shown, tile);
        let last = tile.offset(760., 0.);
        assert_eq!(
            FocusSlide::next(Some(grid), Hit::Tile(7), last, 30).shown,
            last
        );
    }
}
