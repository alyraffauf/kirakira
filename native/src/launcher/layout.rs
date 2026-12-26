//! All touch, drawing, scroll and accessibility coordinates are in the
//! panel's design units. Letterboxing adds usable space between rows.
#[cfg(test)]
use crate::library::browser::Navigate;
use crate::{
    input::grid::{self, Grid},
    library::browser::Browser,
    library::prefs::Prefs,
};
#[derive(Clone, Copy, Default, Debug, PartialEq)]
pub struct Rect {
    pub l: f32,
    pub t: f32,
    pub r: f32,
    pub b: f32,
}
impl Rect {
    pub const fn new(l: f32, t: f32, r: f32, b: f32) -> Self {
        Self { l, t, r, b }
    }
    pub fn centered(x: f32, y: f32, w: f32, h: f32) -> Self {
        Self::new(x - w * 0.5, y - h * 0.5, x + w * 0.5, y + h * 0.5)
    }
    pub fn square(x: f32, y: f32, size: f32) -> Self {
        Self::centered(x, y, size, size)
    }
    pub fn w(self) -> f32 {
        self.r - self.l
    }
    pub fn h(self) -> f32 {
        self.b - self.t
    }
    pub fn x(self) -> f32 {
        (self.l + self.r) * 0.5
    }
    pub fn y(self) -> f32 {
        (self.t + self.b) * 0.5
    }
    pub fn offset(self, x: f32, y: f32) -> Self {
        Self::new(self.l + x, self.t + y, self.r + x, self.b + y)
    }
    pub fn scale(self, s: f32) -> Self {
        Self::new(self.l * s, self.t * s, self.r * s, self.b * s)
    }
    pub fn enlarge(self, s: f32) -> Self {
        Self::centered(self.x(), self.y(), self.w() * s, self.h() * s)
    }
    pub fn inset(self, d: f32) -> Self {
        Self::new(self.l + d, self.t + d, self.r - d, self.b - d)
    }
    #[cfg(test)]
    pub fn intersects(self, b: Self) -> bool {
        self.l < b.r && self.r > b.l && self.t < b.b && self.b > b.t
    }
    pub fn union(self, b: Self) -> Self {
        Self::new(
            self.l.min(b.l),
            self.t.min(b.t),
            self.r.max(b.r),
            self.b.max(b.b),
        )
    }
    pub fn intersection(self, b: Self) -> Self {
        Self::new(
            self.l.max(b.l),
            self.t.max(b.t),
            self.r.min(b.r),
            self.b.min(b.b),
        )
    }
    pub fn contains(self, x: f32, y: f32) -> bool {
        x >= self.l && x < self.r && y >= self.t && y < self.b
    }
    pub fn valid(self) -> bool {
        self.w() > 0. && self.h() > 0. && self.w().is_finite() && self.h().is_finite()
    }
    pub fn fit(self, w: f32, h: f32) -> Self {
        let scale = (self.w() / w).min(self.h() / h);
        Self::centered(self.x(), self.y(), w * scale, h * scale)
    }
    pub fn cover(self, w: f32, h: f32, focus: f32) -> Self {
        let scale = (self.w() / w).max(self.h() / h);
        let sw = w * scale;
        let left = (self.x() - sw * focus).max(self.r - sw).min(self.l);
        Self::centered(left + sw / 2., self.y(), sw, h * scale)
    }
}
#[derive(Default, Debug, Clone, Copy, PartialEq)]
pub struct Metrics {
    pub width: i32,
    pub height: i32,
    pub dpi: i32,
    pub xdpi: f32,
    pub ydpi: f32,
    pub external: bool,
    pub television: bool,
}
impl Metrics {
    pub fn docked(self) -> bool {
        if self.width < 1920 || self.height < 1080 {
            return false;
        }
        if self.television || self.external {
            return true;
        }
        let (w, h) = (self.width as f32, self.height as f32);
        if [self.xdpi, self.ydpi]
            .iter()
            .all(|d| (50.0..=1000.).contains(d))
        {
            let size = (w / self.xdpi).hypot(h / self.ydpi);
            if (10.0..=120.).contains(&size) {
                return true;
            }
            if (3.0..=8.5).contains(&size) {
                return false;
            }
        }
        let density = self.dpi as f32 / 160.;
        (w >= 2560. && h >= 1440.) || (density > 0. && w / density >= 1200. && h / density >= 675.)
    }
}
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Panel {
    pub wide: bool,
    pub single: bool,
    pub docked: bool,
    pub scale: f32,
    pub w: f32,
    pub h: f32,
    pub inset: f32,
    pub extra: f32,
}
impl Default for Panel {
    fn default() -> Self {
        Self::new(
            Metrics {
                width: 1920,
                height: 1080,
                ..Default::default()
            },
            true,
        )
    }
}
impl Panel {
    pub fn new(m: Metrics, single: bool) -> Self {
        let (w, h) = (m.width.max(1) as f32, m.height.max(1) as f32);
        let wide = w / h >= 1.5;
        let (cw, ch) = if wide { (1920., 1080.) } else { (1280., 960.) };
        let scale = (w / cw).min(h / ch);
        let (w, h) = ((w / scale).max(cw), (h / scale).max(ch));
        Self {
            wide,
            single,
            docked: wide && m.docked(),
            scale,
            w,
            h,
            inset: (w - cw) / 2.,
            extra: h - ch,
        }
    }
    pub fn pick<T>(self, wide: T, narrow: T) -> T {
        if self.wide { wide } else { narrow }
    }
    pub fn screen(self) -> Rect {
        Rect::new(0., 0., self.w, self.h)
    }
    pub fn cover_pixels(self, edge: f32) -> u16 {
        // Small variations in the target share a decode. Never upscale the source.
        ((edge * self.scale / 32.).ceil() as u16).clamp(3, 15) * 32
    }
    /// Keep artwork full-bleed, but reserve the header for controls, even on video.
    pub fn below_header(self) -> Rect {
        Rect::new(0., self.header_height(), self.w, self.h)
    }
    pub fn dock(self) -> f32 {
        self.h - self.pick(148., 144.)
    }
    pub fn page_dots_y(self) -> f32 {
        self.h - self.pick(210., 197.)
    }
    pub fn caption_radius(self) -> f32 {
        self.pick(33., 30.5)
    }
    pub const CAPTION_TIP: f32 = 23.5;
    fn caption_height(self) -> f32 {
        self.caption_radius() * 2. + Self::CAPTION_TIP
    }
    fn caption_gap(self) -> f32 {
        self.pick(24., 20.)
    }
    pub fn radius(self) -> f32 {
        self.pick(56., 46.)
    }
    pub fn art_edge(self) -> f32 {
        self.inset + 624.
    }
    pub fn artwork_width(self) -> f32 {
        if self.single {
            self.inset + 663.
        } else {
            self.w * 0.645
        }
    }
    pub fn header_height(self) -> f32 {
        self.pick(132., 100.)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Density {
    Large,
    #[default]
    Medium,
    Compact,
}
impl Density {
    pub const ALL: [Self; 3] = [Self::Large, Self::Medium, Self::Compact];
    pub fn key(self) -> &'static str {
        match self {
            Self::Large => "LARGE",
            Self::Medium => "MEDIUM",
            Self::Compact => "COMPACT",
        }
    }
    pub fn label(self) -> &'static str {
        match self {
            Self::Large => "Large",
            Self::Medium => "Medium",
            Self::Compact => "Compact",
        }
    }
    pub fn read(prefs: &Prefs) -> Self {
        Self::ALL
            .into_iter()
            .find(|d| prefs.string("gridDensity") == d.key())
            .unwrap_or_else(|| {
                if prefs.flag("dense", false) {
                    Self::Compact
                } else {
                    Self::Medium
                }
            })
    }
    pub fn save(self, prefs: &mut Prefs) {
        prefs.set("gridDensity", self.key());
        prefs.set("dense", self == Self::Compact);
    }
    pub fn next(self, step: i32) -> Self {
        Self::ALL[wrap_step(self as usize, step, Self::ALL.len())]
    }
}

