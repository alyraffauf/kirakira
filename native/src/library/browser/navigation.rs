use super::*;

#[derive(Clone, Copy, Default)]
enum Focus {
    #[default]
    Grid,
    Dragging {
        origin: usize,
    },
    Tray {
        index: usize,
    },
}
pub(super) struct Navigation {
    focus: Focus,
    pub(super) jumps: OnceCell<JumpList>,
    pub(super) items: Vec<String>,
    pub(super) tray: Vec<String>,
    pub(super) tab: Tab,
    pub(super) cursor: usize,
    pub(super) grid: Grid,
    pub(super) home_backdrop: Vec<String>,
    positions: HashMap<String, usize>,
    pub(super) version: u64,
    pub(super) has_art: bool,
}
impl Default for Navigation {
    fn default() -> Self {
        Self {
            focus: Focus::Grid,
            jumps: OnceCell::new(),
            items: vec![],
            tray: vec![],
            tab: Tab::Home,
            cursor: 0,
            grid: Grid {
                columns: 4,
                rows: 2,
            },
            home_backdrop: vec![],
            positions: HashMap::new(),
            version: 0,
            has_art: false,
        }
    }
}
impl Browser {
    pub fn tray_index(&self) -> Option<usize> {
        match self.nav.focus {
            Focus::Tray { index } => Some(index),
            _ => None,
        }
    }
    pub(super) fn focus_tray(&mut self, index: Option<usize>) {
        if !self.moving() {
            self.nav.focus = match index.filter(|&i| i < self.nav.tray.len()) {
                Some(index) => Focus::Tray { index },
                None => Focus::Grid,
            };
        }
    }
    pub(super) fn resize(&mut self, grid: Grid) {
        self.nav.grid = grid;
    }
}
impl Browser {
    pub fn tray_focused(&self) -> bool {
        self.tray_index().is_some()
    }
    pub fn moving(&self) -> bool {
        matches!(self.nav.focus, Focus::Dragging { .. })
    }
    pub fn bottom_row(&self) -> bool {
        self.nav.bottom_row()
    }
    #[cfg(test)]
    pub fn capacity(&self) -> usize {
        self.nav.capacity()
    }
    pub fn page_index(&self) -> usize {
        self.nav.page_index()
    }
    pub fn start(&self) -> usize {
        self.nav.start()
    }
    pub fn pages(&self) -> usize {
        self.nav.pages()
    }
    pub(super) fn position(&self, id: &str, len: usize) -> usize {
        self.nav
            .positions
            .get(id)
            .copied()
            .unwrap_or(0)
            .min(len.saturating_sub(1))
    }
    pub(super) fn focus(&mut self, key: &str) {
        if !self.moving()
            && let Some(i) = self.nav.items.iter().position(|k| k == key)
        {
            self.go(i);
        }
    }
    pub(super) fn lift(&mut self) {
        if matches!(self.nav.focus, Focus::Grid) && self.selected().is_some() {
            self.nav.focus = Focus::Dragging {
                origin: self.nav.cursor,
            };
        }
    }
    pub(super) fn begin_move(&mut self) {
        if self.sortable() {
            self.lift();
        }
    }
    pub(super) fn end_drag(&mut self, commit: bool) -> bool {
        let Focus::Dragging { origin } = self.nav.focus else {
            return false;
        };
        if !commit {
            self.nav.go(origin);
        }
        self.nav.focus = Focus::Grid;
        commit
    }
    pub(super) fn go(&mut self, to: usize) {
        self.nav.go(to)
    }
    pub(super) fn page(&mut self, delta: i32) {
        self.nav.page(delta)
    }
}
impl Navigation {
    pub(super) fn reset(&mut self) {
        *self = Self {
            version: self.version + 1,
            ..Self::default()
        };
    }
    pub(super) fn enter(&mut self, target: Tab) {
        // The row is about to be replaced. Remember the pre-drag slot.
        let cursor = match self.focus {
            Focus::Dragging { origin } => origin,
            Focus::Grid | Focus::Tray { .. } => self.cursor,
        };
        self.positions.insert(self.tab.as_key().to_owned(), cursor);
        self.focus = Focus::Grid;
        self.tab = target;
    }

    pub fn bottom_row(&self) -> bool {
        let columns = self.grid.columns.max(1) as usize;
        (self.cursor / columns + 1) * columns
            >= self.items.len().min(self.start() + self.capacity())
    }
    pub fn capacity(&self) -> usize {
        (self.grid.columns * self.grid.rows).max(1) as usize
    }
    pub fn page_index(&self) -> usize {
        self.cursor / self.capacity()
    }
    pub fn start(&self) -> usize {
        self.page_index() * self.capacity()
    }
    pub fn pages(&self) -> usize {
        self.items.len().div_ceil(self.capacity()).max(1)
    }
    pub(super) fn go(&mut self, to: usize) {
        if to >= self.items.len() || to == self.cursor {
            return;
        }
        if matches!(self.focus, Focus::Dragging { .. }) {
            let item = self.items.remove(self.cursor);
            self.items.insert(to, item);
            self.jumps.take();
            self.version += 1;
        }
        self.cursor = to;
    }
    pub(super) fn page(&mut self, delta: i32) {
        let pages = self.pages();
        if pages > 1 {
            let page = (self.page_index() as i64 + delta as i64).rem_euclid(pages as i64) as usize;
            self.go(
                (page * self.capacity() + self.cursor % self.capacity()).min(self.items.len() - 1)
            );
        }
    }
}
