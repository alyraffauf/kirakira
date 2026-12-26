use super::*;

pub enum Navigate<'a> {
    Open(Tab),
    Restore(Tab, &'a str, Filter),
    Search(Filter, Option<&'a str>),
    Resize(Grid),
    Tile(usize),
    Key(&'a str),
    Page(i32),
    Tray(Option<usize>),
    ShiftTray(i32),
    Lift,
    PreviewHome,
    Reorder,
    Finish(bool),
}

pub enum Edit<'a> {
    ToggleAutoAdd,
    ShowSystem(&'a str, bool),
    Sort(Order),
    Transfer(&'a str, &'a str),
    ReplaceTray(&'a str, &'a str),
    Favorite(&'a str),
    RefreshStats(&'a str),
}

impl Browser {
    pub fn navigate(&mut self, action: Navigate<'_>) {
        match action {
            Navigate::Open(tab) => self.open(tab),
            Navigate::Restore(tab, key, filter) => self.restore(tab, key, filter),
            Navigate::Search(filter, result) => self.apply(filter, result),
            Navigate::Resize(grid) => self.resize(grid),
            Navigate::Tile(i) => self.go(i),
            Navigate::Key(key) => self.focus(key),
            Navigate::Page(delta) => self.page(delta),
            Navigate::Tray(index) => self.focus_tray(index),
            Navigate::ShiftTray(delta) => self.shift_tray(delta),
            Navigate::Lift => self.lift(),
            Navigate::PreviewHome => self.preview_home(),
            Navigate::Reorder => self.begin_move(),
            Navigate::Finish(save) => self.finish_move(save),
        }
    }
    pub fn edit(&mut self, prefs: &mut Prefs, action: Edit<'_>) {
        match action {
            Edit::ToggleAutoAdd => self.toggle_auto_add(prefs),
            Edit::ShowSystem(id, show) => self.show_system(prefs, id, show),
            Edit::Sort(order) => self.select_order(prefs, order),
            Edit::Transfer(key, to) => self.transfer(prefs, key, to),
            Edit::ReplaceTray(old, key) => self.replace_tray(prefs, old, key),
            Edit::Favorite(key) => self.favorite(prefs, key),
            Edit::RefreshStats(key) => self.refresh_stats(key, prefs),
        }
    }
}