type RowLifts = [f32; grid::MAX_ROWS];

#[derive(Debug, Clone, Copy)]
pub struct Layout {
    pub panel: Panel,
    pub grid: Grid,
    pub folder: Option<Rect>,
    pub sort: bool,
    pub size: f32,
    pub pitch: f32,
    grid_center: f32,
    pub step: f32,
    pub case_height: f32,
    top: f32,
    raised: RowLifts,
    lift: f32,
    pub header_caption: bool,
    pub caption_y: f32,
    pub shift: f32,
}
impl Layout {
    pub const FOCUS_GROWTH: f32 = 0.08;
    pub const MAX_FOCUS_BORDER: f32 = 8.;
    pub const SLIDE_X: f32 = 410.;
    pub const SLIDE_Y: f32 = 390.;

    fn focused_height(self) -> f32 {
        self.size.max(self.case_height) * (1. + Self::FOCUS_GROWTH)
    }
    fn profile(panel: Panel, has_art: bool) -> grid::DisplayProfile {
        let art = panel.wide && panel.single && has_art;
        match (panel.wide, panel.docked, art) {
            (false, _, _) => grid::DisplayProfile::Narrow,
            (_, false, false) => grid::DisplayProfile::Wide,
            (_, true, false) => grid::DisplayProfile::WideDocked,
            (_, false, true) => grid::DisplayProfile::WideArt,
            (_, true, true) => grid::DisplayProfile::WideArtDocked,
        }
    }
    pub fn folder_preview(panel: Panel, density: Density, has_art: bool) -> Self {
        let side = panel.wide && panel.single && has_art;
        let center = if side {
            (panel.art_edge() + panel.w - panel.inset) * 0.5
        } else {
            panel.w * 0.5
        };
        let width = if side {
            1170.
        } else {
            panel.pick(1370., 1126.)
        };
        let r = Rect::centered(center, panel.h * 0.5, width, panel.h - 188.);
        let (columns, rows) = [(3, 2), (4, 2), (6, 3)][density as usize];
        let gap = panel.caption_height() + panel.caption_gap() + 10.;
        let height = r.h() - panel.header_height() - gap - 78.;
        let step = (height / rows as f32).min(Self::SLIDE_Y);
        let pitch = ((r.w() - 64.) / columns as f32)
            .min(step * 1.15)
            .min(Self::SLIDE_X);
        let size = (pitch.min(step) * 0.89).floor();
        Self {
            panel,
            folder: Some(r),
            sort: false,
            grid: Grid { columns, rows },
            size,
            pitch,
            grid_center: r.x(),
            step,
            case_height: size,
            top: r.t + panel.header_height() + gap + (height - step * (rows - 1) as f32) * 0.5,
            raised: RowLifts::default(),
            lift: gap,
            header_caption: false,
            caption_y: r.t + panel.header_height() + 48.,
            shift: r.x() - panel.w * 0.5,
        }
    }
    pub fn cover_pixels(self) -> u16 {
        // Size for the peak of the focus bounce, including taller fitted cases.
        self.panel.cover_pixels(self.focused_height())
    }
    pub fn library(panel: Panel, b: &Browser, density: Density) -> Self {
        if b.home() {
            return Self::home(panel, density, b.has_art());
        }
        let len = b.items_count();
        let mut layout = if b.game_folder() {
            let mut folder = Self::folder_preview(panel, density, b.has_art());
            folder.sort = b.system();
            folder
        } else {
            Self::collection(panel, density, b.has_art())
        };
        if len > 0 {
            if layout.folder.is_none() {
                layout.place_rows();
            }
            // Moving has no caption, so no row needs to make room for one.
            if b.moving() && layout.folder.is_some() {
                layout.top -= layout.lift * 0.5;
            } else if !b.moving() {
                let row = (b.cursor() % layout.capacity()) / layout.grid.columns as usize;
                layout.raised[..row].fill(1.);
            }
        }
        layout
    }
    pub fn apps(panel: Panel, density: Density) -> Self {
        Self::collection(panel, density, false)
    }
    pub(super) fn home(panel: Panel, density: Density, has_art: bool) -> Self {
        // Home labels share the header with the controls. Every row can use
        // the full space down to the page dots, even as focus moves.
        let profile = Self::profile(panel, has_art);
        let (columns, rows) = match profile {
            grid::DisplayProfile::Narrow => [(3, 2), (4, 2), (6, 3)],
            grid::DisplayProfile::Wide => [(4, 2), (5, 2), (9, 4)],
            grid::DisplayProfile::WideDocked => [(6, 2), (7, 3), (10, 5)],
            grid::DisplayProfile::WideArt => [(4, 2), (5, 2), (7, 3)],
            grid::DisplayProfile::WideArtDocked => [(5, 3), (7, 4), (9, 5)],
        }[density as usize];
        let side = matches!(
            profile,
            grid::DisplayProfile::WideArt | grid::DisplayProfile::WideArtDocked
        );
        let left = if side { panel.art_edge() } else { panel.inset };
        let margin = if side { 12. } else { 32. };
        let pitch = (panel.w - panel.inset - left - 2. * margin) / columns as f32;
        let top = panel.header_height();
        let height = panel.page_dots_y() - 24. - top;
        // Keep adjacent tiles within the focus animation's travel limits.
        let step = (height / rows as f32).min(Self::SLIDE_Y);
        let pitch = pitch.min(step * 1.15).min(Self::SLIDE_X);
        // Reserve space for the 8% focus bounce, border and shadow.
        let fill = match (profile, density) {
            (grid::DisplayProfile::Wide, Density::Medium) => 0.78,
            (grid::DisplayProfile::WideArt, Density::Medium) => 0.92,
            _ => 0.89,
        };
        let size = (pitch * fill).min(step * 0.90).floor();
        Self {
            panel,
            folder: None,
            sort: false,
            grid: Grid { columns, rows },
            size,
            pitch,
            grid_center: (left + panel.w - panel.inset) * 0.5,
            step,
            case_height: (size * 1.07).min(step * 0.90),
            top: top + (height - step * (rows - 1) as f32) * 0.5,
            raised: RowLifts::default(),
            lift: 0.,
            header_caption: true,
            caption_y: top * 0.5,
            // Keep the dock and its controller hints aligned with other tabs.
            shift: if side { 277. } else { 0. },
        }
    }
    fn collection(panel: Panel, density: Density, has_art: bool) -> Self {
        let profile = Self::profile(panel, has_art);
        let grid::GridSpec {
            columns,
            rows,
            tile_size: size,
            pitch,
            step,
            top,
            shift,
        } = grid::layout(profile, density as i32);
        let grid = Grid { columns, rows };
        let gap = panel.extra / (rows as f32 + 1.);
        // Tools and dock items have no grid row to anchor their caption.
        let caption_y = (top + gap - size * 0.58 - 68.).clamp(
            if panel.single {
                panel.pick(145., 120.)
            } else {
                106.
            },
            panel.pick(166., 126.),
        );
        Self {
            panel,
            folder: None,
            sort: false,
            grid,
            size,
            pitch,
            grid_center: panel.w * 0.5 + shift,
            step: step + gap,
            case_height: ((step + gap) * 0.78).min(size * 1.07),
            header_caption: false,
            caption_y,
            top: top + gap,
            raised: RowLifts::default(),
            lift: 0.,
            shift,
        }
    }
    fn place_rows(&mut self) {
        let p = self.panel;
        // Place rows as if the page were full and had page dots, so the first
        // row never moves with the number of items or pages.
        let gaps = (self.grid.rows - 1) as f32;
        let bottom = p.page_dots_y() - 36.;
        // Reserve the largest slot so a late cover or a horizontal move
        // never pushes the other rows around. Only compress empty space.
        let height = self.case_height.max(self.size);
        let half = (self.focused_height() * 0.5).ceil();
        let title = p.caption_height() + p.caption_gap();
        let first = p.header_height() + title + half;
        let last = bottom - half;
        if gaps > 0. {
            self.step = self.step.min((last - first) / gaps);
        }
        let span = self.step * gaps;
        let middle = (p.header_height() + bottom + p.caption_height()) * 0.5;
        self.top = (middle - span * 0.5).max(first).min(last - span);
        self.lift = (title + half + height * 0.5 + 16. - self.step)
            .min(self.top - height * 0.5 - p.header_height())
            .max(0.);
    }
    pub(super) fn close_gap(&mut self) {
        self.raised.fill(0.);
    }
    pub(super) fn animate_rows(&mut self, slide: &mut RowSlide, now: i64, motion: bool) -> u8 {
        slide.apply(&mut self.raised, now, motion && self.lift > 0.)
    }
    pub(crate) fn caption_above(&mut self, top: f32, cell: Rect) {
        let p = self.panel;
        if self.header_caption {
            return;
        }
        // Very wide artwork leaves empty space in the square touch target.
        let y = top - p.caption_gap() - p.caption_height() + p.caption_radius();
        self.caption_y = y.min(cell.t - 42.);
    }
    /// Vertical extent of the caption, including its pointer and shadow.
    pub fn caption_band(self) -> Rect {
        let radius = self.panel.caption_radius();
        Rect::new(
            0.,
            self.caption_y - radius - 32.,
            self.panel.w,
            self.caption_y + radius + Panel::CAPTION_TIP + 36.,
        )
    }

