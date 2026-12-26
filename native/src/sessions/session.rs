pub const MAX_APPS: usize = 12;
pub const SELF: &str = "town.aly.kirakira";

use crate::{library::entry::Component, players::intent::Intent};
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
pub fn package(name: &str) -> bool {
    name.len() <= 255 && crate::library::entry::valid_package(name)
}
pub(super) fn candidate(name: &str) -> bool {
    package(name) && name != SELF
}

pub(super) fn age(then: i64, now: i64) -> String {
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
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum SessionOrigin {
    #[default]
    Managed,
    External {
        task_id: Option<i32>,
        display_id: Option<i32>,
        last_active_ms: i64,
    },
}
impl SessionOrigin {
    pub fn external(task: i32, display: i32, last_active_ms: i64) -> Self {
        Self::External {
            task_id: (task > 0).then_some(task),
            display_id: (display >= 0).then_some(display),
            last_active_ms: last_active_ms.max(0),
        }
    }
}
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(from = "SessionRecord", into = "SessionRecord")]
pub struct Session {
    pub key: String,
    pub title: String,
    pub system: String,
    pub pkg: String,
    pub component: String,
    pub player: String,
    pub started_ms: i64,
    pub suspended_ms: i64,
    // A resumed external game can also launch companion apps.
    pub companion: bool,
    pub rom: bool,
    pub generation: i64,
    pub companion_pkgs: Vec<String>,
    pub origin: SessionOrigin,
}
impl Default for Session {
    fn default() -> Self {
        SessionRecord::default().into()
    }
}
impl Session {
    pub fn task_id(&self) -> Option<i32> {
        match self.origin {
            SessionOrigin::External { task_id, .. } => task_id,
            _ => None,
        }
    }
    pub fn display_id(&self) -> Option<i32> {
        match self.origin {
            SessionOrigin::External { display_id, .. } => display_id,
            _ => None,
        }
    }
    pub fn last_active_ms(&self) -> i64 {
        match self.origin {
            SessionOrigin::External { last_active_ms, .. } => last_active_ms,
            _ => 0,
        }
    }

    pub(super) fn checked(mut self) -> Option<Self> {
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
        self.started_ms = self.started_ms.max(0);
        self.suspended_ms = self.suspended_ms.max(0);
        self.generation = self.generation.max(1);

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
        if self.suspended_ms > 0 && now > 0 {
            parts.push(age(self.suspended_ms, now));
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
impl From<SessionRecord> for Session {
    fn from(s: SessionRecord) -> Self {
        Self {
            key: s.key,
            title: s.title,
            system: s.system,
            pkg: s.pkg,
            component: s.component,
            player: s.player,
            started_ms: s.started,
            suspended_ms: s.suspended,
            companion: s.companion,
            rom: s.rom,
            generation: s.generation,
            companion_pkgs: s.companion_pkgs,
            origin: if s.external {
                SessionOrigin::external(s.task_id, s.display_id, s.task_last_active)
            } else {
                SessionOrigin::Managed
            },
        }
    }
}
impl From<Session> for SessionRecord {
    fn from(s: Session) -> Self {
        Self {
            external: matches!(s.origin, SessionOrigin::External { .. }),
            task_id: s.task_id().unwrap_or(-1),
            display_id: s.display_id().unwrap_or(-1),
            task_last_active: s.last_active_ms(),
            key: s.key,
            title: s.title,
            system: s.system,
            pkg: s.pkg,
            component: s.component,
            player: s.player,
            started: s.started_ms,
            suspended: s.suspended_ms,
            companion: s.companion,
            rom: s.rom,
            generation: s.generation,
            companion_pkgs: s.companion_pkgs,
        }
    }
}
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
struct SessionRecord {
    key: String,
    title: String,
    system: String,
    pkg: String,
    component: String,
    player: String,
    started: i64,
    suspended: i64,
    companion: bool,
    rom: bool,
    #[serde(rename = "gen")]
    generation: i64,
    external: bool,
    task_id: i32,
    display_id: i32,
    task_last_active: i64,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    companion_pkgs: Vec<String>,
}
impl Default for SessionRecord {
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

#[test]
fn legacy_external_session_round_trips_with_companion_apps() {
    let row = serde_json::json!({"key":"gba/game","title":"Game","pkg":"app.player","system":"GBA","component":"app.player/.Main","player":"Player","started":42,"suspended":43,"companion":true,"rom":true,"gen":8,"external":true,"taskId":-1,"displayId":0,"taskLastActive":44,"companionPkgs":["app.guide"]});
    let session: Session = serde_json::from_value(row.clone()).unwrap();
    assert_eq!(
        session.origin,
        SessionOrigin::External {
            task_id: None,
            display_id: Some(0),
            last_active_ms: 44
        }
    );
    assert_eq!(serde_json::to_value(session).unwrap(), row);
}
