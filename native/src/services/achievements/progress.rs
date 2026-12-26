use crate::{
    library::prefs::Prefs,
    services::net::{Error, Result},
};
use indexmap::IndexMap;
use serde_json::Value;

pub fn number(v: &Value) -> Result<i32> {
    v.as_i64()
        .and_then(|n| i32::try_from(n).ok())
        .or_else(|| v.as_str()?.parse::<i32>().ok())
        .filter(|&n| n >= 0)
        .ok_or(Error::Invalid)
}
pub(super) fn game_id(value: &Value) -> Result<i32> {
    match number(value)? {
        0 => Err(Error::Invalid),
        id => Ok(id),
    }
}
pub(super) fn optional_count(v: &Value) -> Result<i32> {
    if v.is_null() { Ok(0) } else { number(v) }
}
fn text(v: &Value) -> &str {
    v.as_str().unwrap_or_default().trim()
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Score {
    pub earned: i32,
    pub total: i32,
    pub hardcore: i32,
    pub award: Option<Award>,
}
#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "kebab-case")]
pub enum Award {
    Mastered,
    Completed,
    BeatenHardcore,
    BeatenSoftcore,
}
impl Award {
    fn key(self) -> &'static str {
        match self {
            Self::Mastered => "mastered",
            Self::Completed => "completed",
            Self::BeatenHardcore => "beaten-hardcore",
            Self::BeatenSoftcore => "beaten-softcore",
        }
    }
    fn label(self) -> &'static str {
        match self {
            Self::Mastered => "Mastered",
            Self::Completed => "Completed",
            Self::BeatenHardcore => "Beaten (Hardcore)",
            Self::BeatenSoftcore => "Beaten",
        }
    }
}
fn normalize(award: &str) -> Option<Award> {
    [
        Award::Mastered,
        Award::Completed,
        Award::BeatenHardcore,
        Award::BeatenSoftcore,
    ]
    .into_iter()
    .find(|a| a.key().eq_ignore_ascii_case(award.trim()))
}
impl Score {
    pub fn label(&self) -> String {
        let mut label = format!("{} / {} earned", self.earned, self.total);
        if let Some(award) = self.award {
            label.push_str("  ·  ");
            label.push_str(award.label());
        } else if self.hardcore > 0 {
            label.push_str(&format!(" ({} HC)", self.hardcore));
        }
        label
    }
    pub fn saved(id: i32, sets: &Prefs, earned: &Prefs) -> Self {
        let count = |p: &Prefs, key: &str| {
            p.number(&format!("{key}/{id}")).clamp(0, i32::MAX as i64) as i32
        };
        Self {
            earned: count(earned, "game"),
            total: count(sets, "total"),
            hardcore: count(earned, "hc"),
            award: normalize(earned.string(&format!("award/{id}"))),
        }
    }
    fn record(&self, id: i32, earned: &mut Prefs) {
        earned.set(format!("game/{id}"), self.earned);
        let hc = format!("hc/{id}");
        if self.hardcore > 0 {
            earned.set(hc, self.hardcore)
        } else {
            earned.remove(&hc)
        }
        let award = format!("award/{id}");
        if let Some(kind) = self.award {
            earned.set(award, kind.key())
        } else {
            earned.remove(&award)
        }
    }
    pub fn update(&self, id: i32, sets: &mut Prefs, earned: &mut Prefs) {
        let before = earned.number(&format!("game/{id}"));
        let total = earned
            .number("total")
            .saturating_sub(before)
            .saturating_add(self.earned.into());
        earned.set("total", total.clamp(0, i32::MAX as i64));
        sets.set(format!("total/{id}"), self.total);
        self.record(id, earned);
    }
}