    pub fn bounds(self) -> Rect {
        self.folder.unwrap_or(self.panel.screen())
    }
    pub fn page_dots_y(self) -> f32 {
        self.folder.map_or(self.panel.page_dots_y(), |r| r.b - 42.)
    }
    pub fn capacity(self) -> usize {
        (self.grid.columns * self.grid.rows) as usize
    }
    pub fn side(self) -> bool {
        self.shift > 0.
    }
    pub(super) fn page_edge(self, x: f32) -> i32 {
        let w = self.panel.w;
        let left = if self.side() {
            self.panel.art_edge()
        } else {
            0.
        };
        // Leave the middle of each outer tile available for dropping, even
        // on dense grids.
        let last = self.grid.columns as usize - 1;
        let first_x = self.center(0).0;
        let last_x = self.center(last).0;
        let zone = ((w - left) * 0.09).min(150.);
        if x < (left + zone).min(first_x - self.size * 0.25) {
            -1
        } else if x > (w - zone).max(last_x + self.size * 0.25) {
            1
        } else {
            0
        }
    }
    /// Every slot is fixed. Pages fill from the top left, however few items
    /// they hold.
    pub fn center(self, i: usize) -> (f32, f32) {
        let cols = self.grid.columns as usize;
        let line = i % self.capacity() / cols;
        let offset = (i % cols) as f32 - (cols as f32 - 1.) * 0.5;
        let x = self.grid_center + offset * self.pitch;
        let rise = self.raised[line] * self.lift;
        let y = self.top + line as f32 * self.step - rise;
        (x, y)
    }
    pub fn tile(self, i: usize) -> Rect {
        let (x, y) = self.center(i);
        Rect::square(x, y, self.size)
    }
}

