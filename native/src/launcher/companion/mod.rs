//! State of the lower display while a game owns the primary display.
pub mod light;
pub mod manual;
use crate::{
    launcher::home::Home,
    launcher::interaction::{Drawer, Gesture, Hit},
    launcher::panels::quick,
};
use light::Light;
use manual::Manual;

pub use super::interaction::CompanionButton;
#[derive(Default, Clone, Copy, PartialEq, Eq, Debug)]
pub enum Overlay {
    #[default]
    Playing,
    Drawer,
    Info,
    Manual,
}
#[derive(Debug, PartialEq, Eq)]
pub enum Action {
    None,
    Home,
    Session,
    Quick(quick::Source),
    Favorite(String),
    Shortcut(String),
    Badges,
    Manual,
}

#[derive(Default)]
pub struct Companion {
    pub owner: i32,
    pub tracker: u64,
    pub start: i64,
    pub key: String,
    pub running: String,
    pub overlay: Overlay,
    pub manual: Manual,
    pub light: Light,
    pub blank: bool,
    pub drawer: Drawer,
    pub opening_app: bool,
    pub info_scroll: f32,
    pub info_max: f32,
    pub last_flushed: i64,
    pub last_score: i64,
}
impl Companion {
    pub fn elapsed(&self, now: i64) -> i64 {
        now.saturating_sub(self.start).max(0)
    }
    pub fn score_due(&self, now: i64, modal: bool) -> bool {
        !self.blank
            && !self.reading(modal)
            && now.saturating_sub(self.start.max(self.last_score)) >= 60_000
    }
    pub fn drawer_pages(&self, h: &Home) -> usize {
        h.b.app_keys()
            .len()
            .div_ceil(h.drawer_layout().capacity())
            .max(1)
    }
    fn visible_app(&self, h: &Home, i: usize) -> bool {
        self.overlay == Overlay::Drawer
            && self.drawer.swipe.settled()
            && i / h.drawer_layout().capacity() == self.drawer.page
    }
    pub fn reading(&self, modal: bool) -> bool {
        modal || self.overlay != Overlay::Playing
    }
    fn show_drawer(&mut self) {
        self.drawer.reset_motion();
        self.drawer.page = 0;
        self.overlay = Overlay::Drawer;
    }
    pub fn close(&mut self) {
        self.drawer.reset_motion();
        self.overlay = Overlay::Playing;
        self.info_scroll = 0.;
    }
    pub fn step(&mut self, h: &mut Home, dir: i32) {
        match self.overlay {
            Overlay::Drawer => {
                self.drawer.reset_motion();
                self.drawer.page =
                    (self.drawer.page as i32 + dir).rem_euclid(self.drawer_pages(h) as i32) as usize
            }
            Overlay::Info => {
                self.info_scroll = (self.info_scroll + dir as f32 * 230.).clamp(0., self.info_max)
            }
            Overlay::Manual => self.manual.step(dir),
            _ => (),
        }
    }
    fn show_info(&mut self, h: &Home, manual: bool) -> Action {
        self.info_scroll = 0.;
        if manual && h.b.entry(&self.key).is_some_and(|e| e.art.manual.is_some()) {
            self.overlay = Overlay::Manual;
            Action::Manual
        } else {
            self.overlay = Overlay::Info;
            Action::None
        }
    }
    pub fn hit(&mut self, h: &mut Home, hit: Hit, gesture: Gesture) -> Action {
        self.light.wake(h.now);
        if self.blank {
            self.blank = false;
            return Action::None;
        }
        if self.drawer.pull != 0. {
            return Action::None;
        }
        match hit {
            Hit::Companion(button) => match button {
                CompanionButton::Home => {
                    return if gesture == Gesture::Hold {
                        Action::Session
                    } else {
                        Action::Home
                    };
                }
                CompanionButton::Apps => self.show_drawer(),
                CompanionButton::Quick => return Action::Quick(quick::Source::Companion),
                CompanionButton::Brightness => return Action::Quick(quick::Source::Brightness),
                CompanionButton::Badges => {
                    if self.overlay == Overlay::Playing && h.book.id(&self.key).is_some() {
                        return Action::Badges;
                    }
                }
                CompanionButton::Info => return self.show_info(h, true),
                CompanionButton::Blank => self.blank = true,
                CompanionButton::Close => self.close(),
                CompanionButton::Zoom => self.manual.toggle(),
            },
            Hit::Tab(i @ 0..=1) => return self.show_info(h, i == 1),
            Hit::Shade => self.close(),
            Hit::Page(dir) => self.step(h, dir),
            Hit::Scroll | Hit::List | Hit::Manual => {
                if let Gesture::Page(dir) = gesture {
                    self.step(h, dir);
                } else if hit == Hit::Manual && gesture == Gesture::Tap {
                    self.manual.toggle();
                }
            }
            Hit::Tray(i) | Hit::App(i) => {
                let key = if matches!(hit, Hit::App(_)) {
                    if !self.visible_app(h, i) {
                        return Action::None;
                    }
                    h.b.app_keys().get(i)
                } else {
                    h.b.tray_keys().get(i)
                };
                if let Some(key) = key {
                    if matches!(gesture, Gesture::Hold | Gesture::Extra(0)) {
                        if h.b.entry(key).is_some_and(|e| !e.folder()) {
                            return Action::Favorite(key.clone());
                        }
                    } else if gesture == Gesture::Tap {
                        return Action::Shortcut(key.clone());
                    }
                }
            }
            _ => (),
        }
        Action::None
    }
}
