//! Cursor, focus and page navigation across the library and both displays.
use super::{
    controls::Controls,
    home::{Cue, Home, Route},
    interaction::{DockTarget, StatusButton, SurfaceFocus},
    layout::Layout,
};
use crate::library::browser::Navigate;
use crate::{
    input::Key,
    library::{browser, search, shelf},
};

impl Home {
    fn controls(&self) -> Controls {
        Controls::library(self.layout())
    }
    fn selected_x(&self) -> f32 {
        if self.b.items_count() == 0 {
            self.panel().w * 0.5
        } else {
            self.layout().center(self.b.cursor()).0
        }
    }
    fn focus_dock(&mut self, target: DockTarget) {
        self.focus.reset(self.now);
        self.b.focus_surface(match target {
            DockTarget::Button(button) => SurfaceFocus::Dock(button),
            DockTarget::Tray(i) => SurfaceFocus::Tray(i),
        });
    }
    fn cross_display(&mut self, k: Key, repeated: bool) -> bool {
        if !self.dual || self.focus.targets.is_empty() {
            return false;
        }
        let toward = if self.swapped() {
            k == Key::Down
        } else {
            k == Key::Up
        };
        let f = &self.focus;
        if let Some(current) = f.upper_status {
            if !k.vertical() {
                let i = self
                    .focus
                    .targets
                    .iter()
                    .position(|t| t.0 == current)
                    .unwrap_or(0);
                let next = (i as i32 + k.delta()).rem_euclid(self.focus.targets.len() as i32);
                self.focus.upper_status = Some(self.focus.targets[next as usize].0);
            } else if !toward {
                self.focus.upper_status = None;
            } else {
                if !repeated {
                    self.sound(Cue::Bump, 0);
                }
                return true;
            }
        } else {
            let edge = if self.swapped() {
                DockTarget::from_surface(self.b.surface()).is_some()
                    || (self.b.surface() == SurfaceFocus::Grid
                        && self.b.bottom_row()
                        && (self.b.game_folder() || self.dock().items().next().is_none()))
            } else {
                matches!(self.b.surface(), SurfaceFocus::Tool(_))
            };
            if !toward || !edge || self.b.moving() {
                return false;
            }
            if repeated {
                return true;
            }
            let x = if let SurfaceFocus::Tool(i) = self.b.surface() {
                self.controls().center(i)
            } else {
                let current = DockTarget::from_surface(self.b.surface());
                self.dock()
                    .items()
                    .find(|(hit, _)| Some(*hit) == current)
                    .map_or(self.selected_x(), |(_, r)| r.x())
            };
            let x = x / self.panel().w;
            // Match Start's first choice while a session is available.
            let targets = &self.focus.targets;
            self.focus.upper_status = targets
                .iter()
                .find(|t| t.0 == StatusButton::Playing)
                .or_else(|| {
                    targets
                        .iter()
                        .min_by(|a, b| (a.1 - x).abs().total_cmp(&(b.1 - x).abs()))
                })
                .map(|t| t.0);
        }
        self.sound(Cue::Focus, k.delta());
        true
    }
    pub fn move_cursor(&mut self, k: Key, repeated: bool) {
        if !k.arrow() || self.cross_display(k, repeated) {
            return;
        }
        let delta = k.delta();
        let mut cue = Cue::Focus;
        if let Some(hit) = DockTarget::from_surface(self.b.surface()) {
            if k == Key::Up {
                self.clear_focus();
            } else if !k.vertical()
                && let Some(next) = self.dock().step(hit, delta)
                && next != hit
            {
                self.focus_dock(next);
            } else {
                cue = Cue::Bump;
            }
        } else if let SurfaceFocus::Tool(i) = self.b.surface() {
            if !k.vertical() {
                self.b
                    .focus_surface(SurfaceFocus::Tool(self.controls().step(i, delta)));
            } else if k == Key::Down {
                self.b.focus_surface(SurfaceFocus::Grid);
            } else {
                cue = Cue::Bump;
            }
        } else if !self.b.moving()
            && k == Key::Up
            && self.b.cursor() - self.b.start() < self.b.grid().columns as usize
        {
            self.b.focus_surface(SurfaceFocus::Tool(
                self.controls().nearest(self.selected_x()),
            ));
        } else if !self.b.moving() && k == Key::Down && self.b.bottom_row() {
            if !self.b.game_folder()
                && let Some(hit) = self.dock().nearest(self.selected_x())
            {
                self.focus_dock(hit);
            } else {
                cue = Cue::Bump;
            }
        } else {
            let page = self.b.page_index();
            let cursor = self.b.cursor();
            let tab = self.b.tab().clone();
            self.focus.stride = if k.vertical() {
                self.b.grid().columns * delta
            } else {
                delta
            };
            let panel = self.panel();
            self.b.step(self.focus.stride, |art| {
                Layout::folder_preview(panel, self.density, art).grid
            });
            if self.b.tab() != &tab {
                self.refresh_layout();
                self.focus.entered_at = self.now;
                cue = Cue::Page;
            } else if cursor == self.b.cursor() {
                cue = Cue::Bump;
            } else if page != self.b.page_index() {
                self.turn(page, delta);
                cue = Cue::Page;
            }
        }
        if cue != Cue::Bump {
            self.focus.selected_at = self.now;
        }
        self.sound(cue, delta);
    }
    fn turn(&mut self, from: usize, delta: i32) {
        let pages = self.b.pages() as i32;
        let width = self.page_width();
        let pager = &mut self.focus.pager;
        pager.selected = from as i32;
        let target = self.b.page_index() as i32;
        let step = if delta < 0 {
            -(pager.selected - target).rem_euclid(pages)
        } else {
            (target - pager.selected).rem_euclid(pages)
        };
        if self.hw.motion {
            pager.settle(pages, width, step);
        } else {
            pager.jump(pages, step);
        }
        self.focus.settled_at = self.now;
    }
    pub fn page(&mut self, delta: i32) {
        let from = self.b.page_index();
        let unfocused = !self.grid_focus();
        self.clear_focus();
        if self.b.pages() > 1 {
            self.b.navigate(Navigate::Page(delta));
            self.turn(from, delta);
            self.sound(Cue::Page, delta);
        } else {
            self.sound(if unfocused { Cue::Focus } else { Cue::Bump }, delta);
        }
    }
    pub fn swipe(&mut self, velocity: f32, cancel: bool) {
        let pages = self.b.pages() as i32;
        let width = self.page_width();
        let pager = &mut self.focus.pager;
        pager.selected = self.b.page_index() as i32;
        if cancel {
            pager.settle(pages, width, 0);
        } else {
            pager.release(pages, width, velocity);
        }
        let step = pager.last_step;
        if !self.hw.motion {
            pager.jump(pages, 0);
        }
        self.focus.settled_at = self.now;
        if step != 0 {
            self.clear_focus();
            self.b.navigate(Navigate::Page(step));
            self.sound(Cue::Page, step);
        }
    }
    pub fn jump(&mut self, bucket: Option<u8>, delta: i32) {
        if !self.grid_focus() || self.b.moving() {
            return;
        }
        let Some(jumps) = self.b.jumps() else {
            return;
        };
        let current = self
            .b
            .selected()
            .map_or(0, |e| search::bucket(e.sort_name()));
        let target = if let Some(bucket) = bucket {
            jumps.direct(bucket)
        } else {
            jumps.step(current, delta)
        };
        if let Some(j) = target {
            self.b.navigate(Navigate::Tile(j.index));
            self.focus.cancel_turn();
            self.focus.selected_at = self.now;
            self.focus.jump = Some((j.bucket, self.now + 820));
            self.sound(Cue::Focus, delta);
        } else {
            self.sound(Cue::Bump, 0);
        }
    }
    pub fn back(&mut self) -> Option<Route> {
        if !self.grid_focus() {
            self.clear_focus();
        } else if self.b.moving() {
            self.drop_item(false);
            return None;
        } else if !self.b.loaded() {
            return None;
        } else if !self.b.home() {
            let previous = self.b.tab().as_key().to_owned();
            self.tab(shelf::HOME);
            self.b.navigate(Navigate::Key(&previous));
        } else {
            return Some(Route::Finish);
        }
        self.sound(Cue::Back, 0);
        None
    }
    pub fn select_shortcut(&mut self, key: &str) {
        let Some(e) = self.b.entry(key) else {
            return self.tab(shelf::HOME);
        };
        if e.folder() {
            return self.tab(key);
        }
        self.tab(if e.setting().is_some() {
            shelf::SETTINGS
        } else if e.app().is_some() {
            browser::APPS
        } else {
            browser::ALL
        });
        self.b.navigate(Navigate::Key(key));
    }
    pub fn open_folder(&mut self, key: &str) {
        self.sound(Cue::Folder, 0);
        self.tab(key);
    }
}