/// Interpolate the row positions together. Animating a single row index
/// instead would move each row in sequence when skipping over a game.
#[derive(Default)]
pub(super) struct RowSlide {
    from: RowLifts,
    to: Option<RowLifts>,
    since: i64,
    duration: f32,
}

impl RowSlide {
    fn apply(&mut self, raised: &mut RowLifts, now: i64, motion: bool) -> u8 {
        if !motion {
            self.to = None;
            return 255;
        }
        let target = *raised;
        let Some(old) = self.to.replace(target) else {
            self.duration = 0.;
            return 255;
        };
        let elapsed = (now - self.since).max(0) as f32;
        if elapsed >= self.duration {
            if old == target {
                return 255;
            }
            *raised = old;
        } else {
            let t = elapsed / self.duration;
            let ease = t * t * (3. - 2. * t);
            *raised = std::array::from_fn(|i| self.from[i] + (old[i] - self.from[i]) * ease);
        }
        if old != target {
            // Reverse at the current position. Short moves take less time,
            // with the same initial acceleration as a full row shift.
            self.from = *raised;
            self.since = now;
            let distance = self
                .from
                .iter()
                .zip(target)
                .map(|(a, b)| (a - b).abs())
                .fold(0., f32::max);
            self.duration = 190. * distance.sqrt();
        }
        // Reveal the label only after the cases have cleared it.
        let remaining = self.duration - (now - self.since).max(0) as f32;
        (255. * (1. - remaining / 45.).clamp(0., 1.)) as u8
    }
}

