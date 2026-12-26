//! Stable entry identities survive volume remounts. Only game keys include
//! extensions, and only app keys start with "app:".
use crate::{
    library::catalog::Platform,
    library::{files, prefs::Prefs, shelf::APP_PREFIX},
};
use serde::{Deserialize, Serialize};
use std::{
    collections::HashMap,
    path::{Path, PathBuf},
    sync::Arc,
};
pub type Fields = HashMap<String, String>;
pub const SCRAPED_FIELDS: [&str; 7] = [
    "desc",
    "genre",
    "developer",
    "publisher",
    "releasedate",
    "rating",
    "players",
];

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, Hash)]
pub struct Component {
    pub package: String,
    pub class: String,
}
impl Component {
    pub fn parse(s: &str) -> Option<Self> {
        let (pkg, class) = s.split_once('/')?;
        if !valid_component(s) {
            return None;
        }
        let class = if class.starts_with('.') {
            format!("{pkg}{class}")
        } else {
            class.into()
        };
        Some(Self {
            package: pkg.into(),
            class,
        })
    }
    pub fn legacy(&self) -> String {
        format!("{}/{}", self.package, self.class)
    }
    pub fn key(&self) -> String {
        format!("{APP_PREFIX}{}", self.legacy())
    }
}
fn valid_package_segment(part: &str) -> bool {
    let mut bytes = part.bytes();
    bytes.next().is_some_and(|b| b.is_ascii_alphabetic())
        && bytes.all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

fn valid_class_segment(part: &str) -> bool {
    let mut bytes = part.bytes();
    bytes
        .next()
        .is_some_and(|b| b.is_ascii_alphabetic() || b == b'_' || b == b'$')
        && bytes.all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'$')
}

pub fn valid_package(name: &str) -> bool {
    name.contains('.') && name.split('.').all(valid_package_segment)
}

