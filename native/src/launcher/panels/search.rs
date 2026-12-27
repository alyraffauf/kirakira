//! Search uses a draft until the user opens the grid. Dismissing the
//! sheet leaves the browser's current folder and selection untouched.
use super::*;
use crate::library::browser::Navigate;
pub(crate) const QUERY_LIMIT: usize = 64;
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SearchSection {
    Filters,
    Keyboard,
    Results,
}
use SearchSection::{Filters, Keyboard, Results};
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FilterKind {
    System,
    Genre,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum KeyCap {
    Char(char),
    Space,
    Backspace,
}
impl KeyCap {
    pub fn label(self, buf: &mut [u8; 4]) -> &str {
        match self {
            Self::Char(c) => c.encode_utf8(buf),
            Self::Space => "Space",
            Self::Backspace => "⌫",
        }
    }
}
pub const KEYS: [KeyCap; 40] = {
    use KeyCap::*;
    [
        Char('1'),
        Char('2'),
        Char('3'),
        Char('4'),
        Char('5'),
        Char('6'),
        Char('7'),
        Char('8'),
        Char('9'),
        Char('0'),
        Char('Q'),
        Char('W'),
        Char('E'),
        Char('R'),
        Char('T'),
        Char('Y'),
        Char('U'),
        Char('I'),
        Char('O'),
        Char('P'),
        Char('A'),
        Char('S'),
        Char('D'),
        Char('F'),
        Char('G'),
        Char('H'),
        Char('J'),
        Char('K'),
        Char('L'),
        Char('-'),
        Char('Z'),
        Char('X'),
        Char('C'),
        Char('V'),
        Char('B'),
        Char('N'),
        Char('M'),
        Space,
        Backspace,
        Char('.'),
    ]
};
#[derive(Debug, Clone, Eq, PartialEq)]
pub enum Action {
    Pick(FilterKind),
    Set(FilterKind, Option<String>),
    Apply(Option<String>),
}
#[derive(Debug, Clone)]
pub struct Search {
    pub filter: Filter,
    pub field: Field,
    pub results: Vec<String>,
    revision: u64,
    pub section: SearchSection,
    pub chip: usize,
    pub keyboard: bool,
    pub cursor: usize,
    pub list: ListCursor,
}
pub fn sheet(h: &Home) -> Sheet {
    let filter = h.b.filter().clone();
    let mut s = Search {
        field: Field::new("Search query", &filter.query),
        filter,
        section: Keyboard,
        chip: 0,
        keyboard: true,
        cursor: 10,
        list: ListCursor::default(),
        results: vec![],
        revision: 0,
    };
    s.refresh(h);
    Sheet::new("Search and filter", Body::Search(s), vec![])
}
fn run(a: Action) -> ResultAction {
    ResultAction::Command(Command::Search(a), String::new())
}
impl Search {
    pub fn refresh(&mut self, h: &Home) {
        self.filter.query = self.field.value.chars().take(QUERY_LIMIT).collect();
        self.list = ListCursor::default();
        self.results.clear();
        self.reload(h);
    }
    fn reload(&mut self, h: &Home) {
        let results = h.b.results(&self.filter);
        // An app install can reorder matches without changing the underlying Home grid.
        if let Some(key) = self.results.get(self.list.index)
            && let Some(i) = results.iter().position(|k| k == key)
        {
            self.list.index = i;
        }
        self.results = results;
        self.revision = h.b.search_revision();
        if self.section == Results && self.results.is_empty() {
            self.area(-1);
        }
    }
    pub fn sync(&mut self, h: &Home, panel: Panel) {
        if self.revision != h.b.search_revision() {
            self.reload(h);
        }
        self.scroll(panel, 0);
    }
    pub fn chips(&self, h: &Home) -> [(String, bool); 6] {
        let f = &self.filter;
        let name = f
            .system
            .as_deref()
            .and_then(|id| h.b.entry(id))
            .map_or("All", |e| e.title.as_str());
        [
            (format!("System: {name}"), f.system.is_some()),
            (
                format!("Genre: {}", f.genre.as_deref().unwrap_or("All")),
                f.genre.is_some(),
            ),
            ("Favorites".into(), f.favorites),
            ("Unplayed".into(), f.unplayed),
            ("Multiplayer".into(), f.multiplayer),
            ("RetroAchievements".into(), f.achievements),
        ]
    }
    fn toggle(&mut self) {
        self.keyboard = !self.keyboard;
        self.section = if self.keyboard { Keyboard } else { Filters };
    }
    fn chip(&mut self, h: &mut Home) -> ResultAction {
        let f = &mut self.filter;
        match self.chip {
            0 => return run(Action::Pick(FilterKind::System)),
            1 => return run(Action::Pick(FilterKind::Genre)),
            2 => f.favorites = !f.favorites,
            3 => f.unplayed = !f.unplayed,
            4 => f.multiplayer = !f.multiplayer,
            5 => f.achievements = !f.achievements,
            _ => return ResultAction::Ignored,
        }
        self.refresh(h);
        h.sound(Cue::Toggle, 0);
        ResultAction::Changed
    }
    fn edit(&mut self, h: &mut Home, k: Key) {
        if self.field.apply_key(k, QUERY_LIMIT, true) {
            self.refresh(h);
            h.sound(Cue::Confirm, 0);
        }
    }
    fn select(&mut self, h: &mut Home) -> ResultAction {
        match self.section {
            Filters => return self.chip(h),
            Keyboard => self.edit(
                h,
                match KEYS.get(self.cursor).copied() {
                    None => return ResultAction::Ignored,
                    Some(KeyCap::Char(c)) => Key::Character(c),
                    Some(KeyCap::Space) => Key::Space,
                    Some(KeyCap::Backspace) => Key::Backspace,
                },
            ),
            Results => {
                if let Some(item) = self.results.get(self.list.index) {
                    return run(Action::Apply(Some(item.clone())));
                }
            }
        }
        ResultAction::Changed
    }
    pub fn visible(&self, p: Panel) -> usize {
        if self.keyboard && p.w / p.h < 1.5 {
            3
        } else {
            6
        }
    }
    pub fn scroll(&mut self, p: Panel, delta: isize) {
        if delta != 0 && !self.results.is_empty() {
            self.section = Results;
        }
        let count = self.visible(p);
        let index = self.list.index.saturating_add_signed(delta);
        self.list.reveal(index, self.results.len(), count);
    }
    fn area(&mut self, delta: i32) {
        loop {
            self.section = match (self.section, delta > 0) {
                (Filters, true) | (Results, false) => Keyboard,
                (Keyboard, true) | (Filters, false) => Results,
                (Results, true) | (Keyboard, false) => Filters,
            };
            match self.section {
                Keyboard if !self.keyboard => continue,
                Results if self.results.is_empty() => continue,
                Filters | Keyboard | Results => break,
            }
        }
    }
}
pub fn key(sheet: &mut Sheet, h: &mut Home, k: Key) -> ResultAction {
    let Body::Search(s) = &mut sheet.body else {
        return ResultAction::Ignored;
    };
    let d = k.delta();
    match k {
        Key::LeftTrigger | Key::RightTrigger | Key::Previous | Key::Next => s.area(d),
        Key::Options => s.toggle(),
        Key::Menu => return run(Action::Apply(None)),
        Key::Details => {
            s.filter = Filter::default();
            s.field.value.clear();
            s.refresh(h);
        }
        Key::Confirm => return s.select(h),
        Key::Character(_) | Key::Backspace | Key::Space => s.edit(h, k),
        Key::Left | Key::Right => match s.section {
            Filters => {
                let columns = if h.panel().wide { 6 } else { 3 };
                let first = s.chip / columns * columns;
                s.chip = first + wrap_step(s.chip, d, columns);
            }
            Keyboard => s.cursor = s.cursor / 10 * 10 + wrap_step(s.cursor, d, 10),
            Results if s.keyboard => s.section = Keyboard,
            Results => {}
        },
        Key::Up | Key::Down => match s.section {
            Filters if !h.panel().wide && ((s.chip < 3 && d > 0) || (s.chip >= 3 && d < 0)) => {
                s.chip = s.chip.saturating_add_signed(3 * d as isize)
            }
            Filters if d > 0 => s.area(1),
            Keyboard if d < 0 && s.cursor < 10 => s.section = Filters,
            Keyboard if d > 0 && s.cursor >= 30 && !s.results.is_empty() => s.section = Results,
            Keyboard if d > 0 && s.cursor >= 30 => {}
            Keyboard => s.cursor = (s.cursor as i32 + 10 * d) as usize,
            Results if s.list.index == 0 && d < 0 => s.area(-1),
            Results => s.scroll(h.panel(), d as isize),
            Filters => {}
        },
        _ => return ResultAction::Ignored,
    }
    if d != 0 {
        h.sound(Cue::Focus, d);
    }
    ResultAction::Changed
}
pub fn hit(sheet: &mut Sheet, h: &mut Home, hit: Hit, g: Gesture) -> ResultAction {
    let Body::Search(s) = &mut sheet.body else {
        return ResultAction::Ignored;
    };
    match hit {
        Hit::Field(_) => return ResultAction::Edit(0),
        Hit::Keyboard(i) if i < KEYS.len() => {
            s.cursor = i;
            s.section = Keyboard;
        }
        Hit::Action(i) if i < 6 => {
            s.chip = i;
            s.section = Filters;
        }
        Hit::Option(i) if i < s.results.len() => {
            s.list.index = i;
            s.section = Results;
        }
        Hit::List => {
            if let Gesture::Page(d) = g {
                let count = s.visible(h.panel());
                sheet.pan_rows(hit, count, d as isize * count as isize);
            }
            return ResultAction::Changed;
        }
        Hit::Hint(0) => return key(sheet, h, Key::Details),
        Hit::Hint(1) => return key(sheet, h, Key::Options),
        Hit::Hint(2) => return key(sheet, h, Key::Menu),
        _ => return ResultAction::Ignored,
    }
    if g == Gesture::Preview {
        ResultAction::Changed
    } else {
        s.select(h)
    }
}
pub fn apply(sheets: &mut Sheets, h: &mut Home, action: Action) -> ResultAction {
    if matches!(action, Action::Set(..)) {
        sheets.pop();
    }
    let Some(Sheet {
        body: Body::Search(s),
        ..
    }) = sheets.current_mut()
    else {
        return ResultAction::Ignored;
    };
    match action {
        Action::Pick(kind) => {
            let choice =
                |id: Option<String>, name: String, icon: &'static str, current: &Option<String>| {
                    let active = *current == id;
                    Choice::new(
                        if active { "check-fat-duotone" } else { icon },
                        name,
                        Command::Search(Action::Set(kind, id)),
                    )
                    .checked(active)
                };
            let sheet = match kind {
                FilterKind::System => {
                    let system = |id, name| choice(id, name, "game-controller", &s.filter.system);
                    let mut options = vec![system(None, "All systems".into())];
                    options.extend(
                        h.b.systems()
                            .map(|e| system(Some(e.key.clone()), e.title.clone())),
                    );
                    Sheet::list("Filter by system", options)
                }
                FilterKind::Genre => {
                    let genre = |id, name| choice(id, name, "squares-four", &s.filter.genre);
                    let mut options = vec![genre(None, "All genres".into())];
                    options.extend(
                        h.b.search_index()
                            .genres
                            .iter()
                            .map(|g| genre(Some(g.clone()), g.clone())),
                    );
                    Sheet::list("Filter by genre", options)
                }
            };
            sheets.push(h, sheet);
        }
        Action::Set(kind, id) => {
            match kind {
                FilterKind::System => s.filter.system = id,
                FilterKind::Genre => s.filter.genre = id,
            }
            s.refresh(h);
        }
        Action::Apply(key) => {
            h.clear_focus();
            h.b.navigate(Navigate::Search(s.filter.clone(), key.as_deref()));
            h.refresh_layout();
            sheets.clear();
            h.sound(Cue::Confirm, 0);
        }
    }
    ResultAction::Changed
}
