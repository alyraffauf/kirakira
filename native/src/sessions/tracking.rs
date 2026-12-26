//! Match a foreground or recently active emulator to a title. A weak match
//! or an incomplete task report must never silently replace a tracked game.
use super::now::{self, Playing, Session};
use crate::{
    library::files,
    library::{browser::Browser, entry::Entry, search::fold},
    players,
};
use indexmap::IndexMap;
use serde::{Deserialize, Serialize};
use std::cmp::Reverse;
use std::collections::{HashMap, HashSet};
pub const LIMIT: usize = 100;
const AGE_MS: i64 = 600_000;
const MAX_BYTES: usize = 256 * 1024;
const USER_RANGE: u32 = 100000;

#[derive(Clone, Default, Debug, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Task {
    #[serde(default = "unknown")]
    pub id: i32,
    #[serde(default = "unknown")]
    pub display: i32,
    pub visible: bool,
    pub focused: bool,
    pub pkg: String,
    pub top: String,
    pub base: String,
    pub action: String,
    pub data: String,
    pub label: String,
    #[serde(rename = "lastActive")]
    pub last_active_ms: i64,
}
fn unknown() -> i32 {
    -1
}
#[derive(Debug, Serialize, Default)]
pub struct Snapshot {
    #[serde(rename = "elapsed")]
    pub elapsed_ms: i64,
    pub complete: bool,
    pub tasks: Vec<Task>,
}
impl Snapshot {
    pub fn parse(text: &str) -> Option<Self> {
        if text.len() > MAX_BYTES {
            return None;
        }
        #[derive(Deserialize)]
        struct Raw {
            #[serde(default)]
            elapsed: i64,
            #[serde(default)]
            complete: bool,
            tasks: Vec<serde_json::Value>,
        }
        let raw: Raw = serde_json::from_str(text).ok()?;
        let count = raw.tasks.len();
        if count > 128 {
            return None;
        }
        let tasks: Vec<Task> = raw
            .tasks
            .into_iter()
            .filter_map(|v| {
                let mut t: Task = serde_json::from_value(v).ok()?;
                t.pkg = t.pkg.trim().into();
                if !now::package(&t.pkg) {
                    return None;
                }
                for v in [&mut t.top, &mut t.base, &mut t.label, &mut t.action] {
                    *v = v.trim().chars().take(256).collect();
                }
                t.data = t.data.trim().chars().take(4096).collect();
                t.last_active_ms = t.last_active_ms.max(0);
                Some(t)
            })
            .collect();
        Some(Self {
            elapsed_ms: raw.elapsed.max(0),
            complete: raw.complete && count == tasks.len(),
            tasks,
        })
    }
    fn missing(&self, s: &Session, app: &str) -> bool {
        self.complete
            && s.external
            && s.task_id > 0
            && self.tasks.iter().any(|t| t.pkg == app)
            && !self
                .tasks
                .iter()
                .any(|t| t.id == s.task_id || t.pkg == s.pkg)
    }
}
impl Task {
    fn recent(&self, elapsed: i64) -> bool {
        self.visible
            || self.focused
            || self.last_active_ms > 0
                && (0..=AGE_MS).contains(&elapsed.saturating_sub(self.last_active_ms))
    }
    fn rank(&self) -> (bool, bool, i64) {
        (self.focused, self.visible, self.last_active_ms)
    }
}