pub fn valid_component(value: &str) -> bool {
    let Some((pkg, class)) = value.split_once('/') else {
        return false;
    };
    if !valid_package(pkg) {
        return false;
    }
    let class = class.strip_prefix('.').unwrap_or(class);
    !class.is_empty() && class.split('.').all(valid_class_segment)
}
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Picture {
    pub path: Option<PathBuf>,
    pub fallback: Option<PathBuf>,
}
impl Picture {
    pub fn candidates(&self) -> impl Iterator<Item = &PathBuf> {
        self.path.iter().chain(&self.fallback)
    }
    pub fn primary(&self) -> Option<&PathBuf> {
        self.candidates().next()
    }
    pub fn file(path: Option<PathBuf>) -> Self {
        Self {
            path,
            fallback: None,
        }
    }
    pub fn custom(&self, private: &Path) -> bool {
        self.path.as_ref().is_some_and(|p| {
            p.strip_prefix(private)
                .is_ok_and(|p| p.starts_with("custom-art"))
        })
    }
    pub fn replace_custom(&mut self, private: &Path, next: Option<PathBuf>) -> Option<PathBuf> {
        if self.custom(private) {
            // A custom image may have no original, or a download may have
            // supplied a new original since the picker opened.
            let original = self.fallback.take();
            let old = std::mem::replace(&mut self.path, original);
            self.override_with(next);
            old
        } else {
            self.override_with(next);
            None
        }
    }
    pub fn override_with(&mut self, path: Option<PathBuf>) {
        if let Some(p) = path {
            if self.fallback.is_none() {
                self.fallback = self.path.take();
            }
            self.path = Some(p);
        }
    }
    #[cfg(test)]
    pub fn original(&self) -> Option<&Path> {
        self.fallback.as_deref().or(self.path.as_deref())
    }
    pub fn exists(&self) -> bool {
        self.path.is_some()
    }
}
#[derive(Clone, Debug, Default)]
pub struct Media {
    pub cover: Picture,
    pub hero: Picture,
    pub ambient: Picture,
    pub logo: Option<PathBuf>,
    pub video: Option<PathBuf>,
    pub manual: Option<PathBuf>,
    pub previews: Vec<Picture>,
    pub screenshots: Vec<PathBuf>,
}
impl Media {
    pub fn box_art(&self) -> &Picture {
        if self.cover.exists() {
            &self.cover
        } else {
            &self.hero
        }
    }
    pub fn wash(&self) -> &Picture {
        if self.hero.exists() {
            &self.hero
        } else {
            &self.cover
        }
    }
}
#[derive(Clone, Debug)]
pub struct Game {
    pub system: Arc<Platform>,
    pub rom: PathBuf,
    pub size: i64,
    pub modified: i64,
    pub player: Option<String>,
    pub fields: Fields,
    pub scraped: Fields,
}
/// Built-in destinations use the same shelf, positions and saved keys as
/// apps. They never enter an Android package scan or the game catalogue.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Setting {
    Appearance,
    Companion,
    Library,
    Achievements,
    Controls,
    System,
}
impl Setting {
    pub fn subtitle(self) -> &'static str {
        match self {
            Self::Appearance => "Themes, layout & sound",
            Self::Library => "Games, folders & artwork",
            Self::Achievements => "RetroAchievements",
            Self::Companion => "Controls & screen dimming",
            Self::Controls => "Buttons & gestures",
            Self::System => "Buttons, backups & updates",
        }
    }

    pub const ALL: [Self; 6] = [
        Self::Appearance,
        Self::Companion,
        Self::Library,
        Self::Achievements,
        Self::Controls,
        Self::System,
    ];
    pub fn key(self) -> &'static str {
        match self {
            Self::Appearance => "setting:appearance",
            Self::Companion => "setting:companion",
            Self::Library => "setting:library",
            Self::Achievements => "setting:achievements",
            Self::Controls => "setting:controls",
            Self::System => "setting:system",
        }
    }
    pub fn title(self) -> &'static str {
        match self {
            Self::Appearance => "Appearance",
            Self::Companion => "Companion",
            Self::Library => "Library",
            Self::Achievements => "Achievements",
            Self::Controls => "Controls",
            Self::System => "System",
        }
    }
}
#[derive(Clone, Debug)]
pub enum Kind {
    Game(Box<Game>),
    App(Component),
    System(Arc<Platform>),
    Collection,
    Setting(Setting),
    Setup,
}
#[derive(Clone, Debug)]
pub struct Entry {
    pub key: String,
    pub title: String,
    pub kind: Kind,
    pub art: Media,
    pub favorite: bool,
    pub hide_logo: bool,
    pub count: usize,
    pub illustrated_folder: bool,
    pub last_played: i64,
    pub playtime: i64,
    pub plays: i64,
}
impl Entry {
    fn new(key: String, title: String, kind: Kind) -> Self {
        Self {
            key,
            title,
            kind,
            art: Media::default(),
            favorite: false,
            hide_logo: false,
            count: 0,
            illustrated_folder: false,
            last_played: 0,
            playtime: 0,
            plays: 0,
        }
    }
    pub fn game(system: Arc<Platform>, rom: PathBuf, relative: &str, fields: Fields) -> Self {
        let title = fields
            .get("name")
            .map(String::as_str)
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| files::stem(&rom))
            .replace(" :", ":")
            .trim()
            .to_owned();
        let key = format!("{}/{relative}", system.id);
        Self::new(
            key,
            title,
            Kind::Game(Box::new(Game {
                system,
                rom,
                size: -1,
                modified: -1,
                player: None,
                fields,
                scraped: Fields::new(),
            })),
        )
    }
    pub fn application(app: Component, title: String) -> Self {
        Self::new(app.key(), title, Kind::App(app))
    }
    pub fn system_folder(system: Arc<Platform>) -> Self {
        Self::new(
            system.id.clone(),
            system.title.clone(),
            Kind::System(system),
        )
    }
    pub fn setup(customize: bool) -> Self {
        Self::new(
            ":setup".into(),
            if customize {
                "Show systems"
            } else {
                "Add games"
            }
            .into(),
            Kind::Setup,
        )
    }
    pub fn is_setup(&self) -> bool {
        matches!(self.kind, Kind::Setup)
    }
    pub fn shortcut(section: Setting) -> Self {
        Self::new(
            section.key().into(),
            section.title().into(),
            Kind::Setting(section),
        )
    }
    pub fn setting(&self) -> Option<Setting> {
        if let Kind::Setting(section) = self.kind {
            Some(section)
        } else {
            None
        }
    }
    pub fn collection(key: &str, title: &str) -> Self {
        Self::new(key.into(), title.into(), Kind::Collection)
    }
    pub fn folder(&self) -> bool {
        matches!(self.kind, Kind::Collection | Kind::System(_))
    }
    pub fn system(&self) -> Option<&Platform> {
        match &self.kind {
            Kind::System(s) => Some(s),
            Kind::Game(g) => Some(&g.system),
            _ => None,
        }
    }
    pub fn system_id(&self) -> &str {
        self.system().map_or("", |s| &s.id)
    }
    pub fn platform(&self) -> &str {
        match &self.kind {
            Kind::Setting(_) => "Settings",
            Kind::App(_) => "App",
            _ => self.system().map_or("", |s| &s.title),
        }
    }
    pub fn label(&self) -> &str {
        self.system().map_or("", |s| &s.label)
    }
    pub fn data(&self) -> Option<&Game> {
        match &self.kind {
            Kind::Game(g) => Some(g),
            _ => None,
        }
    }
    pub fn game_mut(&mut self) -> Option<&mut Game> {
        match &mut self.kind {
            Kind::Game(g) => Some(g),
            _ => None,
        }
    }
    pub fn rom(&self) -> Option<&Path> {
        self.data().map(|g| g.rom.as_path())
    }
    pub fn app_shortcut(&self) -> bool {
        self.rom()
            .is_some_and(|p| files::extension(p).eq_ignore_ascii_case("app"))
    }
    pub fn use_screenshot(&mut self) {
        // ES-DE stores app icons under screenshots. They can fill a missing
        // tile, but never stand in for full-screen artwork.
        let art = if self.app_shortcut() {
            &mut self.art.cover
        } else {
            &mut self.art.hero
        };
        if !art.exists() {
            art.path = self.art.screenshots.first().cloned();
        }
    }
    pub fn relative(&self) -> &str {
        self.key.split_once('/').map_or("", |(_, s)| s)
    }
    pub fn app(&self) -> Option<&Component> {
        match &self.kind {
            Kind::App(a) => Some(a),
            _ => None,
        }
    }
    pub fn field(&self, name: &str) -> &str {
        self.data()
            .and_then(|g| {
                g.fields
                    .get(name)
                    .filter(|s| !s.trim().is_empty())
                    .or_else(|| g.scraped.get(name))
            })
            .map_or("", String::as_str)
    }
    pub fn merge(&mut self, metadata: Fields) {
        let Some(game) = self.game_mut() else { return };
        for (key, v) in metadata {
            if SCRAPED_FIELDS.contains(&key.as_str())
                && !v.trim().is_empty()
                && game.fields.get(&key).is_none_or(|s| s.trim().is_empty())
            {
                game.scraped.insert(key, v.trim().into());
            }
        }
    }
    pub fn year(&self) -> &str {
        self.field("releasedate")
            .get(..4)
            .filter(|s| *s != "0000")
            .unwrap_or("")
    }
    pub fn sort_name(&self) -> &str {
        let s = self.field("sortname");
        if s.is_empty() { &self.title } else { s }
    }
    pub fn count_label(&self) -> String {
        if self.key == crate::library::shelf::SETTINGS {
            return format!("{} sections", self.count);
        }
        format!(
            "{} title{}",
            self.count,
            if self.count == 1 { "" } else { "s" }
        )
    }
    pub fn favorite_key(&self) -> String {
        if self.rom().is_some() {
            format!("star/rom:{}", self.key)
        } else {
            format!("star/{}", self.key)
        }
    }
    pub fn restore(&mut self, prefs: &Prefs) {
        let mut key = String::with_capacity(self.key.len() + 16);
        let mut favorite = self.field("favorite") == "true";
        if let Some(app) = self.app() {
            key.push_str("star/");
            key.push_str(&app.package);
            key.push('/');
            key.push_str(&app.class);
            favorite = prefs.flag(&key, favorite);
            key.clear();
        } else if !valid_component(&self.key) {
            key.push_str("star/");
            key.push_str(&self.key);
            favorite = prefs.flag(&key, favorite);
            key.clear();
        }
        if self.rom().is_some() {
            key.push_str("star/rom:");
        } else {
            key.push_str("star/");
        }
        key.push_str(&self.key);
        self.favorite = prefs.flag(&key, favorite);
        key.clear();
        key.push_str("hideLogo/");
        key.push_str(&self.key);
        self.hide_logo = prefs.flag(&key, false);
        self.refresh_stats_with(prefs, &mut key);
    }
    fn refresh_stats_with(&mut self, prefs: &Prefs, key: &mut String) {
        key.clear();
        key.push_str("playtime/");
        key.push_str(&self.key);
        self.playtime = prefs.number(key).max(0);
        key.clear();
        key.push_str("plays/");
        key.push_str(&self.key);
        self.plays = prefs.number(key).clamp(0, i64::from(i32::MAX));
        key.clear();
        key.push_str("play/");
        key.push_str(&self.key);
        self.last_played = prefs.number(key).max(0);
    }
    pub fn refresh_stats(&mut self, prefs: &Prefs) {
        let mut key = String::with_capacity(self.key.len() + 10);
        self.refresh_stats_with(prefs, &mut key);
    }
    pub fn set_favorite(&mut self, prefs: &mut Prefs, enabled: bool) {
        self.favorite = enabled;
        prefs.set(self.favorite_key(), enabled);
    }
    pub fn toggle_logo(&mut self, prefs: &mut Prefs) {
        self.hide_logo = !self.hide_logo;
        prefs.set(format!("hideLogo/{}", self.key), self.hide_logo);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn app_and_rom_preferences_stay_disjoint() {
        let component = Component::parse("org.app/Foo.rom").unwrap();
        let mut app = Entry::application(component, "App".into());
        let mut rom = Entry::game(
            Platform::new("org.app", "Player", "org.app", "rom").into(),
            "Foo.rom".into(),
            "Foo.rom",
            Fields::new(),
        );
        let mut p = Prefs::default();
        p.set("star/org.app/Foo.rom", true);
        app.restore(&p);
        rom.restore(&p);
        assert!(app.favorite && !rom.favorite);
        app.set_favorite(&mut p, false);
        rom.set_favorite(&mut p, true);
        assert!(p.flag("star/rom:org.app/Foo.rom", false));
        assert!(!p.flag("star/app:org.app/Foo.rom", true));
        assert_eq!(
            Component::parse("com.test/.Launch").unwrap().class,
            "com.test.Launch"
        );
    }
    #[test]
    fn curated_fields_survive_refresh() {
        let mut rom = Entry::game(
            Platform::new("gb", "Game Boy", "gb", "gb").into(),
            "n.gb".into(),
            "a/n.gb",
            [
                ("genre".into(), "Action".into()),
                ("name".into(), "My : Title".into()),
            ]
            .into(),
        );
        rom.merge(
            [
                ("name".into(), "Wrong".into()),
                ("genre".into(), "FPS".into()),
                ("developer".into(), "Studio".into()),
            ]
            .into(),
        );
        assert_eq!(rom.title, "My: Title");
        assert_eq!(rom.field("genre"), "Action");
        assert_eq!(rom.field("developer"), "Studio");
        assert_eq!(rom.key, "gb/a/n.gb");
    }

    #[test]
    fn valid_component_enforces_android_package_and_class_grammar() {
        for ok in [
            "com.example/.MainActivity",
            "org.app/com.example.Main$Inner_1",
            "a.b_2/._Entry",
            "town.aly.kirakira/.Home",
        ] {
            assert!(valid_component(ok), "expected valid: {ok}");
        }
        for bad in [
            "",
            "single/.Main",
            "com.example/",
            "com.example/.",
            "1com.example/.Main",
            "com.1example/.Main",
            "com..example/.Main",
            "com.example/1Main",
            "com.example/Main..Sub",
            "com.example/a/b",
            "com.example/Main-Activity",
            "gba/Game.gba",
        ] {
            assert!(!valid_component(bad), "expected invalid: {bad}");
        }
    }
}
