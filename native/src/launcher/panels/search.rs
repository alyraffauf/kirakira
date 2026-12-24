//! Search uses a draft until the user opens the grid. Dismissing the
//! sheet leaves the browser's current folder and selection untouched.
use super::*;
pub const KEYS: [&str; 40] = [
    "1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "Q", "W", "E", "R", "T", "Y", "U", "I", "O",
    "P", "A", "S", "D", "F", "G", "H", "J", "K", "L", "-", "Z", "X", "C", "V", "B", "N", "M",
    "Space", "⌫", ".",
];
#[derive(Debug, Clone, Eq, PartialEq)]
pub enum Action {
    Pick(bool),
    System(Option<String>),
    Genre(Option<String>),
    Apply(Option<String>),
}
#[derive(Debug, Clone)]
pub struct Search {
    pub filter: Filter,
    pub field: Field,
    pub results: Vec<String>,
    revision: u64,
    pub section: usize,
    pub chip: usize,
    pub keyboard: bool,
    pub cursor: usize,
    pub result: usize,
    pub first: usize,
}
pub fn sheet(h: &Home) -> Sheet {
    let filter = h.b.filter.clone();
    let mut s = Search {
        field: Field::new("Search query", &filter.query),
        filter,
        section: 1,
        chip: 0,
        keyboard: true,
        cursor: 10,
        result: 0,
        first: 0,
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
        self.filter.query = self.field.value.chars().take(64).collect();
        self.result = 0;
        self.first = 0;
        self.results.clear();
        self.reload(h);
    }
    fn reload(&mut self, h: &Home) {
        let results = h.b.results(&self.filter);
        // An app install can reorder matches without changing the underlying Home grid.
        if let Some(key) = self.results.get(self.result)
            && let Some(i) = results.iter().position(|k| k == key)
        {
            self.result = i;
        }
        self.results = results;
        self.revision = h.b.search_revision;
        if self.section == 2 && self.results.is_empty() {
            self.area(-1);
        }
    }
    pub fn sync(&mut self, h: &Home, panel: Panel) {
        if self.revision != h.b.search_revision {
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
        self.section = if self.keyboard { 1 } else { 0 };
    }
    fn chip(&mut self, h: &mut Home) -> ResultAction {
        let f = &mut self.filter;
        match self.chip {
            i @ 0..=1 => return run(Action::Pick(i == 0)),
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
        let s = &mut self.field.value;
        match k {
            Key::Backspace => {
                s.pop();
            }
            Key::Space if !s.is_empty() && !s.ends_with(' ') && s.chars().count() < 64 => {
                s.push(' ')
            }
            Key::Character(c) if !c.is_control() && s.chars().count() < 64 => s.push(c),
            _ => return,
        }
        self.refresh(h);
        h.sound(Cue::Confirm, 0);
    }
    fn select(&mut self, h: &mut Home) -> ResultAction {
        match self.section {
            0 => return self.chip(h),
            1 => match self.cursor {
                38 => self.edit(h, Key::Backspace),
                37 => self.edit(h, Key::Space),
                i => self.edit(h, Key::Character(KEYS[i].chars().next().unwrap())),
            },
            _ => {
                if let Some(item) = self.results.get(self.result) {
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
            self.section = 2;
        }
        let count = self.visible(p);
        self.result = self
            .result
            .saturating_add_signed(delta)
            .min(self.results.len().saturating_sub(1));
        self.first = self
            .first
            .min(self.result)
            .max((self.result + 1).saturating_sub(count));
    }
    fn area(&mut self, delta: i32) {
        let mut next = self.section;
        for _ in 0..3 {
            next = (next as i32 + delta).rem_euclid(3) as usize;
            if (next != 1 || self.keyboard) && (next != 2 || !self.results.is_empty()) {
                self.section = next;
                break;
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
            0 => {
                let columns = if h.panel().wide { 6 } else { 3 };
                let first = s.chip / columns * columns;
                s.chip = first + (s.chip as i32 + d).rem_euclid(columns as i32) as usize;
            }
            1 => s.cursor = s.cursor / 10 * 10 + (s.cursor as i32 % 10 + d).rem_euclid(10) as usize,
            _ if s.keyboard => s.section = 1,
            _ => {}
        },
        Key::Up | Key::Down => match s.section {
            0 if !h.panel().wide && ((s.chip < 3 && d > 0) || (s.chip >= 3 && d < 0)) => {
                s.chip = s.chip.saturating_add_signed(3 * d as isize)
            }
            0 if d > 0 => s.area(1),
            1 if d < 0 && s.cursor < 10 => s.section = 0,
            1 if d > 0 && s.cursor >= 30 && !s.results.is_empty() => s.section = 2,
            1 if d > 0 && s.cursor >= 30 => {}
            1 => s.cursor = (s.cursor as i32 + 10 * d) as usize,
            2 if s.result == 0 && d < 0 => s.area(-1),
            2 => s.scroll(h.panel(), d as isize),
            _ => {}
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
            s.section = 1;
        }
        Hit::Action(i) if i < 6 => {
            s.chip = i;
            s.section = 0;
        }
        Hit::Option(i) if i < s.results.len() => {
            s.result = i;
            s.section = 2;
        }
        Hit::List => {
            if let Gesture::Page(d) = g {
                s.scroll(h.panel(), d as isize * s.visible(h.panel()) as isize);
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
    if matches!(action, Action::System(_) | Action::Genre(_)) {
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
        Action::Pick(system) => {
            let mut values: Vec<_> = if system {
                h.b.systems()
                    .map(|e| (e.key.clone(), e.title.clone()))
                    .collect()
            } else {
                h.b.search_index()
                    .genres
                    .iter()
                    .map(|g| (g.clone(), g.clone()))
                    .collect()
            };
            let current = if system {
                &s.filter.system
            } else {
                &s.filter.genre
            };
            values.insert(
                0,
                (
                    String::new(),
                    if system { "All systems" } else { "All genres" }.into(),
                ),
            );
            let options = values
                .into_iter()
                .map(|(id, title)| {
                    let id = (!id.is_empty()).then_some(id);
                    let active = *current == id;
                    Choice::new(
                        if active {
                            "check-fat-duotone"
                        } else if system {
                            "game-controller"
                        } else {
                            "squares-four"
                        },
                        title,
                        Command::Search(if system {
                            Action::System(id)
                        } else {
                            Action::Genre(id)
                        }),
                    )
                    .checked(active)
                })
                .collect();
            sheets.push(
                h,
                Sheet::list(
                    if system {
                        "Filter by system"
                    } else {
                        "Filter by genre"
                    },
                    options,
                ),
            );
        }
        Action::System(id) => {
            s.filter.system = id;
            s.refresh(h);
        }
        Action::Genre(id) => {
            s.filter.genre = id;
            s.refresh(h);
        }
        Action::Apply(key) => {
            h.clear_focus();
            h.b.apply(s.filter.clone(), key.as_deref());
            h.refresh_layout();
            sheets.clear();
            h.sound(Cue::Confirm, 0);
        }
    }
    ResultAction::Changed
}