pub fn running(ps: &str, user: u32, known: &HashSet<String>) -> Option<HashSet<String>> {
    let mut alive = HashSet::new();
    let mut parsed = false;
    for line in ps.lines() {
        let mut words = line.split_whitespace();
        let Some(uid) = words.next().and_then(|s| s.parse::<u32>().ok()) else {
            continue;
        };
        let Some(name) = words.next() else {
            continue;
        };
        parsed = true;
        if uid / USER_RANGE != user {
            continue;
        }
        let pkg = name.split(':').next().unwrap_or("");
        if known.contains(pkg) && now::package(pkg) {
            alive.insert(pkg.to_owned());
        }
    }
    parsed.then_some(alive)
}
fn norm(s: &str) -> String {
    fold(s)
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .collect()
}
fn path(s: &str) -> String {
    fold(s).replace('\\', "/")
}
#[derive(Debug, Clone)]
pub struct Candidate {
    pub key: String,
    pub title: String,
    pub system: String,
    pub file: String,
    pub rom: String,
}
impl Candidate {
    pub fn from_entry(e: &Entry) -> Option<Self> {
        let p = e.rom()?;
        Some(Self {
            key: e.key.clone(),
            title: e.title.clone(),
            system: e.label().to_owned(),
            file: files::name(p).into(),
            rom: p.to_string_lossy().into(),
        })
    }
    fn matches(&self, label: &str) -> bool {
        if label.len() < 2 {
            return false;
        }
        norm(&self.title) == label
            || norm(
                self.file
                    .rsplit_once('.')
                    .map_or(&self.file, |(stem, _)| stem),
            ) == label
    }
    fn score(&self, uri: &str) -> i32 {
        if uri.is_empty() {
            return 0;
        }
        let tail = uri.rsplit(':').next().unwrap_or_default();
        let suffix =
            |s: &str| !s.is_empty() && uri.strip_suffix(s).is_some_and(|p| p.ends_with(['/', ':']));
        let full = path(&self.rom);
        if !full.is_empty()
            && (uri.ends_with(&full)
                || tail.contains('/') && full.strip_suffix(tail).is_some_and(|p| p.ends_with('/')))
        {
            return 4;
        }
        if suffix(&path(&self.key)) {
            return 2;
        }
        let name = fold(&self.file);
        i32::from(suffix(&name) || uri == name)
    }
}
pub fn best<'a>(task: &Task, choices: &'a [Candidate]) -> Option<&'a Candidate> {
    let label = norm(&task.label);
    let value = task
        .data
        .trim()
        .split(['?', '#'])
        .next()
        .unwrap_or_default();
    let uri = path(&percent_encoding::percent_decode_str(value).decode_utf8_lossy());
    let mut best = 0;
    let mut tied = HashMap::new();
    for e in choices {
        let score = e.score(&uri);
        if score > best {
            best = score;
            tied.clear();
        }
        if score == best && (score > 0 || e.matches(&label)) {
            tied.insert(&e.key, e);
        }
    }
    if tied.len() == 1 {
        return tied.values().next().copied();
    }
    let mut matching = tied.into_values().filter(|e| e.matches(&label));
    let single = matching.next()?;
    matching.next().is_none().then_some(single)
}

/// Keep task evidence tied to the exact sessions that were current when the
/// query started. A replacement launch of the same game must survive it.
pub struct Probe {
    tracked: Vec<Session>,
    report: Option<Snapshot>,
    missing: Vec<Session>,
}
impl Probe {
    pub fn capture(
        tracked: Vec<Session>,
        launcher: &str,
        mut inspect: impl FnMut() -> Option<Snapshot>,
    ) -> Self {
        let report = inspect();
        let mut missing = Vec::new();
        if let Some(snapshot) = &report {
            missing.extend(
                tracked
                    .iter()
                    .filter(|s| snapshot.missing(s, launcher))
                    .cloned(),
            );
            // A launcher switch can briefly leave a gap in the task list.
            if !missing.is_empty() {
                let second = inspect();
                missing.retain(|s| second.as_ref().is_some_and(|v| v.missing(s, launcher)));
            }
        }
        Self {
            tracked,
            report,
            missing,
        }
    }
    pub fn packages(&self) -> HashSet<String> {
        let mut wanted: HashSet<_> = self
            .tracked
            .iter()
            .flat_map(Session::packages)
            .cloned()
            .collect();
        if let Some(snapshot) = &self.report {
            wanted.extend(
                snapshot
                    .tasks
                    .iter()
                    .filter(|task| task.recent(snapshot.elapsed_ms))
                    .map(|task| task.pkg.clone()),
            );
        }
        wanted
    }
    pub fn reconcile(
        self,
        playing: &mut Playing,
        browser: &Browser,
        alive: HashSet<String>,
    ) -> Option<Discovery> {
        for session in self.missing {
            playing.remove(&session);
        }
        playing.prune(&self.tracked, &alive);
        let mut report = self.report?;
        // A partial report may omit the newer task for this package. Only
        // a complete report can establish that an older one is all that's left.
        if !report.complete {
            report.tasks.retain(|task| {
                !self.tracked.iter().any(|session| {
                    session.pkg == task.pkg && session.task_last_active_ms > task.last_active_ms
                })
            });
        }
        if !report
            .tasks
            .iter()
            .any(|t| t.recent(report.elapsed_ms) && alive.contains(&t.pkg))
        {
            return None;
        }
        let library = Library::for_packages(browser, &alive);
        Some(Discovery {
            library,
            report,
            alive,
        })
    }
}

