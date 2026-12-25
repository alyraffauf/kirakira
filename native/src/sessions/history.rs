//! A session is measured in awake uptime. Wall time is used for dates
//! and to reject stale state. The active record and incremental playtime
//! enter the same preferences edit.
use crate::{
    library::entry::Entry,
    library::{
        prefs::{HISTORY, Prefs},
        shelf::APP_PREFIX,
    },
};
use chrono::{DateTime, Datelike, TimeDelta};
use serde::{Deserialize, Serialize};
use std::{
    cmp::Reverse,
    collections::{BTreeSet, HashMap},
};

pub use crate::library::prefs::{HistoryRow as Row, MAX_HISTORY as MAX_ROWS};
pub const MIN: i64 = 5000;
pub const DAY: i64 = 86_400_000;
const CHECKPOINT: &str = "activity.flushed.v1";
const ACTIVE: &str = "activity.active.v1";

pub fn system(e: &Entry) -> String {
    if let Some(s) = e.system() {
        s.title.clone()
    } else if e.app().is_some() {
        "App".into()
    } else {
        String::new()
    }
}
pub fn fallback(key: &str) -> &str {
    let app = key.strip_prefix(APP_PREFIX);
    let raw = app.unwrap_or(key);
    let leaf = raw.rsplit('/').next().unwrap_or(raw);
    if leaf.trim().is_empty() {
        return raw;
    }
    if app.is_none()
        && let Some((stem, _)) = leaf.rsplit_once('.')
        && !stem.is_empty()
    {
        stem
    } else {
        leaf
    }
}
pub fn read(p: &Prefs) -> Vec<Row> {
    p.load::<Vec<serde_json::Value>>(HISTORY)
        .unwrap_or_default()
        .into_iter()
        .filter_map(Row::decode)
        .take(MAX_ROWS)
        .map(|mut row| {
            if row.title.trim().is_empty() {
                row.title = fallback(&row.key).into();
            }
            row
        })
        .collect()
}
fn increment(p: &mut Prefs, prefix: &str, key: &str, amount: i64) {
    let name = format!("{prefix}/{key}");
    let value = p.number(&name).max(0).saturating_add(amount.max(0));
    p.set(name, value);
}
pub fn complete(p: &mut Prefs, row: &Row, remaining: i64) -> bool {
    if row.key.trim().is_empty() || row.duration_ms < MIN {
        return false;
    }
    let mut history = read(p);
    if row.started_at > 0
        && history
            .iter()
            .any(|old| old.key == row.key && old.started_at == row.started_at)
    {
        return false;
    }
    history.truncate(MAX_ROWS - 1);
    history.insert(0, row.clone());
    increment(p, "plays", &row.key, 1);
    if remaining > 0 {
        increment(p, "playtime", &row.key, remaining);
    }
    p.store(HISTORY, &history);
    p.remove(CHECKPOINT);
    true
}
// Read checkpoints saved by earlier versions. New records carry flushed directly.
#[derive(Deserialize)]
struct Checkpoint {
    key: String,
    uptime: i64,
    wall: i64,
    flushed: i64,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Active {
    pub id: u64,
    pub title: String,
    pub system: String,
    pub key: String,
    pub uptime: i64,
    pub wall: i64,
    pub paused: bool,
    pub flushed: i64,
    pub boot: i32,
}
impl Active {
    pub fn elapsed(&self, now: i64, wall: i64) -> i64 {
        let awake = now.saturating_sub(self.uptime);
        if !(0..=DAY).contains(&awake) || self.wall > 0 && wall.saturating_sub(self.wall) > 7 * DAY
        {
            0
        } else {
            awake
        }
    }
}
#[derive(Default)]
pub struct Tracker {
    active: Option<Active>,
    next: u64,
}
impl Tracker {
    pub fn restore(p: &mut Prefs, boot: i32) -> Self {
        let mut tracker = Self::default();
        if let Some(mut a) = p.load::<Active>(ACTIVE)
            && a.boot == boot
            && a.uptime > 0
            && a.paused
            && !a.key.trim().is_empty()
        {
            if let Some(c) = p.load::<Checkpoint>(CHECKPOINT)
                && c.key == a.key
                && c.uptime == a.uptime
                && c.wall == a.wall
            {
                a.flushed = a.flushed.max(c.flushed);
            }
            a.flushed = a.flushed.clamp(0, DAY);
            p.remove(CHECKPOINT);
            p.store(ACTIVE, &a);
            tracker.next = a.id;
            tracker.active = Some(a);
        } else {
            p.remove(ACTIVE);
            p.remove(CHECKPOINT);
        }
        tracker
    }
    pub fn begin(&mut self, p: &mut Prefs, e: &Entry, now: i64, wall: i64, boot: i32) -> u64 {
        // Do not revive a previous paused game if the app is recreated
        // between this launch and its first onPause.
        self.cancel(p);
        self.next = self.next.wrapping_add(1).max(1);
        self.active = Some(Active {
            id: self.next,
            title: e.title.clone(),
            system: system(e),
            key: e.key.clone(),
            uptime: now,
            wall,
            paused: false,
            flushed: 0,
            boot,
        });
        self.next
    }
    pub fn companion(&self, id: u64) -> Option<(&String, i64)> {
        self.active
            .as_ref()
            .filter(|a| a.id == id)
            .map(|a| (&a.key, a.uptime))
    }
    pub fn return_home(&mut self, p: &mut Prefs, now: i64, wall: i64) -> Option<String> {
        let key = self.active.as_ref().filter(|s| s.paused)?.key.clone();
        self.finish(p, None, now, wall, true);
        Some(key)
    }
    pub fn active_id(&self) -> Option<u64> {
        self.active.as_ref().map(|a| a.id)
    }
    pub fn pause(&mut self, p: &mut Prefs) {
        if let Some(a) = &mut self.active {
            a.paused = true;
            p.store(ACTIVE, a);
        }
    }
    pub fn cancel(&mut self, p: &mut Prefs) {
        self.active = None;
        p.remove(ACTIVE);
        p.remove(CHECKPOINT);
    }
    pub fn flush(&mut self, p: &mut Prefs, id: u64, now: i64, wall: i64) -> i64 {
        let Some(a) = self.active.as_mut().filter(|a| a.id == id) else {
            return 0;
        };
        let elapsed = a.elapsed(now, wall);
        if elapsed < MIN || elapsed <= a.flushed {
            return 0;
        }
        let delta = elapsed - a.flushed;
        increment(p, "playtime", &a.key, delta);
        a.flushed = elapsed;
        p.store(ACTIVE, a);
        delta
    }
    pub fn finish(
        &mut self,
        p: &mut Prefs,
        id: Option<u64>,
        now: i64,
        wall: i64,
        paused: bool,
    ) -> Option<Row> {
        let a = self.active.as_ref()?;
        if id.is_some_and(|i| i != a.id) || paused && !a.paused {
            return None;
        }
        let a = self.active.take()?;
        p.remove(ACTIVE);
        let total = a.elapsed(now, wall).max(a.flushed);
        if total < MIN {
            return None;
        }
        let row = Row {
            key: a.key,
            title: a.title,
            system: a.system,
            started_at: a.wall.max(0),
            duration_ms: total,
        };
        complete(p, &row, total - a.flushed).then_some(row)
    }
}
#[derive(Debug, Default)]
pub struct Stat {
    pub key: String,
    pub title: String,
    pub system: String,
    pub ms: i64,
    pub count: i64,
    pub last: i64,
}
#[derive(Default)]
pub struct Summary {
    pub total: i64,
    pub sessions: i64,
    pub games: Vec<Stat>,
    pub recent: Vec<Row>,
}
impl Summary {
    pub fn new<'a>(p: &Prefs, lookup: impl Fn(&str) -> Option<&'a Entry>) -> Self {
        let recent = read(p);
        let mut known = HashMap::new();
        let mut keys = BTreeSet::new();
        for row in &recent {
            // A clock adjustment can put the newest metadata before a later wall time.
            let (_, last) = known
                .entry(row.key.as_str())
                .or_insert((row, row.started_at));
            *last = (*last).max(row.started_at);
        }
        for k in p.keys() {
            if let Some(id) = k
                .strip_prefix("playtime/")
                .or_else(|| k.strip_prefix("plays/"))
                && !id.is_empty()
            {
                keys.insert(id);
            }
        }
        let mut total = 0i64;
        let mut sessions = 0i64;
        let mut games = Vec::new();
        for key in keys {
            let ms = p.number(&format!("playtime/{key}")).max(0);
            let count = p.number(&format!("plays/{key}")).clamp(0, i32::MAX.into());
            if ms == 0 && count == 0 {
                continue;
            }
            let live = lookup(key);
            let previous = known.get(key);
            let title = live
                .map(|e| e.title.clone())
                .or_else(|| previous.map(|(row, _)| row.title.clone()))
                .unwrap_or_else(|| fallback(key).into());
            let system = live
                .map(system)
                .or_else(|| previous.map(|(row, _)| row.system.clone()))
                .unwrap_or_else(|| {
                    if key.starts_with(APP_PREFIX) {
                        "App".into()
                    } else {
                        String::new()
                    }
                });
            let last = p
                .number(&format!("play/{key}"))
                .max(live.map_or(0, |e| e.last_played))
                .max(previous.map_or(0, |(_, last)| *last));
            games.push(Stat {
                key: key.into(),
                title,
                system,
                ms,
                count,
                last,
            });
            total = total.saturating_add(ms);
            sessions = sessions.saturating_add(count);
        }
        games.sort_by_cached_key(|g| {
            (
                Reverse(g.ms),
                Reverse(g.count),
                Reverse(g.last),
                g.title.to_lowercase(),
            )
        });
        Self {
            total,
            sessions: sessions.max(recent.len() as i64).min(i32::MAX.into()),
            games,
            recent,
        }
    }
}
pub fn when(ms: i64, now: i64, offset_minutes: i32) -> String {
    if ms <= 0 {
        return String::new();
    }
    let local = |t| {
        DateTime::from_timestamp_millis(t)
            .and_then(|d| d.checked_add_signed(TimeDelta::minutes(offset_minutes as i64)))
    };
    let (Some(day), Some(today)) = (local(ms), local(now)) else {
        return String::new();
    };
    let age = today
        .date_naive()
        .signed_duration_since(day.date_naive())
        .num_days();
    day.format(match age {
        0 => "Today, %-I:%M %p",
        1 => "Yesterday, %-I:%M %p",
        _ if day.year() == today.year() => "%b %-d, %-I:%M %p",
        _ => "%b %-d, %Y",
    })
    .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::home;
    #[test]
    fn legacy_checkpoint_is_folded_into_the_active_record_once() {
        let h = home(true);
        let e = h.b.games().next().unwrap();
        let mut p = Prefs::default();
        let mut tracker = Tracker::default();
        let id = tracker.begin(&mut p, e, 100, 200, 12);
        tracker.pause(&mut p);
        p.store(
            CHECKPOINT,
            &serde_json::json!({"key": e.key, "uptime": 100, "wall": 200, "flushed": 6000}),
        );
        Tracker::restore(&mut p, 12);
        assert!(!p.has(CHECKPOINT));
        let mut restored = Tracker::restore(&mut p, 12);
        assert_eq!(restored.flush(&mut p, id, 8100, 8200), 2000);
    }
    #[test]
    fn flush_crash_restore_and_duplicate_finish_are_idempotent() {
        let h = home(true);
        let e = &h.b.index[&h.b.games[0]];
        let mut tracker = Tracker::default();
        let mut p = Prefs::default();
        let id = tracker.begin(&mut p, e, 200, 300, 12);
        assert!(tracker.finish(&mut p, None, 9000, 10000, true).is_none());
        tracker.pause(&mut p);
        assert_eq!(tracker.flush(&mut p, id + 1, 8300, 8400), 0);
        assert_eq!(tracker.flush(&mut p, id, 8300, 8400), 8100);
        assert!(!p.has(CHECKPOINT));
        let mut t = Tracker::restore(&mut p, 12);
        assert_eq!(t.flush(&mut p, id, 8300, 8500), 0);
        let item = t.finish(&mut p, Some(id), 12200, 12300, true).unwrap();
        assert_eq!(item.duration_ms, 12000);
        assert!(!complete(&mut p, &item, 12000));
        assert!(Tracker::restore(&mut p, 12).active.is_none());
        let stats = Summary::new(&p, |key| h.b.entry(key));
        assert_eq!(stats.sessions, 1);
        assert_eq!(stats.total, 12000);
        assert_eq!(stats.games[0].last, 300);
    }
    #[test]
    fn reboot_and_clock_discontinuities_cannot_credit_days_of_play() {
        let h = home(false);
        let e = h.b.selected().unwrap();
        let mut p = Prefs::default();
        let mut t = Tracker::default();
        t.begin(&mut p, e, 100, 100, 7);
        t.pause(&mut p);
        assert!(Tracker::restore(&mut p, 8).active.is_none());
        for (up, wall) in [(10, 2000), (5000, 6000), (DAY + 101, 2000), (6000, 9 * DAY)] {
            t.begin(&mut p, e, 100, 100, 7);
            assert!(t.finish(&mut p, None, up, wall, false).is_none());
        }
        assert!(read(&p).is_empty());
    }
    #[test]
    fn dates_use_device_calendar_and_roll_at_midnight() {
        assert_eq!(when(1, 60_000, -300), "Today, 7:00 PM");
        assert_eq!(when(1, 7_200_000, -60), "Yesterday, 11:00 PM");
        assert_eq!(when(1, 370 * DAY, 0), "Jan 1, 1970");
    }
}
