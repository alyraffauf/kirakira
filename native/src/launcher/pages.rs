//! Start menu, settings and inline controls. Each screen owns a cursor and
//! scroll position. Returning from a child always restores the parent row.
use crate::{
    input::Key,
    launcher::home::{Cue, Home, Route},
    launcher::{
        interaction::{Gesture, Hit},
        layout::*,
        palette::*,
    },
    library::browser::{self, Order},
    library::{
        prefs,
        shelf::{HOME, SETTINGS},
        storage,
    },
};
use serde::{Deserialize, Serialize};

#[derive(Copy, Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub enum Page {
    Menu,
    Browse,
    Appearance,
    Light,
    Dark,
    Companion,
    Library,
    Folders,
    Scraper,
    Achievements,
    Controls,
    System,
    Access,
}
impl From<crate::library::entry::Setting> for Page {
    fn from(section: crate::library::entry::Setting) -> Self {
        use crate::library::entry::Setting::*;
        match section {
            Appearance => Self::Appearance,
            Companion => Self::Companion,
            Library => Self::Library,
            Achievements => Self::Achievements,
            Controls => Self::Controls,
            System => Self::System,
        }
    }
}
impl Page {
    pub fn title(self) -> &'static str {
        match self {
            Self::Menu => "Menu",
            Self::Browse => "Browse",
            Self::Appearance => "Appearance",
            Self::Light => "Light theme",
            Self::Dark => "Dark theme",
            Self::Library => "Library",
            Self::Folders => "System folders",
            Self::Companion => "Companion",
            Self::Scraper => "Download artwork",
            Self::System => "System",
            Self::Achievements => "Achievements",
            Self::Controls => "Controls",
            Self::Access => "Game management",
        }
    }
    pub fn palette(self) -> bool {
        matches!(self, Self::Light | Self::Dark)
    }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Prompt {
    NewFolder,
    Music,
    Wallpaper(bool),
    ResetWallpapers,
    Screenshots,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Link {
    Activity,
    Prompt(Prompt),
    Roots,
    SteamGrid,
    ScreenScraper,
    Scrape,
    Retro,
    Sync,
    Disconnect,
    Export,
    Import,
    Update,
    HomeApp,
    Android,
    Manage,
    Displays,
    Brightness,
    RefreshSound,
}
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum Action {
    Section(Page),
    Route(Route),
    Link(Link),
    Toggle(&'static str),
    Mode,
    Density,
    Theme(usize),
    Sort,
    Buttons,
    AddSystems,
    OpenFolder(String),
    ShowSettings(String),
    Show(String),
}
#[derive(Clone, Debug)]
pub struct Item {
    pub icon: &'static str,
    pub name: String,
    pub action: Action,
    pub verb: &'static str,
    pub value: String,
    pub hint: String,
    pub checked: Option<bool>,
    pub theme: Option<usize>,
}
impl Item {
    fn new(icon: &'static str, name: impl Into<String>, action: Action) -> Self {
        Self {
            icon,
            name: name.into(),
            action,
            value: String::new(),
            hint: String::new(),
            checked: None,
            theme: None,
            verb: "Open",
        }
    }
    fn section(icon: &'static str, page: Page) -> Self {
        Self::new(icon, page.title(), Action::Section(page))
    }
    fn link(icon: &'static str, name: impl Into<String>, link: Link) -> Self {
        Self::new(icon, name, Action::Link(link))
    }
    fn checked(mut self, value: bool) -> Self {
        self.checked = Some(value);
        self.verb = "Toggle";
        self
    }
    fn detail(mut self, value: impl Into<String>) -> Self {
        self.value = value.into();
        self
    }
    fn verb(mut self, verb: &'static str) -> Self {
        self.verb = verb;
        self
    }
    fn hint(mut self, hint: impl Into<String>) -> Self {
        self.hint = hint.into();
        self
    }
    fn palette(mut self, i: usize) -> Self {
        self.theme = Some(i);
        self
    }
    pub fn spoken(&self) -> String {
        if self.value.is_empty() {
            self.name.clone()
        } else {
            format!("{}, {}", self.name, self.value)
        }
    }
    pub fn prompt(&self) -> String {
        if self.name == self.verb || self.name.starts_with(&format!("{} ", self.verb)) {
            self.name.clone()
        } else {
            format!("{} {}", self.verb, self.name)
        }
    }
}
pub const MODE_NAMES: [&str; MODES.len()] = ["System", "Light", "Dark"];
pub const MODES: [&str; 3] = ["SYSTEM", "LIGHT", "DARK"];
pub const STYLE_NAMES: [&str; STYLES.len()] = ["Nintendo", "Xbox", "PlayStation"];
pub const STYLES: [&str; 3] = ["NINTENDO", "XBOX", "PLAYSTATION"];
pub fn mode(h: &Home) -> usize {
    MODES
        .iter()
        .position(|&v| v == h.prefs.string("appearance"))
        .unwrap_or(0)
}
pub fn style(h: &Home) -> usize {
    STYLES
        .iter()
        .position(|&v| v == h.prefs.string("buttonStyle"))
        .unwrap_or(0)
}
fn active(h: &Home, dark: bool) -> usize {
    let selected = Palette::saved(&h.prefs, dark);
    THEMES.iter().position(|p| p.id == selected.id).unwrap_or(0)
}
pub use super::home::{Access, Info};
fn page_items(h: &Home, page: Page) -> Vec<Item> {
    use Page::*;
    let p = &h.prefs;
    let switch = |icon, name: &str, key: &'static str, initial| {
        let value = p.flag(key, initial);
        Item::new(icon, name, Action::Toggle(key)).checked(if key == "singleScreen" {
            !value
        } else {
            value
        })
    };
    match page {
        Menu => {
            let mut items = Vec::new();
            if !h.running.suspended.is_empty() {
                items.push(
                    Item::new(
                        "monitor-play-duotone",
                        "Now playing",
                        Action::Route(Route::Playing),
                    )
                    .hint(&h.running.title),
                );
            }
            items.extend([
                Item::new(
                    "sliders-horizontal",
                    "Quick controls",
                    Action::Route(Route::Quick),
                )
                .hint("Sound & display"),
                Item::section("folder-open-fill", Browse).hint("Games and apps"),
                Item::link("timer-duotone", "Activity log", Link::Activity).hint("Play history"),
                Item::link(
                    "folder-simple-plus",
                    "New folder",
                    Link::Prompt(Prompt::NewFolder),
                )
                .hint("Organize Home"),
            ]);
            if let Some(folder) = h.b.entry(SETTINGS) {
                items.push(
                    Item::new(
                        "gear-six-fill",
                        &folder.title,
                        Action::OpenFolder(folder.key.clone()),
                    )
                    .hint("Settings folder"),
                );
                if !h.b.pinned(HOME, &folder.key)
                    && !h.b.pinned(crate::library::shelf::TRAY, &folder.key)
                {
                    items.push(
                        Item::new(
                            "house-simple",
                            format!("Show {} on Home", folder.title),
                            Action::ShowSettings(folder.key.clone()),
                        )
                        .verb("Show"),
                    );
                }
            }
            items
        }
        Browse => vec![
            Item::new(
                "game-controller-fill",
                "All games",
                Action::OpenFolder(browser::ALL.into()),
            ),
            Item::new(
                "squares-four-fill",
                "Apps",
                Action::OpenFolder(browser::APPS.into()),
            ),
            Item::new(
                "heart-fill",
                "Favorites",
                Action::OpenFolder(browser::FAVORITES.into()),
            ),
            Item::new(
                "clock-counter-clockwise-bold",
                "Recently played",
                Action::OpenFolder(browser::RECENT.into()),
            ),
            Item::new(
                "magnifying-glass-bold",
                "Search",
                Action::Route(Route::Search),
            )
            .verb("Search"),
        ],
        Appearance => {
            let light = active(h, false);
            let dark = active(h, true);
            let mut items = vec![
                Item::new("circle-half-duotone", "Mode", Action::Mode).verb("Change"),
                Item::section("sun-duotone", Light)
                    .palette(light)
                    .detail(THEMES[light].label),
                Item::section("moon-stars-duotone", Dark)
                    .palette(dark)
                    .detail(THEMES[dark].label),
                Item::new("arrows-out-simple-bold", "Grid size", Action::Density).verb("Change"),
                switch(
                    "sparkle-duotone",
                    "Seasonal effects",
                    "appearance.seasonalEffects",
                    true,
                ),
            ];
            if h.dual {
                items.push(switch(
                    "monitor-play-duotone",
                    "Video snaps",
                    "appearance.videoSnaps",
                    false,
                ));
            }
            items.extend([
                switch(
                    "speaker-high-duotone",
                    "UI sounds",
                    "appearance.uiSounds",
                    true,
                ),
                switch(
                    "vibrate-duotone",
                    "Haptic feedback",
                    "appearance.haptics",
                    true,
                ),
                switch(
                    "music-notes-duotone",
                    "Ambient music",
                    "appearance.ambientMusic",
                    true,
                ),
                Item::link(
                    "music-note-bold",
                    "Music track",
                    Link::Prompt(Prompt::Music),
                )
                .detail(if p.string(prefs::CUSTOM_LABEL).is_empty() {
                    "Theme"
                } else {
                    p.string(prefs::CUSTOM_LABEL)
                }),
            ]);
            for i in 0..=usize::from(h.dual) {
                let title = wallpaper_title(h.dual, i == 1);
                let icon = if i == 1 {
                    "monitor-play-duotone"
                } else {
                    "grid-four-fill"
                };
                items.push(
                    Item::link(icon, title, Link::Prompt(Prompt::Wallpaper(i == 1))).detail(
                        if h.wallpapers[i].is_some() {
                            "Custom"
                        } else {
                            "Default"
                        },
                    ),
                );
            }
            if h.wallpapers.iter().any(Option::is_some) {
                items.push(
                    Item::link(
                        "arrows-clockwise",
                        "Reset wallpapers",
                        Link::Prompt(Prompt::ResetWallpapers),
                    )
                    .verb("Reset"),
                );
            }
            items
        }
        Light | Dark => THEMES
            .iter()
            .enumerate()
            .filter(|(_, t)| t.dark == (page == Dark))
            .map(|(i, t)| {
                Item::new(
                    if t.dark {
                        "moon-stars-duotone"
                    } else {
                        "sun-duotone"
                    },
                    t.label,
                    Action::Theme(i),
                )
                .palette(i)
                .verb("Select")
            })
            .collect(),
        Companion => vec![
            switch("monitor-play-duotone", "Show companion", "companion", true)
                .hint("Show game controls on the lower screen during play"),
            switch("moon-stars-duotone", "Dim when idle", "dimCompanion", true)
                .hint("Dimming leaves the game screen brightness unchanged"),
            Item::link("link-bold", "Link brightness", Link::Brightness)
                .checked(h.linked_brightness())
                .hint(if h.hw.write_settings {
                    "Adjust both screens with the companion brightness slider"
                } else {
                    "Allow Modify system settings to link both screens"
                }),
        ],
        Library => {
            let root = p.string("romRoot");
            let extras = storage::extras(p).len();
            let title = if root.is_empty() {
                "Automatic"
            } else {
                root.rsplit('/').next().unwrap_or(root)
            };
            let summary = if extras == 0 {
                title.into()
            } else {
                format!("{title} +{extras}")
            };
            vec![
                Item::new(
                    "arrows-clockwise",
                    "Rescan library",
                    Action::Route(Route::Scan),
                )
                .verb("Rescan")
                .hint("Look for new games and ES-DE artwork"),
                Item::new("clock-counter-clockwise-bold", "Sort games", Action::Sort)
                    .detail(h.b.order_label())
                    .verb("Change")
                    .hint("Use left or right to change the order within systems"),
                Item::section("house-simple", Folders),
                Item::link("folder-open-fill", "ROM folders", Link::Roots)
                    .detail(summary)
                    .hint("Choose a primary ROM folder or add extra folders"),
                Item::link(
                    "folder-open",
                    "Screenshots folder",
                    Link::Prompt(Prompt::Screenshots),
                )
                .hint("Choose where KiraKira looks for screenshots"),
                Item::section("download-simple-bold", Scraper),
            ]
        }
        Folders => {
            let mut items = vec![
                Item::new(
                    "folder-simple-plus",
                    "Add new systems to Home",
                    Action::AddSystems,
                )
                .checked(h.b.auto_add())
                .hint("Applies to systems discovered on the next scan"),
            ];
            items.extend(h.b.systems().map(|s| {
                Item::new("folder-open-fill", &s.title, Action::Show(s.key.clone()))
                    .checked(h.b.visible(&s.key))
            }));
            items
        }
        Scraper => vec![
            if h.info.scraping {
                Item::link("x-bold", "Cancel downloads", Link::Scrape).verb("Cancel")
            } else {
                Item::link("download-simple-bold", "Find missing artwork", Link::Scrape)
                    .verb("Find")
            },
            if h.info.steam {
                Item::link(
                    "check-fat-duotone",
                    "SteamGridDB  ·  Connected",
                    Link::SteamGrid,
                )
            } else {
                Item::link("link-bold", "Connect SteamGridDB", Link::SteamGrid).verb("Connect")
            },
            if h.info.scraper_user.is_empty() {
                Item::link("link-bold", "Connect ScreenScraper", Link::ScreenScraper)
                    .verb("Connect")
            } else {
                Item::link(
                    "check-fat-duotone",
                    format!("ScreenScraper  ·  {}", h.info.scraper_user),
                    Link::ScreenScraper,
                )
            },
        ],
        Achievements if h.info.account.is_empty() => {
            vec![Item::link("trophy-fill", "RetroAchievements", Link::Retro).verb("Connect")]
        }
        Achievements => vec![
            Item::link("arrows-clockwise", "Sync achievements", Link::Sync).verb("Sync"),
            Item::link("pencil-simple", "Change account", Link::Retro).verb("Change"),
            Item::link("minus-circle", "Disconnect", Link::Disconnect).verb("Disconnect"),
        ],
        System => {
            let mut items = vec![];
            if h.dual {
                items.push(
                    Item::new("swap", "Swap screens", Action::Route(Route::Swap))
                        .verb("Swap")
                        .hint("Exchange the grid and artwork displays"),
                );
            }
            if h.info.physical || h.dual {
                items.push(
                    switch(
                        "monitor-play-duotone",
                        "Use second screen",
                        "singleScreen",
                        false,
                    )
                    .hint("Show game information on the other display"),
                );
            }
            items.extend([
                switch("swap", "Swap A / B buttons", "swapAB", false)
                    .hint("Switch the select and back buttons"),
                Item::new("game-controller", "Button style", Action::Buttons)
                    .detail(STYLE_NAMES[style(h)])
                    .verb("Change"),
                Item::section("key-bold", Access).detail(h.info.access.label()),
                Item::link("folder-open", "Export backup", Link::Export)
                    .verb("Export")
                    .hint("Save the Home layout and settings to a file"),
                Item::link("folder-open-fill", "Import backup", Link::Import)
                    .verb("Import")
                    .hint("Restore the Home layout and settings from a file"),
                Item::link("arrows-clockwise", "Check for updates", Link::Update).verb("Check"),
                Item::link("house-simple", "Choose Home app", Link::HomeApp)
                    .hint("Set the launcher Android opens when you press Home"),
                Item::link("sliders-horizontal", "Android settings", Link::Android)
                    .hint("Open this device’s Android settings"),
            ]);
            items
        }
        Access => {
            let mut items = vec![];
            match h.info.access {
                crate::launcher::pages::Access::Permission => items.push(
                    Item::link("link-bold", "Grant Shizuku access", Link::Manage).verb("Grant"),
                ),
                crate::launcher::pages::Access::Stopped => {
                    items.push(Item::link("arrows-clockwise", "Open Shizuku", Link::Manage))
                }
                crate::launcher::pages::Access::NotInstalled => {
                    items.push(Item::link("question", "How to connect", Link::Manage))
                }
                crate::launcher::pages::Access::Ready => {}
            }
            items.extend([
                switch(
                    "monitor-play-duotone",
                    "Close companion apps on quit",
                    "nowPlaying.closeCompanionOnQuit",
                    true,
                ),
                switch(
                    "swap",
                    "Auto-close previous game",
                    "nowPlaying.autoClosePrevious",
                    false,
                ),
            ]);
            if !h.running.suspended.is_empty() {
                items.push(
                    Item::new(
                        "game-controller",
                        "Now playing",
                        Action::Route(Route::Playing),
                    )
                    .detail(h.running.suspended.len().to_string()),
                );
            }
            items
        }
        Controls => vec![],
    }
}

pub(super) fn wallpaper_title(dual: bool, upper: bool) -> &'static str {
    match (dual, upper) {
        (false, _) => "Home wallpaper",
        (true, true) => "Upper screen wallpaper",
        (true, false) => "Lower screen wallpaper",
    }
}