/// Matching task names and ROM paths is performed off the UI thread.
pub struct Discovery {
    library: Library,
    report: Snapshot,
    alive: HashSet<String>,
}
impl Discovery {
    pub fn resolve(self, time: i64) -> Vec<Session> {
        self.library.resolve(&self.report, &self.alive, time)
    }
}

#[derive(Default)]
struct Library {
    supported: HashSet<String>,
    entries: HashMap<String, Vec<Candidate>>,
    apps: HashMap<String, (String, String)>,
}
impl Library {
    fn for_packages(b: &Browser, alive: &HashSet<String>) -> Self {
        let mut out = Self::default();
        let catalog = b.catalog();
        for component in catalog.packages.values().flatten() {
            let pkg = component.split('/').next().unwrap_or_default().trim();
            if now::package(pkg) {
                out.supported.insert(pkg.into());
            }
        }
        let mut systems = HashMap::new();
        for (id, s) in &catalog.systems {
            let mut packages = players::packages(&catalog, s);
            out.supported.extend(packages.iter().cloned());
            packages.retain(|pkg| alive.contains(pkg));
            if !packages.is_empty() {
                systems.insert(id.as_str(), packages);
            }
        }
        for e in b.games() {
            if let Some(pkgs) = systems.get(e.system_id())
                && let Some(c) = Candidate::from_entry(e)
            {
                for pkg in pkgs {
                    out.entries.entry(pkg.clone()).or_default().push(c.clone());
                }
            }
        }
        for e in b.apps() {
            if let Some(app) = e.app() {
                out.apps
                    .entry(app.package.clone())
                    .or_insert((e.key.clone(), e.title.clone()));
            }
        }
        out
    }
    fn resolve(&self, snapshot: &Snapshot, alive: &HashSet<String>, time: i64) -> Vec<Session> {
        let mut eligible: Vec<_> = snapshot
            .tasks
            .iter()
            .filter(|t| {
                t.recent(snapshot.elapsed_ms)
                    && self.supported.contains(&t.pkg)
                    && alive.contains(&t.pkg)
                    && t.pkg != now::SELF
            })
            .collect();
        eligible.sort_by_key(|t| Reverse(t.rank()));
        let mut groups: IndexMap<&String, Vec<&Task>> = IndexMap::new();
        for t in eligible {
            groups.entry(&t.pkg).or_default().push(t);
        }
        groups
            .into_iter()
            .map(|(pkg, tasks)| self.session(pkg, &tasks, time))
            .collect()
    }

