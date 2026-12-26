//! Translate controller, touch and accessibility actions into launcher routes.
use super::{
    controls,
    home::{Cue, Home, Route},
    interaction::{DockButton, Gesture, Hit, status},
};
use crate::library::browser::{Edit, Navigate};
use crate::{
    input::Key,
    library::{
        browser::{self, Empty},
        search, shelf,
    },
};

impl Home {
    fn dock_button(&mut self, button: DockButton) -> Option<Route> {
        if self.b.moving() {
            return None;
        }
        if button == DockButton::Apps {
            self.open_folder(browser::APPS);
            return None;
        }
        if !self.b.tray_keys().is_empty() || !self.b.has_options() {
            return None;
        }
        self.clear_focus();
        Some(Route::Move)
    }
    pub fn launch(&mut self) -> Option<Route> {
        if let Some(i) = self.focus.status {
            return self.status(i);
        }
        if let Some(i) = self.focus.tool {
            return self.tool(i);
        }
        if let Some(button) = self.focus.dock {
            return self.dock_button(button);
        }
        if self.b.moving() {
            self.drop_item(true);
            return None;
        }
        let Some(e) = self.b.highlighted().filter(|e| !e.is_setup()) else {
            return match self.b.empty(self.hw.file_access, self.reading) {
                Some(Empty::Scanning) => {
                    self.sound(Cue::Bump, 0);
                    None
                }
                Some(Empty::Customize) => Some(Route::SystemFolders),
                Some(Empty::Access) => Some(Route::Access),
                Some(Empty::Choose) => Some(Route::Choose),
                Some(Empty::Rescan) => Some(Route::Scan),
                None if self.b.tab() == &browser::Tab::Search => Some(Route::Search),
                None => {
                    self.tab(if self.b.tab() == &browser::Tab::Apps {
                        shelf::HOME
                    } else {
                        browser::ALL
                    });
                    None
                }
            };
        };
        if let Some(section) = e.setting() {
            return Some(Route::Preference(section));
        }
        let key = e.key.clone();
        if e.folder() {
            self.open_folder(&key);
            None
        } else {
            Some(Route::Launch(key))
        }
    }
    fn tool(&mut self, i: usize) -> Option<Route> {
        // Keep focus while cycling grid sizes or sort orders.
        if i != controls::QUICK
            && !(matches!(i, controls::GRID | controls::SORT) && self.focus.tool == Some(i))
        {
            self.clear_focus();
        }
        self.sound(Cue::Confirm, 0);
        match i {
            0 if self.b.home() => return Some(Route::Menu),
            0 => return self.back(),
            controls::GRID => {
                self.set_density(self.density.next(1));
                return Some(Route::Density);
            }
            controls::SORT if self.b.system() => {
                let orders = browser::Order::ALL;
                let order = orders[(self.b.order() as usize + 1) % orders.len()];
                self.b.edit(&mut self.prefs, Edit::Sort(order));
                self.refresh_layout();
            }
            controls::QUICK => return Some(Route::Quick),
            _ => {}
        }
        None
    }
    fn status(&mut self, i: usize) -> Option<Route> {
        self.sound(Cue::Confirm, 0);
        match i {
            status::HOME => {
                self.tab(shelf::HOME);
                None
            }
            status::PLAYING => Some(Route::Playing),
            status::QUICK => Some(Route::Quick),
            status::SETTINGS => {
                self.open_folder(shelf::SETTINGS);
                None
            }
            _ => None,
        }
    }
    pub fn key(&mut self, k: Key, repeat: bool) -> Option<Route> {
        if !self.b.loaded() && k != Key::Confirm {
            return None;
        }
        match k {
            k if k.arrow() => self.move_cursor(k, repeat),
            Key::Confirm => return self.launch(),
            Key::Cancel => return self.back(),
            Key::Previous | Key::Next | Key::LeftTrigger | Key::RightTrigger => {
                self.page(k.delta())
            }
            _ if self.b.moving() => return None,
            Key::Details | Key::Options
                if self.focus.dock.is_none()
                    && self.focus.status.is_none()
                    && self.focus.tool.is_none() =>
            {
                return Some(if k == Key::Details {
                    Route::Details
                } else {
                    Route::Organize
                });
            }
            Key::Menu => return Some(Route::Menu),
            Key::Swap => return Some(Route::Swap),
            Key::Controls => return Some(Route::Quick),
            Key::Apps => return self.dock_button(DockButton::Apps),
            Key::Search => {
                self.clear_focus();
                self.sound(Cue::Confirm, 0);
                return Some(Route::Search);
            }
            Key::Character(c) => self.jump(Some(search::bucket(&c.to_string())), 0),
            _ => {}
        }
        None
    }
    fn activate_tile_or_tray(
        &mut self,
        i: usize,
        tray: bool,
        g: Gesture,
        accessibility: bool,
    ) -> Option<Route> {
        let key = if tray {
            self.b.tray_keys()
        } else {
            self.b.items()
        }
        .get(i)?
        .clone();
        if g == Gesture::Extra(0) {
            self.favorite(&key);
            return None;
        }
        let picked = self.grid_focus() && self.b.cursor() == i;
        self.clear_focus();
        if tray {
            self.b.navigate(Navigate::Tray(Some(i)));
        } else {
            self.b.navigate(Navigate::Tile(i));
        }
        self.sound(Cue::Focus, 0);
        match g {
            Gesture::Hold => Some(Route::Organize),
            Gesture::Extra(_) => Some(Route::Details),
            Gesture::Tap if tray || picked || accessibility || self.b.moving() => self.launch(),
            _ => None,
        }
    }
    pub fn activate(&mut self, hit: Hit, g: Gesture, accessibility: bool) -> Option<Route> {
        if let Gesture::Page(delta) = g {
            self.page(delta);
            return None;
        }
        if self.b.moving()
            && !(g == Gesture::Tap
                && matches!(hit, Hit::Tile(_) | Hit::Action(0 | 1) | Hit::Page(_)))
        {
            return None;
        }
        match hit {
            Hit::Tool(0) if g == Gesture::Extra(1) || self.b.home() && g == Gesture::Extra(0) => {
                Some(Route::Quick)
            }
            Hit::Tool(0) | Hit::Status(0) if g == Gesture::Extra(0) => Some(Route::Menu),
            Hit::Shade if self.b.game_folder() => self.tool(0),
            Hit::Tool(i) => self.tool(i),
            Hit::Status(i) => self.status(i),
            Hit::Tile(i) => self.activate_tile_or_tray(i, false, g, accessibility),
            Hit::Tray(i) => self.activate_tile_or_tray(i, true, g, accessibility),
            Hit::Artwork if g == Gesture::Hold => {
                let key = self.b.highlighted()?.key.clone();
                self.b.toggle_logo(&key, &mut self.prefs)?;
                self.sound(Cue::Toggle, 0);
                None
            }
            Hit::Artwork => Some(Route::Details),
            Hit::Page(delta) => {
                self.page(delta);
                None
            }
            Hit::Favorite => {
                let key = self.b.highlighted()?.key.clone();
                self.favorite(&key);
                None
            }
            Hit::Empty => {
                self.clear_focus();
                self.launch()
            }
            Hit::Dock(button) => self.dock_button(button),
            Hit::Action(i) if self.b.moving() => {
                self.drop_item(i == 1);
                None
            }
            Hit::Jump(b) => {
                self.jump(Some(b), 0);
                None
            }
            _ => None,
        }
    }
}