#[derive(Clone, Copy, Debug, Serialize, Deserialize)]
struct Location {
    page: Page,
    #[serde(flatten)]
    cursor: ListCursor,
}
#[derive(Debug, PartialEq)]
pub enum Output {
    Route(Route),
    Link(Link),
}
#[derive(Default)]
pub struct Pages {
    path: Vec<Location>,
    revision: u64,
    pub items: Vec<Item>,
}
impl Pages {
    pub fn open(&self) -> bool {
        !self.path.is_empty()
    }
    pub fn page(&self) -> Option<Page> {
        self.path.last().map(|at| at.page)
    }
    pub fn identity(&self) -> Option<(Page, u64)> {
        self.page().map(|page| (page, self.revision))
    }
    pub fn index(&self) -> usize {
        self.path.last().map_or(0, |at| at.cursor.index)
    }
    pub fn first(&self) -> usize {
        self.path.last().map_or(0, |at| at.cursor.first)
    }
    pub fn item(&self) -> Option<&Item> {
        self.items.get(self.index())
    }
    pub fn parent(&self, h: &Home) -> String {
        self.path
            .iter()
            .rev()
            .nth(1)
            .map_or_else(|| h.b.title(), |loc| loc.page.title().into())
    }
    pub fn load(&mut self, h: &Home, json: &str) {
        if let Ok(path) = serde_json::from_str::<Vec<Location>>(json)
            && path.len() <= 8
        {
            self.path = path;
            self.show_page(h);
        }
    }
    pub fn save(&self) -> String {
        serde_json::to_string(&self.path).unwrap_or_default()
    }
    pub fn enter(&mut self, h: &mut Home, page: Page) {
        if h.b.moving() || self.page() == Some(page) {
            return;
        }
        self.path.push(Location {
            page,
            cursor: ListCursor::default(),
        });
        h.sound(Cue::Confirm, 0);
        self.show_page(h);
        let selected = match page {
            Page::Appearance => Action::Section(if h.palette().dark {
                Page::Dark
            } else {
                Page::Light
            }),
            Page::Dark | Page::Light => Action::Theme(active(h, page == Page::Dark)),
            _ => return,
        };
        if let Some(index) = self.items.iter().position(|item| item.action == selected) {
            self.focus(h, index);
        }
    }
    pub fn back(&mut self, h: &mut Home) {
        let child = self.path.pop();
        h.sound(Cue::Back, 0);
        self.show_page(h);
        // A session or display change can shift the section in its parent.
        if let Some(child) = child
            && let Some(index) = self
                .items
                .iter()
                .position(|i| i.action == Action::Section(child.page))
        {
            self.focus(h, index);
        }
    }
    pub fn close(&mut self) {
        self.path.clear();
        self.items.clear();
    }
    fn show_page(&mut self, h: &Home) {
        self.items.clear();
        self.refresh(h);
    }
    pub fn refresh(&mut self, h: &Home) {
        let items = self.page().map_or_else(Vec::new, |p| page_items(h, p));
        // A row can move or change commands before redraw. Even the same link
        // can switch from Cancel downloads to Find missing artwork.
        if self.items.len() != items.len()
            || self
                .items
                .iter()
                .zip(&items)
                .any(|(old, new)| old.action != new.action || old.name != new.name)
        {
            self.revision += 1;
        }
        // Rows such as Swap screens can come and go while the page is open.
        // Keep focus on the same control when its position changes.
        let mut index = self.index();
        if let Some(old) = self.item()
            && items.get(index).is_none_or(|i| i.action != old.action)
            && let Some(i) = items.iter().position(|i| i.action == old.action)
        {
            index = i;
        }
        self.items = items;
        self.focus(h, index);
    }
    pub fn caption(&self, h: &Home) -> String {
        match self.page() {
            Some(Page::Folders) => "Hidden folders keep their games in All games.".into(),
            Some(Page::Companion) => self.item().map_or_else(String::new, |i| i.hint.clone()),
            Some(Page::System) => h.info.update.clone(),
            Some(Page::Scraper) => h.info.scrape_status.clone(),
            Some(Page::Achievements) => h.info.achievement_status.clone(),
            Some(Page::Access) => format!(
                "{}  ·  {}",
                if h.info.provider.is_empty() {
                    "Shizuku"
                } else {
                    h.info.provider
                },
                h.info.access.label()
            ),
            _ => String::new(),
        }
    }
    pub fn rows(&self, h: &Home) -> Rows {
        let panel = h.panel();
        Rows::choices(
            panel,
            self.items.len(),
            crate::launcher::layout::ChoiceLayout {
                width: panel.pick(1240., 1100.),
                extra: if self.caption(h).is_empty() { 0. } else { 60. },
                fields: self.page() != Some(Page::Library),
            },
        )
    }
    pub fn focus(&mut self, h: &Home, i: usize) {
        let rows = self.rows(h);
        if let Some(pos) = self.path.last_mut() {
            pos.cursor.reveal(i, self.items.len(), rows.count);
        }
    }
    pub fn key(&mut self, h: &mut Home, k: Key) -> Option<Output> {
        let page = self.page()?;
        match k {
            Key::Cancel => self.back(h),
            Key::Menu => {
                self.close();
                h.sound(Cue::Back, 0);
            }
            Key::Swap => return Some(Output::Route(Route::Swap)),
            Key::Confirm => return self.activate(h, self.index(), 1, None),
            Key::Controls => return Some(Output::Route(Route::Quick)),
            Key::Previous | Key::Next => self.scroll(h, k.delta()),
            k if k.arrow() && !self.items.is_empty() => {
                let index = self.index();
                let delta = k.delta();
                let target = if k.vertical() || page.palette() {
                    index
                        .saturating_add_signed(delta as isize)
                        .min(self.items.len() - 1)
                } else if matches!(
                    self.item()?.action,
                    Action::Mode | Action::Density | Action::Sort | Action::Buttons
                ) {
                    return self.activate(h, index, delta, None);
                } else {
                    index
                };
                self.focus(h, target);
                h.sound(
                    if index == target {
                        Cue::Bump
                    } else {
                        Cue::Focus
                    },
                    delta,
                );
            }
            _ => {}
        }
        None
    }
    pub fn pan_rows(&mut self, count: usize, delta: isize) {
        if let Some(pos) = self.path.last_mut() {
            pos.cursor.pan(self.items.len(), count, delta);
        }
    }
    pub fn scroll(&mut self, h: &mut Home, delta: i32) {
        if self.open() {
            let count = self.rows(h).count;
            if self.items.len() <= count {
                h.sound(Cue::Bump, 0);
                return;
            }
            let step = delta as isize * count as isize;
            let index = self.index().saturating_add_signed(step);
            if let Some(position) = self.path.last_mut() {
                position.cursor.first = position
                    .cursor
                    .first
                    .saturating_add_signed(step)
                    .min(self.items.len().saturating_sub(count));
            }
            self.focus(h, index);
            h.sound(Cue::Page, delta);
        }
    }
    pub fn hit(&mut self, h: &mut Home, hit: Hit, g: Gesture) -> Option<Output> {
        if let Gesture::Page(delta) = g {
            self.scroll(h, delta);
            return None;
        }
        match hit {
            Hit::Shade => self.back(h),
            Hit::Hint(1) => return self.activate(h, self.index(), 1, None),
            Hit::Settings(i) if g == Gesture::Preview => {
                self.focus(h, i);
                h.sound(Cue::Focus, 0);
            }
            Hit::Settings(i) => return self.activate(h, i, 1, None),
            Hit::Cycle(i, delta) => return self.activate(h, i, delta, None),
            Hit::Choice(i, choice) => return self.activate(h, i, 1, Some(choice)),
            _ => {}
        }
        None
    }
    fn activate(
        &mut self,
        h: &mut Home,
        i: usize,
        delta: i32,
        choice: Option<usize>,
    ) -> Option<Output> {
        if self.page() == Some(Page::Controls) {
            self.back(h);
            return None;
        }
        let item = self.items.get(i)?.clone();
        self.focus(h, i);
        let cycle = |at: usize, len: usize| {
            choice
                .unwrap_or_else(|| wrap_step(at, delta, len))
                .min(len - 1)
        };
        h.sound(Cue::Toggle, 0);
        let mut out = None;
        match item.action {
            Action::Section(next) => self.enter(h, next),
            Action::Route(route) => {
                h.sound(Cue::Confirm, 0);
                return Some(Output::Route(route));
            }
            Action::Link(link) => {
                h.sound(Cue::Confirm, 0);
                return Some(Output::Link(link));
            }
            Action::OpenFolder(key) => {
                self.close();
                h.open_folder(&key);
                return None;
            }
            Action::ShowSettings(key) => {
                self.close();
                h.transfer(&key, HOME);
                return None;
            }
            Action::AddSystems => {
                h.b.toggle_auto_add(&mut h.prefs);
            }
            Action::Show(id) => {
                h.b.show_system(&mut h.prefs, &id, !item.checked?);
                h.refresh_layout();
            }
            Action::Toggle(key) => {
                let flag = if key == "singleScreen" {
                    item.checked?
                } else {
                    !item.checked?
                };
                h.prefs.set(key, flag);
                h.sound(Cue::Toggle, if item.checked? { -1 } else { 1 });
                out = match key {
                    "singleScreen" => Some(Link::Displays),
                    "appearance.uiSounds" | "appearance.haptics" | "appearance.ambientMusic" => {
                        Some(Link::RefreshSound)
                    }
                    _ => None,
                };
            }
            Action::Mode => {
                h.prefs
                    .set("appearance", MODES[cycle(mode(h), MODES.len())]);
                out = Some(Link::RefreshSound);
            }
            Action::Density => {
                h.set_density(Density::ALL[cycle(h.density as usize, Density::ALL.len())])
            }
            Action::Sort => {
                h.b.select_order(
                    &mut h.prefs,
                    Order::ALL[cycle(h.b.order as usize, Order::ALL.len())],
                );
            }
            Action::Buttons => h
                .prefs
                .set("buttonStyle", STYLES[cycle(style(h), STYLES.len())]),
            Action::Theme(i) => {
                let theme = &THEMES[i];
                h.prefs.set(
                    if theme.dark {
                        "darkTheme"
                    } else {
                        "lightTheme"
                    },
                    theme.id,
                );
                self.back(h);
                h.sound(Cue::Confirm, 0);
                out = Some(Link::RefreshSound);
            }
        }
        self.refresh(h);
        out.map(Output::Link)
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::{library::browser, testing::home};
    #[test]
    fn theme_pages_focus_the_saved_theme_or_the_first_matching_fallback() {
        let mut h = home(true);
        for (page, key) in [(Page::Light, "lightTheme"), (Page::Dark, "darkTheme")] {
            let dark = page == Page::Dark;
            let first = THEMES.iter().find(|theme| theme.dark == dark).unwrap();
            h.prefs.set(key, "missing");
            assert_eq!(Palette::saved(&h.prefs, dark).id, first.id);
            for (index, theme) in THEMES.iter().enumerate().filter(|(_, t)| t.dark == dark) {
                h.prefs.set(key, theme.id);
                let mut pages = Pages::default();
                pages.enter(&mut h, page);
                assert_eq!(pages.item().unwrap().action, Action::Theme(index));
            }
        }
    }

    #[test]
    fn appearance_choices_and_controller_wrap_use_each_rows_options() {
        let mut h = home(true);
        let mut pages = Pages::default();
        pages.enter(&mut h, Page::Appearance);
        for (action, len) in [
            (Action::Mode, MODES.len()),
            (Action::Density, Density::ALL.len()),
        ] {
            let row = pages
                .items
                .iter()
                .position(|item| item.action == action)
                .unwrap();
            let current = |h: &Home| {
                if action == Action::Mode {
                    mode(h)
                } else {
                    h.density as usize
                }
            };
            pages.hit(&mut h, Hit::Choice(row, usize::MAX), Gesture::Tap);
            assert_eq!(current(&h), len - 1);
            pages.key(&mut h, Key::Right);
            assert_eq!(current(&h), 0);
            pages.key(&mut h, Key::Left);
            assert_eq!(current(&h), len - 1);
        }
    }

    #[test]
    fn panning_a_page_scrolls_one_row_and_only_moves_focus_when_clipped() {
        let mut h = home(true);
        let mut pages = Pages::default();
        h.info.physical = true;
        pages.enter(&mut h, Page::System);
        let count = pages.rows(&h).count;
        assert!(pages.items.len() > count);
        pages.focus(&h, 2);
        pages.pan_rows(count, 1);
        assert_eq!((pages.first(), pages.index()), (1, 2));
        pages.focus(&h, 0);
        pages.pan_rows(count, 1);
        assert_eq!((pages.first(), pages.index()), (1, 1));
        pages.pan_rows(count, -1);
        assert_eq!((pages.first(), pages.index()), (0, 1));
    }
    #[test]
    fn a_short_page_cannot_scroll_to_another_control() {
        for page in [Page::Controls, Page::Browse] {
            let mut h = home(true);
            let mut pages = Pages::default();
            pages.enter(&mut h, page);
            assert!(pages.items.len() <= pages.rows(&h).count);
            let before = (pages.first(), pages.index());
            pages.key(&mut h, Key::Next);
            assert_eq!((pages.first(), pages.index()), before);
            assert!(matches!(h.cue, Some((Cue::Bump, _))));
        }
    }
    #[test]
    fn companion_and_quick_controls_use_the_same_brightness_link() {
        let mut h = home(true);
        let mut pages = Pages::default();
        pages.enter(&mut h, Page::Companion);
        pages.key(&mut h, Key::Down);
        pages.key(&mut h, Key::Down);
        for (can_write, preference) in [(false, true), (true, true), (true, false)] {
            h.hw.write_settings = can_write;
            h.prefs.set("linkBrightness", preference);
            pages.refresh(&h);
            assert_eq!(pages.item().unwrap().checked, Some(can_write && preference));
            assert_eq!(
                pages.key(&mut h, Key::Confirm),
                Some(Output::Link(Link::Brightness))
            );
        }
    }

    #[test]
    fn display_switch_keeps_focus_when_the_swap_row_disappears() {
        let mut h = home(true);
        h.info.physical = true;
        let mut pages = Pages::default();
        pages.enter(&mut h, Page::System);
        pages.key(&mut h, Key::Down);
        for dual in [false, true] {
            assert_eq!(
                pages.key(&mut h, Key::Confirm),
                Some(Output::Link(Link::Displays))
            );
            h.dual = dual;
            pages.refresh(&h);
            let row = pages.item().unwrap();
            assert_eq!(row.action, Action::Toggle("singleScreen"));
            assert_eq!(row.checked, Some(dual));
        }
        assert!(!h.prefs.flag("swapAB", false));
    }

    #[test]
    fn unpinning_does_not_lose_shortcuts_or_make_settings_unreachable() {
        use crate::{library::entry::Setting, testing::example};
        let mut h = home(false);
        let key = Setting::Appearance.key();
        assert!(h.b.shelf.add(HOME, key));
        assert!(h.b.shelf.remove(HOME, SETTINGS));
        h.b.save_shelf(&mut h.prefs);
        h.install(example(7, 16, 31), Default::default());
        assert!(!h.b.items.iter().any(|s| s == SETTINGS));
        h.b.focus(key);
        assert_eq!(h.launch(), Some(Route::Preference(Setting::Appearance)));
        let mut pages = Pages::default();
        pages.enter(&mut h, Page::Menu);
        let pin = pages
            .items
            .iter()
            .position(|i| matches!(i.action, Action::ShowSettings(_)))
            .unwrap();
        pages.hit(&mut h, Hit::Settings(pin), Gesture::Tap);
        assert!(h.b.home());
        assert_eq!(h.b.selected().unwrap().key, SETTINGS);
        assert!(h.prefs.load_or_recover_shelf().contains(HOME, SETTINGS));
        h.install(example(7, 16, 31), Default::default());
        assert_eq!(
            h.b.items.iter().filter(|s| s.as_str() == SETTINGS).count(),
            1
        );
    }
    #[test]
    fn browse_preserves_the_five_library_actions_off_the_dock() {
        let mut h = home(false);
        let mut pages = Pages::default();
        for (name, target) in [
            ("Favorites", browser::FAVORITES),
            ("Recently played", browser::RECENT),
            ("All games", browser::ALL),
            ("Apps", browser::APPS),
            ("Search", browser::SEARCH),
        ] {
            pages.enter(&mut h, Page::Menu);
            pages.key(&mut h, Key::Down);
            pages.key(&mut h, Key::Confirm);
            assert_eq!(pages.page(), Some(Page::Browse));
            let index = pages
                .items
                .iter()
                .position(|item| item.name == name)
                .unwrap();
            let action = pages.hit(&mut h, Hit::Settings(index), Gesture::Tap);
            if target == browser::SEARCH {
                assert_eq!(action, Some(Output::Route(Route::Search)));
                assert_eq!(pages.page(), Some(Page::Browse));
                assert_eq!(pages.index(), index);
            } else {
                assert!(!pages.open());
                assert_eq!(action, None);
                assert_eq!(h.b.tab, target);
            }
            h.tab(HOME);
        }
    }
    #[test]
    fn back_from_browse_keeps_its_menu_row_after_the_last_session_ends() {
        let mut h = home(true);
        h.running.suspended.insert(h.b.app_keys()[0].clone());
        h.running.title = "App 0".into();
        let mut pages = Pages::default();
        pages.enter(&mut h, Page::Menu);
        pages.key(&mut h, Key::Down);
        pages.key(&mut h, Key::Down);
        pages.key(&mut h, Key::Confirm);
        assert_eq!(pages.page(), Some(Page::Browse));
        h.running = Default::default();
        pages.refresh(&h);
        pages.key(&mut h, Key::Cancel);
        assert_eq!(pages.item().unwrap().action, Action::Section(Page::Browse));
    }

    #[test]
    fn menu_opens_the_home_folder_and_preserves_preference_selection() {
        let mut h = home(true);
        let mut pages = Pages::default();
        pages.enter(&mut h, Page::Menu);
        assert_eq!(pages.item().unwrap().name, "Quick controls");
        assert_eq!(
            pages.key(&mut h, Key::Confirm),
            Some(Output::Route(Route::Quick))
        );
        pages.key(&mut h, Key::Down);
        assert_eq!(pages.item().unwrap().action, Action::Section(Page::Browse));
        let settings = pages
            .items
            .iter()
            .position(|item| item.action == Action::OpenFolder(SETTINGS.into()))
            .unwrap();
        assert_eq!(
            pages.hit(&mut h, Hit::Settings(settings), Gesture::Tap),
            None
        );
        assert!(!pages.open());
        assert_eq!(h.b.tab, SETTINGS);
        let Some(Route::Preference(target)) = h.launch() else {
            panic!("Settings tile did not open")
        };
        pages.enter(&mut h, target.into());
        assert_eq!(pages.page(), Some(Page::Appearance));
        assert_eq!(pages.index(), 1);
        pages.key(&mut h, Key::Confirm);
        pages.key(&mut h, Key::Down);
        pages.key(&mut h, Key::Confirm);
        assert_eq!(pages.page(), Some(Page::Appearance));
        assert_eq!(h.palette().id, "MADOROMI_HARU_DAY");
        let saved = pages.save();
        pages.close();
        pages.load(&h, &saved);
        assert_eq!(pages.page(), Some(Page::Appearance));
        for _ in 0..18 {
            pages.key(&mut h, Key::Down);
        }
        assert_eq!(pages.item().unwrap().name, "Upper screen wallpaper");
        assert!(pages.first() > 0);
    }
    #[test]
    fn system_visibility_survives_scan_and_keeps_games() {
        let mut h = home(true);
        let mut pages = Pages::default();
        pages.enter(&mut h, Page::Folders);
        let sys = h.b.systems[0].clone();
        pages.hit(&mut h, Hit::Settings(1), Gesture::Tap);
        assert!(!h.b.items.contains(&sys));
        h.tab(browser::ALL);
        assert!(!h.b.items.is_empty());
        pages.hit(&mut h, Hit::Settings(1), Gesture::Tap);
        h.tab(crate::library::shelf::HOME);
        assert!(h.b.items.contains(&sys));
    }
}
