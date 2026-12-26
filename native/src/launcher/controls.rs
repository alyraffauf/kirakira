//! Hit areas for the header and the user's pinned shortcuts.
use super::interaction::{DockButton, DockTarget, HeaderTool};
use super::layout::{Layout, Panel, Rect};
use crate::library::browser::{self, Browser};

use HeaderTool::*;
pub const COUNT: usize = HeaderTool::Sort as usize + 1;
impl std::ops::Index<HeaderTool> for [Rect; COUNT] {
    type Output = Rect;
    fn index(&self, tool: HeaderTool) -> &Rect {
        &self[tool as usize]
    }
}
impl std::ops::IndexMut<HeaderTool> for [Rect; COUNT] {
    fn index_mut(&mut self, tool: HeaderTool) -> &mut Rect {
        &mut self[tool as usize]
    }
}

const DUAL: &[HeaderTool] = &[Primary, Grid];
const SINGLE: &[HeaderTool] = &[Primary, Grid, Quick];

pub struct Controls {
    pub rects: [Rect; COUNT],
    header: &'static [HeaderTool],
}

impl Controls {
    pub fn caption_area(layout: Layout) -> Rect {
        let panel = layout.panel;
        if let Some(r) = layout.folder {
            return r;
        }
        if layout.header_caption {
            let buttons = Self::library(layout).rects;
            Rect::new(
                buttons[Primary].r,
                0.,
                buttons[Grid].l,
                panel.header_height(),
            )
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
            controls.rects[Primary] = Rect::square(left + h * 0.5, y, h);
            if p.single {
                controls.rects[Quick].b = r.t;
            }
            controls.rects[Grid] = Rect::square(right - h * 0.5, y, h);
            if layout.sort {
                controls.header = if p.single {
                    &[Primary, Sort, Grid, Quick]
                } else {
                    &[Primary, Sort, Grid]
                };
                let width = 300.;
                controls.rects[Sort] = Rect::centered(right - h - width * 0.5, y, width, h);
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
        let mut place = |id: HeaderTool, left, top, right, bottom| {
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
        place(Primary, header_left, 0., header_left + head_h, head_h);
        place(Grid, header_right - head_h, 0., header_right, head_h);
        if single {
            place(Quick, header_right, 0., w - margin, head_h);
        }
        Self {
            rects: regions,
            header,
        }
    }

    pub fn step(&self, current: HeaderTool, delta: i32) -> HeaderTool {
        let row = self.header;
        let at = row.iter().position(|&it| it == current).unwrap_or_default();
        row[(at as i32 + delta.signum()).rem_euclid(row.len() as i32) as usize]
    }
    pub fn back_button(&self) -> Rect {
        self.rects[Primary]
    }
    pub fn center(&self, i: HeaderTool) -> f32 {
        self.rects[i].x()
    }
    pub fn nearest(&self, x: f32) -> HeaderTool {
        self.header
            .iter()
            .min_by(|&&a, &&b| {
                (self.center(a) - x)
                    .abs()
                    .total_cmp(&(self.center(b) - x).abs())
            })
            .copied()
            .unwrap_or(Primary)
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
    pub fn items(&self) -> impl Iterator<Item = (DockTarget, Rect)> + '_ {
        let apps = self.apps.map(|r| (DockTarget::Button(DockButton::Apps), r));
        let add = (self.count == 0 && self.tray.valid())
            .then_some((DockTarget::Button(DockButton::Add), self.tray));
        apps.into_iter()
            .chain(add)
            .chain((0..self.count).map(|i| (DockTarget::Tray(i), self.slot(i))))
    }
    pub fn nearest(&self, x: f32) -> Option<DockTarget> {
        self.items()
            .min_by(|(_, a), (_, b)| (a.x() - x).abs().total_cmp(&(b.x() - x).abs()))
            .map(|(hit, _)| hit)
    }
    pub fn step(&self, current: DockTarget, delta: i32) -> Option<DockTarget> {
        let index = self.items().position(|(hit, _)| hit == current)?;
        let len = self.items().count();
        let next = (index as i32 + delta).rem_euclid(len as i32);
        self.items().nth(next as usize).map(|(hit, _)| hit)
    }
}
