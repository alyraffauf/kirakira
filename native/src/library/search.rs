use crate::library::entry::Entry;
use std::cmp::Reverse;
use std::collections::{HashMap, HashSet};
use unicode_normalization::UnicodeNormalization;

pub fn fold(text: &str) -> String {
    if text.is_ascii() {
        return text.to_ascii_lowercase();
    }
    text.nfd()
        .filter(|c| !('\u{0300}'..='\u{036f}').contains(c))
        .collect::<String>()
        .to_lowercase()
}
pub fn multiplayer(players: &str) -> bool {
    let mut n = 0;
    for c in players.bytes() {
        if c.is_ascii_digit() {
            n = n * 10 + c - b'0';
            if n >= 2 {
                return true;
            }
        } else {
            n = 0;
        }
    }
    false
}
pub fn genres(raw: &str) -> impl Iterator<Item = &str> {
    let mut seen = HashSet::new();
    raw.split([',', ';', '/'])
        .map(str::trim)
        .filter(move |s| !s.is_empty() && seen.insert(s.to_lowercase()))
}

#[derive(Debug, Clone, Default, Eq, PartialEq, serde::Serialize, serde::Deserialize)]
pub struct Filter {
    pub query: String,
    pub system: Option<String>,
    pub genre: Option<String>,
    pub favorites: bool,
    pub unplayed: bool,
    pub multiplayer: bool,
    pub achievements: bool,
}
impl Filter {
    pub fn chips(&self) -> usize {
        [
            self.system.is_some(),
            self.genre.is_some(),
            self.favorites,
            self.unplayed,
            self.multiplayer,
            self.achievements,
        ]
        .into_iter()
        .filter(|x| *x)
        .count()
    }
    pub fn active(&self) -> bool {
        self.chips() > 0 || !self.query.trim().is_empty()
    }
    pub fn summary(&self, system: impl Fn(&str) -> String) -> String {
        let mut parts = Vec::new();
        if !self.query.trim().is_empty() {
            parts.push(format!("“{}”", self.query.trim()));
        }
        if let Some(id) = &self.system {
            parts.push(system(id));
        }
        if let Some(genre) = &self.genre {
            parts.push(genre.clone());
        }
        for (set, name) in [
            (self.favorites, "Favorites"),
            (self.unplayed, "Unplayed"),
            (self.multiplayer, "Multiplayer"),
            (self.achievements, "Achievements"),
        ] {
            if set {
                parts.push(name.into());
            }
        }
        if parts.is_empty() {
            "Search".into()
        } else {
            parts.join("  ·  ")
        }
    }
}
#[derive(Debug)]
struct Token {
    key: String,
    title: String,
    genres: Vec<String>,
    multiplayer: bool,
}
#[derive(Debug, Default)]
pub struct Index {
    tokens: Vec<Token>,
    pub genres: Vec<String>,
}
impl Index {
    pub fn new<'a>(entries: impl Iterator<Item = &'a Entry>) -> Self {
        let mut counts = HashMap::new();
        let tokens = entries
            .map(|e| {
                let genres = genres(e.field("genre"))
                    .map(|name| {
                        let key = fold(name);
                        counts.entry(key.clone()).or_insert((name, 0)).1 += 1;
                        key
                    })
                    .collect();
                Token {
                    key: e.key.clone(),
                    title: fold(&e.title),
                    genres,
                    multiplayer: multiplayer(e.field("players")),
                }
            })
            .collect();
        let mut genres: Vec<_> = counts.into_values().collect();
        genres.sort_by_cached_key(|(g, n)| (Reverse(*n), g.to_lowercase()));
        Self {
            tokens,
            genres: genres
                .into_iter()
                .take(32)
                .map(|(g, _)| g.to_owned())
                .collect(),
        }
    }
    pub fn find(
        &self,
        index: &HashMap<String, Entry>,
        f: &Filter,
        achievements: &HashSet<String>,
    ) -> Vec<String> {
        let term = fold(f.query.trim());
        let genre = f.genre.as_deref().map(fold);
        let game_only =
            f.system.is_some() || genre.is_some() || f.unplayed || f.multiplayer || f.achievements;
        self.tokens
            .iter()
            .filter_map(|t| {
                if !t.title.contains(&term)
                    || (f.multiplayer && !t.multiplayer)
                    || genre.as_ref().is_some_and(|g| !t.genres.contains(g))
                {
                    return None;
                }
                let e = index.get(&t.key)?;
                if (game_only && e.rom().is_none())
                    || (f.favorites && !e.favorite)
                    || f.system.as_ref().is_some_and(|id| id != e.system_id())
                    || f.unplayed && (e.last_played != 0 || e.plays != 0 || e.playtime != 0)
                    || f.achievements && !achievements.contains(&t.key)
                {
                    return None;
                }
                Some(t.key.clone())
            })
            .collect()
    }
}

pub fn bucket(name: &str) -> u8 {
    fold(name)
        .bytes()
        .find(|c| c.is_ascii_alphanumeric())
        .map_or(0, |c| if c.is_ascii_digit() { 0 } else { 1 + c - b'a' })
}
pub fn letter(b: u8) -> char {
    if b == 0 { '#' } else { (b'A' + b - 1) as char }
}
#[derive(Debug, Clone, Copy, Default)]
pub struct Jump {
    pub bucket: u8,
    pub index: usize,
    pub count: usize,
}
#[derive(Default, Debug)]
pub struct JumpList {
    pub buckets: Vec<Jump>,
}
impl JumpList {
    pub fn new<'a>(entries: impl Iterator<Item = &'a Entry>) -> Self {
        let mut slots = [Jump::default(); 27];
        for (i, e) in entries.enumerate() {
            let b = bucket(e.sort_name());
            let item = &mut slots[b as usize];
            if item.count == 0 {
                item.bucket = b;
                item.index = i;
            }
            item.count += 1;
        }
        Self {
            buckets: slots.into_iter().filter(|b| b.count > 0).collect(),
        }
    }
    pub fn direct(&self, target: u8) -> Option<Jump> {
        self.buckets
            .iter()
            .find(|b| b.bucket >= target)
            .or_else(|| self.buckets.last())
            .copied()
    }
    pub fn step(&self, current: u8, delta: i32) -> Option<Jump> {
        let n = self.buckets.len();
        if n == 0 {
            return None;
        }
        let i = match self.buckets.binary_search_by_key(&current, |b| b.bucket) {
            Ok(i) => (i as i64 + delta as i64).rem_euclid(n as i64) as usize,
            Err(i) if delta < 0 => (i + n - 1) % n,
            Err(i) if delta > 0 => i % n,
            _ => 0,
        };
        Some(self.buckets[i])
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn diacritics_genre_separators_and_counts() {
        assert_eq!(fold("ÇA brûle"), "ca brule");
        assert_eq!(bucket("…!Été"), 5);
        assert_eq!(bucket("☆ 3D"), 0);
        assert!(!multiplayer("1-1"));
        assert!(multiplayer("1–4 (local)"));
        assert!(multiplayer("10"));
        assert_eq!(
            genres("Arcade, Sports/ARCADE; /RPG").collect::<Vec<_>>(),
            ["Arcade", "Sports", "RPG"]
        );
        let games = ["123", "Écho", "Echoes", "Zeal"].map(|s| Entry::collection(s, s));
        let jump = JumpList::new(games.iter());
        assert_eq!(jump.direct(2).unwrap().count, 2);
        assert_eq!(jump.step(0, -1).unwrap().index, 3);
        assert_eq!(jump.step(26, 1).unwrap().index, 0);
    }
}
