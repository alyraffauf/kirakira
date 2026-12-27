//! Stable control identities for touch, controller and accessibility input.
pub use crate::library::browser::{DockButton, HeaderTool, SurfaceFocus};
use crate::{
    input::pager::{Pager, SwipeKind, should_commit_swipe},
    launcher::layout::wrap_step,
    library::browser::Browser,
};
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum CompanionButton {
    Home,
    Apps,
    Quick,
    Info,
    Brightness,
    Blank,
    Badges,
    Close,
    Zoom,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum DockTarget {
    Button(DockButton),
    Tray(usize),
}
impl DockTarget {
    pub fn from_surface(focus: SurfaceFocus) -> Option<Self> {
        match focus {
            SurfaceFocus::Dock(button) => Some(Self::Button(button)),
            SurfaceFocus::Tray(i) => Some(Self::Tray(i)),
            SurfaceFocus::Grid | SurfaceFocus::Tool(_) => None,
        }
    }
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum StatusButton {
    Home,
    Playing,
    Quick,
    Settings,
}
impl From<DockTarget> for Hit {
    fn from(target: DockTarget) -> Self {
        match target {
            DockTarget::Button(b) => Self::Dock(b),
            DockTarget::Tray(i) => Self::Tray(i),
        }
    }
}
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash)]
pub enum Hit {
    #[default]
    None,
    Tile(usize),
    Tray(usize),
    Tool(HeaderTool),
    Status(StatusButton),
    Page(i32),
    Favorite,
    Empty,
    Dock(DockButton),
    Jump(u8),
    Settings(usize),
    Cycle(usize, i32),
    Choice(usize, usize),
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
    Companion(CompanionButton),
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
    pub(super) source: crate::library::browser::Tab,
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
    pub touch_at: Option<i64>,
    // Returning from the other display restores the browser's surface selection.
    pub upper_status: Option<StatusButton>,
    pub targets: Vec<(StatusButton, f32)>,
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
    pub fn reset(&mut self, now: i64) {
        self.upper_status = None;
        self.selected_at = now;
        self.jump = None;
    }
    pub fn cancel_turn(&mut self) {
        self.pager = Pager::default();
        self.rows = Default::default();
        self.artwork = Default::default();
    }
    pub fn sync(&mut self, b: &Browser, width: f32, now: i64) {
        self.pager
            .animate(width, now.saturating_sub(self.settled_at));
        if self.pager.duration_ms == 0 {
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

pub struct SwipeRelease {
    pub width: f32,
    pub count: usize,
    pub velocity: Option<f32>,
    pub now_ms: i64,
    pub motion: bool,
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
        let change = should_commit_swipe(SwipeKind::Drawer, distance, height, speed);
        change.then_some(distance < 0.)
    }
    pub fn finish_swipe(&mut self, release: SwipeRelease) {
        let count = release.count;
        let step = self.swipe.release(release);
        self.page = wrap_step(self.page, step, count);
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
        self.pager.offset == 0. && self.pager.crossed == 0 && self.pager.duration_ms == 0
    }
    pub fn drag(&mut self, width: f32, distance: f32) {
        if self.pager.duration_ms != 0 {
            self.pager.grab(width);
        }
        self.pager.drag(width, distance);
    }
    pub fn release(
        &mut self,
        SwipeRelease {
            width,
            count,
            velocity,
            now_ms,
            motion,
        }: SwipeRelease,
    ) -> i32 {
        self.released = now_ms;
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
        self.pager.animate(width, now.saturating_sub(self.released))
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
