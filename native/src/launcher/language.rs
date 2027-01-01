//! UI language selection and translations. Library titles and user text are
//! kept as supplied by their sources.
use crate::library::prefs::Prefs;
use std::sync::atomic::{AtomicU8, Ordering};

pub const KEY: &str = "uiLanguage";
pub const NAMES: [&str; 4] = ["Follow system", "English", "日本語", "简体中文"];
const VALUES: [&str; 4] = ["system", "en", "ja", "zh"];

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Language {
    #[default]
    English,
    Japanese,
    Chinese,
}

static SYSTEM: AtomicU8 = AtomicU8::new(0);

pub fn set_system(tag: &str) {
    let language = match tag
        .split(['-', '_', '.'])
        .next()
        .unwrap_or("")
        .to_ascii_lowercase()
        .as_str()
    {
        "ja" => 1,
        "zh" => 2,
        _ => 0,
    };
    SYSTEM.store(language, Ordering::Relaxed);
}

pub fn choice(prefs: &Prefs) -> usize {
    VALUES
        .iter()
        .position(|v| *v == prefs.string(KEY))
        .unwrap_or(0)
}
pub fn select(prefs: &mut Prefs, index: usize) {
    prefs.set(KEY, VALUES[index.min(VALUES.len() - 1)]);
}
pub fn effective(prefs: &Prefs) -> Language {
    match choice(prefs) {
        1 => Language::English,
        2 => Language::Japanese,
        3 => Language::Chinese,
        _ => match SYSTEM.load(Ordering::Relaxed) {
            1 => Language::Japanese,
            2 => Language::Chinese,
            _ => Language::English,
        },
    }
}

// Only exact UI phrases are translated. Unknown strings, including library
// titles and user-provided text, are returned unchanged.
pub fn translate(text: &str, language: Language) -> &str {
    if language == Language::English {
        return text;
    }
    let pair = include!("translations.rs");
    match language {
        Language::Japanese => pair.0,
        Language::Chinese => pair.1,
        Language::English => text,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn selection_and_fallback() {
        let mut prefs = Prefs::default();
        set_system("ja-JP");
        assert_eq!(effective(&prefs), Language::Japanese);
        select(&mut prefs, 3);
        assert_eq!(effective(&prefs), Language::Chinese);
        select(&mut prefs, 1);
        assert_eq!(effective(&prefs), Language::English);
        select(&mut prefs, 0);
        set_system("fr-FR");
        assert_eq!(effective(&prefs), Language::English);
        assert_eq!(translate("Appearance", Language::Japanese), "外観");
        assert_eq!(translate("Appearance", Language::Chinese), "外观");
        assert_eq!(translate("My game", Language::Japanese), "My game");
    }
}
