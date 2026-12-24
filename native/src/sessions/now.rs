//! Recent tasks are keyed by game, with one game per player process. Every
//! destructive operation checks the generation that the user actually saw.
use crate::{library::entry::Component, library::prefs::Prefs, players::intent::Intent};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

pub const MAX: usize = 6;
pub const MAX_APPS: usize = 12;
pub const SELF: &str = "town.aly.kirakira";
pub const AUTO_CLOSE: &str = "nowPlaying.autoClosePrevious";
pub const CLOSE_APPS: &str = "nowPlaying.closeCompanionOnQuit";
const SESSIONS: &str = "nowPlaying.sessions";
const BOOT: &str = "nowPlaying.bootCount";

pub fn package(name: &str) -> bool {
    name.len() <= 255
        && name.contains('.')
        && name.split('.').all(|s| {
            let mut bytes = s.bytes();
            bytes.next().is_some_and(|b| b.is_ascii_alphabetic())
                && bytes.all(|b| b.is_ascii_alphanumeric() || b == b'_')
        })
}
fn candidate(name: &str) -> bool {
    package(name) && name != SELF
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct Session {
    pub key: String,
    pub title: String,
    pub system: String,
    pub pkg: String,
    pub component: String,
    pub player: String,
    pub started: i64,
    pub suspended: i64,
    pub companion: bool,
    pub rom: bool,
    #[serde(rename = "gen")]
    pub generation: i64,
    pub external: bool,
    pub task_id: i32,
    pub display_id: i32,
    pub task_last_active: i64,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub companion_pkgs: Vec<String>,
}
impl Default for Session {
    fn default() -> Self {
        Self {
            key: String::new(),
            title: String::new(),
            system: String::new(),
            pkg: String::new(),
            component: String::new(),
            player: String::new(),
            started: 0,
            suspended: 0,
            companion: false,
            rom: true,
            generation: 1,
            external: false,
            task_id: -1,
            display_id: -1,
            task_last_active: 0,
            companion_pkgs: vec![],
        }
    }
}
impl Session {
    fn checked(mut self) -> Option<Self> {
        for s in [
            &mut self.key,
            &mut self.title,
            &mut self.system,
            &mut self.pkg,
            &mut self.component,
            &mut self.player,
        ] {
            *s = s.trim().into();
        }
        if self.key.is_empty() || self.title.is_empty() || !candidate(&self.pkg) {
            return None;
        }
        let mut seen = HashSet::new();
        self.companion_pkgs = self
            .companion_pkgs
            .into_iter()
            .map(|v| v.trim().to_owned())
            .filter(|v| candidate(v) && v != &self.pkg && seen.insert(v.clone()))
            .take(MAX_APPS)
            .collect();
        self.started = self.started.max(0);
        self.suspended = self.suspended.max(0);
        self.generation = self.generation.max(1);
        self.task_last_active = self.task_last_active.max(0);
        Some(self)
    }
    pub fn subtitle(&self, now: i64) -> String {
        let mut parts = Vec::new();
        if !self.system.is_empty() {
            parts.push(self.system.clone());
        }
        if !self.player.is_empty() && self.title != self.player {
            parts.push(self.player.clone());
        }
        match self.companion_pkgs.len() {
            0 => (),
            1 => parts.push("+1 app".into()),
            n => parts.push(format!("+{n} apps")),
        }
        if self.suspended > 0 && now > 0 {
            parts.push(age(self.suspended, now));
        }
        parts.join("  ·  ")
    }
    pub fn resume(&self, main: Option<Component>) -> Option<Intent> {
        if !candidate(&self.pkg) {
            return None;
        }
        main.or_else(|| Component::parse(&self.component))
            .filter(|c| c.package == self.pkg)
            .map(Intent::main)
    }
    pub fn packages(&self) -> impl Iterator<Item = &String> {
        std::iter::once(&self.pkg).chain(self.companion_pkgs.iter())
    }
    pub fn targets(&self, companions: bool, others: &[Self], protected: &[&str]) -> Vec<String> {
        let mut skip: HashSet<_> = protected.iter().copied().collect();
        skip.extend(
            others
                .iter()
                .filter(|o| o.key != self.key)
                .flat_map(Session::packages)
                .map(String::as_str),
        );
        self.packages()
            .take(if companions { MAX_APPS + 1 } else { 1 })
            .filter(|v| candidate(v) && skip.insert(v))
            .cloned()
            .collect()
    }
}
pub fn age(then: i64, now: i64) -> String {
    if then <= 0 || now <= 0 {
        return String::new();
    }
    match (now - then) / 60000 {
        ..1 => "Just now".into(),
        m @ 1..60 => format!("{m}m ago"),
        m @ 60..1440 => format!("{}h ago", m / 60),
        m => format!("{}d ago", m / 1440),
    }
}
#[derive(Clone, Debug, Default)]
pub struct Playing {
    boot: i32,
    list: Vec<Session>,
    dismissed: HashMap<String, i64>,
    counter: i64,
}
/// The launcher only needs the active keys and status text during drawing.
#[derive(Debug, Default)]
pub struct Status {
    pub suspended: HashSet<String>,
    pub title: String,
}
impl Playing {
    pub fn publish(&self, p: &mut Prefs) -> Status {
        self.save(p);
        Status {
            suspended: self.keys().cloned().collect(),
            title: self.pill(),
        }
    }
    pub fn load(p: &mut Prefs, boot: i32) -> Self {
        let mut state = Self {
            boot,
            ..Default::default()
        };
        if p.has(BOOT).then(|| p.number(BOOT)) != Some(i64::from(boot)) {
            p.remove(SESSIONS);
            p.set(BOOT, boot);
            return state;
        }
        let Some(raw) = p.load::<Vec<serde_json::Value>>(SESSIONS) else {
            p.remove(SESSIONS);
            return state;
        };
        for mut row in raw {
            if let Some(values) = row.get_mut("companionPkgs").and_then(|v| v.as_array_mut()) {
                values.retain(|v| v.is_string());
            }
            let Some(s) = serde_json::from_value::<Session>(row)
                .ok()
                .and_then(Session::checked)
            else {
                continue;
            };
            if state.list.iter().all(|r| r.key != s.key && r.pkg != s.pkg) {
                state.counter = state.counter.max(s.generation);
                state.list.push(s);
                if state.list.len() == MAX {
                    break;
                }
            }
        }
        state
    }
    pub fn save(&self, p: &mut Prefs) {
        p.set(BOOT, self.boot);
        p.store(SESSIONS, &self.list);
    }
    fn keys(&self) -> impl Iterator<Item = &String> {
        self.list.iter().map(|r| &r.key)
    }
    pub fn snapshot(&self) -> Vec<Session> {
        self.list.clone()
    }
    pub fn is_empty(&self) -> bool {
        self.list.is_empty()
    }
    /// Keep the selected game in focus even when task reports reorder the list.
    pub fn refresh_selection(&self, shown: &mut Vec<Session>, index: usize) -> Option<usize> {
        if *shown == self.list {
            return None;
        }
        let next = shown
            .get(index)
            .and_then(|s| self.list.iter().position(|t| t.key == s.key))
            .unwrap_or_else(|| index.min(self.list.len().saturating_sub(1)));
        shown.clone_from(&self.list);
        Some(next)
    }
    #[cfg(test)]
    pub fn list(&self) -> &[Session] {
        &self.list
    }
    pub fn find(&self, key: &str) -> Option<&Session> {
        self.list.iter().find(|s| s.key == key)
    }
    fn pill(&self) -> String {
        match self.list.as_slice() {
            [] => String::new(),
            [s] => s.title.clone(),
            [s, rest @ ..] => format!("{} (+{})", s.title, rest.len()),
        }
    }
    pub fn generation_matches(&self, s: &Session) -> bool {
        self.find(&s.key)
            .is_some_and(|r| r.generation == s.generation)
    }
    fn next(&mut self) -> i64 {
        self.counter = self.counter.checked_add(1).unwrap_or(1);
        self.counter
    }
    pub fn launch(&mut self, s: Session, fresh: bool) -> bool {
        let Some(mut s) = s.checked() else {
            return false;
        };
        if !fresh && let Some(old) = self.find(&s.key).filter(|old| old.pkg == s.pkg) {
            if old.started > 0 {
                s.started = old.started;
            }
            s.companion_pkgs = old.companion_pkgs.clone();
        } else {
            s.companion_pkgs.clear();
        }
        self.list.retain(|r| r.pkg != s.pkg && r.key != s.key);
        s.generation = self.next();
        self.list.insert(0, s);
        self.list.truncate(MAX);
        true
    }
    pub fn suspend(&mut self, key: &str, now: i64) {
        if let Some(i) = self.list.iter().position(|s| s.key == key) {
            let mut s = self.list.remove(i);
            s.suspended = now.max(0);
            self.list.insert(0, s);
        }
    }
    pub fn record_app(&mut self, key: &str, pkg: &str) -> bool {
        if !candidate(pkg) {
            return false;
        }
        let Some(i) = self.list.iter().position(|s| {
            s.key == key && s.pkg != pkg && !s.companion_pkgs.iter().any(|p| p == pkg)
        }) else {
            return false;
        };
        self.list[i].generation = self.next();
        let list = &mut self.list[i].companion_pkgs;
        if list.len() >= MAX_APPS {
            list.remove(0);
        }
        list.push(pkg.into());
        true
    }
    pub fn remove(&mut self, s: &Session) -> bool {
        if !self.generation_matches(s) {
            return false;
        }
        self.list.retain(|r| r.key != s.key);
        true
    }
    pub fn dismiss(&mut self, s: &Session, elapsed: i64) -> bool {
        if !self.remove(s) {
            return false;
        }
        let t = self.dismissed.entry(s.pkg.clone()).or_default();
        *t = (*t).max(elapsed);
        if self.dismissed.len() > 32
            && let Some((k, _)) = self.dismissed.iter().min_by_key(|(_, v)| *v)
        {
            self.dismissed.remove(&k.clone());
        }
        true
    }
    pub fn adopt(&mut self, s: Session) -> bool {
        let Some(mut s) = s.checked() else {
            return false;
        };
        if self
            .dismissed
            .get(&s.pkg)
            .is_some_and(|t| s.task_last_active <= *t)
        {
            return false;
        }
        if let Some(i) = self.list.iter().position(|v| v.pkg == s.pkg) {
            let current = &self.list[i];
            if !current.external {
                return false;
            }
            if current.key == s.key {
                let (task, display) = (
                    if s.task_id > 0 {
                        s.task_id
                    } else {
                        current.task_id
                    },
                    if s.display_id >= 0 {
                        s.display_id
                    } else {
                        current.display_id
                    },
                );
                let changed = (task, display) != (current.task_id, current.display_id);
                let timestamp = current.task_last_active.max(s.task_last_active);
                if changed {
                    self.list[i].generation = self.next();
                    self.list[i].task_id = task;
                    self.list[i].display_id = display;
                }
                self.list[i].task_last_active = timestamp;
                return changed;
            }
            if s.task_last_active <= current.task_last_active {
                return false;
            }
        }
        if self.list.iter().any(|v| v.key == s.key && v.pkg != s.pkg) {
            return false;
        }
        self.list.retain(|v| v.pkg != s.pkg);
        if self.list.len() >= MAX {
            let Some(i) = self.list.iter().rposition(|v| v.external) else {
                return false;
            };
            self.list.remove(i);
        }
        self.dismissed.remove(&s.pkg);
        s.external = true;
        s.companion = false;
        s.companion_pkgs.clear();
        s.generation = self.next();
        self.list.insert(0, s);
        true
    }
    pub(crate) fn prune(&mut self, snapshot: &[Session], alive: &HashSet<String>) -> Vec<Session> {
        let mut removed = vec![];
        for s in snapshot.iter() {
            if !self.generation_matches(s) {
                continue;
            }
            if !alive.contains(&s.pkg) {
                self.remove(s);
                removed.push(s.clone());
            } else if s.companion_pkgs.iter().any(|p| !alive.contains(p)) {
                let generation = self.next();
                if let Some(cur) = self.list.iter_mut().find(|v| v.key == s.key) {
                    cur.companion_pkgs.retain(|p| alive.contains(p));
                    cur.generation = generation;
                }
            }
        }
        removed
    }
}
#[derive(Debug, Default)]
pub struct Closed {
    pub games: Vec<Session>,
    pub companions: Vec<String>,
    pub failed: usize,
}

fn owners<'a>(pkg: &'a str, all: &'a [Session]) -> HashSet<&'a str> {
    let mut owners = HashSet::from([pkg]);
    loop {
        let count = owners.len();
        for session in all {
            if session
                .companion_pkgs
                .iter()
                .any(|p| owners.contains(p.as_str()))
            {
                owners.insert(&session.pkg);
            }
        }
        if owners.len() == count {
            return owners;
        }
    }
}

/// Stop games before their companion apps. Unselected and failed games
/// protect every package they still use. Mutually dependent games have no
/// safe first stop, so try them in selection order until a stop fails.
pub fn close(
    snapshot: &[Session],
    all: &[Session],
    apps: bool,
    protected: &[&str],
    mut stop: impl FnMut(&str) -> bool,
) -> Closed {
    let mut result = Closed::default();
    let mut requested: Vec<_> = snapshot
        .iter()
        .filter(|s| {
            all.iter()
                .any(|v| v.key == s.key && v.generation == s.generation)
        })
        .map(|s| (s, owners(&s.pkg, all)))
        .collect();
    let mut eligible: HashSet<_> = requested
        .iter()
        .map(|(s, _)| s.pkg.as_str())
        .filter(|pkg| candidate(pkg) && !protected.contains(pkg))
        .collect();
    // Each owner's set is a subset of its dependents' sets. Close owners
    // first, keeping selection order within a mutually dependent group.
    requested.sort_by_key(|(_, owners)| owners.len());
    for (s, owners) in requested {
        if !owners.is_subset(&eligible) || !stop(&s.pkg) {
            eligible.remove(s.pkg.as_str());
            result.failed += 1;
            continue;
        }
        result.games.push(s.clone());
    }
    if apps {
        let remaining: Vec<_> = all
            .iter()
            .filter(|s| !eligible.contains(s.pkg.as_str()))
            .cloned()
            .collect();
        let mut seen: HashSet<_> = result.games.iter().map(|s| s.pkg.clone()).collect();
        for s in &result.games {
            for pkg in s.targets(true, &remaining, protected) {
                if seen.insert(pkg.clone()) && stop(&pkg) {
                    result.companions.push(pkg);
                }
            }
        }
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    fn sample(key: &str, pkg: &str) -> Session {
        Session {
            key: key.into(),
            title: key.into(),
            pkg: pkg.into(),
            component: format!("{pkg}/.Main"),
            started: 150,
            suspended: 300,
            ..Default::default()
        }
    }
    #[test]
    fn selection_survives_background_changes_and_removing_the_last_item() {
        let mut playing = Playing::default();
        playing.launch(sample("a", "app.game"), true);
        let mut shown = playing.snapshot();
        assert_eq!(playing.refresh_selection(&mut shown, 0), None);
        playing.launch(sample("b", "app.second"), true);
        assert_eq!(playing.refresh_selection(&mut shown, 0), Some(1));
        assert_eq!(shown[1].key, "a");
        playing.remove(&shown[1]);
        assert_eq!(playing.refresh_selection(&mut shown, 1), Some(0));
        playing.remove(&shown[0]);
        assert_eq!(playing.refresh_selection(&mut shown, 0), Some(0));
        assert!(shown.is_empty());
    }
    #[test]
    fn load_skips_bad_rows_and_resets_at_reboot() {
        let mut p = Prefs::default();
        p.set(BOOT, 22);
        p.set(SESSIONS,r#"[null,{"key":"one","title":"Game","pkg":"a.b","gen":-1,"companionPkgs":["a.b","c.d","c.d",12,"town.aly.kirakira","!"]},{"key":"two","title":"Also","pkg":"a.b"},{"key":"three","pkg":"a.d","title":"X"}]"#);
        let mut a = Playing::load(&mut p, 22);
        assert_eq!(a.pill(), "Game (+1)");
        assert_eq!(a.list()[0].companion_pkgs, ["c.d"]);
        let snapshot = a.list()[0].clone();
        a.launch(sample("one", "a.b"), false);
        assert_eq!(a.list()[0].companion_pkgs, ["c.d"]);
        assert!(!a.remove(&snapshot));
        a.launch(sample("one", "a.b"), true);
        assert!(a.list()[0].companion_pkgs.is_empty());
        a.save(&mut p);
        assert_eq!(Playing::load(&mut p, 22).list(), a.list());
        assert!(Playing::load(&mut p, 23).list().is_empty());
        assert!(!p.has(SESSIONS));
    }
    #[test]
    fn external_updates_respect_dismissal_and_never_replace_managed_games() {
        let mut a = Playing::default();
        let mut s = sample("title", "a.b");
        s.task_last_active = 1000;
        assert!(a.adopt(s.clone()));
        let old = a.list()[0].clone();
        s.task_last_active += 80;
        assert!(!a.adopt(s.clone()));
        s.task_id = 8;
        assert!(a.adopt(s.clone()));
        assert!(!a.remove(&old));
        let current = a.list()[0].clone();
        a.dismiss(&current, 1200);
        assert!(!a.adopt(s.clone()));
        s.task_last_active = 1201;
        assert!(a.adopt(s.clone()));
        for i in 0..MAX {
            a.launch(sample(&i.to_string(), &format!("app.game{i}")), true);
        }
        assert!(!a.adopt(s));
        assert_eq!(a.list().len(), MAX);
        assert!(!a.adopt(sample("external", "app.game3")));
    }
    #[test]
    fn delayed_process_probe_cannot_prune_a_new_launch() {
        let mut a = Playing::default();
        a.launch(sample("A", "a.b"), true);
        a.record_app("A", "book.reader");
        a.launch(sample("B", "x.y"), true);
        let snapshot = a.list().to_vec();
        a.launch(sample("B", "x.y"), true);
        assert!(
            a.prune(&snapshot, &HashSet::from(["a.b".into()]))
                .is_empty()
        );
        assert!(a.find("A").unwrap().companion_pkgs.is_empty());
        assert!(!a.remove(&snapshot[1]));
        assert!(!a.remove(&snapshot[0]));
        let snapshot = a.list().to_vec();
        assert_eq!(a.prune(&snapshot, &HashSet::new()).len(), 2);
    }
    #[test]
    fn close_preserves_shared_apps_when_a_game_fails_to_quit() {
        let mut a = Playing::default();
        a.launch(sample("A", "player.one"), true);
        a.launch(sample("B", "player.two"), true);
        for game in ["A", "B"] {
            a.record_app(game, "guide.shared");
        }
        a.record_app("A", "guide.private");
        a.record_app("A", "next.game");
        let mut stopped = vec![];
        let result = close(a.list(), a.list(), true, &["next.game"], |p| {
            stopped.push(p.to_owned());
            p != "player.two"
        });
        assert_eq!(result.games.len(), 1);
        assert_eq!(result.failed, 1);
        assert_eq!(stopped, ["player.two", "player.one", "guide.private"]);
        assert_eq!(result.companions, ["guide.private"]);
    }
    #[test]
    fn close_waits_for_the_owner_of_a_shared_primary_package() {
        let mut playing = Playing::default();
        playing.launch(sample("A", "player.one"), true);
        playing.record_app("A", "player.two");
        playing.launch(sample("B", "player.two"), true);
        let all = playing.snapshot();
        let mut stopped = vec![];
        let result = close(&all, &all, true, &[], |pkg| {
            stopped.push(pkg.to_owned());
            pkg != "player.one"
        });
        assert_eq!(stopped, ["player.one"]);
        assert_eq!(result.failed, 2);
        assert!(result.games.is_empty());

        stopped.clear();
        let result = close(&all, &all, true, &[], |pkg| {
            stopped.push(pkg.to_owned());
            true
        });
        assert_eq!(stopped, ["player.one", "player.two"]);
        assert_eq!(result.games.len(), 2);
        assert!(result.companions.is_empty());
    }
    #[test]
    fn close_all_can_retry_sessions_that_own_each_other() {
        let mut playing = Playing::default();
        playing.launch(sample("A", "player.one"), true);
        playing.record_app("A", "player.two");
        playing.launch(sample("B", "player.two"), true);
        playing.record_app("B", "player.one");
        let all = playing.snapshot();
        let result = close(&all, &all, true, &[], |_| false);
        assert_eq!(result.failed, 2);
        let result = close(&all, &all, true, &[], |_| true);
        assert_eq!(result.games.len(), 2);
        assert!(result.companions.is_empty());
    }
    #[test]
    fn resume_uses_only_main_activity_in_same_package() {
        let mut s = sample("A", "a.b");
        let i = s.resume(None).unwrap();
        assert!(i.data.is_empty() && i.extras.is_empty() && i.clips.is_empty());
        assert_eq!(i.flags, crate::players::intent::NEW_TASK);
        s.component = "other.app/.Main".into();
        assert!(s.resume(None).is_none());
        for v in [
            "android",
            "",
            SELF,
            "bad..component",
            " space.invalid",
            "package.-name",
            "123.abc",
            "a.b;",
        ] {
            assert!(!candidate(v));
        }
        assert!(package("com.A1_foo.ok"));
        assert_eq!(age(1, 86_400_001), "1d ago");
        assert_eq!(age(1, 60001), "1m ago");
    }
}