pub(crate) fn wrap_step(index: usize, delta: i32, len: usize) -> usize {
    (index as i128 + i128::from(delta)).rem_euclid(len.max(1) as i128) as usize
}

#[derive(Clone, Copy, Default, Debug, serde::Serialize, serde::Deserialize)]
pub struct ListCursor {
    pub index: usize,
    pub first: usize,
}

impl ListCursor {
    // Key navigation moves the cursor first. A drag moves the viewport
    // first and leaves the cursor alone while the same row is visible.
    pub fn reveal(&mut self, index: usize, len: usize, count: usize) {
        self.index = index.min(len.saturating_sub(1));
        self.first = self
            .first
            .min(len.saturating_sub(count))
            .clamp((self.index + 1).saturating_sub(count), self.index);
    }
    pub fn pan(&mut self, len: usize, count: usize, delta: isize) {
        if len <= count || delta == 0 {
            return;
        }
        self.first = self.first.saturating_add_signed(delta).min(len - count);
        self.index = self.index.clamp(self.first, self.first + count - 1);
    }
}

pub struct ChoiceLayout {
    pub width: f32,
    pub extra: f32,
    pub fields: bool,
}

pub struct Rows {
    pub rect: Rect,
    pub area: Rect,
    pub height: f32,
    pub count: usize,
}
impl Rows {
    pub fn choices(
        panel: Panel,
        len: usize,
        ChoiceLayout {
            width,
            extra,
            fields,
        }: ChoiceLayout,
    ) -> Self {
        let height = if fields {
            panel.pick(124., 114.)
        } else {
            panel.pick(112., 103.)
        };
        let fixed = 114. + 130. + extra;
        let count = (((panel.h - 84. - fixed) / height).floor() as usize).clamp(1, 7);
        let rect = Rect::centered(
            panel.w * 0.5,
            panel.h * 0.5,
            width,
            len.clamp(1, count) as f32 * height + fixed,
        );
        Self {
            rect,
            area: Rect::new(
                rect.l + 25.,
                rect.t + 114. + extra,
                rect.r - 25.,
                rect.b - 130.,
            ),
            height,
            count,
        }
    }

