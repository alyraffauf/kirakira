use super::*;
use crate::{library::entry::Entry, library::files};
use regex::Regex;
use std::sync::LazyLock;

fn collapse(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}
pub(super) fn title(raw: &str) -> String {
    static SQUARE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\[[^\]]*\]").unwrap());
    static TAGS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\([^)]*\)").unwrap());
    static ARTICLE: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"(?i)^(.+?),\s+(the|a|an)(\s*[-:].*)?$").unwrap());
    let plain = raw.replace('_', " ");
    let mut s = collapse(&TAGS.replace_all(&SQUARE.replace_all(&plain, ""), ""));
    if s.is_empty() {
        s = collapse(&plain.replace(['(', ')', '[', ']'], " "));
    }
    if let Some(cap) = ARTICLE.captures(&s) {
        return collapse(&format!(
            "{} {}{}",
            &cap[2],
            cap[1].trim(),
            cap.get(3).map_or("", |m| m.as_str())
        ));
    }
    s
}
fn valid(id: &str) -> bool {
    (1..=10).contains(&id.len())
        && id.bytes().all(|b| b.is_ascii_digit())
        && id.bytes().any(|b| b != b'0')
}
fn parse(s: &str) -> Option<&str> {
    static SHORTCUT: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"(?i)steam://run(?:gameid)?/([0-9]{1,10})\b").unwrap());
    let s = s.trim_start_matches('\u{feff}').trim();
    if valid(s) {
        return Some(s);
    }
    if let Some(id) = SHORTCUT
        .captures(s)
        .and_then(|c| c.get(1))
        .map(|v| v.as_str())
        .filter(|s| valid(s))
    {
        return Some(id);
    }
    s.split(['\r', '\n']).map(str::trim).find(|id| valid(id))
}
pub(super) fn app_id(e: &Entry) -> Option<String> {
    let path = e.rom()?;
    let shortcut = matches!(
        files::extension(path).to_ascii_lowercase().as_str(),
        "steam" | "steamappid"
    );
    if !shortcut && !e.system_id().eq_ignore_ascii_case("steam") {
        return None;
    }
    if let Ok(s) = files::text(path, 4096)
        && let Some(id) = parse(&s)
    {
        return Some(id.into());
    }
    let id = files::stem(path).trim();
    (shortcut && valid(id)).then(|| id.into())
}
fn fold(raw: &str) -> String {
    crate::library::search::fold(raw)
        .split(|c: char| !c.is_ascii_alphanumeric())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ")
}
fn int(v: &Value) -> i64 {
    v.as_i64()
        .or_else(|| v.as_str()?.parse().ok())
        .and_then(|n| i32::try_from(n).ok())
        .unwrap_or(0) as i64
}
pub(super) fn direct(v: &Value) -> Option<i64> {
    let id = int(&v["data"]["id"]);
    (v["success"] == true && id > 0).then_some(id)
}
pub(super) fn search(v: &Value, query: &str) -> Option<i64> {
    if v["success"] != true {
        return None;
    }
    let target = fold(query);
    let mut best = None;
    for (i, item) in array(&v["data"]).iter().enumerate() {
        let id = int(&item["id"]);
        if id <= 0 {
            continue;
        }
        let name = fold(text(&item["name"]));
        let mut rank = if item["verified"] == true { 20 } else { 0 } - i as i64 * 2;
        if !name.is_empty() && !target.is_empty() {
            let delta = name.len().abs_diff(target.len()).min(200) as i64;
            rank += if name == target {
                1000
            } else if name.starts_with(&target) {
                400 - delta
            } else if target.starts_with(&name) {
                300 - delta
            } else if name.contains(&target) {
                150
            } else {
                0
            };
        }
        if best.is_none_or(|(score, _)| score < rank) {
            best = Some((rank, id));
        }
    }
    best.map(|(_, id)| id)
}
pub(super) fn artwork(v: &Value, slot: Slot) -> Option<Candidate> {
    if v["success"] != true {
        return None;
    }
    let mut best = None;
    for (i, item) in array(&v["data"]).iter().enumerate() {
        if ["nsfw", "humor", "epilepsy"]
            .iter()
            .any(|&k| item[k] == true || text(&item[k]).eq_ignore_ascii_case("true"))
        {
            continue;
        }
        let url = text(&item["url"]);
        if !Provider::Steam.permits(url, true) {
            continue;
        }
        let mime = text(&item["mime"]).to_ascii_lowercase();
        let ext = match mime.as_str() {
            "image/png" => "png",
            "image/jpeg" | "image/jpg" => "jpg",
            "image/webp" => "webp",
            "" if path_ext(url) => url.split('?').next()?.rsplit('.').next()?,
            _ => continue,
        }
        .to_ascii_lowercase();
        let (w, h) = (int(&item["width"]), int(&item["height"]));
        let mut score = 10 * int(&item["score"])
            + 2 * (int(&item["upvotes"]) - int(&item["downvotes"]))
            - i as i64;
        match slot {
            Slot::Cover => {
                if w > 0 && h > 0 {
                    score += if 10 * h >= 12 * w {
                        2000
                    } else if 100 * h >= 85 * w {
                        1500
                    } else {
                        -500
                    };
                    if (400..=2048).contains(&w) {
                        score += 100;
                    }
                }
                if matches!(ext.as_str(), "png" | "webp") {
                    score += 20;
                }
            }
            Slot::Hero => {
                if w > h && h > 0 {
                    score += 2000;
                }
                if (1280..=3840).contains(&w) && h > 0 {
                    score += 150;
                }
                if matches!(ext.as_str(), "png" | "jpg" | "jpeg") {
                    score += 20;
                }
            }
            Slot::Logo => {
                score += match ext.as_str() {
                    "png" => 500,
                    "webp" => 300,
                    _ => 0,
                };
                if (300..=2400).contains(&w) {
                    score += 100;
                }
            }
        }
        if best.is_none_or(|(prior, _)| prior < score) {
            best = Some((score, url));
        }
    }
    best.map(|(_, url)| Candidate {
        url: url.into(),
        provider: Provider::Steam,
    })
}
#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    #[test]
    fn search_strips_tags_keeps_subtitles_and_prefers_exact_matches() {
        assert_eq!(title(" Axis,_The : Orbit_(USA) [!] "), "The Axis : Orbit");
        assert_eq!(title("[Only]"), "Only");
        let data = json!({"success":true,"data":[{"id":6,"name":"Space 2","verified":true},{"id":8,"name":"Space!"}]});
        assert_eq!(search(&data, "SPACE"), Some(8));
        assert_eq!(
            parse("\u{feff} [InternetShortcut]\nURL=steam://rungameid/107"),
            Some("107")
        );
        assert_eq!(parse("99999999999"), None);
        assert_eq!(parse("0"), None);
    }
    #[test]
    fn unaccented_exact_match_beats_a_verified_sequel() {
        let data = json!({"success":true,"data":[
            {"id":1,"name":"Pokémon 2","verified":true},
            {"id":2,"name":"Pokemon"}
        ]});
        assert_eq!(search(&data, "Pokémon"), Some(2));
    }
    #[test]
    fn steam_shortcuts_accept_standalone_ids_with_any_line_ending() {
        for end in ["\n", "\r\n", "\r"] {
            let file = format!("Game{end} 107 {end}Game name");
            assert_eq!(parse(&file), Some("107"));
        }
    }
    #[test]
    fn art_is_static_trusted_and_ranked_for_each_surface() {
        let items = json!({"success":true,"data":[
            {"score":99999,"epilepsy":true,"url":"https://cdn.steamgriddb.com/bad.jpg"},
            {"score":88888,"url":"https://cdn.steamgriddb.com/bad.gif"},
            {"score":77777,"url":"https://example.org/bad.png"},
            {"url":"https://cdn.steamgriddb.com/wide.jpg","width":1920,"height":1080},
            {"url":"https://cdn.steamgriddb.com/tall.png","width":640,"height":900}
        ]});
        assert!(
            artwork(&items, Slot::Cover)
                .unwrap()
                .url
                .ends_with("tall.png")
        );
        assert!(
            artwork(&items, Slot::Logo)
                .unwrap()
                .url
                .ends_with("tall.png")
        );
        assert!(
            artwork(&items, Slot::Hero)
                .unwrap()
                .url
                .ends_with("wide.jpg")
        );
    }
}
