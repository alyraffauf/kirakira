//! Launch history and running games. All persisted times are milliseconds.
mod close;
pub mod history;
pub mod now;
mod session;
pub mod tracking;

pub fn playtime(ms: i64) -> String {
    let total = ms.max(0) / 60000;
    let (h, m) = (total / 60, total % 60);
    match (h, m) {
        (0, 0) => "<1m".into(),
        (0, _) => format!("{m}m"),
        (_, 0) => format!("{h}h"),
        _ => format!("{h}h {m}m"),
    }
}
pub fn stats(ms: i64, count: i64) -> String {
    let mut text = vec![];
    if ms > 0 {
        text.push(format!("Played {}", playtime(ms)));
    }
    if count > 0 {
        text.push(format!(
            "{count} session{}",
            if count == 1 { "" } else { "s" }
        ));
    }
    text.join(" · ")
}

pub fn both(pkg: &str) -> bool {
    matches!(
        pkg,
        "com.seedlessds.app"
            | "com.pokedaisy.app"
            | "io.github.rfandango.azahar"
            | "org.azahar_emu.azahar"
            | "org.citra.citra_emu"
            | "org.citra.citra_emu.mmj"
            | "io.github.lime3ds.android"
            | "io.github.mandarine3ds.mandarine"
            | "info.cemu.cemu"
            | "me.magnum.melonds"
            | "me.magnum.melondualds"
            | "com.dsemu.drastic"
            | "psplay.grill.com"
            | "rip.moth.cocoonshell"
            | "com.retroidpocket.dualscreen.assistant"
    )
}
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DualMode {
    Auto,
    Companion,
    Both,
}
impl DualMode {
    pub const ALL: [Self; 3] = [Self::Auto, Self::Companion, Self::Both];
    pub fn key(self) -> &'static str {
        match self {
            Self::Auto => "AUTO",
            Self::Companion => "COMPANION",
            Self::Both => "BOTH",
        }
    }
    pub fn label(self) -> &'static str {
        match self {
            Self::Auto => "Auto",
            Self::Companion => "Companion",
            Self::Both => "Both screens",
        }
    }
}
pub fn mode(prefs: &crate::library::prefs::Prefs, item: &crate::library::entry::Entry) -> DualMode {
    let current = prefs.string(&format!("dualMode/{}", item.key));
    if let Some(i) = DualMode::ALL.into_iter().find(|m| m.key() == current) {
        return i;
    }
    let legacy = item
        .app()
        .is_some_and(|c| prefs.flag(&format!("dual/{}", c.legacy()), false));
    if prefs.flag(&format!("dual/{}", item.key), legacy) {
        DualMode::Both
    } else {
        DualMode::Auto
    }
}
pub fn uses_both(prefs: &crate::library::prefs::Prefs, e: &crate::library::entry::Entry) -> bool {
    match mode(prefs, e) {
        DualMode::Both => true,
        DualMode::Companion => false,
        DualMode::Auto => {
            e.system().is_some_and(|s| s.dual) || e.app().is_some_and(|c| both(&c.package))
        }
    }
}
#[derive(Debug, PartialEq, Eq)]
pub enum Destination {
    Library,
    Lower,
    AlreadyRunning,
}
pub fn shortcut(running: &str, target: &str, dual: bool) -> Destination {
    if dual || target.is_empty() || both(target) {
        Destination::Library
    } else if running == target {
        Destination::AlreadyRunning
    } else {
        Destination::Lower
    }
}
pub fn elapsed(ms: i64) -> String {
    let seconds = ms.max(0) / 1000;
    let (h, m, s) = (seconds / 3600, seconds / 60 % 60, seconds % 60);
    if h > 0 {
        format!("{h}:{m:02}:{s:02}")
    } else {
        format!("{m}:{s:02}")
    }
}