pub struct Progress {
    games: IndexMap<i32, (Score, Option<String>)>,
    total: i32,
}
impl Progress {
    pub fn apply(&self, earned: &mut Prefs, at: i64) {
        super::clear(earned);
        for (&id, (score, _)) in &self.games {
            score.record(id, earned);
        }
        for (n, title) in self
            .games
            .values()
            .filter_map(|v| v.1.as_deref())
            .take(2)
            .enumerate()
        {
            earned.set(format!("recent/{n}"), title);
        }
        earned.set("total", self.total);
        earned.set("played", self.games.len() as i64);
        earned.set("progressTime", at);
    }
}
fn unlock(row: &Value, count: i32) -> Option<String> {
    let title = text(&row["Title"]);
    let date = text(&row["MostRecentAwardedDate"]).split('T').next()?;
    let pattern = |c: char| if c.is_ascii_digit() { '0' } else { c };
    (count > 0
        && !title.is_empty()
        && date.len() == 10
        && date.chars().map(pattern).eq("0000-00-00".chars()))
    .then(|| format!("{date}  ·  {title}"))
}

/// Replace earned data only after the entire paginated response validates.
/// A game appearing on two pages contributes just its newest reported count.
pub fn completion(mut page: impl FnMut(usize) -> Result<Value>) -> Result<Progress> {
    let mut games = IndexMap::new();
    let mut offset = 0;
    let mut expected = None;
    for _ in 0..200 {
        let response = page(offset)?;
        let total = number(&response["Total"])? as usize;
        let rows = response["Results"].as_array().ok_or(Error::Invalid)?;
        // A changing total can make a partial report look complete.
        if *expected.get_or_insert(total) != total || offset + rows.len() > total {
            return Err(Error::Invalid);
        }
        for row in rows {
            let id = game_id(&row["GameID"])?;
            let hardcore = optional_count(&row["NumAwardedHardcore"])?;
            let earned = number(&row["NumAwarded"])?.max(hardcore);
            let score = Score {
                earned,
                hardcore,
                award: normalize(text(&row["HighestAwardKind"])),
                ..Default::default()
            };
            games.insert(id, (score, unlock(row, earned)));
        }
        offset += rows.len();
        if offset == total {
            let total = games
                .values()
                .try_fold(0i32, |acc, x| acc.checked_add(x.0.earned))
                .ok_or(Error::Invalid)?;
            return Ok(Progress { games, total });
        }
        if rows.is_empty() {
            break;
        }
    }
    Err(Error::Invalid)
}
#[derive(Debug)]
pub struct Badges {
    pub score: Score,
    pub text: String,
    pub offline: bool,
}
pub fn badges(data: &Value) -> Result<Badges> {
    if !data.is_object()
        || data
            .get("Error")
            .is_some_and(|v| !v.is_null() && v != false)
    {
        return Err(Error::Invalid);
    }
    let mut entries = Vec::new();
    let mut count = 0;
    let mut unlocked = 0;
    if let Some(list) = data["Achievements"].as_object() {
        for item in list.values() {
            let tier = if !text(&item["DateEarnedHardcore"]).is_empty() {
                count += 1;
                0
            } else if !text(&item["DateEarned"]).is_empty() {
                1
            } else {
                2
            };
            let points = number(&item["Points"])?;
            unlocked += i32::from(tier < 2);
            let unit = if points == 1 { "pt" } else { "pts" };
            let mark = if tier < 2 { '✓' } else { '○' };
            let mode = if tier == 0 { " (Hardcore)" } else { "" };
            let title = item["Title"].as_str().ok_or(Error::Invalid)?;
            let description = item["Description"].as_str().ok_or(Error::Invalid)?;
            entries.push((
                tier,
                format!("{mark}  {title}   ·   {points} {unit}{mode}\n{description}"),
            ));
        }
    } else if !data["Achievements"].as_array().is_some_and(Vec::is_empty) {
        return Err(Error::Invalid);
    }
    entries.sort();
    let reported = |key: &str| {
        data.get(key)
            .filter(|value| !value.is_null())
            .map(number)
            .transpose()
    };
    let hardcore = reported("NumAwardedToUserHardcore")?
        .or(reported("NumAwardedHardcore")?)
        .unwrap_or(count);
    let earned = reported("NumAwardedToUser")?
        .unwrap_or(unlocked)
        .max(hardcore);
    let total = reported("NumAchievements")?.unwrap_or(entries.len() as i32);
    if total != entries.len() as i32 || earned > total {
        return Err(Error::Invalid);
    }
    let score = Score {
        earned,
        total,
        hardcore,
        award: normalize(text(&data["HighestAwardKind"])),
    };
    let mut lines = vec![];
    if let Some(award) = score.award {
        let suffix = if hardcore > 0 {
            format!(" ({hardcore} hardcore)")
        } else {
            String::new()
        };
        lines.push(format!(
            "★ {}  ·  {earned} / {total} earned{suffix}",
            award.label()
        ));
    } else if hardcore > 0 && !entries.is_empty() {
        lines.push(format!("{earned} / {total} earned  ·  {hardcore} hardcore"));
    }
    lines.extend(entries.into_iter().map(|v| v.1));
    Ok(Badges {
        score,
        text: lines.join("\n\n"),
        offline: false,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    #[test]
    fn validates_all_pages_deduplicates_and_updates_recent_unlocks() {
        let p = completion(|offset| {
            Ok(match offset {
                0 => json!({
                    "Total": "3",
                    "Results": [
                        {"GameID": 1, "NumAwarded": 22},
                        {"GameID": 2, "NumAwarded": 1}
                    ]
                }),
                2 => json!({
                    "Total": 3,
                    "Results": [{
                        "GameID": "1",
                        "NumAwarded": 2,
                        "NumAwardedHardcore": 3,
                        "Title": "A",
                        "MostRecentAwardedDate": "2026-09-01T00:01",
                        "HighestAwardKind": "MASTERED"
                    }]
                }),
                _ => unreachable!(),
            })
        })
        .unwrap();
        let mut saved = Prefs::default();
        saved.set("obsolete", true);
        p.apply(&mut saved, 88);
        assert_eq!(saved.number("total"), 4);
        assert_eq!(saved.number("played"), 2);
        assert_eq!(saved.string("recent/0"), "2026-09-01  ·  A");
        assert_eq!(saved.string("award/1"), "mastered");
        assert!(!saved.has("obsolete"));
    }
    #[test]
    fn incomplete_and_malformed_reports_are_not_committed() {
        for bad in [
            json!(-1),
            json!(0.5),
            json!(true),
            json!("0.2"),
            json!(4294967297u64),
        ] {
            assert!(number(&bad).is_err());
        }
        assert!(completion(|_| Ok(json!({"Total":1,"Results":[]}))).is_err());
        assert!(completion(|_|Ok(json!({"Total":2,"Results":[{"GameID":1,"NumAwarded":2147483647},{"GameID":2,"NumAwarded":4}]}))).is_err());
        let mut calls = 0;
        assert!(
            completion(|_| {
                calls += 1;
                Ok(json!({"Total":300,"Results":[{"GameID":1,"NumAwarded":1}]}))
            })
            .is_err()
        );
        assert_eq!(calls, 200);
    }
    #[test]
    fn badge_tiers_and_score_updates() {
        let data = json!({"NumAwardedToUser":2,"HighestAwardKind":"Beaten-Softcore","Achievements":{
            "1":{"Title":"Hidden","Description":"x","Points":8},
            "2":{"Title":"First","Description":"ok","Points":1,"DateEarnedHardcore":"today"},
            "3":{"Title":"Second","Description":"hello","Points":3,"DateEarned":"today"}
        }});
        let b = badges(&data).unwrap();
        assert!(b.text.find("First").unwrap() < b.text.find("Second").unwrap());
        assert!(b.text.find("Second").unwrap() < b.text.find("Hidden").unwrap());
        assert!(b.text.contains("1 pt (Hardcore)"));
        let (mut sets, mut earned) = (Prefs::default(), Prefs::default());
        b.score.update(1, &mut sets, &mut earned);
        b.score.update(1, &mut sets, &mut earned);
        assert_eq!(earned.number("total"), 2);
        assert_eq!(
            Score::saved(1, &sets, &earned).label(),
            "2 / 3 earned  ·  Beaten"
        );
    }
}
