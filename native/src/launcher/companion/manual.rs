use crate::{
    input::pager::{SwipeKind, should_commit_swipe},
    launcher::layout::Rect,
    library::prefs::Prefs,
};

/// Pixel dimensions for PdfRenderer. Even badly shaped pages must fit the
/// allocation budget after rounding both sides, including a 1-pixel edge.
pub fn render_size(width: i32, height: i32, viewport: i32, zoom: f32) -> (i32, i32) {
    if width <= 0 || height <= 0 {
        return (0, 0);
    }
    const PIXELS: i64 = 4_194_304;
    let zoom = if zoom.is_finite() {
        zoom.clamp(1., 3.)
    } else {
        1.
    };
    let mut w = (viewport.max(1) as f64 * f64::from(zoom))
        .round()
        .clamp(1., i32::MAX as f64) as i64;
    let mut h = (w as f64 * f64::from(height) / f64::from(width))
        .round()
        .clamp(1., i32::MAX as f64) as i64;
    if w * h > PIXELS {
        let scale = (PIXELS as f64 / (w * h) as f64).sqrt();
        w = ((w as f64 * scale).floor() as i64).clamp(1, PIXELS);
        h = ((h as f64 * scale).floor() as i64).clamp(1, PIXELS / w);
    }
    (w as i32, h as i32)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ManualPageState {
    Idle,
    Loading,
    Displayed(usize),
    Error,
}

pub struct Manual {
    pub state: ManualPageState,
    pub total: usize,
    pub page: usize,
    pub zoom: f32,
    pub pan: (f32, f32),
    pub viewport: Rect,
    pub fitted: Rect,
    pub pinch: f32,
    pub last_tap: i64,
}
impl Default for Manual {
    fn default() -> Self {
        Self {
            state: ManualPageState::Idle,
            total: 0,
            page: 0,
            zoom: 1.,
            pan: (0., 0.),
            viewport: Rect::default(),
            fitted: Rect::default(),
            pinch: 0.,
            last_tap: 0,
        }
    }
}
impl Manual {
    pub fn open(&mut self, p: &Prefs, key: &str, pages: usize) {
        self.total = pages;
        self.state = if pages == 0 {
            ManualPageState::Error
        } else {
            ManualPageState::Idle
        };
        self.page =
            (p.number(&format!("manualPage/{key}")).max(0) as usize).min(pages.saturating_sub(1));
        self.reset();
    }
    pub fn step(&mut self, dir: i32) {
        if self.total == 0 {
            return;
        }
        let page = self
            .page
            .saturating_add_signed(dir as isize)
            .min(self.total - 1);
        if self.page == page {
            return;
        }
        self.page = page;
        self.reset();
        self.state = ManualPageState::Idle;
    }
    /// Called after a real frame. A request may still be pending, failed, or
    /// obsolete when a user flips through a large manual.
    pub fn remember(&mut self, p: &mut Prefs, key: &str) -> Option<(String, usize)> {
        let ManualPageState::Displayed(page) = self.state else {
            return None;
        };
        self.state = ManualPageState::Idle;
        if page != self.page || page >= self.total {
            return None;
        }
        let k = format!("manualPage/{key}");
        if p.has(&k) && p.number(&k) == page as i64 {
            return None;
        }
        p.set(k.clone(), page);
        Some((k, page))
    }
    pub fn reset(&mut self) {
        self.zoom = 1.;
        self.pan = (0., 0.);
        self.pinch = 0.;
    }
    pub fn toggle(&mut self) {
        if self.zoom > 1.05 {
            self.reset();
        } else {
            self.zoom_at(2., self.viewport.x(), self.viewport.y());
        }
    }
    pub fn zoom_at(&mut self, zoom: f32, x: f32, y: f32) {
        if !zoom.is_finite() {
            return;
        }
        let new = zoom.clamp(1., 2.5);
        let ratio = new / self.zoom;
        self.zoom = new;
        self.pan.0 = self.pan.0 * ratio + (x - self.fitted.x()) * (1. - ratio);
        self.pan.1 = self.pan.1 * ratio + (y - self.fitted.y()) * (1. - ratio);
        self.bound();
    }
    pub fn bound(&mut self) {
        let clamp = |v: f32, size: f32, screen: f32| {
            let edge = ((size * self.zoom - screen) * 0.5).max(0.);
            if v.is_finite() {
                v.clamp(-edge, edge)
            } else {
                0.
            }
        };
        self.pan.0 = clamp(self.pan.0, self.fitted.w(), self.viewport.w());
        self.pan.1 = clamp(self.pan.1, self.fitted.h(), self.viewport.h());
    }
    pub fn swipe(&self, dx: f32, dy: f32, speed: f32, slop: f32) -> i32 {
        let width = self.viewport.w();
        let distance = dx.abs();
        if self.zoom > 1.05 || width <= 0. || distance <= slop || distance <= dy.abs() * 1.25 {
            return 0;
        }
        if should_commit_swipe(SwipeKind::Manual { slop }, dx, width, speed) {
            if dx < 0. { 1 } else { -1 }
        } else {
            0
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn zoom_is_anchored_and_panning_reaches_edges_but_cannot_flip_pages() {
        let mut m = Manual {
            viewport: Rect::new(0., 0., 1000., 700.),
            ..Default::default()
        };
        m.fitted = m.viewport;
        assert_eq!(m.swipe(-200., 0., 0., 10.), 1);
        assert_eq!(m.swipe(20., 0., 920., 10.), -1);
        assert_eq!(m.swipe(200., 190., 0., 10.), 0);
        m.zoom_at(2., 700., 200.);
        assert_eq!(m.pan, (-200., 150.));
        assert_eq!(m.swipe(-300., 0., 0., 10.), 0);
        m.pan = (600., -900.);
        m.bound();
        assert_eq!(m.pan, (500., -350.));
        m.toggle();
        assert_eq!(m.pan, (0., 0.));
    }
    #[test]
    fn remembered_page_is_clamped_when_a_manual_is_replaced() {
        let mut p = Prefs::default();
        let mut m = Manual::default();
        m.open(&p, "game", 20);
        m.step(6);
        assert!(m.remember(&mut p, "game").is_none());
        m.state = ManualPageState::Displayed(6);
        m.remember(&mut p, "game").unwrap();
        m.open(&p, "game", 3);
        assert_eq!(m.page, 2);
        m.step(i32::MIN);
        m.state = ManualPageState::Displayed(2);
        assert!(m.remember(&mut p, "game").is_none());
        assert_eq!(p.number("manualPage/game"), 6);
        m.state = ManualPageState::Displayed(m.page);
        m.remember(&mut p, "game").unwrap();
        assert_eq!(m.page, 0);
        assert_eq!(p.number("manualPage/game"), 0);
    }
}