    fn session(&self, pkg: &str, tasks: &[&Task], time: i64) -> Session {
        let entries = self.entries.get(pkg).map_or(&[][..], Vec::as_slice);
        let exact = tasks.iter().find_map(|t| best(t, entries).map(|e| (*t, e)));
        let task = exact.map_or(tasks[0], |(t, _)| t);
        let app = self.apps.get(pkg);
        let player = app.map_or(pkg, |(_, s)| s.as_str()).to_owned();
        let (key, title, system) = if let Some((_, e)) = exact {
            (e.key.clone(), e.title.clone(), e.system.clone())
        } else {
            let component = task.top.split_once('/').map_or("activity", |(_, c)| c);
            let key = app.map_or_else(|| format!("app:{pkg}/{component}"), |(k, _)| k.clone());
            let system = shared_system(entries);
            (key, player.clone(), system)
        };
        Session {
            key,
            title,
            system,
            player,
            pkg: pkg.to_owned(),
            component: if task.top.is_empty() {
                task.base.clone()
            } else {
                task.top.clone()
            },
            started_ms: time,
            suspended_ms: time,
            external: true,
            rom: exact.is_some(),
            task_id: task.id,
            display_id: task.display,
            task_last_active_ms: task.last_active_ms,
            ..Default::default()
        }
    }
}

