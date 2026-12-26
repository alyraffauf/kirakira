//! Stable control identities for touch, controller and accessibility input.
use crate::{input::pager::Pager, library::browser::Browser};
pub mod status {
    pub const HOME: usize = 0;
    pub const PLAYING: usize = 1;
    pub const QUICK: usize = 2;
    pub const SETTINGS: usize = 3;
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum DockButton {
    Apps,
    Add,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash)]
pub enum Hit {
    #[default]
    None,
    Tile(usize),
    Tray(usize),
    Tool(usize),
    Status(usize),
    Page(i32),
    Favorite,
    Empty,
    Dock(DockButton),
    Jump(u8),
    Settings(usize),
    Cycle(usize, i32),
    Hint(usize),
    Artwork,
    SessionOptions(usize),
    CloseSession(usize),
    Shade,
    List,
    Option(usize),
    Field(usize),
    Action(usize),
    Slider(usize),
    Keyboard(usize),
    Gallery(usize),
    Companion(usize),
    App(usize),
    Tab(usize),
    Scroll,
    Manual,
    Viewer,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Gesture {
    Tap,
    Hold,
    Preview,
    Page(i32),
    Extra(usize),
    Adjust(i32),
    Set(i32),
}

pub(super) struct TileDrag {
    pub(super) source: String,
    pub(super) folder: Option<usize>,
    pub(super) start: (f32, f32),
    pub(super) offset: (f32, f32),
    pub(super) finger: (f32, f32),
    pub(super) moved: bool,
    pub(super) hover: Option<(Hit, i64)>,
}
impl TileDrag {
    pub(super) fn stationary(&self, x: f32, y: f32) -> bool {
        !self.moved && (x - self.start.0).abs().max((y - self.start.1).abs()) < 27.
    }
    pub fn center(&self) -> (f32, f32) {
        (self.finger.0 + self.offset.0, self.finger.1 + self.offset.1)
    }
}

#[derive(Default)]
pub struct Focus {
    pub tool: Option<usize>,
    pub dock: Option<DockButton>,
    pub touch_at: Option<i64>,
    pub status: Option<usize>,
    pub targets: Vec<(usize, f32)>,
    pub pressed: Hit,
    pub(super) drag: Option<TileDrag>,
    pub(super) rows: super::layout::RowSlide,
    pub selected_at: i64,
    pub stride: i32,
    pub entered_at: i64,
    pub jump: Option<(u8, i64)>,
    pub pager: Pager,
    pub artwork: Swipe,
    pub settled_at: i64,
}
impl Focus {
    pub fn dock_hit(&self, b: &Browser) -> Option<Hit> {
        self.dock
            .map(Hit::Dock)
            .or_else(|| b.tray_index().map(Hit::Tray))
    }
    pub fn on_grid(&self, b: &Browser) -> bool {
        self.status.is_none() && self.tool.is_none() && self.dock_hit(b).is_none()
    }
    pub fn reset(&mut self, now: i64) {
        self.tool = None;
        self.dock = None;
        self.status = None;
        self.selected_at = now;
        self.jump = None;
    }
    pub fn cancel_turn(&mut self) {
        self.pager = Pager::default();
        self.rows = Default::default();
        self.artwork = Default::default();
    }
    pub fn sync(&mut self, b: &Browser, width: f32, now: i64) {
        self.pager.animate(
            width,
            now.saturating_sub(self.settled_at)
                .clamp(0, i32::MAX as i64) as i32,
        );
        if self.pager.duration == 0 {
            self.pager.selected = b.page_index() as i32;
        }
    }
}

#[derive(Default)]
pub struct Drawer {
    pub page: usize,
    pub swipe: Swipe,
    pub pull: f32,
}

impl Drawer {
    pub fn slide(&mut self, open: bool, y: f32, distance: f32, height: f32) {
        self.pull = if open {
            distance.clamp(0., height)
        } else if y > 135. {
            distance.clamp(-height, 0.)
        } else {
            0.
        };
    }
    /// Supply no velocity on cancellation, keeping the previous overlay.
    pub fn finish_pull(&mut self, height: f32, velocity: Option<f32>) -> Option<bool> {
        let distance = std::mem::take(&mut self.pull);
        let speed = velocity?;
        let change = if speed.abs() >= 900. && distance.abs() > 32. {
            speed * distance > 0.
        } else {
            distance.abs() > height * 0.5
        };
        change.then_some(distance < 0.)
    }
    pub fn finish_swipe(
        &mut self,
        n: usize,
        width: f32,
        velocity: Option<f32>,
        now: i64,
        motion: bool,
    ) {
        let step = self.swipe.release(width, n, velocity, now, motion);
        self.page = (self.page as i64 + i64::from(step)).rem_euclid(n.max(1) as i64) as usize;
    }
    pub fn reset_motion(&mut self) {
        self.pull = 0.;
        self.swipe = Swipe::default();
    }
}

/// Tracks a swipe relative to the current selection. Artwork and the app
/// drawer keep their own selection until the finger leaves the display.
#[derive(Default)]
pub struct Swipe {
    pager: Pager,
    released: i64,
}
impl Swipe {
    pub fn settled(&self) -> bool {
        self.pager.offset == 0. && self.pager.crossed == 0 && self.pager.duration == 0
    }
    pub fn drag(&mut self, width: f32, distance: f32) {
        if self.pager.duration != 0 {
            self.pager.grab(width);
        }
        self.pager.drag(width, distance);
    }
    pub fn release(
        &mut self,
        width: f32,
        count: usize,
        velocity: Option<f32>,
        now: i64,
        motion: bool,
    ) -> i32 {
        self.released = now;
        let count = count.max(1) as i32;
        if let Some(speed) = velocity
            && count > 1
        {
            self.pager.release(count, width, speed);
        } else {
            self.pager.settle(count, width, 0);
        }
        let step = self.pager.last_step;
        if !motion {
            *self = Self::default();
        }
        step
    }
    pub fn tick(&mut self, width: f32, now: i64) -> bool {
        self.pager.animate(
            width,
            now.saturating_sub(self.released).clamp(0, i32::MAX as i64) as i32,
        )
    }
    pub fn visible(
        &self,
        index: usize,
        count: usize,
        width: f32,
    ) -> impl Iterator<Item = (usize, f32)> {
        let n = count.max(1) as i64;
        let at = (index as i64 + i64::from(self.pager.crossed)).rem_euclid(n);
        let offset = self.pager.offset;
        let dir = if offset > 0. { -1 } else { 1 };
        let adjacent = (
            (at + dir).rem_euclid(n) as usize,
            offset + dir as f32 * width,
        );
        std::iter::once((at as usize, offset))
            .chain((count > 1 && offset != 0.).then_some(adjacent))
    }
}
