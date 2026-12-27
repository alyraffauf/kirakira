use super::*;

pub enum Location<'a> {
    Tab(Tab),
    HomeItem(&'a str),
    Shortcut(&'a str),
    Search(Filter, Option<&'a str>),
    Saved(Tab, &'a str, Filter),
}

#[derive(Clone, Copy)]
pub enum Destination<'a> {
    Row(&'a str),
    ReplaceTray(&'a str),
}

pub enum DragTarget {
    Home,
    Before(usize),
    Center(usize),
    After(usize),
}

pub enum Pickup {
    Selected,
    Tile(usize),
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Placement {
    Cancel,
    Here,
    Folder(usize),
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum MoveOutcome {
    Cancelled,
    Restored,
    Reordered,
    Transferred,
}

impl Browser {
    fn shortcut<'a>(&self, key: &'a str) -> (Tab, Option<&'a str>) {
        match self.entry(key) {
            None => (Tab::Home, None),
            Some(e) if e.folder() => (Tab::parse(key), None),
            Some(e) if e.setting().is_some() => (Tab::Folder(SETTINGS.into()), Some(key)),
            Some(e) if e.app().is_some() => (Tab::Apps, Some(key)),
            Some(_) => (Tab::All, Some(key)),
        }
    }

    pub fn visit(&mut self, location: Location<'_>) {
        let search = matches!(location, Location::Search(..));
        let (tab, key) = match location {
            Location::Tab(tab) => (tab, None),
            Location::HomeItem(key) => (Tab::Home, Some(key)),
            Location::Shortcut(key) => self.shortcut(key),
            Location::Search(filter, result) => (self.search_tab(filter, result), result),
            Location::Saved(tab, key, filter) => {
                if !self.restore_filter(&tab, filter) {
                    return;
                }
                (tab, Some(key))
            }
        };
        self.open(tab);
        // New searches start at the first result. Other tabs remember their slot.
        if search {
            self.go(0);
        }
        if let Some(key) = key {
            self.focus(key);
        }
    }

    pub fn begin_move(&mut self, pickup: Pickup) -> bool {
        if self.moving() {
            return false;
        }
        match pickup {
            Pickup::Selected if !self.sortable() => return false,
            Pickup::Selected => {}
            Pickup::Tile(index) => {
                if !self
                    .entry_at(self.items(), index)
                    .is_some_and(|item| self.can_drag(item))
                {
                    return false;
                }
                self.focus_surface(SurfaceFocus::Grid);
                self.go(index);
            }
        }
        self.lift();
        self.moving()
    }

    fn drop_folder(&self, index: usize) -> Option<&str> {
        let key = self.items().get(index)?;
        (self.home() && !self.selected()?.folder() && self.destination_folder(key)).then_some(key)
    }

    /// The center of a folder accepts the tile. Its edges insert beside it.
    pub fn drag_over(&mut self, target: DragTarget) -> Option<usize> {
        use DragTarget::*;
        if !self.moving() {
            return None;
        }
        let index = match target {
            Home => {
                if !self.home() {
                    self.preview_home();
                }
                return None;
            }
            _ if !self.sortable() => return None,
            Before(i) | Center(i) | After(i) => i,
        };
        let target = if self.drop_folder(index).is_some() {
            if matches!(target, Center(_)) {
                return Some(index);
            }
            index + usize::from(matches!(target, After(_))) - usize::from(self.cursor() < index)
        } else {
            index
        };
        // Empty Home slots append to the end of the packed grid.
        self.go(target.min(self.items_count().saturating_sub(1)));
        None
    }

    fn cancel_move(&mut self) -> MoveOutcome {
        if let Some(source) = self.preview_source.take()
            && let Some(key) = self.selected().map(|e| e.key.clone())
        {
            self.open(source);
            self.focus(&key);
            MoveOutcome::Restored
        } else {
            self.finish_move(false);
            MoveOutcome::Cancelled
        }
    }

    pub fn place(&mut self, prefs: &mut Prefs, placement: Placement) -> MoveOutcome {
        if !self.moving() {
            return MoveOutcome::Cancelled;
        }
        let destination = match placement {
            Placement::Cancel => return self.cancel_move(),
            Placement::Here if !self.sortable() => return self.cancel_move(),
            Placement::Here if self.preview_source.is_none() => {
                self.finish_move(true);
                self.save_shelf(prefs);
                return MoveOutcome::Reordered;
            }
            Placement::Here => HOME,
            Placement::Folder(index) => {
                let Some(folder) = self.drop_folder(index) else {
                    return self.cancel_move();
                };
                folder
            }
        };
        let destination = destination.to_owned();
        let Some(key) = self.selected().map(|item| item.key.clone()) else {
            return self.cancel_move();
        };
        if self.transfer(prefs, &key, Destination::Row(&destination)) {
            MoveOutcome::Transferred
        } else {
            self.cancel_move()
        }
    }

    pub fn move_folders<'a>(&'a self, from: &'a str) -> impl Iterator<Item = &'a Entry> {
        self.folders()
            .filter(move |id| *id != from && self.destination_folder(id))
            .filter_map(|id| self.entry(id))
    }

    fn can_transfer(&self, key: &str, to: &str) -> bool {
        self.entry(key).is_some_and(|item| {
            to == HOME || to == TRAY || (!item.folder() && self.destination_folder(to))
        })
    }

    fn focus_destination(&mut self, key: &str, to: &str) {
        if to == TRAY {
            if self.game_folder() {
                self.open(Tab::Home);
            }
            self.focus_tray(self.tray_keys().iter().position(|k| k == key));
        } else {
            self.open(Tab::parse(to));
            self.focus(key);
        }
    }

    pub fn transfer(&mut self, prefs: &mut Prefs, key: &str, destination: Destination<'_>) -> bool {
        let to = match destination {
            Destination::Row(to) => to,
            Destination::ReplaceTray(_) => TRAY,
        };
        if matches!(destination, Destination::Row(TRAY)) && self.needs_tray_replacement(key) {
            return false;
        }
        if !self.can_transfer(key, to) {
            return false;
        }
        if self
            .preview_source
            .as_ref()
            .is_some_and(|source| source.as_key() == to)
        {
            self.finish_move(false);
        } else {
            match destination {
                Destination::ReplaceTray(old) => {
                    if !self.replace_tray(old, key) {
                        return false;
                    }
                }
                Destination::Row(_) => self.relocate(key, to),
            }
            self.save_shelf(prefs);
            self.rebuild();
        }
        self.focus_destination(key, to);
        true
    }
}
