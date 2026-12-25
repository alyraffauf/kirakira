use super::*;
use crate::library::entry::Fields;
use indexmap::IndexSet;
const REGIONS: &[&str] = &["us", "wor", "eu", "ss", "jp"];

fn index(order: &[&str], key: &str) -> Option<usize> {
    order.iter().position(|s| s.eq_ignore_ascii_case(key))
}
fn localized<'a>(list: &'a Value, field: &str, preferences: &[&str]) -> Option<&'a str> {
    array(list)
        .iter()
        .filter(|v| !text(&v["text"]).is_empty())
        .min_by_key(|v| index(preferences, text(&v[field])).unwrap_or(preferences.len()))
        .map(|v| text(&v["text"]))
}
fn date(value: &str) -> Option<String> {
    let mut parts = value.trim().split('-');
    let year = parts.next()?;
    let month = parts.next().unwrap_or("01");
    let day = parts.next().unwrap_or("01");
    if year == "0000"
        || year.len() != 4
        || month.len() != 2
        || day.len() != 2
        || parts.next().is_some()
        || [year, month, day]
            .iter()
            .any(|s| !s.bytes().all(|b| b.is_ascii_digit()))
    {
        return None;
    }
    Some(format!("{year}{month}{day}T000000"))
}
fn rating(value: &str) -> Option<String> {
    let n = value.parse::<f64>().ok()?;
    if !n.is_finite() || n <= 0. || n > 100. {
        return None;
    }
    let value = if n <= 1. {
        n
    } else if n <= 20. {
        n / 20.
    } else {
        n / 100.
    };
    Some(format!("{value:.2}"))
}
pub(super) fn metadata(game: &Value) -> Fields {
    let mut fields = Fields::new();
    for (name, key) in [
        ("developer", "developpeur"),
        ("publisher", "editeur"),
        ("players", "joueurs"),
    ] {
        let s = text(&game[key]["text"]);
        if !s.is_empty() {
            fields.insert(name.into(), s.into());
        }
    }
    if let Some(s) = localized(&game["synopsis"], "langue", &["en"]) {
        fields.insert("desc".into(), s.into());
    }
    let genres: IndexSet<_> = array(&game["genres"])
        .iter()
        .filter_map(|item| localized(&item["noms"], "langue", &["en"]))
        .collect();
    if !genres.is_empty() {
        fields.insert(
            "genre".into(),
            genres.into_iter().collect::<Vec<_>>().join(", "),
        );
    }
    if let Some(s) = localized(&game["dates"], "region", REGIONS).and_then(date) {
        fields.insert("releasedate".into(), s);
    }
    if let Some(s) = rating(text(&game["note"]["text"])) {
        fields.insert("rating".into(), s);
    }
    fields
}
pub(super) fn artwork(game: &Value, slot: Slot) -> Option<Candidate> {
    let types: &[&str] = match slot {
        Slot::Cover => &["box-2D", "box-2D-front", "box-3D", "mixrbv2", "mixrbv1"],
        Slot::Hero => &["fanart", "ss", "sstitle", "screenmarquee"],
        Slot::Logo => &["wheel-hd", "wheel", "wheel-carbon", "wheel-steel"],
    };
    array(&game["medias"])
        .iter()
        .enumerate()
        .filter_map(|(i, item)| {
            let order = index(types, text(&item["type"]))?;
            let url = text(&item["url"]);
            if !Provider::Screen.permits(url, true)
                || !(ext(text(&item["format"])) || path_ext(url))
            {
                return None;
            }
            let region = index(REGIONS, text(&item["region"])).unwrap_or(REGIONS.len());
            Some((order * 100 + region * 10 + i, url))
        })
        .min_by_key(|&(priority, _)| priority)
        .map(|(_, url)| Candidate {
            url: url.into(),
            provider: Provider::Screen,
        })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    #[test]
    fn selects_localized_metadata_and_falls_back_to_the_first_translation() {
        let game = json!({
            "synopsis":[{"langue":"fr","text":"Monde"},{"langue":"en","text":"World"}],
            "genres":[{"noms":[{"langue":"de","text":"Sport"}]},{"noms":[{"langue":"es","text":"Sport"}]}],
            "dates":[{"region":"jp","text":"2000-01-10"},{"region":"us","text":"2002"}],
            "note":{"text":"17"},
            "medias":[{"type":"box-3D","region":"us","url":"https://api.screenscraper.fr/fallback.png"},
            {"type":"box-2D","region":"eu","format":"jpg","url":"https://api.screenscraper.fr/image.php?id=42"}]
        });
        let f = metadata(&game);
        assert_eq!(f["desc"], "World");
        assert_eq!(f["genre"], "Sport");
        assert_eq!(f["releasedate"], "20020101T000000");
        assert_eq!(f["rating"], "0.85");
        assert!(artwork(&game, Slot::Cover).unwrap().url.ends_with("id=42"));
        assert!(artwork(&game, Slot::Logo).is_none());
        assert_eq!(rating("NaN"), None);
        assert_eq!(rating("90").as_deref(), Some("0.90"));
        assert_eq!(date("0000"), None);
    }
    #[test]
    fn system_ids_honor_direct_matches_and_known_platform_aliases() {
        assert_eq!(systems::id("GENESIS"), 1);
        assert_eq!(systems::id(" SFC "), 4);
        assert_eq!(systems::id("supergrafx"), 31);
        assert_eq!(systems::id("ngpc"), 82);
        assert_eq!(systems::id("consolearcade"), 75);
        assert_eq!(systems::id("pico8"), 234);
        assert_eq!(systems::id("manualunknown"), 0);
    }
}