fn shared_system(entries: &[Candidate]) -> String {
    let mut labels = entries
        .iter()
        .map(|e| e.system.as_str())
        .filter(|s| !s.is_empty());
    let Some(first) = labels.next() else {
        return String::new();
    };
    if labels.all(|s| s == first) {
        first.to_owned()
    } else {
        String::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn task_removal_needs_two_complete_reports_and_the_same_session() {
        let h = crate::testing::home(false);
        let report =
            || Snapshot::parse(r#"{"complete":true,"tasks":[{"pkg":"town.aly.kirakira","id":3}]}"#);
        let mut playing = Playing::default();
        let game = Session {
            pkg: "game.app".into(),
            key: "A".into(),
            title: "A".into(),
            external: true,
            task_id: 8,
            ..Default::default()
        };
        assert!(playing.launch(game.clone(), true));
        let mut response = report();
        let probe = Probe::capture(playing.snapshot(), now::SELF, || response.take());
        assert_eq!(probe.packages(), HashSet::from(["game.app".into()]));
        let alive = probe.packages();
        probe.reconcile(&mut playing, &h.b, alive);
        assert!(playing.find("A").is_some());
        let old = Probe::capture(playing.snapshot(), now::SELF, report);
        assert!(playing.launch(game, true));
        old.reconcile(&mut playing, &h.b, HashSet::new());
        assert!(playing.find("A").is_some());
        let current = Probe::capture(playing.snapshot(), now::SELF, report);
        current.reconcile(&mut playing, &h.b, HashSet::from(["game.app".into()]));
        assert!(playing.is_empty());
    }
    #[test]
    fn partial_report_cannot_redirect_resume_to_an_older_task() {
        use crate::library::{prefs::Prefs, scan::Scan};

        let mut prefs = Prefs::default();
        let mut browser = Browser::new(&mut prefs);
        let mut scan = Scan::default();
        scan.catalog
            .packages
            .insert("PLAYER".into(), vec!["player.game/.Main".into()]);
        browser.install(scan, &mut prefs, false);
        let mut playing = Playing::default();
        let reports = [
            (true, 8, 0, 900, (8, 0)),
            (false, 7, 2, 800, (8, 0)),
            (false, 9, 1, 1000, (9, 1)),
            (true, 7, 2, 800, (7, 2)),
        ];
        for (complete, id, display, last, expected) in reports {
            let report = format!(
                r#"{{"complete":{complete},"elapsed":1100,"tasks":[{{"pkg":"player.game","id":{id},"display":{display},"lastActive":{last}}}]}}"#
            );
            let probe = Probe::capture(playing.snapshot(), now::SELF, || Snapshot::parse(&report));
            let alive = HashSet::from(["player.game".into()]);
            if let Some(discovery) = probe.reconcile(&mut playing, &browser, alive) {
                for session in discovery.resolve(1200) {
                    playing.adopt(session);
                }
            }
            let [session] = playing.list() else {
                panic!("expected one live session")
            };
            assert_eq!((session.task_id, session.display_id), expected);
        }
    }
    #[test]
    fn process_probe_targets_only_current_packages_and_recent_tasks() {
        let report = Snapshot::parse(
            r#"{"elapsed":710000,"tasks":[{"pkg":"old.game","lastActive":5},{"pkg":"new.game","lastActive":700000},{"pkg":"focus.game","focused":true}]}"#,
        );
        let mut calls = 0;
        let mut first = report;
        let probe = Probe::capture(vec![], now::SELF, || {
            calls += 1;
            first.take()
        });
        assert_eq!(calls, 1);
        assert_eq!(
            probe.packages(),
            HashSet::from(["new.game".into(), "focus.game".into()])
        );
    }
    #[test]
    fn malformed_or_partial_snapshots_never_prove_that_a_task_is_gone() {
        let s = Session {
            pkg: "game.app".into(),
            task_id: 12,
            external: true,
            ..Default::default()
        };
        let invalid =
            Snapshot::parse(r#"{"complete":true,"tasks":[{},{"pkg":"town.aly.kirakira"}]}"#)
                .unwrap();
        assert!(!invalid.missing(&s, now::SELF));
        let full =
            Snapshot::parse(r#"{"complete":true,"tasks":[{"pkg":"town.aly.kirakira","id":8}]}"#)
                .unwrap();
        assert!(full.missing(&s, now::SELF));
        assert!(Snapshot::parse(&" ".repeat(262145)).is_none());
        assert!(Snapshot::parse("{}").is_none());
    }
    #[test]
    fn prefer_exact_path_and_require_unique_titles_for_ambiguous_roms() {
        let sample = |id: &str, title: &str| Candidate {
            key: format!("{id}/rpg.gba"),
            title: title.into(),
            system: "Game Boy Advance".into(),
            file: "rpg.gba".into(),
            rom: format!("/storage/card/{id}/rpg.gba"),
        };
        let games = [sample("a", "Pokémon"), sample("b", "Zelda")];
        let mut task = Task {
            data: "file:///sdcard/rpg.gba".into(),
            ..Default::default()
        };
        assert!(best(&task, &games).is_none());
        task.label = "Pokemon".into();
        assert_eq!(best(&task, &games).unwrap().key, games[0].key);
        task.data = "content://tree/document/card%3Ab%2Frpg.gba?unrelated=a#frag".into();
        assert_eq!(best(&task, &games).unwrap().key, games[1].key);
        task.data = String::new();
        task.label = "Zelda".into();
        assert_eq!(best(&task, &games).unwrap().key, games[1].key);
        task.label = "Z".into();
        assert!(best(&task, &games).is_none());
    }
    #[test]
    fn process_report_is_scoped_to_the_profile_and_fails_closed() {
        let set = HashSet::from(["org.one".into(), "org.two".into()]);
        let ps = "UID ARGS\n10234 org.one:service\n101234 org.two\n11065 unrelated.app\n";
        assert_eq!(
            running(ps, 0, &set),
            Some(HashSet::from(["org.one".into()]))
        );
        assert_eq!(
            running(ps, 1, &set),
            Some(HashSet::from(["org.two".into()]))
        );
        assert_eq!(running("UID ARGS\n", 0, &set), None);
    }
    #[test]
    fn external_sessions_require_live_supported_recent_tasks() {
        let mut lib = Library::default();
        lib.supported.insert("game.app".into());
        let mut snapshot=Snapshot::parse(r#"{"elapsed":950000,"tasks":[{"pkg":"game.app","id":2,"lastActive":100},{"pkg":"other.app","visible":true}]}"#).unwrap();
        let alive = HashSet::from(["game.app".into(), "other.app".into()]);
        assert!(lib.resolve(&snapshot, &alive, 10).is_empty());
        snapshot.tasks[0].focused = true;
        assert!(lib.resolve(&snapshot, &HashSet::new(), 10).is_empty());
        let found = lib.resolve(&snapshot, &alive, 10);
        assert_eq!(found.len(), 1);
        assert_eq!(found[0].task_id, 2);
        assert!(!found[0].rom);
    }
}
