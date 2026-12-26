use super::now;
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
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
