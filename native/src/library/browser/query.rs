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
        self.nav.jumps(&self.store)
    }
    pub(super) fn restore_filter(&mut self, tab: &Tab, filter: Filter) -> bool {
        self.query.filter = filter;
        if let Tab::Folder(id) = tab
            && !self.entry(id).is_some_and(Entry::folder)
        {
            if self.tab() == &Tab::Search {
                self.refresh();
            }
            return false;
        }
        true
    }
    pub(super) fn search_tab(&mut self, mut filter: Filter, result: Option<&str>) -> Tab {
        filter.query = filter.query.trim().into();
        self.query.filter = filter;
        if result.is_some() || self.query.filter.active() {
            Tab::Search
        } else {
            Tab::All
        }
    }
}