    pub fn row(&self, index: usize) -> Rect {
        let t = self.area.t + index as f32 * self.height;
        Rect::new(self.area.l, t, self.area.r - 10., t + self.height)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn physical_diagonal_precedes_virtual_density() {
        let rp = Metrics {
            width: 1920,
            height: 1080,
            xdpi: 400.,
            ydpi: 400.,
            dpi: 160,
            ..Default::default()
        };
        assert!(!rp.docked());
        assert!(
            Metrics {
                external: true,
                ..rp
            }
            .docked()
        );
        assert!(
            Metrics {
                xdpi: 180.,
                ydpi: 180.,
                ..rp
            }
            .docked()
        );
    }
    #[test]
    fn the_first_tile_stays_put_however_many_items_there_are() {
        for (width, height) in [(1920, 1080), (1280, 960), (2392, 1080)] {
            let panel = Panel::new(
                Metrics {
                    width,
                    height,
                    ..Default::default()
                },
                false,
            );
            let mut b = Browser::new(&mut Prefs::default());
            for tab in [crate::library::shelf::HOME, crate::library::browser::ALL] {
                b.navigate(Navigate::Open(crate::library::browser::Tab::parse(tab)));
                for density in Density::ALL {
                    b.layout_fixture(1, false);
                    let single = Layout::library(panel, &b, density).tile(0);
                    assert!(single.x() < panel.w * 0.5);
                    for count in [2, 7, 100] {
                        b.layout_fixture(count, false);
                        let layout = Layout::library(panel, &b, density);
                        for first in (0..count).step_by(layout.capacity()) {
                            assert_eq!(layout.tile(first), single, "{tab} {density:?} {count}");
                        }
                    }
                }
            }
        }
    }
    #[test]
    fn active_tile_does_not_run_into_header_or_dock() {
        for (w, h) in [
            (1920, 1080),
            (1280, 720),
            (1280, 960),
            (2560, 1440),
            (2392, 1080),
            (1200, 800),
        ] {
            for single in [true, false] {
                let panel = Panel::new(
                    Metrics {
                        width: w,
                        height: h,
                        external: w == 2560,
                        ..Default::default()
                    },
                    single,
                );
                let mut b = Browser::new(&mut Prefs::default());
                for d in Density::ALL {
                    for art in [true, false] {
                        let folder = Layout::folder_preview(panel, d, art);
                        for i in 0..folder.capacity() {
                            let tile = folder.tile(i).enlarge(1. + Layout::FOCUS_GROWTH);
                            let bounds = folder.bounds();
                            assert!(
                                bounds.contains(tile.l, tile.t) && bounds.contains(tile.r, tile.b),
                                "{folder:?} {tile:?}"
                            );
                        }
                        for tab in [crate::library::shelf::HOME, crate::library::browser::ALL] {
                            b.navigate(Navigate::Open(crate::library::browser::Tab::parse(tab)));
                            b.layout_fixture(b.items_count(), art);
                            let layout = Layout::library(panel, &b, d);
                            if b.home() {
                                let focus = layout
                                    .tile(0)
                                    .enlarge(1. + Layout::FOCUS_GROWTH)
                                    .inset(-Layout::MAX_FOCUS_BORDER);
                                if layout.side() {
                                    assert!(focus.l >= panel.art_edge(), "{layout:?} {focus:?}");
                                }
                                assert!(focus.r < layout.tile(1).l);
                                assert!(focus.b < layout.tile(layout.grid.columns as usize).t);
                            }
                            for i in 0..layout.capacity() {
                                let r = layout.tile(i).enlarge(1.036);
                                assert!(
                                    r.l > 0.
                                        && r.r < panel.w
                                        && r.t > panel.header_height()
                                        && r.b < panel.dock(),
                                    "{layout:?} {r:?}"
                                );
                            }
                        }
                    }
                }
            }
        }
    }
}
