//! Hit areas for the header and the user's pinned shortcuts.
use super::interaction::{DockButton, Hit};
use super::layout::{Layout, Panel, Rect};
use crate::library::browser::{self, Browser};

pub const GRID: usize = 1;
pub const QUICK: usize = 2;
pub const SORT: usize = 3;
pub const COUNT: usize = 4;

const DUAL: &[usize] = &[0, GRID];
const SINGLE: &[usize] = &[0, GRID, QUICK];

pub struct Controls {
    pub rects: [Rect; COUNT],
    header: &'static [usize],
}

impl Controls {
    pub fn caption_area(layout: Layout) -> Rect {
        let panel = layout.panel;
        if let Some(r) = layout.folder {
            return r;
        }
        if layout.header_caption {
            let buttons = Self::library(layout).rects;
            Rect::new(buttons[0].r, 0., buttons[GRID].l, panel.header_height())
        } else {
            let mut area = panel.below_header();
            if layout.side() {
                area.l = panel.art_edge();
            }
            area
        }
    }

    pub fn library(layout: Layout) -> Self {
        let mut controls = Self::new(layout.panel, layout.side());
        if let Some(r) = layout.folder {
            let p = layout.panel;
            let h = p.header_height();
            let left = r.l + 10.;
            let right = r.r - 10.;
            let y = r.t + h * 0.5;
            controls.rects[0] = Rect::square(left + h * 0.5, y, h);
            if p.single {
                controls.rects[QUICK].b = r.t;
            }
            controls.rects[GRID] = Rect::square(right - h * 0.5, y, h);
            if layout.sort {
                controls.header = if p.single {
                    &[0, SORT, GRID, QUICK]
                } else {
                    &[0, SORT, GRID]
                };
                let width = 300.;
                controls.rects[SORT] = Rect::centered(right - h - width * 0.5, y, width, h);
            }
        }
        controls
    }
    pub fn new(panel: Panel, art: bool) -> Self {
        let Panel {
            w, wide, single, ..
        } = panel;
        let header = if single { SINGLE } else { DUAL };
        let mut regions = [Rect::default(); COUNT];
        let mut place = |id: usize, left, top, right, bottom| {
            regions[id] = Rect::new(left, top, right, bottom);
        };
        let margin = if wide { 40. } else { 18. };
        let head_h = panel.header_height();
        let header_left = if art { panel.art_edge() } else { margin };
        let header_right = if single {
            w - margin - if wide { 416. } else { 362. }
        } else {
            w - margin
        };
        place(0, header_left, 0., header_left + head_h, head_h);
        place(GRID, header_right - head_h, 0., header_right, head_h);
        if single {
            place(QUICK, header_right, 0., w - margin, head_h);
        }
        Self {
            rects: regions,
            header,
        }
    }

    pub fn step(&self, current: usize, delta: i32) -> usize {
        let row = self.header;
        let at = row.iter().position(|&it| it == current).unwrap_or_default();
        row[(at as i32 + delta.signum()).rem_euclid(row.len() as i32) as usize]
    }
    pub fn back_button(&self) -> Rect {
        self.rects[0]
    }
    pub fn center(&self, i: usize) -> f32 {
        self.rects[i].x()
    }
    pub fn nearest(&self, x: f32) -> usize {
        self.header
            .iter()
            .min_by(|&&a, &&b| {
                (self.center(a) - x)
                    .abs()
                    .total_cmp(&(self.center(b) - x).abs())
            })
            .copied()
            .unwrap_or(0)
    }
}

/// One glass surface, with separate targets for Apps and every shortcut.
pub struct Dock {
    apps: Option<Rect>,
    pub frame: Rect,
    pub divider: Option<f32>,
    pub tray: Rect,
    pub pin_size: f32,
    pitch: f32,
    count: usize,
}

impl Dock {
    pub fn new(layout: Layout, b: &Browser) -> Self {
        let p = layout.panel;
        let width = p.w - 2. * layout.shift;
        let center = p.w * 0.5 + layout.shift;
        let y = p.h - p.pick(94., 87.);
        let count = b.tray_keys().len();
        let show_apps = b.tab() != &browser::Tab::Apps;
        let height = p.pick(150., 132.);
        let button = p.pick(132., 118.);
        if count == 0 {
            let add = b.game_folder() || b.has_options();
            let paired = show_apps && add;
            let half = if paired { p.pick(72., 64.) } else { 0. };
            let width = if paired {
                4. * half
            } else if show_apps || add {
                button
            } else {
                0.
            };
            return Self {
                frame: Rect::centered(center, y, width, if paired { height } else { button }),
                apps: show_apps.then(|| Rect::square(center - half, y, button)),
                tray: if add {
                    Rect::square(center + half, y, button)
                } else {
                    Rect::default()
                },
                divider: paired.then_some(center),
                pitch: 0.,
                pin_size: 0.,
                count,
            };
        }

        // Reserve the fixed controller hints before fitting the pins.
        let leading = if show_apps { p.pick(138., 122.) } else { 0. };
        let padding = p.pick(40., 30.);
        let available = width - leading - padding - p.pick(392., 356.);
        let pitch = (available / count as f32)
            .clamp(p.pick(122., 112.), p.pick(148., 132.))
            .floor();
        let pin_size = p.pick(112_f32, 100.).min(pitch - p.pick(22., 20.));
        let span = count as f32 * pitch;
        let frame = Rect::centered(center, y, leading + span + padding, height);
        let tray = Rect::centered(center + leading * 0.5, y, span, height);
        let x = frame.l + height * 0.5 + 1.;
        // Bisect the visible gap, not the distance between unequal icons' centers.
        let dots_right = x + p.pick(28., 25.);
        let pin_left = tray.l + (pitch - pin_size) * 0.5;
        let split = (dots_right + pin_left) * 0.5;
        Self {
            frame,
            apps: show_apps.then(|| Rect::centered(x, y, (split - x - 3.) * 2., button)),
            divider: show_apps.then_some(split),
            tray,
            pin_size,
            pitch,
            count,
        }
    }
    pub fn slot(&self, i: usize) -> Rect {
        let x = self.tray.x() + (i as f32 + 0.5 - self.count as f32 * 0.5) * self.pitch;
        Rect::centered(x, self.tray.y(), self.pitch, self.tray.h())
    }
    pub fn items(&self) -> impl Iterator<Item = (Hit, Rect)> + '_ {
        let apps = self.apps.map(|r| (Hit::Dock(DockButton::Apps), r));
        let add = (self.count == 0 && self.tray.valid())
            .then_some((Hit::Dock(DockButton::Add), self.tray));
        apps.into_iter()
            .chain(add)
            .chain((0..self.count).map(|i| (Hit::Tray(i), self.slot(i))))
    }
    pub fn nearest(&self, x: f32) -> Option<Hit> {
        self.items()
            .min_by(|(_, a), (_, b)| (a.x() - x).abs().total_cmp(&(b.x() - x).abs()))
            .map(|(hit, _)| hit)
    }
    pub fn step(&self, current: Hit, delta: i32) -> Option<Hit> {
        let index = self.items().position(|(hit, _)| hit == current)?;
        let len = self.items().count();
        let next = (index as i32 + delta).rem_euclid(len as i32);
        self.items().nth(next as usize).map(|(hit, _)| hit)
    }
}
