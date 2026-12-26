use super::*;
#[derive(Default)]
pub(super) struct Query {
    pub(super) filter: Filter,
    search: OnceCell<search::Index>,
    pub(super) search_revision: u64,
}
impl Query {
    pub(super) fn invalidate(&mut self) {
        self.search.take();
        self.search_revision += 1;
    }
}
impl Browser {
    pub fn search_index(&self) -> &search::Index {
        self.query.search.get_or_init(|| {
            search::Index::new(
                self.store
                    .games
                    .iter()
                    .chain(&self.store.apps)
                    .chain(self.shelf().collections().map(|(key, _)| key))
                    .filter_map(|k| self.store.index.get(k))
                    .chain(
                        Setting::ALL
                            .into_iter()
                            .filter_map(|s| self.store.index.get(s.key())),
                    ),
            )
        })
    }
    pub fn results(&self, f: &Filter) -> Vec<String> {
        self.search_index()
            .find(&self.store.index, f, &self.store.achievements)
    }
    pub fn jumps(&self) -> Option<&JumpList> {
        if !self.store.loaded
            || self.home()
            || self.moving()
            || self.nav.tab == Tab::Recent
            || self.nav.items.len() < 2
        {
            return None;
        }
        Some(self.nav.jumps.get_or_init(|| {
            JumpList::new(
                self.nav
                    .items
                    .iter()
                    .filter_map(|k| self.store.index.get(k)),
            )
        }))
    }
    pub(super) fn restore(&mut self, tab: Tab, key: &str, filter: Filter) {
        self.query.filter = filter;
        if let Tab::Folder(id) = &tab
            && !self.entry(id).is_some_and(Entry::folder)
        {
            if self.nav.tab == Tab::Search {
                self.refresh();
            }
            return;
        }
        self.open(tab);
        self.focus(key);
    }
    pub(super) fn apply(&mut self, mut filter: Filter, result: Option<&str>) {
        filter.query = filter.query.trim().into();
        self.query.filter = filter;
        self.open(if result.is_some() || self.query.filter.active() {
            Tab::Search
        } else {
            Tab::All
        });
        self.nav.cursor = 0;
        if let Some(key) = result {
            self.focus(key);
        }
    }
}
